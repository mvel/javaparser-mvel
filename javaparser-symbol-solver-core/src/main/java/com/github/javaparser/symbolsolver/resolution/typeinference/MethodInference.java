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

package com.github.javaparser.symbolsolver.resolution.typeinference;

import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedParameterDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.logic.ConflictingGenericTypesException;
import com.github.javaparser.resolution.logic.InferenceContext;
import com.github.javaparser.resolution.model.LambdaArgumentTypePlaceholder;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.resolution.types.ResolvedTypeVariable;
import com.github.javaparser.resolution.types.parametrization.ResolvedTypeParametersMap;
import com.github.javaparser.resolution.types.parametrization.TypeParameterSubstitution;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.javaparsermodel.ThrownExceptions;
import com.github.javaparser.utils.Pair;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Creates the contexts to infer the type parameters of the methods.
 */
public final class MethodInference {

    private MethodInference() {}

    /**
     * Only the type parameters of the method are unknown. The ones of its type are known from the type of the scope.
     */
    public static InferenceContext of(ResolvedMethodLikeDeclaration method, TypeSolver typeSolver) {
        return of(method.getTypeParameters(), typeSolver);
    }

    public static InferenceContext of(List<ResolvedTypeParameterDeclaration> typeParameters, TypeSolver typeSolver) {
        return new InferenceContext(
                typeSolver, typeParameters, types -> LeastUpperBoundLogic.of().lub(types));
    }

    /**
     * Infers the type parameters of a method that is called.
     *
     * @param typeArguments the types of the type parameters that are already known, such as the ones of the type of the
     *                      scope and the explicit ones
     * @param arguments the expressions that are passed. It can be empty if they are not known.
     * @return the method with the known and the inferred types. The type parameters that depend on something else, such
     * as what is returned by a lambda or the type that is expected by the caller, are still there.
     */
    public static MethodUsage infer(
            ResolvedMethodDeclaration method,
            TypeParameterSubstitution typeArguments,
            List<ResolvedType> argumentTypes,
            List<Expression> arguments,
            TypeSolver typeSolver) {
        // The method is needed to give a type to the parameters of the lambdas that are in its arguments
        InferenceContext context =
                infer(method, method.getTypeParameters(), typeArguments, argumentTypes, arguments, false, typeSolver);

        TypeParameterSubstitution substitution = new TypeParameterSubstitution();
        typeArguments.getValues().forEach(value -> substitution.add(value.a, value.b));
        for (ResolvedTypeParameterDeclaration typeParameter : method.getTypeParameters()) {
            if (typeArguments.getValues().stream().noneMatch(value -> value.a.isSameAs(typeParameter))) {
                context.getInferredType(typeParameter).ifPresent(type -> substitution.add(typeParameter, type));
            }
        }
        return new MethodUsage(method).replaceTypeParameters(substitution);
    }

