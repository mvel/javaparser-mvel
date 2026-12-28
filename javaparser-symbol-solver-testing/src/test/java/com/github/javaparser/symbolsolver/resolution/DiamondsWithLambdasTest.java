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

import static com.github.javaparser.symbolsolver.resolution.Probes.parse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * The lambdas and the method references that are passed to a constructor with a diamond give it its type arguments, and
 * get from it the types of their parameters (JLS 15.9.3, 18.2.1 and 18.5.2). The expected types are the ones of javac.
 */
class DiamondsWithLambdasTest {

    private static CompilationUnit body(String body) {
        return parse("import java.util.*; import java.util.function.*; import java.util.concurrent.Callable; class A {"
                + " static class Box<T> { Box(T t) {} }"
                + " static class Lazy<T> { T value; Lazy(Supplier<? extends T> s) {} T get() { return null; }"
                + "   void copy() { var c = new Lazy<>(() -> value); } }"
                + " static class Fn<P, Q> { Fn(Function<P, Q> f) {} Fn(P p, Function<? super P, ? extends Q> f) {}"
                + "   Q apply(P p) { return null; } }"
                + " static class Two<P, Q> { Two(Supplier<P> s, Function<P, Q> f) {} }"
                + " static class Reduction<T, R> { Reduction(List<T> l, R r, BiFunction<R, ? super T, R> f) {} }"
                + " static class Task<T> { Task(Callable<T> c) {} Task(Runnable r) {} }"
                + " static class Holder { Holder(Fn<String, Integer> f) {} Holder(Box<Fn<String, Integer>> b) {} }"
                + " static <T> T id(T t) { return t; } void take(Fn<String, Integer> f) {} int number() { return 1; }"
                + " void m(boolean b) { " + body + " } }");
    }

    private static String typeOf(CompilationUnit cu, String expression) {
        return cu.findFirst(
                        Expression.class,
                        e -> e.toString().replace("\r\n", "\n").equals(expression))
                .get()
                .calculateResolvedType()
                .describe()
                .replace("java.util.function.", "")
                .replace("java.util.", "")
                .replace("java.lang.", "")
                .replace("A.", "");
    }

    /**
     * The result does not depend on what is asked first.
     *
     * @param expected pairs of an expression and its type
     */
    private static void assertTypes(String body, String... expected) {
        CompilationUnit forwards = body(body);
        for (int i = 0; i < expected.length; i += 2) {
            assertEquals(expected[i + 1], typeOf(forwards, expected[i]), expected[i]);
        }
        CompilationUnit backwards = body(body);
        for (int i = expected.length - 2; i >= 0; i -= 2) {
            assertEquals(expected[i + 1], typeOf(backwards, expected[i]), expected[i]);
        }
    }

    @Test
    void whatALambdaReturns() {
        assertTypes(
                "var l = new Lazy<>(() -> 1); id(l);", "new Lazy<>(() -> 1)", "Lazy<Integer>", "l", "Lazy<Integer>");
        assertTypes("new Lazy<>(() -> \"\").get().length();", "new Lazy<>(() -> \"\").get()", "String");
        assertTypes("id(new Lazy<>((() -> 1)));", "new Lazy<>((() -> 1))", "Lazy<Integer>");
        assertTypes("id(new Lazy<>(b ? () -> 1 : () -> 2));", "new Lazy<>(b ? () -> 1 : () -> 2)", "Lazy<Integer>");
        assertTypes("id(new Lazy<>(() -> null));", "new Lazy<>(() -> null)", "Lazy<Object>");
        CompilationUnit cu = body("var l = new Lazy<>(() -> { if (b) return 1; return 2.0; }); id(l);");
        assertEquals("Lazy<Number>", typeOf(cu, "l"));
    }

    @Test
    void whatALambdaReturnsAndTheTarget() {
        assertTypes("Lazy<Number> l = new Lazy<>(() -> 1);", "new Lazy<>(() -> 1)", "Lazy<Number>");
        assertTypes(
                "Lazy<List<String>> l = new Lazy<>(() -> List.of());",
                "new Lazy<>(() -> List.of())",
                "Lazy<List<String>>",
                "List.of()",
                "List<String>");
        assertTypes(
                "var l = new Lazy<>(() -> List.of());",
                "new Lazy<>(() -> List.of())",
                "Lazy<List<Object>>",
                "List.of()",
                "List<Object>");
        assertTypes(
                "Lazy<Lazy<Number>> l = new Lazy<>(() -> new Lazy<>(() -> 1));",
                "new Lazy<>(() -> new Lazy<>(() -> 1))",
                "Lazy<Lazy<Number>>",
                "new Lazy<>(() -> 1)",
                "Lazy<Number>");
    }

