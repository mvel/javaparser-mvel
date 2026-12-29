/*
 * Copyright (C) 2007-2010 Júlio Vilmar Gesser.
 * Copyright (C) 2011, 2013-2026 The JavaParser Team.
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

package com.github.javaparser.ast.visitor;

import static com.github.javaparser.StaticJavaParser.parseExpression;
import static com.github.javaparser.StaticJavaParser.parseStatement;
import static org.junit.jupiter.api.Assertions.*;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.printer.DefaultPrettyPrinterVisitor;
import com.github.javaparser.printer.configuration.DefaultPrinterConfiguration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A project can add its own nodes to the AST, without changing the visitors of JavaParser.
 */
class ExtensionNodeVisitorTest {

    /** The expression {@code from..to}, that does not exist in Java. */
    private static class RangeExpr extends Expression {
        private final Expression from;
        private final Expression to;

        RangeExpr(Expression from, Expression to) {
            super(null);
            this.from = from;
            this.to = to;
            setAsParentNodeOf(from);
            setAsParentNodeOf(to);
        }

        @Override
        public <R, A> R accept(GenericVisitor<R, A> v, A arg) {
            return v.visitExtensionNode(this, arg);
        }

        @Override
        public <A> void accept(VoidVisitor<A> v, A arg) {
            v.visitExtensionNode(this, arg);
        }
    }

    /** {@code print(a..b);} */
    private static Statement statementWithARange() {
        Statement statement = parseStatement("print(x);");
        statement.findFirst(NameExpr.class).get().replace(new RangeExpr(parseExpression("a"), parseExpression("b")));
        return statement;
    }

    @Test
    void aVoidVisitorCanVisitAnExtensionNode() {
        List<String> names = new ArrayList<>();
        statementWithARange()
                .accept(
                        new VoidVisitorAdapter<Void>() {
                            @Override
                            public void visit(NameExpr n, Void arg) {
                                names.add(n.getNameAsString());
                            }

                            @Override
                            public void visitExtensionNode(Node n, Void arg) {
                                n.getChildNodes().forEach(child -> child.accept(this, arg));
                            }
                        },
                        null);
        assertEquals(Arrays.asList("a", "b"), names);
    }

    @Test
    void aGenericVisitorCanVisitAnExtensionNode() {
        String found = statementWithARange()
                .accept(
                        new GenericVisitorAdapter<String, Void>() {
                            @Override
                            public String visitExtensionNode(Node n, Void arg) {
                                return n.getClass().getSimpleName();
                            }
                        },
                        null);
        assertEquals("RangeExpr", found);
    }

    @Test
    void aPrinterCanPrintAnExtensionNode() {
        DefaultPrettyPrinterVisitor printer = new DefaultPrettyPrinterVisitor(new DefaultPrinterConfiguration()) {
            @Override
            public void visitExtensionNode(Node n, Void arg) {
                RangeExpr range = (RangeExpr) n;
                range.from.accept(this, arg);
                printer.print("..");
                range.to.accept(this, arg);
            }
        };
        statementWithARange().accept(printer, null);
        assertEquals("print(a..b);", printer.toString());
    }

    @Test
    void theVisitorsWithDefaultsCallTheDefaultAction() {
        Node range = new RangeExpr(parseExpression("a"), parseExpression("b"));
        List<Node> visited = new ArrayList<>();
        range.accept(
                new VoidVisitorWithDefaults<Void>() {
                    @Override
                    public void defaultAction(Node n, Void arg) {
                        visited.add(n);
                    }
                },
                null);
        assertSame(range, visited.get(0));
        assertSame(
                range,
                range.accept(
                        new GenericVisitorWithDefaults<Node, Void>() {
                            @Override
                            public Node defaultAction(Node n, Void arg) {
                                return n;
                            }
                        },
                        null));
    }

    @Test
    void aVisitorThatDoesNotSupportExtensionNodesFails() {
        Statement statement = statementWithARange();
        UnsupportedOperationException ofVoidVisitor = assertThrows(
                UnsupportedOperationException.class, () -> statement.accept(new VoidVisitorAdapter<Void>() {}, null));
        assertTrue(ofVoidVisitor.getMessage().contains("RangeExpr"));
        UnsupportedOperationException ofGenericVisitor = assertThrows(
                UnsupportedOperationException.class,
                () -> statement.accept(new GenericVisitorAdapter<Void, Void>() {}, null));
        assertTrue(ofGenericVisitor.getMessage().contains("RangeExpr"));
    }
}
