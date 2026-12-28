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
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.StringLiteralExpr;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The type of the call of a generic method depends on where its result goes (JLS 15.12 and 18.5.2.1). */
class TargetTypingTest {

    private static CompilationUnit body(String body) {
        return parse("import java.util.*; import java.util.function.*; import java.util.stream.*; class A<V> {"
                + " @SafeVarargs static <K, W> Map<K, W> mapOf(Map.Entry<? extends K, ? extends W>... e) { return null; }"
                + " static <K, W> Map.Entry<K, W> entry(K k, W w) { return null; }"
                + " static <T> T id(T t) { return t; } static <T> T get() { return null; }"
                + " static <W> Predicate<Map.Entry<?, W>> onValues(Predicate<? super W> p) { return null; }"
                + " static <T> Predicate<T> equalTo(T t) { return null; }"
                + " boolean removeIf(Predicate<? super Map.Entry<String, V>> p) { return true; }"
                + " static <T> void add(List<T> l, T t) {} void supply(Supplier<List<Object>> s) {}"
                + " static <R> Optional<R> supplyIt(Supplier<R> s) { return null; }"
                + " static <C extends Comparable> Comparator<C> natural() { return null; }"
                + " static <T> Optional<T> first(Function<String, Optional<T>> f) { return null; }"
                + " void takeAll(List<Object>... l) {} void take(List<Object> l) {} void take(String s) {}"
                + " List<Object> m(Object o, boolean b) { " + body + " } }");
    }

    private static String typeOf(CompilationUnit cu, String call) {
        return cu.findFirst(MethodCallExpr.class, c -> c.toString().equals(call))
                .get()
                .calculateResolvedType()
                .describe()
                .replace("java.util.", "")
                .replace("java.lang.", "");
    }

    private static void assertType(String expected, String call, String body) {
        assertEquals(expected, typeOf(body(body), call));
    }

    @Test
    void declaredTypeOfAVariable() {
        assertType("List<Object>", "List.of(\"a\")", "List<Object> l = List.of(\"a\");");
        assertType("List<String>", "Collections.emptyList()", "List<String> l = Collections.emptyList();");
        assertType("String", "get()", "String s = get();");
    }

    @Test
    void variableArityOfEntries() {
        String body = "Map<String, Object> m = mapOf(entry(\"symbol\", \"RHT\"));";
        assertType("Map<String, Object>", "mapOf(entry(\"symbol\", \"RHT\"))", body);
        assertType("Map.Entry<String, String>", "entry(\"symbol\", \"RHT\")", body);
    }

    @Test
    void theTypeOfTheArgumentsIsEnough() {
        assertType("List<Integer>", "List.of(1)", "Object l = List.of(1);");
        assertType("List<Integer>", "List.of(1)", "var l = List.of(1);");
        assertType("List<Integer>", "List.of(1)", "List<? extends Number> l = List.of(1);");
        assertType("Integer", "id(1)", "Number n = id(1);");
    }

    @Test
    void aTargetThatDoesNotFitIsIgnored() {
        assertType("List<String>", "List.of(\"a\")", "List<Integer> l = List.of(\"a\");");
        assertType("List<Integer>", "List.of(1)", "List<Long> l = List.of(1);");
        assertType("String", "id(\"a\")", "Integer n = id(\"a\");");
        assertType("Integer", "id(1)", "long n = id(1);");
    }

    @Test
    void otherPlacesThatGiveATarget() {
        assertType("List<Object>", "List.of(1)", "List<Object> l; l = (List.of(1));");
        assertType("List<Object>", "List.of(1)", "return List.of(1);");
        assertType("List<Object>", "List.of(1)", "Supplier<List<Object>> s = () -> List.of(1);");
        assertType("List<Object>", "List.of(1)", "List<Object> l = b ? List.of(1) : List.of(\"\");");
        assertType("List<Object>", "List.of(\"\")", "List<Object> l = b ? List.of(1) : List.of(\"\");");
    }

