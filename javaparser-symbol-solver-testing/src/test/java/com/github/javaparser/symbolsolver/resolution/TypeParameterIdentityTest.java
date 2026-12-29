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

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.util.EnumSet;
import org.junit.jupiter.api.Test;

/** Type parameters are told apart by where they are declared, several of them can have the same name. */
class TypeParameterIdentityTest {

    public enum Color {
        RED,
        BLUE
    }

    public static class Mass<T> {
        public int belief(T value) {
            return 0;
        }

        public String belief(EnumSet<? extends Enum<?>> values) {
            return null;
        }
    }

    private static void assertProbesWith(String members, String body, String... expected) {
        assertProbes(
                "import java.util.*; import java.util.function.*; import java.util.stream.*; class A<T, K, V, E> { "
                        + members + " void m(T t, K k, V v, E e, Object o) { " + body + " } }",
                expected);
    }

    @Test
    void typeParameterOfANestedClassHidesTheOneOfTheOuterClass() {
        assertProbes(
                "class C<E> { static class B<E> { E e; B<E> self() { return this; } }"
                        + " void m(B<String> b) { probe(b.e); probe(b.self()); } }",
                "java.lang.String",
                "C.B<java.lang.String>");
    }

    @Test
    void typeParametersAreReplacedSimultaneously() {
        assertProbesWith(
                "static <K, V> Map<V, K> swap(Map<K, V> m) { return null; }",
                "Map<V, K> m = null; probe(swap(m)); probe(swap(swap(m)));",
                "java.util.Map<K, V>",
                "java.util.Map<V, K>");
    }

    @Test
    void typeParameterOfTheMethodHasTheNameOfTheOneOfTheCaller() {
        assertProbesWith(
                "static <T> T check(T t) { return t; } static <E> List<E> wrap(E e) { return null; }",
                "List<T> l = null; probe(check(l)); probe(wrap(t)); probe(wrap(wrap(e))); probe(check(check(k)));",
                "java.util.List<T>",
                "java.util.List<T>",
                "java.util.List<java.util.List<E>>",
                "K");
    }

    @Test
    void typeArgumentsOfAnAncestor() {
        assertProbesWith(
                "static class P<K, V> { V value(K k) { return null; } } static class Q<V, K> extends P<V, K> {}",
                "Q<String, Integer> q = null; probe(q.value(\"\")); Q<V, K> r = null; probe(r.value(v));",
                "java.lang.Integer",
                "K");
    }

    @Test
    void conditionalWithLocalAndAnonymousClasses() {
        assertProbesWith(
                "boolean b;",
                "class P {} class Q extends P {} class R extends P {} probe(b ? new Q() : new R());"
                        + " class I implements Comparable<K> { public int compareTo(K o) { return 0; } }"
                        + " class J implements Comparable<K> { public int compareTo(K o) { return 0; } }"
                        + " probe(b ? new I() : new J());"
                        + " probe(b ? new ArrayList<K>() {} : new LinkedList<K>() {});",
                "A.P",
                "java.lang.Comparable<K>",
                "java.util.AbstractList<K>");
    }

    @Test
    void conditionalWhoseOperandsHaveATypeVariableOfTheirContextAsTypeArgument() {
        assertProbesWith(
                "boolean b;",
                "probe(b ? new ArrayList<K>() : new LinkedList<K>()); probe(b ? new HashMap<K, List<V>>() : new"
                        + " TreeMap<K, List<V>>()); probe(b ? new ArrayList<K[]>() : new LinkedList<K[]>());",
                "java.util.AbstractList<K>",
                "java.util.AbstractMap<K, java.util.List<V>>",
                "java.util.AbstractList<K[]>");
    }

    @Test
    void conditionalWithAnOperandWhoseTypeArgumentsAreNotKnown() {
        assertProbesWith(
                "boolean b;",
                "List<K> l = null; probe(b ? Collections.emptyList() : l); probe(b ? l : new ArrayList<>());"
                        + " Set<K> s = null; Map<K, V> m = null; probe(b ? m.keySet() : s);",
                "java.util.List<K>",
                "java.util.List<K>",
                "java.util.Set<K>");
    }