    /**
     * Infers the type parameters of a method that is called considering also where its result goes (JLS 18.5.2.1), as in
     * {@code List<Object> list = Arrays.asList("")}, that would be a {@code List<String>} without knowing it.
     *
     * @param method the method with the types that follow from its arguments
     * @param targetType the type of what the result is assigned to, or null if it is not known. What remains free in the
     *                   arguments, or in the result, gets a type anyway, as in {@code var list = List.of()}.
     * @param isPartial true if more about the result will be known later: then nothing that is free gets a type
     * @param withLambdas false to not consider the lambdas whose parameters do not have a type yet
     * @return nothing if the target type does not fit the arguments
     */
    public static Optional<MethodUsage> inferWithTarget(
            MethodUsage method,
            List<ResolvedType> argumentTypes,
            List<Expression> arguments,
            ResolvedType targetType,
            boolean isPartial,
            boolean withLambdas,
            TypeSolver typeSolver) {
        ResolvedMethodDeclaration declaration = method.getDeclaration();
        List<ResolvedTypeParameterDeclaration> typeParameters = declaration.getTypeParameters();
        InferenceContext context = of(typeParameters, typeSolver);
        UnaryOperator<ResolvedType> withInferenceVariables =
                type -> method.typeParametersMap().replaceAll(context.addSingle(type));
        addArguments(
                context,
                declaration,
                typeParameters,
                withInferenceVariables,
                argumentTypes,
                arguments,
                true,
                withLambdas,
                typeSolver);
        // What is not known from the types of the arguments comes from the method references
        List<ResolvedTypeParameterDeclaration> knownOtherwise = typeParameters.stream()
                .filter(typeParameter -> !context.getInferredType(typeParameter).isPresent())
                .filter(typeParameter -> method.typeParametersMap()
                        .getValueBySignature(typeParameter.getQualifiedName())
                        .isPresent())
                .collect(Collectors.toList());
        try {
            if (targetType != null) {
                context.addActualType(targetType, withInferenceVariables.apply(declaration.getReturnType()));
            }
            if (!isPartial) {
                addDeclaredBounds(context, typeParameters, withInferenceVariables);
            }
            context.incorporate();
        } catch (ConflictingGenericTypesException e) {
            return Optional.empty();
        }
        for (ResolvedTypeParameterDeclaration typeParameter : knownOtherwise) {
            context.markAsNotFree(context.addSingle(new ResolvedTypeVariable(typeParameter)));
        }
        if (!isPartial) {
            context.determineFreeVariables();
        }
        if (!context.isConsistent()) {
            return Optional.empty();
        }
        TypeParameterSubstitution substitution = new TypeParameterSubstitution();
        for (ResolvedTypeParameterDeclaration typeParameter : typeParameters) {
            Optional<ResolvedType> inferredType = context.getInferredType(typeParameter);
            Optional<ResolvedType> previousType =
                    method.typeParametersMap().getValueBySignature(typeParameter.getQualifiedName());
            if (inferredType.isPresent()
                    && knownOtherwise.contains(typeParameter)
                    && !inferredType.get().isAssignableBy(previousType.get())) {
                return Optional.empty();
            }
            (inferredType.isPresent() ? inferredType : previousType)
                    .ifPresent(type -> substitution.add(typeParameter, type));
        }
        MethodUsage unknown = new MethodUsage(declaration);
        ResolvedTypeParametersMap.Builder ofTheScope = method.typeParametersMap().toBuilder();
        substitution.getValues().forEach(value -> ofTheScope.setValue(value.a, value.b));
        return Optional.of(unknown.replaceTypeParameters(ofTheScope.build().toSubstitution()));
    }

    /**
     * Infers the type arguments of a class instance creation with a diamond, e.g. {@code new ArrayList<>(strings)}.
     *
     * @param withLambdas false to not consider the lambdas whose parameters do not have a type yet
     * @return the type arguments, or nothing if some of them do not follow from the arguments of the constructor
     */
    public static Optional<List<ResolvedType>> inferDiamond(
            ResolvedConstructorDeclaration constructor,
            List<Expression> arguments,
            boolean withLambdas,
            TypeSolver typeSolver) {
        List<ResolvedType> argumentTypes = argumentTypesOfDiamond(arguments, withLambdas, typeSolver);
        List<ResolvedTypeParameterDeclaration> classTypeParameters =
                constructor.declaringType().getTypeParameters();
        InferenceContext context = infer(
                constructor,
                typeParametersOfDiamond(constructor),
                new TypeParameterSubstitution(),
                argumentTypes,
                arguments,
                withLambdas,
                typeSolver);
        List<ResolvedType> result = new ArrayList<>();
        for (ResolvedTypeParameterDeclaration typeParameter : classTypeParameters) {
            Optional<ResolvedType> inferredType = context.getInferredType(typeParameter);
            if (inferredType.isPresent()) {
                result.add(inferredType.get());
            } else if (isInside(constructor.declaringType(), arguments)
                    && isMentioned(typeParameter, argumentTypes, arguments, withLambdas, typeSolver)) {
                // new Node<>(element) in the class Node<E>
                result.add(new ResolvedTypeVariable(typeParameter));
            }
        }
        return result.size() == classTypeParameters.size() ? Optional.of(result) : Optional.empty();
    }

