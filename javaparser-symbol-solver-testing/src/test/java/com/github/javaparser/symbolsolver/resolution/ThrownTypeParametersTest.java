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

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import org.junit.jupiter.api.Test;

/**
 * A type parameter that a method throws is inferred from the checked exceptions of the lambda that is passed to it (JLS
 * 18.1.3, 18.2.5 and 18.4). The expected types are the ones of javac.
 */
class ThrownTypeParametersTest {

    private static final String DECLARATIONS = "import java.io.*; import java.sql.SQLException; import java.util.*;"
            + " import java.util.function.*; class A {"
            + " interface Action<X extends Throwable> { void run() throws X; }"
            + " interface Source<T, X extends Throwable> { T get() throws X; }"
            + " interface Mapper<P, R, X extends Throwable> { R apply(P p) throws X; }"
            + " interface Mixed<X extends Throwable> { void run() throws IOException, X; }"
            + " static class Task<X extends Exception> { Task(Action<X> a) throws X {} }"
            + " static class Resource implements AutoCloseable { public void close() throws SQLException {} }"
            + " A() throws IOException {}"
            + " static <X extends Throwable> void run(Action<X> a) throws X {}"
            + " static <X extends Throwable> Action<X> action(Action<X> a) { return a; }"
            + " static <X extends IOException> Action<X> ioAction(Action<X> a) { return a; }"
            + " static <X extends Throwable> Mixed<X> mixed(Mixed<X> a) { return a; }"
            + " static <X extends Throwable> X caught(Action<X> a) { return null; }"
            + " static <X extends Throwable> X either(Action<X> a, Action<X> b) { return null; }"
            + " static <T, X extends Throwable> Source<T, X> source(Source<T, X> s) { return s; }"
            + " static <P, R, X extends Throwable> Mapper<P, R, X> mapper(P p, Mapper<P, R, X> m) { return m; }"
            + " static <X extends Throwable> X thrown() throws X { return null; }"
            + " static <X extends Throwable> X any() { return null; }"
            + " static <X extends Throwable> X first(X x, Action<? extends X> a) { return x; }"
            + " static <T> T id(T t) { return t; }"
            + " static void io() throws IOException {} static void sql() throws SQLException {}"
            + " static String read(String s) throws FileNotFoundException, EOFException { return s; }"
            + " void m(boolean b, int n) throws Throwable { ";

    private static CompilationUnit body(String body) {
        return parse(DECLARATIONS + body + " } }");
    }

    private static String simple(Expression expression) {
        return expression
                .calculateResolvedType()
                .describe()
                .replaceAll("java\\.(util|lang|io|sql)\\.", "")
                .replace("A.", "");
    }

    /**
     * What is asked first does not matter.
     */
    private static void assertVariable(String expected, String initializer) {
        String code = "var v = " + initializer + "; v.hashCode();";
        CompilationUnit cu = body(code);
        assertEquals(expected, simple(variable(cu)), initializer);
        cu = body(code);
        cu.findAll(LambdaExpr.class).forEach(Expression::calculateResolvedType);
        assertEquals(expected, simple(variable(cu)), initializer);
    }

    private static Expression variable(CompilationUnit cu) {
        return cu.findFirst(
                        Expression.class, e -> e.isNameExpr() && e.toString().equals("v"))
                .get();
    }

    private static void assertThrown(String expected, String lambdaBody) {
        assertVariable("Action<" + expected + ">", "action(() -> " + lambdaBody + ")");
    }

    @Test
    void whatIsThrown() {
        assertThrown("IOException", "{ throw new IOException(); }");
        assertThrown("IOException", "{ IOException e = null; throw (e); }");
        assertThrown("IOException", "io()");
        assertThrown("FileNotFoundException", "new FileReader(\"\")");
        assertThrown("IOException", "{ if (b) throw new FileNotFoundException(); throw new EOFException(); }");
        assertThrown("Exception", "{ for (;;) { io(); while (b) { sql(); } } }");
        assertThrown("IOException", "{ int i = switch (n) { case 1 -> 2; default -> throw new IOException(); }; }");
        assertThrown("Throwable", "{ Throwable t = null; throw t; }");
    }