    @Test
    void placesThatDoNotGiveATarget() {
        assertType("List<Integer>", "List.of(1)", "List<Object> l = (List) List.of(1);");
        assertType("List<Integer>", "List.of(1)", "List<Object> l = new ArrayList<>(List.of(1));");
        assertType("List<Integer>", "List.of(1)", "Object s = List.of(1).get(0);");
        assertType("List<Integer>", "List.<Integer>of(1)", "List<Object> l = List.<Integer>of(1);");
    }

    @Test
    void argumentOfACall() {
        assertType("List<Object>", "List.of(1)", "take(List.of(1));");
        assertType("List<Object>", "List.of(2)", "takeAll(List.of(1), List.of(2));");
    }

    @Test
    void resultOfALambdaThatIsUsedToInferIt() {
        assertType(
                "Optional<String>",
                "Optional.of(\"a\")",
                "first(x -> { if (b) { return Optional.of(\"a\"); } return Optional.empty(); });");
        assertType("List<Object>", "List.of(1)", "supply(() -> List.of(1));");
        assertType(
                "List<Object>",
                "List.of(1)",
                "first(x -> { List<Object> l = switch (x.length()) { case 0 -> List.of(1); default -> null; };"
                        + " return Optional.empty(); });");
    }

    @Test
    void targetOfTheEnclosingCall() {
        String body = "List<Object> l = id(Arrays.asList(\"a\"));";
        assertType("List<Object>", "id(Arrays.asList(\"a\"))", body);
        assertType("List<Object>", "Arrays.asList(\"a\")", body);
        body = "removeIf(onValues(equalTo(o)));";
        assertType("function.Predicate<Map.Entry<?, V>>", "onValues(equalTo(o))", body);
        assertType("function.Predicate<Object>", "equalTo(o)", body);
        body = "List<Object> l = Stream.of(1).collect(Collectors.toList());";
        assertType("List<Object>", "Stream.of(1).collect(Collectors.toList())", body);
        assertType("stream.Collector<Object, ?, List<Object>>", "Collectors.toList()", body);
    }

    /** A type parameter that nothing gives a type to is its own bound (JLS 18.4). */
    @Test
    void whatNothingDetermines() {
        assertType("List<Object>", "List.of()", "var l = List.of();");
        assertType("List<Object>", "List.of()", "Object l = List.of();");
        assertType("Object", "List.of().get(0)", "var x = List.of().get(0);");
        assertType("Comparator<Comparable>", "natural()", "var c = natural();");
        assertType(
                "List<List<Object>>",
                "Arrays.asList(List.of(), List.of())",
                "var l = Arrays.asList(List.of(), List.of());");
        assertType("List<Object>", "id(List.of())", "var l = id(List.of());");
        assertType("Optional<Integer>", "supplyIt(() -> 1)", "var o = supplyIt(() -> 1);");
    }

    @Test
    void whatNothingDeterminesAmongSeveralArguments() {
        String[] calls = {"Arrays.asList(List.of(), List.of(1))", "Arrays.asList(List.of(1), List.of())"};
        for (String call : calls) {
            String body = "var l = " + call + ";";
            assertType("List<List<?>>", call, body);
            assertType("List<Object>", "List.of()", body);
            assertType("List<Integer>", "List.of(1)", body);
        }
    }

    @Test
    void useOfAVariableWhoseInitializerDeterminesNothing() {
        assertType("Object", "l.get(0)", "var l = List.of(); l.get(0);");
        assertType("List<?>", "l.get(1)", "var l = Arrays.asList(List.of(), List.of(1)); l.get(1);");
        CompilationUnit cu = body("var l = List.of(); l.get(0);");
        assertEquals("Object", typeOf(cu, "l.get(0)"));
        cu.findFirst(MethodCallExpr.class, c -> c.toString().equals("List.of()"))
                .get()
                .addArgument(new StringLiteralExpr("a"));
        assertEquals("String", typeOf(cu, "l.get(0)"));
    }

    private static void assertTypeOfDiamond(String expected, String creation, String body) {
        String actual = body(body)
                .findFirst(ObjectCreationExpr.class, c -> c.toString().equals(creation))
                .get()
                .calculateResolvedType()
                .describe();
        assertEquals(expected, actual.replace("java.util.", "").replace("java.lang.", ""));
    }