    /**
     * Infers the type arguments of a diamond considering also where the object goes, as in
     * {@code List<Object> list = new ArrayList<>(List.of(""))}.
     *
     * @param type the class that is created
     * @param constructor nothing if there is none, as for an anonymous class that implements an interface
     * @param targetType the type of what the object is assigned to, or null if it is not known
     * @param withLambdas false to not consider the lambdas whose parameters do not have a type yet
     * @return the types of the type parameters of the class and of the constructor, without the ones that are not known,
     * or nothing if the target type does not fit the arguments
     */
    public static Optional<TypeParameterSubstitution> inferDiamondWithTarget(
            ObjectCreationExpr creation,
            ResolvedReferenceTypeDeclaration type,
            Optional<ResolvedConstructorDeclaration> constructor,
            List<ResolvedType> argumentTypes,
            ResolvedType targetType,
            boolean withLambdas,
            TypeSolver typeSolver) {
        List<ResolvedTypeParameterDeclaration> typeParameters =
                constructor.map(MethodInference::typeParametersOfDiamond).orElseGet(type::getTypeParameters);
        InferenceContext context = of(typeParameters, typeSolver);
        constructor.ifPresent(declaration -> addArguments(
                context,
                declaration,
                typeParameters,
                context::addSingle,
                argumentTypes,
                creation.getArguments(),
                true,
                withLambdas,
                typeSolver));
        try {
            if (targetType != null) {
                context.addActualType(targetType, context.addSingle(ReferenceTypeImpl.undeterminedParameters(type)));
            }
            addDeclaredBounds(context, typeParameters, context::addSingle);
            context.incorporate();
        } catch (ConflictingGenericTypesException e) {
            return Optional.empty();
        }
        context.determineFreeVariables();
        if (!context.isConsistent()) {
            return Optional.empty();
        }
        boolean isInside = isInside(type, Collections.singletonList(creation));
        TypeParameterSubstitution substitution = new TypeParameterSubstitution();
        for (ResolvedTypeParameterDeclaration typeParameter : typeParameters) {
            // The object is not created with a wildcard. If there is one it comes from an argument, whose type is
            // captured.
            Optional<ResolvedType> inferredType =
                    context.getInferredType(typeParameter).filter(inferred -> !inferred.isWildcard());
            List<ResolvedTypeParameterDeclaration> self = Collections.singletonList(typeParameter);
            if (inferredType.isPresent()) {
                substitution.add(typeParameter, inferredType.get());
            } else if (isInside
                    && (targetType != null && targetType.mention(self)
                            || isMentioned(
                                    typeParameter, argumentTypes, creation.getArguments(), withLambdas, typeSolver))) {
                // Node<E> node = new Node<>() in the class Node<E>
                substitution.add(typeParameter, new ResolvedTypeVariable(typeParameter));
            }
        }
        return Optional.of(substitution);
    }

    /**
     * In {@code <K, M extends Map<K, String>> M index(Supplier<M> map, K key)} the bound tells what is the K of the map
     * that is created by {@code TreeMap::new} (JLS 18.1.3).
     */
    private static void addDeclaredBounds(
            InferenceContext context,
            List<ResolvedTypeParameterDeclaration> typeParameters,
            UnaryOperator<ResolvedType> withInferenceVariables) {
        for (ResolvedTypeParameterDeclaration typeParameter : typeParameters) {
            for (ResolvedTypeParameterDeclaration.Bound bound : typeParameter.getBounds()) {
                if (bound.isExtends()
                        && bound.getType().isReferenceType()
                        && bound.getType().mention(typeParameters)
                        && !bound.getType().mention(Collections.singletonList(typeParameter))) {
                    context.addActualType(
                            withInferenceVariables.apply(bound.getType()),
                            withInferenceVariables.apply(new ResolvedTypeVariable(typeParameter)));
                }
            }
        }
    }

    /**
     * @param arguments some arguments of a call, that are lambdas whose parameters are known, or that contain lambdas
     * @param types the types of the parameters that they are passed to
     * @return what they say about the type parameters
     */
    public static TypeParameterSubstitution inferFromLambdas(
            List<ResolvedTypeParameterDeclaration> typeParameters,
            List<Expression> arguments,
            List<ResolvedType> types,
            TypeSolver typeSolver) {
        InferenceContext context = of(typeParameters, typeSolver);
        TypeParameterSubstitution result = new TypeParameterSubstitution();
        try {
            for (int i = 0; i < arguments.size(); i++) {
                Expression argument = arguments.get(i);
                ResolvedType formalType = context.addSingle(types.get(i));
                if (hasFunction(argument)) {
                    FunctionArguments.add(context, argument, formalType, true, true, typeSolver);
                } else {
                    ResolvedType type = JavaParserFacade.get(typeSolver).getType(argument);
                    context.addActualType(
                            formalType, typeOfArgument(context, argument, type, types.get(i), true, true, typeSolver));
                }
            }
            context.incorporate();
        } catch (ConflictingGenericTypesException e) {
            return result;
        }
        for (ResolvedTypeParameterDeclaration typeParameter : typeParameters) {
            context.getInferredType(typeParameter).ifPresent(type -> result.add(typeParameter, type));
        }
        return result;
    }

