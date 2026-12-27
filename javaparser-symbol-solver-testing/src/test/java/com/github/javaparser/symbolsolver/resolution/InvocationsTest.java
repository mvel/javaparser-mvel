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

package com.github.javaparser.symbolsolver.resolution;

import static com.github.javaparser.symbolsolver.resolution.Probes.*;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** Selection of the invoked method or constructor, and types of lambda expressions. */
class InvocationsTest {

    private static final String RUN = "import java.util.*; import java.util.function.*; import java.util.concurrent.*;"
            + " class A { static String run(Runnable r) { return null; } static <T> T run(Callable<T> c) { return null; }"
            + " static <T> T sup(Supplier<T> s) { return null; } int x; void m(Object o) { ";

    @Test
    void returnsOfNestedLambdasDoNotCount() {
        assertProbes(
                RUN + "probe(run(() -> { Supplier<Integer> s = () -> { return 1; }; s.get(); }));"
                        + " probe(run(() -> { new Object() { int f() { return 1; } }; }));"
                        + " probe(sup(() -> { Function<String, Long> f = q -> { return 1L; }; return \"s\"; })); } }",
                "java.lang.String",
                "java.lang.String",
                "java.lang.String");
    }

    @Test
    void lambdasInVariousPositions() {
        CompilationUnit cu = parse("import java.util.function.*; class A { int x;"
                + " Function<String, Integer> r() { return s -> s.length(); }"
                + " Runnable c = x > 1 ? () -> r() : () -> {};"
                + " Object k = (Supplier<String>) () -> \"a\";"
                + " Runnable[] a = {() -> r()}; Object b = new Runnable[] {() -> r()}; }");
        List<String> types = cu.findAll(LambdaExpr.class).stream()
                .map(l -> l.calculateResolvedType().asReferenceType().getQualifiedName())
                .collect(Collectors.toList());
        assertEquals(
                java.util.Arrays.asList(
                        "java.util.function.Function",
                        "java.lang.Runnable",
                        "java.lang.Runnable",
                        "java.util.function.Supplier",
                        "java.lang.Runnable",
                        "java.lang.Runnable"),
                types);
    }

    @Test
    void lambdaThatOnlyThrows() {
        CompilationUnit cu = parse("import java.util.concurrent.*; class A {"
                + " Callable<Integer> c = () -> { throw new Exception(); }; }");
        assertEquals(
                "java.util.concurrent.Callable<java.lang.Integer>",
                cu.findFirst(LambdaExpr.class).get().calculateResolvedType().describe());
    }

    private static String resolveInvocation(String code) {
        ExplicitConstructorInvocationStmt invocation =
                parse(code).findFirst(ExplicitConstructorInvocationStmt.class).get();
        return invocation.resolve().getQualifiedSignature();
    }

    @Test
    void explicitConstructorInvocationInAnEnum() {
        assertEquals(
                "A.E.E(int)", resolveInvocation("class A { A(int i) {} enum E { P; E() { this(1); } E(int i) {} } }"));
        assertEquals("E.E(int)", resolveInvocation("enum E { P; E() { this(1); } E(int i) {} }"));
    }

    @Test
    void explicitConstructorInvocationInARecord() {
        assertEquals(
                "A.R.R(java.lang.String)",
                resolveInvocation(
                        "class A { A(String s) {} record R(int a) { R() { this(\"\"); } R(String s) { this(1); } } }"));
    }

    @Test
    void theArgumentsOfAConstructorInvocationAreResolvedInTheirContext() {
        assertEquals(
                "B.B(java.lang.String)",
                resolveInvocation("class S { S(int i) {} } class B extends S { B(int i) { this(\"\" + i); }"
                        + " B(String s) { super(1); } }"));
    }

