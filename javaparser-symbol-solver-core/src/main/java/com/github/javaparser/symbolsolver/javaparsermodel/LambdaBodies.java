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
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.resolution.TypeSolver;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Compatibility of the body of a lambda expression with void and non-void functional methods (JLS 15.27.2).
 */
public final class LambdaBodies {

    private LambdaBodies() {}

    /**
     * @return the expressions that the lambda can return. An expression body is one also if the lambda returns void.
     */
    public static List<Expression> results(LambdaExpr lambdaExpr) {
        List<Expression> results = new ArrayList<>();
        if (lambdaExpr.getBody() instanceof ExpressionStmt) {
            results.add(((ExpressionStmt) lambdaExpr.getBody()).getExpression());
        } else {
            returnStatements(lambdaExpr.getBody())
                    .forEach(returnStmt -> returnStmt.getExpression().ifPresent(results::add));
        }
        return results;
    }

    /**
     * Do the types of the parameters come from the place where the lambda is?
     */
    public static boolean isImplicitlyTyped(LambdaExpr lambdaExpr) {
        return lambdaExpr.getParameters().stream().anyMatch(parameter -> isInferredParameterType(parameter.getType()));
    }

    /**
     * Is it the type of a parameter of a lambda that has none, or that is declared with {@code var} (JLS 15.27.1)?
     */
    public static boolean isInferredParameterType(Type type) {
        Node parent = type.getParentNode().orElse(null);
        return (type.isUnknownType() || type.isVarType())
                && parent instanceof Parameter
                && parent.getParentNode().orElse(null) instanceof LambdaExpr;
    }

    /**
     * @return the return statements that return from the given lambda body, i.e. without the ones of the lambda
     * expressions and classes nested in it.
     */
    static List<ReturnStmt> returnStatements(Statement body) {
        List<ReturnStmt> result = new ArrayList<>();
        collectReturnStatements(body, result);
        return result;
    }

    private static void collectReturnStatements(Node node, List<ReturnStmt> result) {
        if (node instanceof ReturnStmt) {
            result.add((ReturnStmt) node);
            return;
        }
        if (node instanceof LambdaExpr || node instanceof BodyDeclaration) {
            return;
        }
        for (Node child : node.getChildNodes()) {
            collectReturnStatements(child, result);
        }
    }

    /**
     * @return true if the lambda can only return a value, false if it can only return void, or empty if it is compatible
     * with both.
     */
    static Optional<Boolean> returnsValue(LambdaExpr lambdaExpr, TypeSolver typeSolver) {
        Statement body = lambdaExpr.getBody();
        if (body instanceof ExpressionStmt) {
            // Only a statement expression can implement a void method
            Expression expression = ((ExpressionStmt) body).getExpression();
            return isStatementExpression(expression) ? Optional.empty() : Optional.of(true);
        }
        List<ReturnStmt> returnStatements = returnStatements(body);
        if (!returnStatements.isEmpty()) {
            return Optional.of(returnStatements.get(0).getExpression().isPresent());
        }
        // A block that never completes, e.g. because it always throws, is also compatible with a non-void method
        return neverCompletes(body, typeSolver) ? Optional.empty() : Optional.of(false);
    }

    static boolean neverCompletes(Statement body, TypeSolver typeSolver) {
        return body instanceof BlockStmt && !body.accept(new NormalCompletionVisitor(typeSolver), null);
    }

    /** JLS 14.8. The nodes that are not known are supposed to be statement expressions. */
    private static boolean isStatementExpression(Expression expression) {
        return !(expression.isLiteralExpr()
                || expression.isNameExpr()
                || expression.isFieldAccessExpr()
                || expression.isBinaryExpr()
                || expression.isConditionalExpr()
                || expression.isSwitchExpr()
                || expression.isEnclosedExpr()
                || expression.isInstanceOfExpr()
                || expression.isCastExpr()
                || expression.isLambdaExpr()
                || expression.isMethodReferenceExpr()
                || expression.isArrayAccessExpr()
                || expression.isArrayCreationExpr()
                || expression.isClassExpr()
                || expression.isThisExpr()
                || (expression.isUnaryExpr() && !isIncrementOrDecrement(expression)));
    }

    private static boolean isIncrementOrDecrement(Expression expression) {
        switch (expression.asUnaryExpr().getOperator()) {
            case PREFIX_INCREMENT:
            case PREFIX_DECREMENT:
            case POSTFIX_INCREMENT:
            case POSTFIX_DECREMENT:
                return true;
            default:
                return false;
        }
    }
}
