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
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * The parameters of the lambdas that are passed to a generic method get their types from the other arguments, from where
 * the result of the method goes, and from what the other lambdas return (JLS 15.27.1 and 18.5.2). The expected types are
 * the ones of javac.
 */
class LambdaParametersTest {

    private static CompilationUnit body(String body) {
        return parse("import java.util.*; import java.util.function.*; import java.util.stream.*; class A {"
                + " static class Then<P, Q, R> { Then(Function<P, Q> f, Function<Q, R> g) {} }"
                + " static class Index<K, M extends Map<K, K>> { Index(K key, Supplier<M> map) {} }"
                + " static <P, Q> Function<P, Q> function(Function<P, Q> f) { return f; }"
                + " static <P, Q, R> Function<P, R> then(Function<P, Q> f, Function<Q, R> g) { return null; }"
                + " void sort(Comparator<String> c) {} Comparator<String> field;"
                + " Comparator<String> returned() { return Comparator.comparing(r -> r.length()); }"
                + " void m(boolean b, List<String> l) { " + body + " } }");
    }

    /**
     * The type of a parameter of a lambda is described with the wildcard of the functional interface.
     */
    private static String typeOf(CompilationUnit cu, String expression) {
        return cu.findFirst(
                        Expression.class,
                        e -> e.toString().replace("\r\n", "\n").equals(expression))
                .get()
                .calculateResolvedType()
                .describe()
                .replaceAll("^\\? super ", "")
                .replaceAll("java\\.(util\\.|lang\\.)(function\\.|stream\\.)?", "")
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

    // ---- the target

    @Test
    void fromTheTarget() {
        String[] expected = {
            "Comparator.comparing(s -> s.length())", "Comparator<String>", "s.length()", "int", "s", "String"
        };
        assertTypes("Comparator<String> c = Comparator.comparing(s -> s.length());", expected);
        assertTypes("Comparator<String> c; c = Comparator.comparing(s -> s.length());", expected);
        assertTypes("field = Comparator.comparing(s -> s.length());", expected);
        assertTypes("sort(Comparator.comparing(s -> s.length()));", expected);
        assertTypes("l.sort((Comparator.comparing(s -> s.length())));", expected);
        assertTypes("Comparator<String> c = b ? Comparator.comparing(s -> s.length()) : null;", expected);
        assertTypes("Comparator<String>[] c = { Comparator.comparing(s -> s.length()) };", expected);
        assertTypes("new TreeSet<String>(Comparator.comparing(s -> s.length()));", expected);
        assertTypes("Set<String> t = new TreeSet<>(Comparator.comparing(s -> s.length()));", expected);
        assertTypes("Supplier<Comparator<String>> c = () -> Comparator.comparing(s -> s.length());", expected);
        assertTypes("Optional<Comparator<String>> c = Optional.of(Comparator.comparing(s -> s.length()));", expected);
        assertTypes("", "Comparator.comparing(r -> r.length())", "Comparator<String>", "r", "String");
    }

    @Test
    void fromTheTargetOfTheResultOfALambda() {
        assertTypes(
                "Function<String, Function<Integer, Boolean>> f = function(s -> function(i -> s.length() > i));",
                "function(i -> s.length() > i)",
                "Function<Integer, Boolean>",
                "i",
                "Integer",
                "s",
                "String");
    }

    @Test
    void withoutATarget() {
        assertTypes("Object o = function(p -> p.hashCode());", "p", "Object", "p.hashCode()", "int");
        assertTypes("function(p -> p.hashCode()).apply(null);", "p", "Object");
        // The scope of a call is not a place that gives it a type
        assertTypes(
                "Comparator<String> c = Comparator.comparing((String s) -> s.length()).thenComparing(t -> t.trim());",
                "t",
                "String",
                "Comparator.comparing((String s) -> s.length())",
                "Comparator<String>");
    }

    // ---- the other lambdas

    @Test
    void fromWhatAnotherLambdaReturns() {
        assertTypes(
                "Comparator<String> c = Comparator.comparing(s -> s.length(), (x, y) -> y - x);",
                "x",
                "Integer",
                "y - x",
                "int",
                "Comparator.comparing(s -> s.length(), (x, y) -> y - x)",
                "Comparator<String>");
        assertTypes(
                "var t = then((String s) -> s.length(), i -> i > 1); then(null, (Integer z) -> t);",
                "t",
                "Function<String, Boolean>",
                "i",
                "Integer");
        assertTypes("Function<String, Boolean> f = then(s -> s.length(), i -> i > 1);", "i", "Integer", "s", "String");
        assertTypes(
                "Object o = new Then<>((String s) -> s.length(), i -> i > 1);",
                "new Then<>((String s) -> s.length(), i -> i > 1)",
                "Then<String, Integer, Boolean>",
                "i",
                "Integer");
    }

    @Test
    void collectors() {
        assertTypes(
                "var m = l.stream().collect(Collectors.toMap(s -> s, s -> s.length(), (x, y) -> x + y)); m.size();",
                "m",
                "Map<String, Integer>",
                "x",
                "Integer",
                "s.length()",
                "int");
        assertTypes(
                "var m = l.stream().collect(Collectors.groupingBy(s -> s.length(),"
                        + " Collectors.mapping(t -> t.isEmpty(), Collectors.toSet()))); m.size();",
                "m",
                "Map<Integer, Set<Boolean>>",
                "s",
                "String",
                "t",
                "String");
        assertTypes(
                "var n = l.stream().collect(Collectors.collectingAndThen(Collectors.groupingBy(s -> s.length()),"
                        + " m -> m.size())); n.hashCode();",
                "n",
                "Integer",
                "m",
                "Map<Integer, List<String>>");
    }

    /**
     * What the class of a method reference has as type arguments follows from the arguments of its constructor, or from
     * the bound of a type parameter as the M extends Map&lt;K, D&gt; of groupingBy.
     */
    @Test
    void methodReferences() {
        assertTypes(
                "var m = l.stream().collect(Collectors.groupingBy(s -> s.length(), TreeMap::new, Collectors.toList()));"
                        + " m.size();",
                "m",
                "TreeMap<Integer, List<String>>",
                "s",
                "String");
        assertTypes(
                "var f = function(ArrayList<String>::new); var c = Collector.of(() -> new ArrayList<String>(),"
                        + " ArrayList::add, (x, y) -> { x.addAll(y); return x; }); c.hashCode();",
                "x",
                "ArrayList<String>");
    }

    // ---- var

    @Test
    void referencesToMethodsAndConstructorsWithoutTypeArguments() {
        assertTypes(
                "var d = l.stream().collect(Collectors.toCollection(ArrayDeque::new)); d.size();",
                "d",
                "ArrayDeque<String>",
                "ArrayDeque::new",
                "Supplier<ArrayDeque<String>>",
                "Collectors.toCollection(ArrayDeque::new)",
                "Collector<String, ?, ArrayDeque<String>>");
        // The type parameter of the referenced method has the same name as the one of the result
        assertTypes(
                "Object o = Collector.of(LinkedHashSet::new, (s, e) -> { }, (x, y) -> x,"
                        + " (Set<Integer> r) -> r.size());",
                "LinkedHashSet::new",
                "Supplier<Set<Integer>>",
                "x",
                "Set<Integer>");
        assertTypes(
                "var c = Collector.of(Collections::<String>emptyList, (s, e) -> { }, (x, y) -> x); c.hashCode();",
                "x",
                "List<String>");
    }

    @Test
    void lambdasInADiamondThatALambdaReturns() {
        for (String map : new String[] {
            "() -> new TreeMap<>((x, y) -> y - x)",
            "() -> { return new TreeMap<>((x, y) -> y - x); }",
            "() -> b ? new TreeMap<>((x, y) -> y - x) : (new TreeMap<>())"
        }) {
            assertTypes(
                    "var m = l.stream().collect(Collectors.groupingBy(s -> s.length(), " + map
                            + ", Collectors.mapping(t -> t.trim(), Collectors.toList()))); m.size();",
                    "m",
                    "TreeMap<Integer, List<String>>",
                    "x",
                    "Integer",
                    "y - x",
                    "int",
                    "new TreeMap<>((x, y) -> y - x)",
                    "TreeMap<Integer, List<String>>",
                    "t",
                    "String");
        }
        assertTypes(
                "var m = l.stream().collect(Collectors.toMap(s -> s.length(), s -> s, (p, q) -> p,"
                        + " () -> new TreeMap<>(Comparator.comparing(x -> -x)))); m.size();",
                "m",
                "TreeMap<Integer, String>",
                "x",
                "Integer",
                "p",
                "String");
        assertTypes(
                "var c = l.stream().map(s -> s.length()).collect(Collectors.toCollection("
                        + "() -> new TreeSet<>((x, y) -> y - x))); c.first();",
                "c",
                "TreeSet<Integer>",
                "x",
                "Integer");
        assertTypes(
                "var i = new Index<>(1, () -> new TreeMap<>((x, y) -> y - x)); i.hashCode();",
                "i",
                "Index<Integer, TreeMap<Integer, Integer>>",
                "x",
                "Integer");
    }

    @Test
    void lambdasThatReturnADiamond() {
        assertTypes(
                "var m = l.stream().collect(Collectors.groupingBy(s -> s.length(), () -> new TreeMap<>(),"
                        + " Collectors.toList())); m.size();",
                "m",
                "TreeMap<Integer, List<String>>",
                "s",
                "String",
                "new TreeMap<>()",
                "TreeMap<Integer, List<String>>",
                "() -> new TreeMap<>()",
                "Supplier<TreeMap<Integer, List<String>>>",
                "Collectors.toList()",
                "Collector<String, ?, List<String>>");
        assertTypes(
                "var m = l.stream().collect(Collectors.toMap(s -> s, s -> s.length(), (x, y) -> x + y,"
                        + " () -> { return new TreeMap<>(); })); m.size();",
                "m",
                "TreeMap<String, Integer>",
                "x",
                "Integer",
                "new TreeMap<>()",
                "TreeMap<String, Integer>");
        assertTypes(
                "var c = l.stream().collect(Collectors.toCollection(() -> b ? new TreeSet<>() : (new TreeSet<>())));"
                        + " c.first();",
                "c",
                "TreeSet<String>",
                "c.first()",
                "String",
                "b ? new TreeSet<>() : (new TreeSet<>())",
                "TreeSet<String>");
        assertTypes(
                "Map<String, List<Integer>> m = null; m.computeIfAbsent(\"\", k -> new ArrayList<>(k.length())).add(1);",
                "k",
                "String",
                "new ArrayList<>(k.length())",
                "ArrayList<Integer>",
                "m.computeIfAbsent(\"\", k -> new ArrayList<>(k.length()))",
                "List<Integer>");
        assertTypes(
                "ThreadLocal<List<String>> t = ThreadLocal.withInitial(() -> new ArrayList<>());",
                "new ArrayList<>()",
                "ArrayList<String>");
    }

    @Test
    void declaredParametersOfALambdaThatReturnsADiamond() {
        // The type of z does not depend on the call, whose type depends on the one of z
        assertTypes(
                "Object o = Collector.of(LinkedList::new, (q, s) -> { }, (x, y) -> x,"
                        + " (Deque<Integer> z) -> new ArrayList<>(z));",
                "z",
                "Deque<Integer>",
                "new ArrayList<>(z)",
                "ArrayList<Integer>",
                "x",
                "Deque<Integer>");
    }

    @Test
    void parameterOfALambdaAsAnArgument() {
        assertTypes(
                "class M<E> extends ArrayList<E> { } M<Integer> n = null;"
                        + " Object o = Stream.of(n).reduce((p, q) -> { p.addAll(q); return p; });",
                "p.addAll(q)",
                "boolean");
    }

    @Test
    void parametersWithVar() {
        assertTypes(
                "Function<String, Integer> f = (var s) -> s.length();",
                "s",
                "String",
                "s.length()",
                "int",
                "(var s) -> s.length()",
                "Function<String, Integer>");
        assertTypes(
                "BiFunction<String, Integer, Object> f = (var s, final var i) -> s.charAt(i);",
                "s",
                "String",
                "i",
                "Integer");
        assertTypes(
                "l.stream().map((var s) -> s.length()).toList();",
                "s",
                "String",
                "l.stream().map((var s) -> s.length())",
                "Stream<Integer>");
        assertTypes("Comparator<String> c = Comparator.comparing((var s) -> s.length());", "s", "String");
        assertTypes("var t = new Then<>((String s) -> s.length(), (var i) -> i > 1);", "i", "Integer");
        assertTypes("Object o = (Function<String, Integer>) (var s) -> s.length();", "s", "String");
    }

    @Test
    void theDeclaredTypeOfAParameter() {
        for (String lambda : new String[] {"(var s) -> s.length()", "s -> s.length()", "(String s) -> s.length()"}) {
            CompilationUnit cu = body("Function<String, Integer> f = " + lambda + ";");
            Parameter parameter = cu.findFirst(
                            Parameter.class, p -> p.getNameAsString().equals("s"))
                    .get();
            assertEquals("java.lang.String", parameter.resolve().getType().describe(), lambda);
            assertEquals("java.lang.String", parameter.getType().resolve().describe(), lambda);
        }
    }

    // ---- many lambdas

    @Test
    void manyNestedCallsWithLambdas() {
        String call = "function(e -> 1)";
        for (int i = 0; i < 12; i++) {
            call = "then(s" + i + " -> 1, t" + i + " -> " + call + ")";
        }
        CompilationUnit cu = body("Object o = " + call + ";");
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> cu.findAll(MethodCallExpr.class)
                .forEach(Expression::calculateResolvedType));
    }

    // ---- changes

    @Test
    void changingTheTarget() {
        CompilationUnit cu = body("Comparator<String> c = Comparator.comparing(s -> s.hashCode());");
        assertEquals("String", typeOf(cu, "s"));
        cu.findFirst(VariableDeclarator.class, v -> v.getNameAsString().equals("c"))
                .get()
                .setType("Comparator<Long>");
        assertEquals("Long", typeOf(cu, "s"));
        assertEquals("Comparator<Long>", typeOf(cu, "Comparator.comparing(s -> s.hashCode())"));
    }

    @Test
    void changingAnotherLambda() {
        CompilationUnit cu = body("Object o = then((Long n) -> 77, i -> i.hashCode());");
        assertEquals("Integer", typeOf(cu, "i"));
        cu.findFirst(Expression.class, e -> e.toString().equals("77")).get().replace(new StringLiteralExpr("a"));
        assertEquals("String", typeOf(cu, "i"));
    }
}