    @Test
    void overloadsWithArraysOfPrimitives() {
        // each one, in every position, as the order of the declarations must not matter
        String[] types = {"boolean", "byte", "char", "double", "float", "int", "long", "short"};
        for (int first = 0; first < types.length; first++) {
            StringBuilder code = new StringBuilder("class A { static <T> T[] c(T[] a) { return a; }");
            StringBuilder probes = new StringBuilder();
            String[] expected = new String[types.length];
            for (int i = 0; i < types.length; i++) {
                String type = types[(first + i) % types.length];
                code.append(" static " + type + "[] c(" + type + "[] a) { return a; }");
                probes.append(" probe(c(new " + type + "[0]));");
                expected[i] = type + "[]";
            }
            assertProbes(code + " void m() {" + probes + " } }", expected);
        }
    }

    @Test
    void theElementsOfAnArrayAreNotBoxed() {
        assertProbes(
                "class A { String f(Integer[] a) { return null; } String f(long[] a) { return null; }"
                        + " int f(Object o) { return 1; }"
                        + " void m() { probe(f(new int[0])); probe(f(new Integer[0])); probe(f(new long[0])); } }",
                "int",
                "java.lang.String",
                "java.lang.String");
    }

    @Test
    void genericArrayDoesNotAcceptPrimitives() {
        assertProbes(
                "class A { <T> int f(T[] a) { return 1; } String f(Object o) { return null; }"
                        + " void m() { probe(f(new int[0])); probe(f(new int[0][0])); probe(f(new String[0])); } }",
                "java.lang.String",
                "int",
                "int");
    }

    @Test
    void variableArityWithArraysAndPrimitives() {
        assertProbes(
                "import java.util.*; class A { int f(Integer... a) { return 1; } long g(long... a) { return 1; }"
                        + " <T> T[] h(T... a) { return a; }"
                        + " void m() { probe(f(1, 2)); probe(f(1)); probe(g(1, 2)); probe(g(1)); probe(g(new long[0]));"
                        + " probe(Arrays.asList(new int[0])); probe(h(new String[0]));"
                        + " probe(String.format(\"\", new int[0])); } }",
                "int",
                "int",
                "long",
                "long",
                "long",
                "java.util.List<int[]>",
                "java.lang.String[]",
                "java.lang.String");
    }

    @Test
    void superCallInAnAnonymousClass() {
        assertProbes(
                "class M<K, V> { V set(V v) { return v; } } class A { static <B> M<Class<B>, B> e() {"
                        + " return new M<Class<B>, B>() { B set(B v) { probe(super.set(v)); return v; } }; } }",
                "B");
    }

    @Test
    void anAnonymousClassAsArgument() {
        assertProbes(
                "import java.util.function.*; class A<T> { Iterable<T> kids(T t) { return null; } int count(Consumer<T> c)"
                        + " { return 0; } Consumer<T> c() { return new Consumer<T>() { public void accept(T t) {"
                        + " kids(t).forEach(this); probe(count(this)); } }; } }",
                "int");
    }

    @Test
    void aLocalClassIsInScopeOnlyInItsBlock() {
        assertProbes(
                "class A { static class L { long f() { return 0; } }"
                        + " void m(int i) { { class L { int f() { return 0; } } probe(new L().f()); }"
                        + " { class L { String f() { return null; } class M { char f() { return 0; } } } probe(new L().f()); L.M n = null; probe(n.f()); }"
                        + " Runnable r = () -> { class L { byte f() { return 0; } } probe(new L().f()); };"
                        + " switch (i) { case 1: class L { short f() { return 0; } } case 2: probe(new L().f()); }"
                        + " probe(new L().f()); }"
                        + " { class L { float f() { return 0; } } probe(new L().f()); } }",
                "int",
                "java.lang.String",
                "char",
                "byte",
                "short",
                "long",
                "float");
    }

    @Test
    void aLocalClassAsArgument() {
        assertProbes(
                "import java.util.*; import java.util.function.*; class A { <R> void m(Spliterator.OfInt from) {"
                        + " class S implements IntConsumer { public void accept(int i) { probe(from.tryAdvance(this)); } } } }",
                "boolean");
    }
}