    private static boolean isMentioned(
            ResolvedTypeParameterDeclaration typeParameter,
            List<ResolvedType> argumentTypes,
            List<Expression> arguments,
            boolean withLambdas,
            TypeSolver typeSolver) {
        List<ResolvedTypeParameterDeclaration> self = Collections.singletonList(typeParameter);
        return argumentTypes.stream().anyMatch(type -> type.mention(self))
                || arguments.stream()
                        .anyMatch(argument -> FunctionArguments.returns(
                                argument, type -> type.mention(self), withLambdas, typeSolver));
    }

    /**
     * The types of the lambdas and of the method references are not known: they are the ones of the parameters.
     */
    private static List<ResolvedType> argumentTypesOfDiamond(
            List<Expression> arguments, boolean withLambdas, TypeSolver typeSolver) {
        List<ResolvedType> argumentTypes = new ArrayList<>();
        for (Expression argument : arguments) {
            if (hasFunction(argument)) {
                argumentTypes.add(new LambdaArgumentTypePlaceholder(argumentTypes.size()));
            } else {
                JavaParserFacade facade = JavaParserFacade.get(typeSolver);
                argumentTypes.add(
                        withLambdas || !FunctionArguments.needsParameterTypes(argument)
                                ? facade.getType(argument)
                                : facade.getType(argument, false));
            }
        }
        return argumentTypes;
    }

    private static boolean isInside(ResolvedReferenceTypeDeclaration declaration, List<Expression> arguments) {
        return declaration
                .toAst()
                .filter(ast -> arguments.stream().anyMatch(ast::isAncestorOf))
                .isPresent();
    }

    private static InferenceContext infer(
            ResolvedMethodLikeDeclaration method,
            List<ResolvedTypeParameterDeclaration> typeParameters,
            TypeParameterSubstitution typeArguments,
            List<ResolvedType> argumentTypes,
            List<Expression> arguments,
            boolean withLambdas,
            TypeSolver typeSolver) {
        InferenceContext context = of(typeParameters, typeSolver);
        // First the inference variables, because a method that calls itself can have its own type parameters among the
        // type arguments
        addArguments(
                context,
                method,
                typeParameters,
                formalType -> typeArguments.apply(context.addSingle(formalType)),
                argumentTypes,
                arguments,
                false,
                withLambdas,
                typeSolver);
        context.inferFromDeclaredBounds();
        return context;
    }

    /**
     * @param withInferenceVariables replaces the type parameters in the types of the parameters
     * @param withCalls true to infer also the type parameters of the calls among the arguments
     * @param withLambdas false to not consider the lambdas whose parameters do not have a type yet
     */
    private static void addArguments(
            InferenceContext context,
            ResolvedMethodLikeDeclaration method,
            List<ResolvedTypeParameterDeclaration> typeParameters,
            UnaryOperator<ResolvedType> withInferenceVariables,
            List<ResolvedType> argumentTypes,
            List<Expression> arguments,
            boolean withCalls,
            boolean withLambdas,
            TypeSolver typeSolver) {
        if (typeParameters.stream()
                .anyMatch(typeParameter -> ThrownExceptions.isException(typeParameter, typeSolver))) {
            method.getSpecifiedExceptions().forEach(type -> context.markAsThrown(withInferenceVariables.apply(type)));
        }
        int params = method.getNumberOfParams();
        for (int i = 0; i < argumentTypes.size(); i++) {
            ResolvedType argumentType = argumentTypes.get(i);
            ResolvedParameterDeclaration param = method.getParam(Math.min(i, params - 1));
            ResolvedType formalType = param.getType();
            if (param.isVariadic() && !(argumentTypes.size() == params && isPassedAsArray(formalType, argumentType))) {
                formalType = formalType.asArrayType().getComponentType();
            }
            if (!formalType.mention(typeParameters)) {
                continue;
            }
            boolean isFunction = i < arguments.size() && hasFunction(arguments.get(i));
            if (isFunction && !withCalls && !(method instanceof ResolvedConstructorDeclaration)) {
                // What it returns is in its type, if it is already known
                FunctionArguments.addDeclaredParameters(
                        context, arguments.get(i), withInferenceVariables.apply(formalType), typeSolver);
            } else if (isFunction) {
                FunctionArguments.add(
                        context,
                        arguments.get(i),
                        withInferenceVariables.apply(formalType),
                        withCalls,
                        withLambdas,
                        typeSolver);
                continue;
            }
            if (i < arguments.size()) {
                argumentType = typeOfArgument(
                        context, arguments.get(i), argumentType, formalType, withCalls, withLambdas, typeSolver);
            }
            if (formalType.isReferenceType()
                    && argumentType.isReferenceType()
                    && argumentType.asReferenceType().isRawType()) {
                // An unchecked conversion tells nothing about the type arguments (JLS 18.2.2)
                continue;
            }
            context.addActualType(withInferenceVariables.apply(formalType), argumentType);
        }
    }