    @Test
    void nothingThatHasToBeDeclared() {
        assertThrown("RuntimeException", "{ }");
        assertThrown("RuntimeException", "{ throw new IllegalStateException(); }");
        assertThrown("RuntimeException", "{ throw new Error(); }");
        assertThrown("RuntimeException", "{ throw null; }");
        assertVariable("RuntimeException", "caught(() -> { })");
        assertVariable("RuntimeException", "thrown()");
        assertVariable("Action<IOException>", "ioAction(() -> { })");
    }

    @Test
    void whatIsInsideOfAnotherBodyIsNotThrown() {
        assertThrown("RuntimeException", "{ Source<String, IOException> s = () -> { throw new IOException(); }; }");
        assertThrown("RuntimeException", "{ new Object() { void f() throws IOException { io(); } }; }");
        assertThrown("RuntimeException", "{ class L { void f() throws IOException { io(); } } }");
    }

    @Test
    void whatIsCaught() {
        assertThrown("RuntimeException", "{ try { io(); } catch (IOException e) { } }");
        assertThrown("SQLException", "{ try { io(); sql(); } catch (IOException e) { } }");
        assertThrown("IOException", "{ try { io(); } catch (FileNotFoundException e) { } }");
        assertThrown("SQLException", "{ try { io(); } catch (IOException e) { throw new SQLException(e); } }");
        assertThrown("Exception", "{ try { io(); } finally { sql(); } }");
        assertThrown("RuntimeException", "{ try { io(); } finally { return; } }");
        assertThrown("SQLException", "{ try { sql(); } catch (RuntimeException | Error e) { throw e; } }");
    }

    @Test
    void whatIsThrownAgain() {
        assertThrown("IOException", "{ try { io(); } catch (Exception e) { throw e; } }");
        assertThrown("IOException", "{ try { io(); } catch (final Throwable e) { throw e; } }");
        assertThrown("Exception", "{ try { io(); } catch (Exception e) { e = new Exception(); throw e; } }");
        assertThrown("Exception", "{ try { io(); sql(); } catch (IOException | SQLException e) { throw e; } }");
    }

    @Test
    void resources() {
        assertThrown("SQLException", "{ try (Resource r = new Resource()) { } }");
        assertThrown("SQLException", "{ try (var r = new Resource()) { } }");
        assertThrown("IOException", "{ try (Reader r = new StringReader(\"\")) { } }");
        assertThrown("RuntimeException", "{ try (Resource r = new Resource()) { } catch (SQLException e) { } }");
    }

    @Test
    void genericCallsInTheBody() {
        assertThrown("IOException", "run(() -> io())");
        assertThrown("RuntimeException", "run(() -> { })");
        assertThrown("IOException", "{ new Task<>(() -> io()); }");
        assertThrown("IOException", "{ new Task<IOException>(() -> { }); }");
        assertThrown("IOException", "A.<IOException>run(() -> { })");
        assertThrown("SQLException", "{ Action<SQLException> a = null; a.run(); }");
        assertThrown("IOException", "Optional.of(1).orElseThrow(() -> new IOException())");
        assertThrown("IOException", "{ Optional.of(1).orElseThrow(IOException::new); }");
    }

    @Test
    void theOtherTypeParameters() {
        assertVariable("Source<String, IOException>", "source(() -> { io(); return \"\"; })");
        assertVariable("Source<Integer, RuntimeException>", "source(() -> 1)");
        assertVariable("Source<List<Integer>, IOException>", "source(() -> { io(); return List.of(1); })");
        assertVariable("Mapper<String, FileReader, FileNotFoundException>", "mapper(\"\", s -> new FileReader(s))");
        assertVariable("Mapper<String, Integer, RuntimeException>", "mapper(\"\", s -> s.length())");
        assertVariable("Action<IOException>", "id(action(() -> io()))");
    }

    @Test
    void severalLambdas() {
        assertVariable("Exception", "either(() -> io(), () -> sql())");
        assertVariable("IOException", "either(() -> io(), () -> { })");
        assertVariable("Task<IOException>", "new Task<>(() -> io())");
        assertVariable("Task<RuntimeException>", "new Task<>(() -> { })");
    }