    @Test
    void parametersFromTheOtherArguments() {
        assertTypes(
                "new Fn<>(\"a\", s -> s.length()).apply(\"b\");",
                "new Fn<>(\"a\", s -> s.length()).apply(\"b\")",
                "Integer",
                "new Fn<>(\"a\", s -> s.length())",
                "Fn<String, Integer>",
                "s.length()",
                "int",
                "s",
                "String");
        assertTypes(
                "var r = new Reduction<>(List.of(\"a\"), 0, (n, e) -> n + e.length());",
                "new Reduction<>(List.of(\"a\"), 0, (n, e) -> n + e.length())",
                "Reduction<String, Integer>",
                "n",
                "Integer",
                "e",
                "String");
        assertTypes(
                "var t = new Two<>(() -> List.of(\"a\"), x -> x.get(0).length());",
                "new Two<>(() -> List.of(\"a\"), x -> x.get(0).length())",
                "Two<List<String>, Integer>",
                "x",
                "List<String>");
    }

    @Test
    void parametersFromTheTarget() {
        assertTypes(
                "Fn<String, Object> f = new Fn<>(s -> s.length());",
                "new Fn<>(s -> s.length())",
                "Fn<String, Object>",
                "s.length()",
                "int",
                "s",
                "String");
        assertTypes(
                "Set<String> t = new TreeSet<>((x, y) -> x.compareTo(y));",
                "new TreeSet<>((x, y) -> x.compareTo(y))",
                "TreeSet<String>",
                "x.compareTo(y)",
                "int",
                "y",
                "String");
        assertTypes(
                "PriorityQueue<int[]> q = new PriorityQueue<>(9, (x, y) -> x[0] - y[0]);", "x", "int[]", "x[0]", "int");
        assertTypes(
                "take(new Fn<>(s -> s.length()));", "new Fn<>(s -> s.length())", "Fn<String, Integer>", "s", "String");
        assertTypes(
                "Supplier<Fn<String, Integer>> f = () -> { return new Fn<>(s -> s.length()); };",
                "new Fn<>(s -> s.length())",
                "Fn<String, Integer>",
                "s",
                "String");
        assertTypes("List<Fn<String, Integer>> l = List.of(new Fn<>(s -> s.length()));", "s", "String");
    }

    @Test
    void explicitlyTypedParameters() {
        assertTypes(
                "var f = new Fn<>((String s) -> s.length());",
                "new Fn<>((String s) -> s.length())",
                "Fn<String, Integer>");
        assertTypes(
                "var q = new PriorityQueue<>((Integer x, Integer y) -> y - x);",
                "new PriorityQueue<>((Integer x, Integer y) -> y - x)",
                "PriorityQueue<Integer>");
    }

    @Test
    void nestedDiamonds() {
        assertTypes(
                "var f = new Fn<>(\"a\", s -> new Fn<>(s, r -> r.length() + s.length()));",
                "new Fn<>(\"a\", s -> new Fn<>(s, r -> r.length() + s.length()))",
                "Fn<String, Fn<String, Integer>>",
                "new Fn<>(s, r -> r.length() + s.length())",
                "Fn<String, Integer>",
                "r",
                "String");
        assertTypes(
                "var l = new Lazy<>(() -> new Fn<>(\"a\", s -> s.length()));",
                "new Lazy<>(() -> new Fn<>(\"a\", s -> s.length()))",
                "Lazy<Fn<String, Integer>>",
                "s",
                "String");
        assertTypes(
                "Box<Fn<String, Number>> x = new Box<>(new Fn<>(\"a\", s -> s.length()));",
                "new Box<>(new Fn<>(\"a\", s -> s.length()))",
                "Box<Fn<String, Number>>",
                "new Fn<>(\"a\", s -> s.length())",
                "Fn<String, Number>",
                "s",
                "String");
        assertTypes(
                "var l = List.of(new Fn<>(\"a\", s -> s.length()));",
                "List.of(new Fn<>(\"a\", s -> s.length()))",
                "List<Fn<String, Integer>>",
                "s",
                "String");
        assertTypes(
                "new Holder(new Box<>(new Fn<>(\"a\", s -> s.length())));",
                "new Box<>(new Fn<>(\"a\", s -> s.length()))",
                "Box<Fn<String, Integer>>",
                "s",
                "String");
    }

