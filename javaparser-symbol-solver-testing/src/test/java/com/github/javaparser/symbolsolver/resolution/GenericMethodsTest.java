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
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Inference of the type arguments, and selection among generic methods. */
class GenericMethodsTest {

    private static void assertProbesWith(String members, String body, String... expected) {
        assertProbes(
                "import java.util.*; import java.util.function.*; import java.util.stream.*; class A { " + members
                        + " void m(Object o) { " + body + " } }",
                expected);
    }

    @Test
    void variableArityOfAGenericType() {
        assertProbesWith(
                "<T> Optional<T> find(Class<T>... types) { return null; } <T> T first(List<T>... l) { return null; }",
                "List<Integer> l = null; probe(find(String.class)); probe(find(String.class).get().length());"
                        + " probe(first(l, l));",
                "java.util.Optional<java.lang.String>",
                "int",
                "java.lang.Integer");
    }

    @Test
    void overloadsOnATypeParameterAndOnObject() {
        assertProbes(
                "class M<T extends Number> { int f(T t) { return 1; } String f(Object o) { return null; } }"
                        + " class A { void m(M<Integer> i) { probe(i.f(1)); probe(i.f(\"\")); } }",
                "int",
                "java.lang.String");
    }

    @Test
    void anOverridingMethodIsPreferredToTheGenericOneThatItOverrides() {
        MethodCallExpr call = parse("interface V<T> { void visit(T t); } class A implements V<Object> {"
                        + " public void visit(Object o) {} void m() { visit(\"\"); } }")
                .findFirst(MethodCallExpr.class)
                .get();
        assertEquals("A.visit(java.lang.Object)", call.resolve().getQualifiedSignature());
    }

    @Test
    void methodInheritedThroughSeveralTypes() {
        assertProbesWith(
                "<E, C extends Collection<E> & Iterable<E>> void n(C c) { probe(c.iterator().hasNext()); }",
                "Collection<? extends Integer> c = null; ArrayList<String> a = null; a.forEach(e -> probe(e.length()));"
                        + " c.forEach(e -> probe(e.intValue()));",
                "boolean",
                "int",
                "int");
    }

    @Test
    void diamondAsAnArgument() {
        assertProbesWith(
                "",
                "Map<String, List<Integer>> m = null; probe(m.put(\"\", new LinkedList<>()));"
                        + " probe(m.computeIfAbsent(\"\", k -> new ArrayList<>()));"
                        + " probe(m.computeIfAbsent(\"\", k -> new ArrayList<>()).get(0));",
                "java.util.List<java.lang.Integer>",
                "java.util.List<java.lang.Integer>",
                "java.lang.Integer");
    }

    @Test
    void severalArgumentsForTheSameTypeParameter() {
        assertProbesWith(
                "<T> T pick(T a, T b) { return a; }",
                "Number n = 1; Integer i = 1; List<Integer> l = null; probe(pick(n, i)); probe(pick(i, i));"
                        + " l.forEach(e -> probe(pick(e, i)));",
                "java.lang.Number",
                "java.lang.Integer",
                "java.lang.Integer");
    }

    @Test
    void membersOfAnUnknownType() {
        assertProbesWith(
                "",
                "List<?> l = null; List<? super Integer> s = null; probe(l.get(0).hashCode()); probe(s.get(0));"
                        + " probe(l.iterator().next().hashCode());",
                "int",
                "java.lang.Object",
                "int");
    }

    @Test
    void erasureOfAnUnboundedWildcard() {
        MethodCallExpr get = parse("class A { Object m(java.util.List<?> l) { return l.get(0); } }")
                .findFirst(MethodCallExpr.class)
                .get();
        assertEquals("?", get.calculateResolvedType().erasure().describe());
    }

    @Test
    void lambdaReturningParametersAndLiterals() {
        assertProbesWith(
                "",
                "List<String> l = null; probe(l.stream().map(s -> s.isEmpty() ? \"\" : s).findFirst().get());"
                        + " probe(l.stream().map(s -> { if (s.isEmpty()) { return \"\"; } return s; }).findFirst().get());"
                        + " probe(l.stream().map(s -> { if (s.isEmpty()) { return s; } return s.trim(); }).findFirst().get());",
                "java.lang.String",
                "java.lang.String",
                "java.lang.String");
    }

    @Test
    void lambdaInAnExplicitConstructorInvocation() {
        assertProbes(
                "import java.util.function.*; class B { B(Function<String, Integer> f) {} }"
                        + " class A extends B { A() { super(s -> { probe(s); return s.length(); }); } }",
                "java.lang.String");
    }

    @Test
    void lambdaParameterInAConstructorArgument() {
        assertProbesWith(
                "",
                "new Thread(() -> probe(o)); new TreeSet<String>((a, b) -> probe(a.length()));",
                "java.lang.Object",
                "int");
    }

    @Test
    void functionalInterfacesWithCovariantReturnTypes() {
        assertProbes(
                "interface P { Object f(); } interface Q extends P { String f(); } class A { int q(Q q) { return 1; }"
                        + " void m() { probe(q(() -> \"\")); Q r = () -> null; probe(r.f().length()); } }",
                "int",
                "int");
    }

    @Test
    void memberTypeQualifiedByASubtype() {
        assertProbesWith(
                "", "HashMap.SimpleEntry<String, Integer> e = null; probe(e.getKey().length()); probe(e.getValue());",
                "int", "java.lang.Integer");
    }

