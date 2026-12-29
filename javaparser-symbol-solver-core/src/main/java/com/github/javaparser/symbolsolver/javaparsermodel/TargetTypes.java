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
import com.github.javaparser.ast.expr.ArrayCreationExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.SwitchExpr;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.YieldStmt;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic;
import com.github.javaparser.resolution.logic.MethodResolutionLogic;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.types.ResolvedArrayType;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.resolution.typeinference.MethodInference;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Computes the type expected by the context of an expression, its <i>target type</i> (JLS 5). That is what gives a type
 * to the lambda expressions, the method references and the array initializers.
 */
public final class TargetTypes {

    private TargetTypes() {}

    /**
     * @return the type that the context of the given expression expects. It is empty if the context does not give a type
     * to the expression, or if the expression is an argument of a method call: in such a case the type depends on the
     * inference of the type arguments of the call.
     */
    public static Optional<ResolvedType> of(Expression expression, TypeSolver typeSolver) {
        return of(expression, false, typeSolver);
    }

    /**
     * @param withLambdas false to know what gives a type to the parameters of a lambda. If the expression is an argument
     *                    of a constructor with a diamond, the type does not consider the lambdas that need one then.
     */
    static Optional<ResolvedType> of(Expression expression, boolean withLambdas, TypeSolver typeSolver) {
        Node child = expression;
        Node parent = child.getParentNode().orElse(null);
        // The operands of a conditional have the target type of the conditional (JLS 15.25)
        while (parent instanceof EnclosedExpr
                || (parent instanceof ConditionalExpr && ((ConditionalExpr) parent).getCondition() != child)) {
            child = parent;
            parent = child.getParentNode().orElse(null);
        }
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);

