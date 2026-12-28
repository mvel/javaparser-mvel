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
import com.github.javaparser.ast.body.MethodDeclaration;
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
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SwitchExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.YieldStmt;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.AssociableToAST;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParametrizable;
import com.github.javaparser.resolution.logic.MethodResolutionLogic;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.resolution.typeinference.MethodInference;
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
        if (!(inner instanceof MethodCallExpr) || !hasTypeArguments(type)) {
            return type;
        }
        MethodCallExpr call = (MethodCallExpr) inner;
        try {
            if (!canHaveTarget(call) && !isOpen(call, type, typeSolver)) {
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
     * Is there a type parameter without a type, as in {@code List.of()}, in the call or in one of its arguments?
     */
    private static boolean isOpen(MethodCallExpr call, ResolvedType type, TypeSolver typeSolver) {
        return !isKnown(type, call)
                || call.getArguments().stream()
                        .filter(argument -> argument.isMethodCallExpr() || argument.isEnclosedExpr())
                        .anyMatch(argument ->
                                !isKnown(JavaParserFacade.get(typeSolver).getType(argument, false), call));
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
    static MethodUsage withTarget(MethodCallExpr call, MethodUsage method, TypeSolver typeSolver) {
        if (!MethodInference.isInferred(call, method)) {
            return method;
        }
        Optional<ResolvedType> targetType =
                targetType(call, method.returnType(), typeSolver).filter(type -> isKnown(type, call));
        // A target that is not known does not mean that there is none
        boolean isOpen = (targetType.isPresent() || hasNoTarget(call)) && isOpen(call, method.returnType(), typeSolver);
        if (!targetType.isPresent() && !isOpen) {
            return method;
        }
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        List<ResolvedType> argumentTypes = call.getArguments().stream()
                .map(argument -> facade.getType(argument, false))
                .collect(Collectors.toList());
        Optional<MethodUsage> result = targetType.flatMap(
                type -> MethodInference.inferWithTarget(method, argumentTypes, call.getArguments(), type, typeSolver));
        if (!result.isPresent() && isOpen) {
            result = MethodInference.inferWithTarget(method, argumentTypes, call.getArguments(), null, typeSolver);
        }
        return result.orElse(method);
    }

    private static Optional<ResolvedType> targetType(Expression call, ResolvedType type, TypeSolver typeSolver) {
        Node child = call;
        Node parent = child.getParentNode().orElse(null);
        while (parent instanceof EnclosedExpr
                || parent instanceof ConditionalExpr && ((ConditionalExpr) parent).getCondition() != child) {
            child = parent;
            parent = child.getParentNode().orElse(null);
        }
        if (parent instanceof MethodCallExpr) {
            return targetTypeOfArgument((MethodCallExpr) parent, child, type, typeSolver);
        }
        if (parent instanceof CastExpr
                || parent instanceof AssignExpr
                        && (((AssignExpr) parent).getTarget() == child
                                || ((AssignExpr) parent).getOperator() != AssignExpr.Operator.ASSIGN)
                || parent instanceof ObjectCreationExpr
                        && ((ObjectCreationExpr) parent).getType().isUsingDiamondOperator()) {
            // A cast does not give a type to a call (JLS 15.12)
            return Optional.empty();
        }
        return isResultOfInferredLambda(parent, typeSolver) ? Optional.empty() : TargetTypes.of(call, typeSolver);
    }

    /**
     * Is it the result of a lambda that is itself used to infer what its result is (JLS 18.2.1), as in
     * {@code map(x -> List.of(x))}? Its type does not come from there then.
     */
    private static boolean isResultOfInferredLambda(Node place, TypeSolver typeSolver) {
        Node node = place;
        while (!(node instanceof LambdaExpr)) {
            Node parent = node == null ? null : node.getParentNode().orElse(null);
            if (node instanceof YieldStmt || node instanceof ExpressionStmt && parent instanceof SwitchEntry) {
                // A result of a switch expression, that can be a result of the lambda in turn
                node = node.findAncestor(SwitchExpr.class).orElse(null);
            } else if (node instanceof ReturnStmt) {
                while (node != null && !(node instanceof LambdaExpr || node instanceof MethodDeclaration)) {
                    node = node.getParentNode().orElse(null);
                }
            } else if (node instanceof EnclosedExpr
                    || node instanceof ConditionalExpr
                    || node instanceof SwitchExpr
                    || node instanceof ExpressionStmt && parent instanceof LambdaExpr) {
                node = parent;
            } else {
                return false;
            }
        }
        Node argument = node;
        Node call = argument.getParentNode().orElse(null);
        while (call instanceof EnclosedExpr) {
            argument = call;
            call = argument.getParentNode().orElse(null);
        }
        if (!(call instanceof MethodCallExpr)) {
            return false;
        }
        int position = positionOf(argument, ((MethodCallExpr) call).getArguments());
        if (position < 0) {
            return false;
        }
        ResolvedMethodDeclaration method = JavaParserFacade.get(typeSolver).calledMethod((MethodCallExpr) call);
        return TargetTypes.returnedByFunctionalMethod(declaredType(method, position))
                .filter(type -> type.mention(method.getTypeParameters()))
                .isPresent();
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

    private static boolean isVariadic(ResolvedMethodDeclaration method, int position) {
        return method.hasVariadicParameter() && position >= method.getNumberOfParams() - 1;
    }

    private static ResolvedType declaredType(ResolvedMethodDeclaration method, int position) {
        boolean isVariadic = isVariadic(method, position);
        ResolvedType type = method.getParam(isVariadic ? method.getNumberOfParams() - 1 : position)
                .getType();
        return componentType(type, isVariadic);
    }

    private static Optional<ResolvedType> targetTypeOfArgument(
            MethodCallExpr call, Node argument, ResolvedType argumentType, TypeSolver typeSolver) {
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
        MethodUsage method = facade.solveMethodWithTarget(call);
        ResolvedType type = MethodResolutionLogic.getMethodUsageExplicitAndVariadicParameterType(method, position);
        // An array can be passed as it is to a variable arity parameter, but its type is not needed
        return Optional.ofNullable(type)
                .map(parameterType -> componentType(parameterType, isVariadic(declaration, position)));
    }

    private static ResolvedType componentType(ResolvedType type, boolean isVariadic) {
        return isVariadic && type.isArray() ? type.asArrayType().getComponentType() : type;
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