    @Test
    void theArgumentsAreResolvedWhileTheTypesAreInferred() {
        assertProbesWith(
                "",
                "Integer i = 1; List<Integer> l = null; probe(Stream.concat(new ArrayList<Integer>(Arrays.asList(i)).stream(),"
                        + " l.stream()).collect(Collectors.toList()).size());",
                "int");
    }

    /**
     * The type of the last expression of the given kind. It is resolved several times from scratch, as the outcome could
     * depend on the order of a hash set.
     */
    private static <E extends Expression> void assertTypeEveryTime(String expected, Class<E> kind, String code) {
        for (int i = 0; i < 20; i++) {
            List<E> expressions = parse(
                            "import java.util.*; import java.util.function.*; import java.util.stream.*; " + code)
                    .findAll(kind);
            assertEquals(
                    expected,
                    expressions
                            .get(expressions.size() - 1)
                            .calculateResolvedType()
                            .describe());
        }
    }

    @Test
    void typeParametersWithTheSameNameAreNotMixed() {
        // BinaryOperator.apply returns the R of BiFunction, that is not the one of Collector.of
        assertTypeEveryTime(
                "java.util.function.Function<B<E>, java.util.List<E>>",
                MethodReferenceExpr.class,
                "class B<E> { List<E> build() { return null; } B<E> add(E e) { return null; }"
                        + " B<E> combine(B<E> b) { return null; } static <E> B<E> make() { return null; }"
                        + " Object o = Collector.of(B::make, B::add, B::combine, B::build); }");
    }

    @Test
    void referenceToAMethodThatOverridesAnotherOneWithAMoreSpecificType() {
        assertTypeEveryTime(
                "java.util.stream.Stream<A.C>",
                NameExpr.class,
                "class A { static class N { public N clone() { return null; } }"
                        + " static class C extends N { public C clone() { return null; } }"
                        + " void m(List<C> list) { var clones = list.stream().map(C::clone); Object o = clones; } }");
    }

    @Test
    void functionalMethodInheritedFromAnotherInterface() {
        assertTypeEveryTime(
                "java.util.Map<C, java.util.Map<X, Y>>",
                MethodCallExpr.class,
                "class A<X, C, Y> { interface Function<F, T> extends java.util.function.Function<F, T> {}"
                        + " static <K, W> Map<K, W> map(Set<K> keys, Function<? super K, W> f) { return null; }"
                        + " Map<X, Y> column(C c) { return null; }"
                        + " Object m(Set<C> keys) { return map(keys, this::column); } }");
    }

    @Test
    void functionalMethodThatRedeclaresTheInheritedOne() {
        assertTypeEveryTime(
                "java.util.Map<C, java.util.Map<R, V>>",
                MethodCallExpr.class,
                "class A<R, C, V> { interface Function<F, T> extends java.util.function.Function<F, T> { T apply(F f); }"
                        + " static <K, W> Map<K, W> map(Set<K> keys, Function<? super K, W> f) { return null; }"
                        + " Map<R, V> column(C c) { return null; }"
                        + " Object m(Set<C> keys) { return map(keys, this::column); } }");
    }

    @Test
    void anArgumentOfTypeVariableIsNotInferredFromObject() {
        assertProbes(
                "import java.util.*; class A<E> { static <E> List<E> list(Object... o) { return null; }"
                        + " List<E> m(E[] a) { probe(list(a)); probe(list(a.clone())); return null; } }",
                "java.util.List<E>",
                "java.util.List<E>");
    }

    @Test
    void parameterOfALambdaOfTypeObject() {
        String type = parse("import java.util.*; import java.util.stream.*; class A { Object c ="
                        + " Collector.<Object, List<Object>, Object>of(() -> new ArrayList<>(), (list, o) -> list.add(o),"
                        + " (a, b) -> a, list -> list); }")
                .findAll(NameExpr.class, name -> name.getNameAsString().equals("o"))
                .get(0)
                .calculateResolvedType()
                .describe();
        assertEquals("java.lang.Object", type);
    }

    @Test
    void aPrimitiveArgumentOfAMethodWrittenWithItsPackage() {
        assertProbesWith(
                "",
                "int n = 1; long l = 2; probe(java.util.Objects.requireNonNull(n));"
                        + " probe(java.util.Objects.requireNonNull(++n)); probe(java.util.Objects.requireNonNull(l));"
                        + " probe(java.util.Optional.of(n)); probe(java.util.Objects.requireNonNullElse(\"\", \"\"));"
                        + " probe(java.util.Objects.requireNonNullElse(n, n));",
                "java.lang.Integer",
                "java.lang.Integer",
                "java.lang.Long",
                "java.util.Optional<java.lang.Integer>",
                "java.lang.String",
                "java.lang.Integer");
    }

    @Test
    void parameterOfALambdaWhoseTypeIsNotInferredYet() {
        String transform =
                "static <K, V, W> Map<K, W> transform(Map<K, V> map, Function<? super V, W> f) { return null; }";
        String code = "import java.util.*; class A {"
                + " interface Function<F, X> extends java.util.function.Function<F, X> { X apply(F f); }"
                + " static class Maps { " + transform + transform.replace("Map<", "SortedMap<")
                + transform.replace("Map<", "NavigableMap<") + " }"
                + " <R, C, V> Object m(Map<R, Map<C, V>> map) { return Maps.transform(map, row -> row); } }";
        // It depends on the order of a hash set, it failed about once in five times
        for (int i = 0; i < 60; i++) {
            String type = parse(code)
                    .findFirst(MethodCallExpr.class)
                    .get()
                    .calculateResolvedType()
                    .describe();
            assertTrue(type.startsWith("java.util.Map<R, "), type);
        }
    }
}
