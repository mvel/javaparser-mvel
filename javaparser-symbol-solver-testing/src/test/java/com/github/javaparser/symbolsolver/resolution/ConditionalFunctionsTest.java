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

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Lambdas and method references in a conditional expression that is passed to a method: each operand has the functional
 * interface of the parameter as its target type (JLS 15.25.3). The expected types are the ones of javac.
 */
class ConditionalFunctionsTest {

    private static final String DECLARATIONS =
            "import java.io.*; import java.util.*; import java.util.function.*; class A {"
                    + " interface Action<X extends Throwable> { void run() throws X; }"
                    + " Runnable r; Function<String, Integer> g;"
                    + " static void nop() {} static int one() { return 1; }"
                    + " static void run(Runnable r) {}"
                    + " static int runAll(Runnable... r) { return 1; }"
                    + " static <R> R apply(Function<String, R> f) { return null; }"
                    + " static <X extends Throwable> Action<X> action(Action<X> a) { return a; }"
                    + " static <T> T id(T t) { return t; }"
                    + " static int over(Supplier<Integer> s) { return 1; }"
                    + " static String over(Runnable s) { return null; }"
                    + " static long over(Function<String, Integer> s) { return 1; }"
                    + " static void io() throws IOException {}"
                    + " void m(boolean b, boolean c) { ";

    private static CompilationUnit body(String body) {
        return parse(DECLARATIONS + body + " } }");
    }

    private static String simple(Expression expression) {
        return expression
                .calculateResolvedType()
                .describe()
                .replaceAll("java\\.(util|lang|io)\\.(function\\.)?", "")
                .replace("A.", "");
    }

    private static Expression find(CompilationUnit cu, String expression) {
        return cu.findFirst(Expression.class, e -> e.toString().equals(expression))
                .get();
    }

    /**
     * What is asked first does not matter.
     */
    private static void assertCall(String expected, String call) {
        String code = "var v = " + call + "; v.hashCode();";
        CompilationUnit cu = body(code);
        assertEquals(expected, simple(find(cu, "v")), call);
        cu = body(code);
        functions(cu).forEach(Expression::calculateResolvedType);
        assertEquals(expected, simple(find(cu, "v")), call);
    }

    private static void assertFunctions(String expected, String call) {
        for (Expression function : functions(body(call + ";"))) {
            assertEquals(expected, simple(function), function + " in " + call);
        }
        CompilationUnit cu = body(call + ";");
        cu.findAll(Expression.class, e -> e.isMethodCallExpr() || e.isObjectCreationExpr())
                .forEach(Expression::calculateResolvedType);
        for (Expression function : functions(cu)) {
            assertEquals(expected, simple(function), function + " in " + call);
        }
    }

    private static List<Expression> functions(CompilationUnit cu) {
        return cu.findAll(Expression.class, e -> e.isLambdaExpr() || e.isMethodReferenceExpr());
    }

    @Test
    void theOperandsHaveTheTypeOfTheParameter() {
        assertFunctions("Runnable", "run(b ? () -> { } : r)");
        assertFunctions("Runnable", "run(b ? r : () -> { })");
        assertFunctions("Runnable", "run(b ? () -> { } : null)");
        assertFunctions("Runnable", "run(b ? null : A::nop)");
        assertFunctions("Runnable", "run(b ? A::nop : () -> { })");
        assertFunctions("Runnable", "run((b ? (() -> { }) : (r)))");
        assertFunctions("Runnable", "run((A::nop))");
        assertFunctions("Runnable", "run(b ? c ? () -> { } : r : A::nop)");
        assertFunctions("Runnable", "runAll(r, b ? () -> { } : r)");
        assertFunctions("Runnable", "new Thread(b ? A::nop : r)");
        assertEquals("void", simple(find(body("run(b ? () -> { } : r);"), "run(b ? () -> {\n} : r)")));
    }

    @Test
    void theConditionalExpressionHasTheTypeOfTheParameter() {
        assertEquals("Runnable", simple(find(body("run(b ? A::nop : r);"), "b ? A::nop : r")));
    }

    @Test
    void whatIsReturned() {
        assertCall("Integer", "apply(b ? s -> s.length() : s -> 1)");
        assertCall("Integer", "apply(b ? s -> s.length() : null)");
        assertCall("Integer", "apply(b ? g : s -> s.length())");
        assertCall("Integer", "apply(b ? String::length : s -> s.length())");
        assertCall("Integer", "apply(b ? s -> null : String::length)");
        assertCall("Action<IOException>", "action(b ? () -> io() : () -> { })");
        assertCall("Integer", "Optional.of(\"\").map(b ? s -> s.length() : s -> 1).get()");
    }

    @Test
    void theyReturnDifferentTypes() {
        assertCall("Number", "apply(b ? s -> 1 : s -> 2.0)");
        assertCall("Number", "apply(b ? c ? s -> 1 : s -> 2 : (s -> 2.0))");
        assertCall("AbstractList<String>", "apply(b ? s -> new ArrayList<String>() : s -> new LinkedList<String>())");
    }

    @Test
    void theTypeOfAParameterOfALambda() {
        CompilationUnit cu = body("apply(b ? s -> s.length() : t -> t.isEmpty());");
        assertEquals("int", simple(find(cu, "s.length()")));
        assertEquals("boolean", simple(find(cu, "t.isEmpty()")));
    }

    @Test
    void theTarget() {
        assertFunctions("Runnable", "Runnable x = id(b ? () -> { } : () -> { })");
        assertFunctions("Runnable", "Runnable x = id(b ? () -> { } : r)");
    }

    /** All the operands have to fit the parameter (JLS 15.12.2.2). */
    @Test
    void theOverloadedMethod() {
        assertCall("int", "over(b ? () -> 1 : () -> 2)");
        assertCall("String", "over(b ? () -> { } : null)");
        assertCall("long", "over(b ? null : s -> 1)");
        assertCall("String", "over(b ? () -> one() : () -> { })");
        assertCall("int", "over(b ? () -> one() : () -> 1)");
        assertCall("int", "over(b ? () -> { throw new Error(); } : () -> { return 1; })");
        assertCall("String", "over(b ? r : () -> one())");
        assertCall("String", "over(b ? () -> one() : r)");
        assertCall("long", "over(b ? Integer::parseInt : g)");
    }

    @Test
    void theReferencedMethod() {
        CompilationUnit cu = body("apply(b ? Integer::parseInt : g); new Thread(b ? A::nop : r); run((A::nop));");
        List<MethodReferenceExpr> references = cu.findAll(MethodReferenceExpr.class);
        assertEquals("parseInt(java.lang.String)", references.get(0).resolve().getSignature());
        assertEquals("nop()", references.get(1).resolve().getSignature());
        assertEquals("nop()", references.get(2).resolve().getSignature());
    }
}