    @Test
    void argumentOfADiamond() {
        String creation = "new ArrayList<>(List.of())";
        for (String type : new String[] {"Object", "String"}) {
            String body = "List<" + type + "> l = " + creation + ";";
            assertType("List<" + type + ">", "List.of()", body);
            assertTypeOfDiamond("ArrayList<" + type + ">", creation, body);
        }
        assertType("List<Object>", "List.of()", "var l = " + creation + ";");
        assertTypeOfDiamond("ArrayList<Object>", creation, "var l = " + creation + ";");
        assertType("List<Object>", "List.of()", creation + ".get(0);");
        assertType("Object", creation + ".get(0)", creation + ".get(0);");
        assertType("List<Object>", "List.of()", "take(" + creation + ");");
        assertType("List<String>", "List.of()", "Supplier<List<String>> s = () -> " + creation + ";");
    }

    @Test
    void diamondWithoutArguments() {
        assertTypeOfDiamond("ArrayList<String>", "new ArrayList<>()", "List<String> l = new ArrayList<>();");
        assertTypeOfDiamond("ArrayList<Object>", "new ArrayList<>()", "var l = new ArrayList<>();");
        assertTypeOfDiamond("ArrayList<Object>", "new ArrayList<>()", "take(new ArrayList<>());");
        assertType("Object", "l.get(0)", "var l = new ArrayList<>(); l.get(0);");
        assertType(
                "List<List<?>>",
                "Arrays.asList(new ArrayList<>(), List.of(1))",
                "var l = Arrays.asList(new ArrayList<>(), List.of(1));");
    }

    @Test
    void diamondWhoseArgumentsAreMoreSpecificThanItsTarget() {
        assertTypeOfDiamond(
                "ArrayList<Object>", "new ArrayList<>(List.of(1))", "List<Object> l = new ArrayList<>(List.of(1));");
        assertTypeOfDiamond(
                "ArrayList<Integer>", "new ArrayList<>(List.of(1))", "var l = new ArrayList<>(List.of(1));");
        assertTypeOfDiamond(
                "ArrayList<Integer>", "new ArrayList<>(List.of(1))", "List<String> l = new ArrayList<>(List.of(1));");
    }

    @Test
    void nestedDiamonds() {
        String body = "List<List<String>> l = new ArrayList<>(List.of(new ArrayList<>(List.of())));";
        assertType("List<String>", "List.of()", body);
        assertTypeOfDiamond("ArrayList<String>", "new ArrayList<>(List.of())", body);
        assertType("List<ArrayList<String>>", "List.of(new ArrayList<>(List.of()))", body);
        assertTypeOfDiamond("ArrayList<List<String>>", "new ArrayList<>(List.of(new ArrayList<>(List.of())))", body);
    }

