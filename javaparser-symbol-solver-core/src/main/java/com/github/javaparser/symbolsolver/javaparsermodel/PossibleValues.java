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
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.SwitchExpr;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.YieldStmt;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The operands of conditional expressions and the results of switch expressions are the possible values of the whole
 * expression, and they have its target type (JLS 15.25.3 and 15.28.1).
 */
public final class PossibleValues {

    private PossibleValues() {}

    /**
     * @return the expression itself, without parentheses, if it is neither a conditional nor a switch expression
     */
    public static List<Expression> of(Expression expression) {
        List<Expression> values = new ArrayList<>();
        add(expression, values);
        return values;
    }

    private static void add(Expression expression, List<Expression> values) {
        if (expression.isEnclosedExpr()) {
            add(expression.asEnclosedExpr().getInner(), values);
        } else if (expression.isConditionalExpr()) {
            add(expression.asConditionalExpr().getThenExpr(), values);
            add(expression.asConditionalExpr().getElseExpr(), values);
        } else if (expression.isSwitchExpr()) {
            for (SwitchEntry entry : expression.asSwitchExpr().getEntries()) {
                if (entry.getType() == SwitchEntry.Type.EXPRESSION) {
                    add(entry.getStatement(0).asExpressionStmt().getExpression(), values);
                } else {
                    entry.findAll(YieldStmt.class).stream()
                            .filter(yield ->
                                    yield.findAncestor(SwitchExpr.class).orElse(null) == expression)
                            .forEach(yield -> add(yield.getExpression(), values));
                }
            }
        } else {
            values.add(expression);
        }
    }

    /**
     * @return the outermost expression that the given one is a possible value of, as the argument in
     * {@code f(b ? (s -> 1) : null)} for the lambda
     */
    public static Expression outermost(Expression value) {
        Expression result = value;
        Optional<Expression> parent = parentOf(result);
        while (parent.isPresent()) {
            result = parent.get();
            parent = parentOf(result);
        }
        return result;
    }

    private static Optional<Expression> parentOf(Expression value) {
        Node parent = value.getParentNode().orElse(null);
        if (parent instanceof EnclosedExpr
                || parent instanceof ConditionalExpr && ((ConditionalExpr) parent).getCondition() != value) {
            return Optional.of((Expression) parent);
        }
        if (parent instanceof YieldStmt) {
            return parent.findAncestor(SwitchExpr.class).map(Expression.class::cast);
        }
        if (parent instanceof ExpressionStmt) {
            return parent.getParentNode()
                    .filter(entry -> entry instanceof SwitchEntry
                            && ((SwitchEntry) entry).getType() == SwitchEntry.Type.EXPRESSION)
                    .flatMap(Node::getParentNode)
                    .filter(SwitchExpr.class::isInstance)
                    .map(Expression.class::cast);
        }
        return Optional.empty();
    }
}