    @Test
    void collectors() {
        assertProbesWith(
                "",
                "List<T> l = null; probe(l.stream().collect(Collectors.toList()));"
                        + " probe(l.stream().map(x -> k).collect(Collectors.toSet()));",
                "java.util.List<T>",
                "java.util.Set<K>");
    }

    @Test
    void methodReferenceWithoutTypeArguments() {
        assertProbes(
                "import java.util.*; import java.util.stream.*; class P<L, R> { L left() { return null; } }"
                        + " class A { void m(List<P<String, Object>> l, Map<String, Integer> m) {"
                        + " probe(l.stream().map(P::left)); probe(l.stream().map(P::left).collect(Collectors.toList()));"
                        + " probe(m.entrySet().stream().map(Map.Entry::getValue)); } }",
                "java.util.stream.Stream<java.lang.String>",
                "java.util.List<java.lang.String>",
                "java.util.stream.Stream<java.lang.Integer>");
    }

    @Test
    void diamondWithArguments() {
        assertProbesWith(
                "static class W<X> { W(List<X> l) {} W(X x, int i) {} }",
                "List<T> l = null; probe(new W<>(l)); probe(new W<>(k, 1)); probe(new ArrayList<>(l));",
                "A.W<T>",
                "A.W<K>",
                "java.util.ArrayList<T>");
    }

    @Test
    void diamondAsArgument() {
        assertProbesWith(
                "static <X> X first(Collection<X> c, X x) { return x; } static int objects(List<Object> l) { return 0; }",
                "List<Integer> l = null; probe(first(new ArrayList<>(l), (Number) 1.0));"
                        + " probe(first(new ArrayList<>(new ArrayList<>(l)), (Number) 1.0)); probe(first(new ArrayList<>(l), 1));"
                        + " probe(objects(new ArrayList<>(l)));",
                "java.lang.Number",
                "java.lang.Number",
                "java.lang.Integer",
                "int");
    }

    @Test
    void diamondWhoseTypeArgumentsAreNotKnown() {
        assertProbesWith(
                "",
                "probe(new ArrayList<>(3)); probe(new TreeSet<>(Comparator.comparing(String::length)));",
                "java.util.ArrayList",
                "java.util.TreeSet");
    }

    @Test
    void diamondWithARawArgument() {
        assertProbes(
                "class A<N> extends java.util.ArrayList<N> { static Object m(A n) { probe(new java.util.ArrayList<>(n)); } }",
                "java.util.ArrayList");
    }

    @Test
    void diamondInsideItsOwnClass() {
        assertProbes("class N<E> { N(E e) { probe(new N<>(e)); } }", "N<E>");
    }

    @Test
    void lambdaThatReturnsSomethingElseThanItShould() {
        assertEquals(
                "java.util.function.Supplier<java.util.List<java.lang.Integer>>",
                parse("import java.util.*; import java.util.function.*; class A { void m(List<String> l) {"
                                + " Supplier<List<Integer>> s = () -> new ArrayList<>(l); } }")
                        .findFirst(LambdaExpr.class)
                        .get()
                        .calculateResolvedType()
                        .describe());
    }

    @Test
    void mostGeneralOfSeveralArguments() {
        assertProbesWith(
                "Map.Entry<?, ?>[] empty; static <X> X[] toArray(Iterable<? extends X> i, X[] a) { return a; }",
                "Iterable<Map.Entry<? extends K, ? extends V>> i = null; probe(toArray(i, empty));",
                "java.util.Map.Entry<?, ?>[]");
    }

    @Test
    void overloadsOnATypeParameterAndOnAnEnumSetOfACompiledClass() {
        ParserConfiguration configuration = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(new JavaSymbolSolver(new ReflectionTypeSolver(false)));
        String test = TypeParameterIdentityTest.class.getCanonicalName();
        MethodCallExpr[] calls = new JavaParser(configuration)
                .parse("import java.util.*; import " + test + ".*; class A { void m(Mass<Color> m, EnumSet<Color> s) {"
                        + " m.belief(Color.RED); m.belief(s); } }")
                .getResult()
                .get()
                .findAll(MethodCallExpr.class)
                .toArray(new MethodCallExpr[0]);
        assertEquals("int", calls[0].calculateResolvedType().describe());
        assertEquals("java.lang.String", calls[1].calculateResolvedType().describe());
    }
}