    /**
     * What an argument leaves open is inferred together with the call that it is passed to.
     */
    static ResolvedType typeOfArgument(
            InferenceContext context,
            Expression argument,
            ResolvedType argumentType,
            ResolvedType declaredType,
            boolean withCalls,
            boolean withLambdas,
            TypeSolver typeSolver) {
        Expression expression = argument;
        while (expression.isEnclosedExpr()) {
            expression = expression.asEnclosedExpr().getInner();
        }
        if (expression.isObjectCreationExpr()
                && expression.asObjectCreationExpr().getType().isUsingDiamondOperator()
                && argumentType.isReferenceType()
                && (argumentType.asReferenceType().isRawType()
                        ? withCalls
                        : withLambdas || !FunctionArguments.needsParameterTypes(expression))) {
            // In max(new ArrayList<>(integers), number) the list can be a List<Number>
            ObjectCreationExpr creation = expression.asObjectCreationExpr();
            SymbolReference<ResolvedConstructorDeclaration> constructor =
                    JavaParserFacade.get(typeSolver).solve(creation, withLambdas);
            if (constructor.isSolved()) {
                return typeOfDiamond(
                        context,
                        creation,
                        constructor.getCorrespondingDeclaration(),
                        withCalls,
                        withLambdas,
                        typeSolver);
            }
        }
        if (withCalls && expression.isMethodCallExpr() && isAffectedByParameter(declaredType, argumentType)) {
            MethodCallExpr call = expression.asMethodCallExpr();
            MethodUsage method = JavaParserFacade.get(typeSolver).solveMethodAsUsage(call);
            if (isInferred(call, method)) {
                return typeOfCall(context, call, method, withLambdas, typeSolver);
            }
        }
        ResolvedType type = context.withUnknownTypeParameters(
                argumentType, UndeterminedTypeParameters.of(argument, argumentType, typeSolver));
        if (withCalls
                && argument.findFirst(Expression.class, MethodInference::isFunction)
                        .isPresent()) {
            context.markAsNotFree(type);
        }
        return type;
    }

    private static boolean isFunction(Expression expression) {
        return expression.isLambdaExpr() || expression.isMethodReferenceExpr();
    }

    /**
     * Is the argument, or one of its possible values, a lambda or a method reference?
     */
    public static boolean hasFunction(Expression argument) {
        if (argument.isEnclosedExpr()) {
            return hasFunction(argument.asEnclosedExpr().getInner());
        }
        if (argument.isConditionalExpr()) {
            return hasFunction(argument.asConditionalExpr().getThenExpr())
                    || hasFunction(argument.asConditionalExpr().getElseExpr());
        }
        return isFunction(argument);
    }

    /**
     * Can the type of a call depend on the parameter that it is passed to? It cannot if the parameter only gives upper
     * bounds to types that are already known, as an Entry&lt;String, Integer&gt; that is passed to an
     * Entry&lt;? extends K, ? extends V&gt;.
     */
    public static boolean isAffectedByParameter(ResolvedType declaredType, ResolvedType argumentType) {
        if (!mentionsTypes(argumentType)) {
            return false;
        }
        if (!declaredType.isReferenceType() || !argumentType.isReferenceType()) {
            return true;
        }
        List<ResolvedType> parameters = declaredType.asReferenceType().typeParametersValues();
        return parameters.isEmpty()
                || !parameters.stream()
                        .allMatch(type -> type.isWildcard()
                                && (!type.asWildcard().isBounded()
                                        || type.asWildcard().isExtends()))
                || !argumentType.asReferenceType().typeParametersValues().stream()
                        .allMatch(type -> type.isReferenceType()
                                && !mentionsTypes(type)
                                // It can come from a diamond, whose type arguments are not known yet
                                && !type.asReferenceType().isRawType());
    }