    /** The time does not multiply with each level. */
    @Test
    void manyNestedDiamondsAndCalls() {
        String creation = "List.of(1)";
        String call = "List.of(1)";
        for (int i = 0; i < 20; i++) {
            creation = "new ArrayList<>(" + creation + ")";
            call = "List.copyOf(" + call + ")";
        }
        String outerCreation = creation;
        String outerCall = call;
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            assertTypeOfDiamond("ArrayList<Object>", outerCreation, "List<Object> l = " + outerCreation + ";");
            assertType("List<Object>", outerCall, "List<Object> l = " + outerCall + ";");
        });
    }

    @Test
    void diamondInsideItsClass() {
        String body = "class N<E> { N() {} N(E e) {} void f(E e) { N<E> n = %s; } } ";
        assertTypeOfDiamond("A.N<E>", "new N<>()", String.format(body, "new N<>()"));
        assertTypeOfDiamond("A.N<E>", "new N<>(e)", String.format(body, "new N<>(e)"));
    }

    @Test
    void diamondWithARawArgument() {
        assertTypeOfDiamond("ArrayList", "new ArrayList<>(r)", "List r = null; List<String> l = new ArrayList<>(r);");
        assertTypeOfDiamond(
                "A.B<List>", "new B<>(r)", "class B<T> { B(T t) {} void f(List r) { var b = new B<>(r); } }");
    }

    @Test
    void theTypeArgumentsOfADiamondAreNotWildcards() {
        assertTypeOfDiamond(
                "A.N<E>",
                "new N<>(id(c), e)",
                "class N<E> { N(Comparator<? super E> c, E e) {}"
                        + " void f(Comparator<? super E> c, E e) { N<E> n = new N<>(id(c), e); } }");
    }

    @Test
    void changingTheDeclaredTypeOfADiamond() {
        CompilationUnit cu = body("List<String> l = new ArrayList<>(List.of());");
        assertEquals("List<String>", typeOf(cu, "List.of()"));
        cu.findFirst(VariableDeclarator.class).get().setType("List<Integer>");
        assertEquals("List<Integer>", typeOf(cu, "List.of()"));
        cu.findFirst(ObjectCreationExpr.class).get().setType("ArrayList<Number>");
        assertEquals("List<Number>", typeOf(cu, "List.of()"));
    }

    @Test
    void aGenericMethodThatCallsItself() {
        assertType("List<X>", "f(t)", "class L { <X> List<X> f(X t) { var l = f(t); return f(t); } }");
    }

    @Test
    void theTypeParameterOfTheEnclosingMethodIsAType() {
        assertType("List<X>", "List.of(t)", "class L { <X> void f(X t) { var l = List.of(t); } }");
    }

    @Test
    void changingTheDeclaredType() {
        CompilationUnit cu = body("List<Object> l = List.of(1);");
        assertEquals("List<Object>", typeOf(cu, "List.of(1)"));
        cu.findFirst(VariableDeclarator.class).get().setType("List<Number>");
        assertEquals("List<Number>", typeOf(cu, "List.of(1)"));
        cu.findFirst(VariableDeclarator.class).get().setType("Object");
        assertEquals("List<Integer>", typeOf(cu, "List.of(1)"));
    }

    @Test
    void changingTheReturnType() {
        CompilationUnit cu = body("return List.of(1);");
        assertEquals("List<Object>", typeOf(cu, "List.of(1)"));
        cu.findFirst(MethodDeclaration.class, m -> m.getNameAsString().equals("m"))
                .get()
                .setType("List<Number>");
        assertEquals("List<Number>", typeOf(cu, "List.of(1)"));
    }

    @Test
    void changingTheTargetOfAnAssignment() {
        CompilationUnit cu = body("List<Object> l; List<Number> n; l = List.of(1);");
        assertEquals("List<Object>", typeOf(cu, "List.of(1)"));
        cu.findFirst(AssignExpr.class).get().getTarget().asNameExpr().setName("n");
        assertEquals("List<Number>", typeOf(cu, "List.of(1)"));
    }

    @Test
    void changingAnotherArgumentOfTheEnclosingCall() {
        CompilationUnit cu = body("add(List.of(), id(1));");
        assertEquals("List<Integer>", typeOf(cu, "List.of()"));
        cu.findFirst(MethodCallExpr.class, c -> c.toString().equals("id(1)"))
                .get()
                .setArgument(0, new StringLiteralExpr("a"));
        assertEquals("List<String>", typeOf(cu, "List.of()"));
    }

    @Test
    void movingACall() {
        CompilationUnit cu = body("List<Object> l = List.of(1); List<Number> n = null; Object p = null;");
        Expression call = cu.findFirst(MethodCallExpr.class).get();
        assertEquals("List<Object>", typeOf(cu, "List.of(1)"));
        for (int i = 1; i <= 2; i++) {
            call.remove();
            VariableDeclarator variable = cu.findAll(VariableDeclarator.class).get(i);
            cu.findAll(VariableDeclarator.class).get(i - 1).removeInitializer();
            variable.setInitializer(call);
            assertEquals(i == 1 ? "List<Number>" : "List<Integer>", typeOf(cu, "List.of(1)"));
        }
    }
}