        if (parent instanceof VariableDeclarator) {
            VariableDeclarator variable = (VariableDeclarator) parent;
            return variable.getType().isVarType()
                    ? Optional.empty()
                    : Optional.of(facade.convertToUsage(variable.getType()));
        }
        if (parent instanceof AssignExpr) {
            return Optional.of(facade.getType(((AssignExpr) parent).getTarget()));
        }
        if (parent instanceof CastExpr) {
            return Optional.of(facade.convertToUsage(((CastExpr) parent).getType()));
        }
        if (parent instanceof ArrayCreationExpr && child instanceof ArrayInitializerExpr) {
            return Optional.of(facade.getType(parent));
        }
        if (parent instanceof ArrayInitializerExpr) {
            return of((ArrayInitializerExpr) parent, withLambdas, typeSolver)
                    .filter(ResolvedType::isArray)
                    .map(ResolvedType::asArrayType)
                    .map(ResolvedArrayType::getComponentType);
        }
        if (parent instanceof ObjectCreationExpr) {
            ObjectCreationExpr objectCreation = (ObjectCreationExpr) parent;
            if (objectCreation.getType().isUsingDiamondOperator()) {
                return ofArgument(
                                objectCreation.getArguments(),
                                (Expression) child,
                                () -> facade.solve(objectCreation, withLambdas))
                        .map(type -> (withLambdas
                                        ? facade.solveDiamondWithTarget(objectCreation)
                                        : facade.solveDiamondForLambdas(objectCreation))
                                .apply(type));
            }
            ResolvedType createdType = facade.convertToUsage(objectCreation.getType());
            // The type of the constructor parameter can refer to the type arguments, e.g. new TreeSet<String>(...)
            return ofArgument(
                            objectCreation.getArguments(),
                            (Expression) child,
                            () -> facade.solve(objectCreation, withLambdas))
                    .map(type -> createdType.isReferenceType()
                            ? createdType.asReferenceType().useThisTypeParametersOnTheGivenType(type)
                            : type);
        }
        if (parent instanceof ExplicitConstructorInvocationStmt) {
            ExplicitConstructorInvocationStmt invocation = (ExplicitConstructorInvocationStmt) parent;
            return ofArgument(
                    invocation.getArguments(), (Expression) child, () -> facade.solve(invocation, withLambdas));
        }
        if (parent instanceof ReturnStmt) {
            return ofReturnedValue(parent, withLambdas, typeSolver);
        }
        // The values of a switch expression have the target type of the switch (JLS 15.28.1)
        if (parent instanceof YieldStmt) {
            return parent.findAncestor(SwitchExpr.class).flatMap(switchExpr -> of(switchExpr, withLambdas, typeSolver));
        }
        if (parent instanceof ExpressionStmt
                && parent.getParentNode().orElse(null) instanceof SwitchEntry
                && parent.getParentNode().get().getParentNode().orElse(null) instanceof SwitchExpr
                && ((SwitchEntry) parent.getParentNode().get()).getType() == SwitchEntry.Type.EXPRESSION) {
            return of((SwitchExpr) parent.getParentNode().get().getParentNode().get(), withLambdas, typeSolver);
        }
        if (parent instanceof ExpressionStmt && parent.getParentNode().orElse(null) instanceof LambdaExpr) {
            return ofReturnedValue(parent, withLambdas, typeSolver);
        }
        return Optional.empty();
    }

    private static Optional<ResolvedType> ofArgument(
            NodeList<Expression> arguments,
            Expression argument,
            Supplier<SymbolReference<ResolvedConstructorDeclaration>> solver) {
        int position = 0;
        while (position < arguments.size() && arguments.get(position) != argument) {
            position++;
        }
        if (position == arguments.size()) {
            // e.g. the scope of the creation of an inner class
            return Optional.empty();
        }
        SymbolReference<ResolvedConstructorDeclaration> constructor = solver.get();
        if (!constructor.isSolved()) {
            return Optional.empty();
        }
        ResolvedType parameterType = MethodResolutionLogic.getMethodsExplicitAndVariadicParameterType(
                constructor.getCorrespondingDeclaration(), position);
        // A functional interface passed as a variable arity argument
        if (parameterType != null && parameterType.isArray() && MethodInference.hasFunction(argument)) {
            parameterType = parameterType.asArrayType().getComponentType();
        }
        return Optional.ofNullable(parameterType);
    }

    /** The return type of the method, or of the functional method of the lambda, that contains the statement. */
    private static Optional<ResolvedType> ofReturnedValue(Node statement, boolean withLambdas, TypeSolver typeSolver) {
        for (Node node = statement; node != null; node = node.getParentNode().orElse(null)) {
            if (node instanceof MethodDeclaration) {
                return Optional.of(
                        JavaParserFacade.get(typeSolver).convertToUsage(((MethodDeclaration) node).getType()));
            }
            if (node instanceof LambdaExpr) {
                return ofLambda((LambdaExpr) node, withLambdas, typeSolver)
                        .flatMap(TargetTypes::returnedByFunctionalMethod);
            }
        }
        return Optional.empty();
    }

    /**
     * What gives a type to the parameters of a lambda. It follows from what the other lambdas of the same call return, if
     * it is not known without them (JLS 18.5.2.2), as in {@code toMap(s -> s, s -> s.length(), (m, n) -> m + n)}.
     */
    public static Optional<ResolvedType> ofLambda(LambdaExpr lambda, TypeSolver typeSolver) {
        Optional<ResolvedType> type = ofLambda(lambda, false, typeSolver);
        Expression argument = argumentOf(lambda);
        Node parent = argument.getParentNode().orElse(null);
        if (!type.isPresent() || !(parent instanceof MethodCallExpr || CallTypes.isDiamond(parent))) {
            return type;
        }
        return Optional.of(CallTypes.withOtherLambdas((Expression) parent, argument, type.get(), typeSolver));
    }

    /**
     * The expression that is passed if the lambda or the method reference is, as in {@code f(b ? (s -> 1) : null)}.
     */
    public static Expression argumentOf(Expression function) {
        Expression argument = function;
        Node parent = argument.getParentNode().orElse(null);
        while (parent instanceof EnclosedExpr || parent instanceof ConditionalExpr) {
            argument = (Expression) parent;
            parent = argument.getParentNode().orElse(null);
        }
        return argument;
    }

    /** The target type of a lambda, also if it is an argument of a method call. */
    private static Optional<ResolvedType> ofLambda(LambdaExpr lambda, boolean withLambdas, TypeSolver typeSolver) {
        Node argument = argumentOf(lambda);
        Node parent = argument.getParentNode().orElse(null);
        if (!(parent instanceof MethodCallExpr)) {
            return of(lambda, withLambdas, typeSolver);
        }
        NodeList<Expression> arguments = ((MethodCallExpr) parent).getArguments();
        int position = 0;
        while (position < arguments.size() && arguments.get(position) != argument) {
            position++;
        }
        if (position == arguments.size()) {
            return Optional.empty();
        }
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        MethodUsage method = withLambdas
                ? facade.solveMethodWithTarget((MethodCallExpr) parent)
                : facade.solveMethodForLambdas((MethodCallExpr) parent);
        ResolvedType type = MethodResolutionLogic.getMethodUsageExplicitAndVariadicParameterType(method, position);
        return Optional.ofNullable(
                type != null && type.isArray() ? type.asArrayType().getComponentType() : type);
    }

    /**
     * What the functional method returns for the type arguments of the type, e.g. String for Supplier&lt;String&gt;. An
     * argument with a wildcard stands for its bound (JLS 9.9).
     */
    static Optional<ResolvedType> returnedByFunctionalMethod(ResolvedType functionalInterface) {
        return FunctionalInterfaceLogic.getParametrizedFunctionalMethod(functionalInterface)
                .map(MethodUsage::returnType)
                .map(type -> type.isWildcard() && type.asWildcard().isBounded()
                        ? type.asWildcard().getBoundedType()
                        : type);
    }
}
