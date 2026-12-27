/*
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

package com.github.javaparser.symbolsolver;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.symbolsolver.resolution.AbstractResolutionTest;
import org.junit.jupiter.api.Test;

/** What an anonymous class inherits has the type arguments that stand after {@code new}. */
class AnonymousClassSupertypeTest extends AbstractResolutionTest {

    private static final String SHELF = "import java.util.*;"
            + " class Shelf<T> { T front; T first() { return front; } }"
            + " interface Stock<T> { T best(); }"
            + " interface Fresh<T> extends Stock<List<T>> { }"
            + " class Depot { Object check() { ";

    private String typeOf(String call, String body) {
        CompilationUnit cu = createParserWithResolver(defaultTypeSolver())
                .parse(SHELF + body + " } }")
                .getResult()
                .get();
        return cu.findAll(MethodCallExpr.class).stream()
                .filter(c -> c.toString().equals(call))
                .findFirst()
                .get()
                .calculateResolvedType()
                .describe();
    }

    @Test
    void ofAMethodOfTheClass() {
        assertEquals(
                "java.lang.Integer",
                typeOf("get(0)", "return new ArrayList<Integer>() { int total() { return get(0); } };"));
        assertEquals(
                "java.lang.Integer",
                typeOf("this.get(0)", "return new ArrayList<Integer>() { int total() { return this.get(0); } };"));
        assertEquals(
                "java.lang.Integer",
                typeOf(
                        "super.get(i)",
                        "return new ArrayList<Integer>() { public Integer get(int i) { return super.get(i); } };"));
    }

    @Test
    void ofAMethodWhoseTypeOnlyMentionsTheVariable() {
        assertEquals(
                "java.util.stream.Stream<java.lang.String>",
                typeOf("stream()", "return new ArrayList<String>() { Object all() { return stream(); } };"));
        assertEquals(
                "java.lang.Integer",
                typeOf(
                        "get(\"a\").get(0)",
                        "return new HashMap<String, List<Integer>>() { int first() { return get(\"a\").get(0); } };"));
    }

    @Test
    void ofAMethodOfAnInterface() {
        assertEquals(
                "java.lang.Integer",
                typeOf(
                        "best()",
                        "return new Stock<Integer>() { public Integer best() { return 1; } int twice() { return best() * 2; } };"));
        assertEquals(
                "java.util.List<java.lang.Integer>",
                typeOf("best()", "return new Fresh<Integer>() { Object own() { return best(); } };"));
    }
}