    @Test
    void argumentOfAGenericMethod() {
        assertTypes(
                "id(id(new Fn<>(\"a\", s -> s.length())));",
                "id(id(new Fn<>(\"a\", s -> s.length())))",
                "Fn<String, Integer>",
                "id(new Fn<>(\"a\", s -> s.length()))",
                "Fn<String, Integer>",
                "s",
                "String");
    }

    @Test
    void methodReferences() {
        assertTypes("var l = new Lazy<>(this::number);", "new Lazy<>(this::number)", "Lazy<Integer>");
        assertTypes("var l = new Lazy<>(ArrayList::new);", "new Lazy<>(ArrayList::new)", "Lazy<ArrayList<Object>>");
        assertTypes(
                "var l = new Lazy<>(ArrayList<String>::new);",
                "new Lazy<>(ArrayList<String>::new)",
                "Lazy<ArrayList<String>>");
        assertTypes(
                "var f = new Fn<>(\"a\", String::length);", "new Fn<>(\"a\", String::length)", "Fn<String, Integer>");
        assertTypes("var f = new Fn<>(String::length);", "new Fn<>(String::length)", "Fn<String, Integer>");
        assertTypes("var f = new Fn<>(3, int[]::new);", "new Fn<>(3, int[]::new)", "Fn<Integer, int[]>");
    }

    @Test
    void theConstructorDependsOnTheLambda() {
        assertTypes("var t = new Task<>(() -> \"a\");", "new Task<>(() -> \"a\")", "Task<String>");
        assertTypes("var t = new Task<>(() -> {});", "new Task<>(() -> {\n})", "Task<Object>");
    }

    @Test
    void insideTheClassItself() {
        assertTypes("", "new Lazy<>(() -> value)", "Lazy<T>");
    }

    @Test
    void anUnknownNameInTheLambda() {
        assertTypes(
                "var l = new Lazy<>(() -> missing); new Fn<>(\"a\", s -> missing);",
                "new Lazy<>(() -> missing)",
                "Lazy",
                "new Fn<>(\"a\", s -> missing)",
                "Fn");
    }

    @Test
    void manyNestedDiamondsAndLambdas() {
        String creation = "new Lazy<>(() -> 1)";
        for (int i = 0; i < 15; i++) {
            creation = "new Fn<>(\"a\", s" + i + " -> " + creation + ")";
        }
        CompilationUnit cu = body("var l = " + creation + "; Object o = " + creation + ";");
        assertTimeoutPreemptively(
                Duration.ofSeconds(20), () -> cu.findAll(Expression.class, e -> e.isObjectCreationExpr())
                        .forEach(Expression::calculateResolvedType));
        assertEquals("Lazy<Integer>", typeOf(cu, "new Lazy<>(() -> 1)"));
    }

    // ---- changes

    @Test
    void changingAnotherArgument() {
        CompilationUnit cu = body("var f = new Fn<>(77, x -> x.hashCode());");
        assertEquals("Integer", typeOf(cu, "x"));
        cu.findFirst(Expression.class, e -> e.toString().equals("77")).get().replace(new StringLiteralExpr("a"));
        assertEquals("String", typeOf(cu, "x"));
        assertEquals("Fn<String, Integer>", typeOf(cu, "new Fn<>(\"a\", x -> x.hashCode())"));
    }

    @Test
    void changingTheBodyOfTheLambda() {
        CompilationUnit cu = body("var l = new Lazy<>(() -> 77); id(l);");
        assertEquals("Lazy<Integer>", typeOf(cu, "l"));
        cu.findFirst(Expression.class, e -> e.toString().equals("77")).get().replace(new StringLiteralExpr("a"));
        assertEquals("Lazy<String>", typeOf(cu, "l"));
    }

    @Test
    void changingTheTarget() {
        CompilationUnit cu = body("Fn<String, Integer> f = new Fn<>(x -> x.hashCode());");
        assertEquals("String", typeOf(cu, "x"));
        cu.findFirst(VariableDeclarator.class, v -> v.getNameAsString().equals("f"))
                .get()
                .setType("Fn<Long, Number>");
        assertEquals("Long", typeOf(cu, "x"));
        assertEquals("Fn<Long, Number>", typeOf(cu, "new Fn<>(x -> x.hashCode())"));
    }
}