    private static boolean mentionsTypes(ResolvedType type) {
        return type.isTypeVariable()
                || type.isReferenceType()
                        && !type.asReferenceType().typeParametersValues().isEmpty()
                || type.isArray() && mentionsTypes(type.asArrayType().getComponentType());
    }

    /**
     * Does the type of the call depend on the inference of the type parameters of the method?
     */
    public static boolean isInferred(MethodCallExpr call, MethodUsage method) {
        List<ResolvedTypeParameterDeclaration> typeParameters =
                method.getDeclaration().getTypeParameters();
        return !call.getTypeArguments().isPresent()
                && !typeParameters.isEmpty()
                && method.getDeclaration().getReturnType().mention(typeParameters);
    }

    /**
     * Has the method a type parameter for an exception? What a lambda throws can depend on it, also if the type of the
     * call does not.
     */
    public static boolean isExceptionInferred(MethodCallExpr call, MethodUsage method, TypeSolver typeSolver) {
        return !call.getTypeArguments().isPresent()
                && method.getDeclaration().getTypeParameters().stream()
                        .anyMatch(typeParameter -> ThrownExceptions.isException(typeParameter, typeSolver));
    }

    private static ResolvedType typeOfCall(
            InferenceContext context,
            MethodCallExpr call,
            MethodUsage method,
            boolean withLambdas,
            TypeSolver typeSolver) {
        ResolvedMethodDeclaration declaration = method.getDeclaration();
        List<ResolvedTypeParameterDeclaration> typeParameters = declaration.getTypeParameters();
        TypeParameterSubstitution inferenceVariables = context.newInferenceVariables(typeParameters);
        UnaryOperator<ResolvedType> withInferenceVariables =
                type -> method.typeParametersMap().replaceAll(inferenceVariables.apply(type));
        List<ResolvedType> argumentTypes = call.getArguments().stream()
                .map(argument -> JavaParserFacade.get(typeSolver).getType(argument, false))
                .collect(Collectors.toList());
        addArguments(
                context,
                declaration,
                typeParameters,
                withInferenceVariables,
                argumentTypes,
                call.getArguments(),
                true,
                withLambdas,
                typeSolver);
        for (Pair<ResolvedTypeParameterDeclaration, ResolvedType> variable : inferenceVariables.getValues()) {
            // It can come from a method reference
            method.typeParametersMap()
                    .getValueBySignature(variable.a.getQualifiedName())
                    .filter(type -> context.resolve(variable.b).isTypeVariable())
                    .ifPresent(type -> context.addActualType(variable.b, type));
        }
        addDeclaredBounds(context, typeParameters, withInferenceVariables);
        return withInferenceVariables.apply(declaration.getReturnType());
    }

    private static ResolvedType typeOfDiamond(
            InferenceContext context,
            ObjectCreationExpr creation,
            ResolvedConstructorDeclaration constructor,
            boolean withCalls,
            boolean withLambdas,
            TypeSolver typeSolver) {
        List<ResolvedTypeParameterDeclaration> typeParameters = typeParametersOfDiamond(constructor);
        TypeParameterSubstitution inferenceVariables = context.newInferenceVariables(typeParameters);
        List<ResolvedType> argumentTypes = argumentTypesOfDiamond(creation.getArguments(), withLambdas, typeSolver);
        addArguments(
                context,
                constructor,
                typeParameters,
                inferenceVariables::apply,
                argumentTypes,
                creation.getArguments(),
                withCalls,
                withLambdas,
                typeSolver);
        return inferenceVariables.apply(ReferenceTypeImpl.undeterminedParameters(constructor.declaringType()));
    }

    public static List<ResolvedTypeParameterDeclaration> typeParametersOfDiamond(
            ResolvedConstructorDeclaration constructor) {
        List<ResolvedTypeParameterDeclaration> typeParameters =
                new ArrayList<>(constructor.declaringType().getTypeParameters());
        typeParameters.addAll(constructor.getTypeParameters());
        return typeParameters;
    }

    /**
     * The argument can be the array itself, but an int[] is a single element of a T... because T cannot be int.
     */
    private static boolean isPassedAsArray(ResolvedType formalType, ResolvedType argumentType) {
        if (argumentType.isNull()) {
            return true;
        }
        return argumentType.isArray()
                && argumentType.asArrayType().getComponentType().isPrimitive()
                        == formalType.asArrayType().getComponentType().isPrimitive();
    }
}