    @Test
    void withAnotherArgument() {
        assertVariable("IOException", "first(new FileNotFoundException(), () -> io())");
        assertVariable("FileNotFoundException", "first(new FileNotFoundException(), () -> { })");
    }

    @Test
    void conditionalExpressions() {
        assertVariable("Action<IOException>", "b ? action(() -> io()) : action(A::io)");
        assertVariable("Action<IOException>", "b ? null : (action(() -> io()))");
        assertVariable("IOException", "b ? caught(() -> new FileReader(\"\")) : caught(() -> io())");
    }

    @Test
    void whatIsNotUsedHasNoTarget() {
        assertThrown("Throwable", "{ throw any(); }");
        CompilationUnit cu = body("run(() -> thrown());");
        assertEquals(
                "RuntimeException",
                simple(cu.findFirst(Expression.class, e -> e.toString().equals("thrown()"))
                        .get()));
    }

    @Test
    void whatTheFunctionalMethodDeclaresOtherwise() {
        assertVariable("Mixed<SQLException>", "mixed(() -> { io(); sql(); })");
        assertVariable("Mixed<RuntimeException>", "mixed(() -> io())");
    }

    @Test
    void references() {
        assertVariable("Action<IOException>", "action(A::io)");
        assertVariable("Action<IOException>", "action(A::new)");
        assertVariable("Mapper<String, String, IOException>", "mapper(\"\", A::read)");
        assertVariable("Mapper<String, FileReader, FileNotFoundException>", "mapper(\"\", FileReader::new)");
        assertVariable("Mapper<String, Integer, RuntimeException>", "mapper(\"\", String::length)");
    }

    @Test
    void theTarget() {
        CompilationUnit cu =
                body("Action<Exception> a = action(() -> io()); Action<IOException> b2 = action(() -> { });"
                        + " run(() -> io()); Exception e = caught(() -> { });");
        assertEquals("Action<Exception>", simple(cu.findAll(LambdaExpr.class).get(0)));
        assertEquals("Action<IOException>", simple(cu.findAll(LambdaExpr.class).get(1)));
        assertEquals("Action<IOException>", simple(cu.findAll(LambdaExpr.class).get(2)));
        assertEquals(
                "Action<RuntimeException>", simple(cu.findAll(LambdaExpr.class).get(3)));
    }

    @Test
    void theBodyChanges() {
        CompilationUnit cu = body("var v = action(() -> { }); v.hashCode();");
        assertEquals("Action<RuntimeException>", simple(variable(cu)));
        cu.findFirst(LambdaExpr.class).get().getBody().asBlockStmt().addStatement("io();");
        assertEquals("Action<IOException>", simple(variable(cu)));
        cu.findFirst(LambdaExpr.class)
                .get()
                .getBody()
                .asBlockStmt()
                .setStatement(0, StaticJavaParser.parseStatement("throw new SQLException();"));
        assertEquals("Action<SQLException>", simple(variable(cu)));
    }

    @Test
    void theExceptionsOfAMethodChange() {
        CompilationUnit cu =
                body("var v = either(() -> io(), () -> { try (var r = new Resource()) { } }); v.hashCode();");
        assertEquals("Exception", simple(variable(cu)));
        method(cu, "io").getThrownExceptions().clear();
        assertEquals("SQLException", simple(variable(cu)));
        method(cu, "close").getThrownExceptions().set(0, StaticJavaParser.parseClassOrInterfaceType("EOFException"));
        assertEquals("EOFException", simple(variable(cu)));
    }

    private static MethodDeclaration method(CompilationUnit cu, String name) {
        return cu.findFirst(MethodDeclaration.class, method -> method.getNameAsString()
                        .equals(name))
                .get();
    }

    @Test
    void theExceptionOfAMethodWithoutSource() {
        ResolvedMethodDeclaration method = new ReflectionTypeSolver()
                .solveType("java.util.Optional").getDeclaredMethods().stream()
                        .filter(m -> m.getName().equals("orElseThrow") && m.getNumberOfParams() == 1)
                        .findFirst()
                        .get();
        assertEquals("X", method.getSpecifiedException(0).describe());
    }
}
