/*
 * Copyright (C) 2015-2016 Federico Tomassetti
 * Copyright (C) 2017-2026 The JavaParser Team.
 *
 * This file is part of JavaParser.
 *
 * JavaParser can be used either under the terms of
 * a) the GNU Lesser General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 * b) the terms of the Apache License
 *
 * You should have received a copy of both licenses in LICENCE.LGPL and
 * LICENCE.APACHE. Please refer to those files for details.
 *
 * JavaParser is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 */

package com.github.javaparser.symbolsolver.javaparsermodel;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithArguments;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.ThrowStmt;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.AssociableToAST;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParametrizable;
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic;
import com.github.javaparser.resolution.logic.MethodResolutionLogic;
import com.github.javaparser.resolution.model.LambdaArgumentTypePlaceholder;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.resolution.types.ResolvedWildcard;
import com.github.javaparser.resolution.types.parametrization.TypeParameterSubstitution;
import com.github.javaparser.symbolsolver.resolution.typeinference.FunctionArguments;
import com.github.javaparser.symbolsolver.resolution.typeinference.LeastUpperBoundLogic;
import com.github.javaparser.symbolsolver.resolution.typeinference.MethodInference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The type of the call of a generic method depends on its target type (JLS 15.12): {@code List<Object> list =
 * Arrays.asList("")} is right because the call is a {@code List<Object>}.
 * <p>
 * The target type of an argument is known only when the method it is passed to has been found, and to find it the type of
 * the argument is needed. For that reason {@link JavaParserFacade#getType} gives the type that follows from the
 * arguments of a call, and the resolution of the methods uses it. The target type is considered only here, for the type
 * that is asked for from outside.
 */
public final class CallTypes {

    private CallTypes() {}

    /**
     * @param type the type of the expression according to {@link JavaParserFacade#getType}
     * @return the type of the expression in the place where it is. If the target type does not fit it is the given type:
     * in such a case the code is not valid, or it needs a conversion that Java does not have.
     */
    public static ResolvedType withTarget(Expression expression, ResolvedType type, TypeSolver typeSolver) {
        Expression inner = expression;
        while (inner instanceof EnclosedExpr) {
            inner = ((EnclosedExpr) inner).getInner();
        }
        if (isDiamond(inner) && type.isReferenceType()) {
            return typeOfDiamond((ObjectCreationExpr) inner, type.asReferenceType(), typeSolver);
        }
        if (inner.isLambdaExpr() || inner.isMethodReferenceExpr()) {
            return typeOfFunction(inner, type, typeSolver);
        }
        if (inner.isConditionalExpr() && isRawType(type)) {
            // Both operands are the same diamond, or something else that is a raw type
            return withTarget(inner.asConditionalExpr().getThenExpr(), type, typeSolver);
        }
        if (inner.isConditionalExpr() && !isKnown(type, inner)) {
            return typeOfOperands(inner.asConditionalExpr(), type, typeSolver);
        }
        if (!(inner instanceof MethodCallExpr)
                || !hasTypeArguments(type)
                        && !isRawType(type)
                        && inner.asMethodCallExpr().getArguments().stream().noneMatch(MethodInference::hasFunction)) {
            return type;
        }
        MethodCallExpr call = (MethodCallExpr) inner;
        try {
            if (!canHaveTarget(call) && !isOpen(call, type, true, typeSolver)) {
                return type;
            }
            ResolvedType returnType =
                    JavaParserFacade.get(typeSolver).solveMethodWithTarget(call).returnType();
            return returnType.isWildcard() ? type : returnType;
        } catch (RuntimeException e) {
            // Something around the call cannot be resolved, but the call can
            return type;
        }
    }

    /**
     * The type of a conditional expression such as {@code b ? new ArrayList<>() : null} or
     * {@code b ? f(() -> 1) : f(() -> 2)}, if it is not known without the target type or the lambdas of its operands.
     */
    private static ResolvedType typeOfOperands(ConditionalExpr conditional, ResolvedType type, TypeSolver typeSolver) {
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        ResolvedType thenType =
                withTarget(conditional.getThenExpr(), facade.getType(conditional.getThenExpr()), typeSolver);
        ResolvedType elseType =
                withTarget(conditional.getElseExpr(), facade.getType(conditional.getElseExpr()), typeSolver);
        if (thenType.equals(elseType) || elseType.isNull()) {
            return thenType;
        }
        if (thenType.isNull()) {
            return elseType;
        }
        if (!thenType.isReferenceType() || !elseType.isReferenceType()) {
            return type;
        }
        return LeastUpperBoundLogic.of().lub(new LinkedHashSet<>(Arrays.asList(thenType, elseType)));
    }

    /**
     * What a lambda or a method reference returns can be open, as in {@code groupingBy(f, TreeMap::new, toList())}.
     */
    private static ResolvedType typeOfFunction(Expression function, ResolvedType type, TypeSolver typeSolver) {
        if (isKnown(type, function) && !mentionsRawType(type)) {
            return type;
        }
        try {
            return targetType(function, type, true, typeSolver)
                    .filter(target -> isKnown(target, function))
                    .orElse(type);
        } catch (RuntimeException e) {
            // As for the calls
            return type;
        }
    }

    private static boolean mentionsRawType(ResolvedType type) {
        if (type.isArray()) {
            return mentionsRawType(type.asArrayType().getComponentType());
        }
        if (type.isWildcard()) {
            return type.asWildcard().isBounded()
                    && mentionsRawType(type.asWildcard().getBoundedType());
        }
        return isRawType(type)
                || type.isReferenceType()
                        && type.asReferenceType().typeParametersValues().stream()
                                .anyMatch(CallTypes::mentionsRawType);
    }

    static boolean isDiamond(Node node) {
        return node instanceof ObjectCreationExpr
                && ((ObjectCreationExpr) node).getType().isUsingDiamondOperator();
    }

    private static ResolvedType typeOfDiamond(
            ObjectCreationExpr creation, ResolvedReferenceType type, TypeSolver typeSolver) {
        Optional<ResolvedReferenceTypeDeclaration> declaration = type.getTypeDeclaration();
        if (!declaration.isPresent() || !canHaveTarget(creation) && !isOpen(creation, type, true, typeSolver)) {
            return type;
        }
        try {
            TypeParameterSubstitution substitution =
                    JavaParserFacade.get(typeSolver).solveDiamondWithTarget(creation);
            List<ResolvedType> typeArguments = new ArrayList<>();
            for (ResolvedTypeParameterDeclaration typeParameter :
                    declaration.get().getTypeParameters()) {
                substitution.getValues().stream()
                        .filter(value -> value.a.isSameAs(typeParameter))
                        .findFirst()
                        .ifPresent(value -> typeArguments.add(value.b));
            }
            return typeArguments.size() == declaration.get().getTypeParameters().size()
                    ? new ReferenceTypeImpl(declaration.get(), typeArguments)
                    : type;
        } catch (RuntimeException e) {
            // As for the calls
            return type;
        }
    }

    /**
     * @return the types that the type parameters of the class and of its constructor stand for. It is empty if nothing is
     * known apart from what follows from the arguments.
     *
     * @param withLambdas false to know what gives a type to the parameters of the lambdas among the arguments. The ones
     *                    that need one are not considered then.
     */
    static TypeParameterSubstitution typeArgumentsOfDiamond(
            ObjectCreationExpr creation, boolean withLambdas, TypeSolver typeSolver) {
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        ResolvedType type = facade.getType(creation, withLambdas);
        TypeParameterSubstitution unknown = new TypeParameterSubstitution();
        if (!type.isReferenceType()
                || !type.asReferenceType().getTypeDeclaration().isPresent()) {
            return unknown;
        }
        ResolvedReferenceTypeDeclaration declaration =
                type.asReferenceType().getTypeDeclaration().get();
        ResolvedType typeWithParameters =
                type.asReferenceType().isRawType() ? ReferenceTypeImpl.undeterminedParameters(declaration) : type;
        Optional<ResolvedType> resultType =
                withLambdas ? Optional.empty() : typeOfResultFromOtherLambdas(creation, typeSolver);
        Optional<ResolvedType> targetType = resultType.isPresent()
                ? resultType
                : targetType(creation, typeWithParameters, withLambdas, typeSolver)
                        .filter(target -> isKnown(target, creation));
        boolean isOpen =
                (targetType.isPresent() || hasNoTarget(creation)) && isOpen(creation, type, withLambdas, typeSolver);
        Optional<ResolvedConstructorDeclaration> constructor =
                constructorOf(creation, declaration, withLambdas, typeSolver);
        if (!constructor.isPresent() && !creation.getArguments().isEmpty()) {
            return unknown;
        }
        List<ResolvedType> argumentTypes = argumentTypes(creation, typeSolver);
        if (constructor.isPresent() && needsUncheckedConversion(creation, constructor.get(), argumentTypes)) {
            return unknown;
        }
        Optional<TypeParameterSubstitution> result =
                targetType.flatMap(target -> MethodInference.inferDiamondWithTarget(
                        creation, declaration, constructor, argumentTypes, target, withLambdas, typeSolver));
        if (!result.isPresent() && (!withLambdas || isOpen || !targetType.isPresent() && hasNoTarget(creation))) {
            result = MethodInference.inferDiamondWithTarget(
                    creation, declaration, constructor, argumentTypes, null, withLambdas, typeSolver);
        }
        return result.orElse(unknown);
    }

    /**
     * The object has a raw type if an argument has one, and the parameter does not (JLS 18.5.2).
     */
    private static boolean needsUncheckedConversion(
            ObjectCreationExpr creation, ResolvedConstructorDeclaration constructor, List<ResolvedType> argumentTypes) {
        for (int i = 0; i < argumentTypes.size(); i++) {
            ResolvedType argumentType = argumentTypes.get(i);
            ResolvedType parameterType = declaredType(constructor, i);
            if (argumentType.isReferenceType()
                    && argumentType.asReferenceType().isRawType()
                    && !isOpen(creation.getArgument(i), argumentType)
                    && parameterType.isReferenceType()
                    && !parameterType.asReferenceType().typeParametersValues().isEmpty()
                    && parameterType.mention(constructor.declaringType().getTypeParameters())) {
                return true;
            }
        }
        return false;
    }

    private static Optional<ResolvedConstructorDeclaration> constructorOf(
            ObjectCreationExpr creation,
            ResolvedReferenceTypeDeclaration declaration,
            boolean withLambdas,
            TypeSolver typeSolver) {
        if (declaration.isInterface()) {
            return Optional.empty();
        }
        SymbolReference<ResolvedConstructorDeclaration> constructor =
                JavaParserFacade.get(typeSolver).solve(creation, withLambdas);
        return constructor.isSolved() ? Optional.of(constructor.getCorrespondingDeclaration()) : Optional.empty();
    }

    private static boolean hasNoTarget(Expression call) {
        Node parent = call.getParentNode().orElse(null);
        while (parent instanceof EnclosedExpr || parent instanceof ConditionalExpr) {
            parent = parent.getParentNode().orElse(null);
        }
        return !canHaveTarget(call)
                || parent instanceof CastExpr
                || parent instanceof VariableDeclarator
                        && ((VariableDeclarator) parent).getType().isVarType();
    }

    /**
     * Is there a type parameter without a type, as in {@code List.of()} and {@code new ArrayList<>()}, in the call or in
     * one of its arguments?
     *
     * @param withLambdas false to not consider the lambdas whose parameters do not have a type yet
     */
    private static <E extends Expression & NodeWithArguments<?>> boolean isOpen(
            E call, ResolvedType type, boolean withLambdas, TypeSolver typeSolver) {
        return isOpen(call, type)
                || call.getArguments().stream()
                        .filter(argument ->
                                argument.isMethodCallExpr() || argument.isEnclosedExpr() || isDiamond(argument))
                        .filter(argument -> !MethodInference.hasFunction(argument))
                        .anyMatch(argument -> isOpen(
                                argument, JavaParserFacade.get(typeSolver).getType(argument, false)))
                || call.getArguments().stream()
                        .anyMatch(argument -> returnsOpenDiamond(argument, false, withLambdas, typeSolver));
    }

    /**
     * Does a lambda, that is the argument or that is passed to it, return a diamond whose type arguments are not known? The
     * type of the argument does not tell: it is a raw type then, as the one of {@code () -> new TreeMap<>()}. The same
     * is true for {@code TreeMap::new}.
     */
    private static boolean returnsOpenDiamond(
            Expression argument, boolean isReturned, boolean withLambdas, TypeSolver typeSolver) {
        if (argument.isEnclosedExpr()) {
            return returnsOpenDiamond(argument.asEnclosedExpr().getInner(), isReturned, withLambdas, typeSolver);
        }
        if (argument.isConditionalExpr()) {
            ConditionalExpr conditional = argument.asConditionalExpr();
            return returnsOpenDiamond(conditional.getThenExpr(), isReturned, withLambdas, typeSolver)
                    || returnsOpenDiamond(conditional.getElseExpr(), isReturned, withLambdas, typeSolver);
        }
        if (argument.isLambdaExpr()) {
            return (withLambdas || !FunctionArguments.needsParameterTypes(argument))
                    && LambdaBodies.results(argument.asLambdaExpr()).stream()
                            .anyMatch(result -> returnsOpenDiamond(result, true, withLambdas, typeSolver));
        }
        if (argument.isMethodReferenceExpr()) {
            MethodReferenceExpr reference = argument.asMethodReferenceExpr();
            return reference.getIdentifier().equals("new")
                    && isRawType(FunctionArguments.typeOfScope(reference, JavaParserFacade.get(typeSolver)));
        }
        boolean isDiamond = isDiamond(argument);
        if (isDiamond
                && isReturned
                && isRawType(JavaParserFacade.get(typeSolver).getType(argument, withLambdas))) {
            return true;
        }
        return (isDiamond || argument.isMethodCallExpr())
                && ((NodeWithArguments<?>) argument)
                        .getArguments().stream()
                                .anyMatch(inner -> returnsOpenDiamond(inner, false, withLambdas, typeSolver));
    }

    private static boolean isRawType(ResolvedType type) {
        return type.isReferenceType() && type.asReferenceType().isRawType();
    }

    private static boolean isOpen(Expression expression, ResolvedType type) {
        Expression inner = expression;
        while (inner instanceof EnclosedExpr) {
            inner = ((EnclosedExpr) inner).getInner();
        }
        // The type arguments of a diamond that are not known are missing
        return !isKnown(type, expression)
                || isDiamond(inner)
                        && type.isReferenceType()
                        && type.asReferenceType().isRawType();
    }

    /**
     * Most calls are the scope of another one, or an operand. They do not have to be examined further.
     */
    private static boolean canHaveTarget(Expression call) {
        Node child = call;
        Node parent = child.getParentNode().orElse(null);
        while (parent instanceof EnclosedExpr || parent instanceof ConditionalExpr) {
            child = parent;
            parent = child.getParentNode().orElse(null);
        }
        if (parent instanceof MethodCallExpr) {
            return ((MethodCallExpr) parent).getScope().orElse(null) != child;
        }
        if (parent instanceof ExpressionStmt) {
            Node container = parent.getParentNode().orElse(null);
            return container instanceof LambdaExpr || container instanceof SwitchEntry;
        }
        return !(parent instanceof FieldAccessExpr
                || parent instanceof BinaryExpr
                || parent instanceof UnaryExpr
                || parent instanceof ThrowStmt
                || parent instanceof ForEachStmt);
    }

    private static boolean hasTypeArguments(ResolvedType type) {
        return type.isTypeVariable()
                || type.isReferenceType()
                        && !type.asReferenceType().typeParametersValues().isEmpty()
                || type.isArray() && hasTypeArguments(type.asArrayType().getComponentType());
    }

    /**
     * @return the method with the types that follow also from the target type, or the given method if the target type is
     * not known or does not matter
     */
    static MethodUsage withTarget(MethodCallExpr call, MethodUsage method, boolean withLambdas, TypeSolver typeSolver) {
        boolean isInferred = MethodInference.isInferred(call, method);
        boolean isExceptionInferred = MethodInference.isExceptionInferred(call, method, typeSolver);
        if (!isInferred && !isExceptionInferred) {
            return method;
        }
        Optional<ResolvedType> place =
                isInferred ? targetType(call, method.returnType(), withLambdas, typeSolver) : Optional.empty();
        // The value of the call is not used if the lambda that contains it returns nothing
        boolean hasNoTarget = !isInferred
                || place.filter(ResolvedType::isVoid).isPresent()
                || !place.isPresent() && hasNoTarget(call);
        place = place.filter(type -> !type.isVoid());
        Optional<ResolvedType> targetType = place.filter(type -> isKnown(type, call));
        boolean isPartial = !withLambdas && !targetType.isPresent();
        if (isPartial) {
            targetType = place.flatMap(type -> knownPart(type, call));
        }
        // A target that is not known does not mean that there is none
        boolean isOpen = (targetType.isPresent() || hasNoTarget)
                && (isExceptionInferred || isOpen(call, method.returnType(), withLambdas, typeSolver));
        if (!targetType.isPresent() && !isOpen) {
            return method;
        }
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        List<ResolvedType> argumentTypes = call.getArguments().stream()
                .map(argument -> facade.getType(argument, false))
                .collect(Collectors.toList());
        Optional<MethodUsage> result = targetType.flatMap(type -> MethodInference.inferWithTarget(
                method, argumentTypes, call.getArguments(), type, isPartial, withLambdas, typeSolver));
        if (!result.isPresent() && isOpen) {
            result = MethodInference.inferWithTarget(
                    method,
                    argumentTypes,
                    call.getArguments(),
                    null,
                    !withLambdas && place.isPresent(),
                    withLambdas,
                    typeSolver);
        }
        return result.orElse(method);
    }

    /**
     * @return the method with the types that follow from all of its arguments, the lambdas included
     */
    static MethodUsage withoutTarget(MethodCallExpr call, MethodUsage method, TypeSolver typeSolver) {
        List<ResolvedType> argumentTypes = call.getArguments().stream()
                .map(argument -> JavaParserFacade.get(typeSolver).getType(argument, false))
                .collect(Collectors.toList());
        return MethodInference.inferWithTarget(
                        method, argumentTypes, call.getArguments(), null, false, true, typeSolver)
                .orElse(method);
    }

    /**
     * As {@link #withoutTarget(MethodCallExpr, MethodUsage, TypeSolver)}, for a diamond.
     */
    static Optional<TypeParameterSubstitution> withoutTarget(
            ObjectCreationExpr creation, ResolvedConstructorDeclaration constructor, TypeSolver typeSolver) {
        return MethodInference.inferDiamondWithTarget(
                creation,
                constructor.declaringType(),
                Optional.of(constructor),
                argumentTypes(creation, typeSolver),
                null,
                true,
                typeSolver);
    }

    private static List<ResolvedType> argumentTypes(ObjectCreationExpr creation, TypeSolver typeSolver) {
        List<ResolvedType> argumentTypes = new ArrayList<>();
        for (Expression argument : creation.getArguments()) {
            argumentTypes.add(
                    MethodInference.hasFunction(argument)
                            ? new LambdaArgumentTypePlaceholder(argumentTypes.size())
                            : JavaParserFacade.get(typeSolver).getType(argument, false));
        }
        return argumentTypes;
    }

    private static Optional<ResolvedType> targetType(
            Expression call, ResolvedType type, boolean withLambdas, TypeSolver typeSolver) {
        Node child = call;
        Node parent = child.getParentNode().orElse(null);
        while (parent instanceof EnclosedExpr
                || parent instanceof ConditionalExpr && ((ConditionalExpr) parent).getCondition() != child) {
            child = parent;
            parent = child.getParentNode().orElse(null);
        }
        if (parent instanceof MethodCallExpr) {
            return targetTypeOfArgument((MethodCallExpr) parent, child, type, withLambdas, typeSolver);
        }
        if (isDiamond(parent)) {
            return targetTypeOfArgument((ObjectCreationExpr) parent, child, type, withLambdas, typeSolver);
        }
        if (parent instanceof CastExpr
                || parent instanceof AssignExpr
                        && (((AssignExpr) parent).getTarget() == child
                                || ((AssignExpr) parent).getOperator() != AssignExpr.Operator.ASSIGN)) {
            // A cast does not give a type to a call (JLS 15.12)
            return Optional.empty();
        }
        return TargetTypes.of(call, withLambdas, typeSolver);
    }

    private static int positionOf(Node argument, NodeList<Expression> arguments) {
        for (int i = 0; i < arguments.size(); i++) {
            if (arguments.get(i) == argument) {
                return i;
            }
        }
        // It is the scope
        return -1;
    }

    private static boolean isVariadic(ResolvedMethodLikeDeclaration method, int position) {
        return method.hasVariadicParameter() && position >= method.getNumberOfParams() - 1;
    }

    private static ResolvedType declaredType(ResolvedMethodLikeDeclaration method, int position) {
        boolean isVariadic = isVariadic(method, position);
        ResolvedType type = method.getParam(isVariadic ? method.getNumberOfParams() - 1 : position)
                .getType();
        return componentType(type, isVariadic);
    }

    private static Optional<ResolvedType> targetTypeOfArgument(
            MethodCallExpr call, Node argument, ResolvedType argumentType, boolean withLambdas, TypeSolver typeSolver) {
        int position = positionOf(argument, call.getArguments());
        if (position < 0) {
            return Optional.empty();
        }
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        // Inferring the types of a call takes much more time than finding its method
        ResolvedMethodDeclaration declaration = facade.calledMethod(call);
        if (!MethodInference.isAffectedByParameter(declaredType(declaration, position), argumentType)) {
            return Optional.empty();
        }
        MethodUsage method = withLambdas ? facade.solveMethodWithTarget(call) : facade.solveMethodForLambdas(call);
        ResolvedType type = MethodResolutionLogic.getMethodUsageExplicitAndVariadicParameterType(method, position);
        // An array can be passed as it is to a variable arity parameter, but its type is not needed
        return Optional.ofNullable(type)
                .map(parameterType -> componentType(parameterType, isVariadic(declaration, position)));
    }

    /** An argument of a constructor whose class has a diamond. */
    private static Optional<ResolvedType> targetTypeOfArgument(
            ObjectCreationExpr creation,
            Node argument,
            ResolvedType argumentType,
            boolean withLambdas,
            TypeSolver typeSolver) {
        int position = positionOf(argument, creation.getArguments());
        if (position < 0) {
            return Optional.empty();
        }
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        SymbolReference<ResolvedConstructorDeclaration> constructor = facade.solve(creation, withLambdas);
        if (!constructor.isSolved()) {
            return Optional.empty();
        }
        ResolvedType declaredType = declaredType(constructor.getCorrespondingDeclaration(), position);
        return MethodInference.isAffectedByParameter(declaredType, argumentType)
                ? Optional.of((withLambdas
                                ? facade.solveDiamondWithTarget(creation)
                                : facade.solveDiamondForLambdas(creation))
                        .apply(declaredType))
                : Optional.empty();
    }

    private static ResolvedType componentType(ResolvedType type, boolean isVariadic) {
        return isVariadic && type.isArray() ? type.asArrayType().getComponentType() : type;
    }

    /**
     * The target can depend on what the lambdas return, but not all of it: the one of {@code toMap(s -> s, s -> 1)} in
     * {@code strings.collect(...)} is a {@code Collector<? super String, A, R>}, that says what s is.
     */
    private static Optional<ResolvedType> knownPart(ResolvedType type, Node place) {
        return type.isReferenceType() ? Optional.of(knownArgument(type, place)) : Optional.empty();
    }

    private static ResolvedType knownArgument(ResolvedType type, Node place) {
        if (isKnown(type, place)) {
            return type;
        }
        return type.isReferenceType()
                ? type.asReferenceType().transformTypeParameters(argument -> knownArgument(argument, place))
                : ResolvedWildcard.UNBOUNDED;
    }

    /**
     * @param type the type of the parameter that the argument, which has a lambda, is passed to
     * @return the type with what follows from the other lambdas, if it is needed to know the parameters of the lambda
     */
    static ResolvedType withOtherLambdas(
            Expression call, Expression argument, ResolvedType type, TypeSolver typeSolver) {
        if (hasKnownParameters(type, call)) {
            return type;
        }
        ResolvedType result = typeArgumentsFromOtherLambdas(call, argument, typeSolver)
                .apply(declaredType(calledDeclaration(call, typeSolver), argument, call));
        return hasKnownParameters(result, call) ? result : type;
    }

    /**
     * What a lambda returns can have the type of a type parameter that only the lambda determines, as the {@code M extends
     * Map<K, D>} of {@code groupingBy(s -> s.length(), () -> new TreeMap<>((x, y) -> y - x), toList())}. Its bound says
     * what the types of x and y are then (JLS 18.1.3).
     *
     * @param creation a diamond
     * @return nothing if a lambda does not return it, or if none of its arguments needs to know it
     */
    private static Optional<ResolvedType> typeOfResultFromOtherLambdas(
            ObjectCreationExpr creation, TypeSolver typeSolver) {
        if (creation.getArguments().stream().noneMatch(FunctionArguments::needsParameterTypes)) {
            return Optional.empty();
        }
        Node result = creation;
        Node parent = result.getParentNode().orElse(null);
        while (parent instanceof EnclosedExpr
                || parent instanceof ConditionalExpr && ((ConditionalExpr) parent).getCondition() != result) {
            result = parent;
            parent = result.getParentNode().orElse(null);
        }
        LambdaExpr lambda =
                parent == null ? null : parent.findAncestor(LambdaExpr.class).orElse(null);
        if (lambda == null || !LambdaBodies.results(lambda).contains(result)) {
            return Optional.empty();
        }
        Expression argument = (Expression) TargetTypes.argumentOf(lambda);
        Node call = argument.getParentNode().orElse(null);
        if (!(call instanceof MethodCallExpr || isDiamond(call))
                || positionOf(argument, ((NodeWithArguments<?>) call).getArguments()) < 0) {
            return Optional.empty();
        }
        ResolvedMethodLikeDeclaration declaration = calledDeclaration((Expression) call, typeSolver);
        return TargetTypes.returnedByFunctionalMethod(declaredType(declaration, argument, (Expression) call))
                .flatMap(type -> type.isTypeVariable()
                        ? type.asTypeParameter().getBounds().stream()
                                .filter(ResolvedTypeParameterDeclaration.Bound::isExtends)
                                .map(ResolvedTypeParameterDeclaration.Bound::getType)
                                .findFirst()
                        : Optional.of(type))
                .filter(ResolvedType::isReferenceType)
                .map(typeArgumentsFromOtherLambdas((Expression) call, argument, typeSolver)::apply)
                .flatMap(type -> knownPart(type, creation));
    }

    private static ResolvedType declaredType(
            ResolvedMethodLikeDeclaration declaration, Expression argument, Expression call) {
        return declaredType(declaration, positionOf(argument, ((NodeWithArguments<?>) call).getArguments()));
    }

    private static ResolvedMethodLikeDeclaration calledDeclaration(Expression call, TypeSolver typeSolver) {
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        return call.isMethodCallExpr()
                ? facade.calledMethod(call.asMethodCallExpr())
                : facade.solve(call.asObjectCreationExpr(), false).getCorrespondingDeclaration();
    }

    /**
     * @return what is known about the type parameters without the given argument
     */
    private static TypeParameterSubstitution typeArgumentsFromOtherLambdas(
            Expression call, Expression argument, TypeSolver typeSolver) {
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        ResolvedMethodLikeDeclaration declaration = calledDeclaration(call, typeSolver);
        List<ResolvedTypeParameterDeclaration> typeParameters;
        TypeParameterSubstitution typeArguments;
        if (call.isMethodCallExpr()) {
            typeParameters = declaration.getTypeParameters();
            typeArguments = facade.solveMethodForLambdas(call.asMethodCallExpr())
                    .typeParametersMap()
                    .toSubstitution();
        } else {
            typeParameters = MethodInference.typeParametersOfDiamond((ResolvedConstructorDeclaration) declaration);
            typeArguments = facade.solveDiamondForLambdas(call.asObjectCreationExpr());
        }
        TypeParameterSubstitution known = new TypeParameterSubstitution();
        typeArguments.getValues().stream()
                .filter(value -> isKnown(value.b, call))
                .forEach(value -> known.add(value.a, value.b));
        NodeList<Expression> arguments = ((NodeWithArguments<?>) call).getArguments();
        List<Expression> others = new ArrayList<>();
        List<ResolvedType> types = new ArrayList<>();
        for (int i = 0; i < arguments.size(); i++) {
            Expression other = arguments.get(i);
            if (other == argument || !FunctionArguments.needsParameterTypes(other)) {
                continue;
            }
            boolean isFunction = MethodInference.hasFunction(other);
            ResolvedType parameterType = known.apply(declaredType(declaration, i));
            if (!isFunction || hasKnownParameters(parameterType, call)) {
                others.add(other);
                types.add(parameterType);
            }
        }
        MethodInference.inferFromLambdas(typeParameters, others, types, typeSolver).getValues().stream()
                .filter(value -> known.getValues().stream().noneMatch(other -> other.a.isSameAs(value.a)))
                .forEach(value -> known.add(value.a, value.b));
        return known;
    }

    private static boolean hasKnownParameters(ResolvedType functionalInterface, Node place) {
        return FunctionalInterfaceLogic.getParametrizedFunctionalMethod(functionalInterface)
                .filter(method -> method.getParamTypes().stream().allMatch(type -> isKnown(type, place)))
                .isPresent();
    }

    /**
     * Type variables are types only where they are declared. The other ones were not inferred.
     */
    private static boolean isKnown(ResolvedType type, Node place) {
        if (type.isTypeVariable()) {
            ResolvedTypeParametrizable container = type.asTypeParameter().getContainer();
            return container instanceof AssociableToAST
                    && ((AssociableToAST) container)
                            .toAst()
                            .filter(ast -> ast.isAncestorOf(place))
                            .isPresent();
        }
        if (type.isArray()) {
            return isKnown(type.asArrayType().getComponentType(), place);
        }
        if (type.isWildcard()) {
            return !type.asWildcard().isBounded() || isKnown(type.asWildcard().getBoundedType(), place);
        }
        return !type.isReferenceType()
                || type.asReferenceType().typeParametersValues().stream()
                        .allMatch(argument -> isKnown(argument, place));
    }
}
