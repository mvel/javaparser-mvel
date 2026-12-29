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
import static org.junit.jupiter.api.Assertions.*;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.type.PrimitiveType;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The types that are cached must be the ones that a fresh resolution would give, whatever happened to the AST. */
class IncrementalResolutionTest {

    private static final JavaParser PARSER =
            new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));

    private static Statement statement(String code) {
        return PARSER.parseStatement(code).getResult().get();
    }

    private static Expression expression(String code) {
        return PARSER.parseExpression(code).getResult().get();
    }

    private static String typeOf(CompilationUnit cu, int probe) {
        return typeOfProbe(probes(cu).get(probe));
    }

    @Test
    void theTypeIsCached() {
        Expression expression = probes(parse("class A { void m() { probe(\"a\".concat(\"b\")); } }"))
                .get(0)
                .getArgument(0);
        assertSame(expression.calculateResolvedType(), expression.calculateResolvedType());
    }

    @Test
    void replacingAnOperand() {
        CompilationUnit cu = parse("class A { void m() { probe((1 + 2) * 3); } }");
        assertEquals("int", typeOf(cu, 0));
        cu.findAll(IntegerLiteralExpr.class).get(0).replace(new LongLiteralExpr("1L"));
        assertEquals("long", typeOf(cu, 0));
    }

    @Test
    void renamingAName() {
        CompilationUnit cu = parse("class A { int x; String y; void m() { probe(x); } }");
        assertEquals("int", typeOf(cu, 0));
        probes(cu).get(0).getArgument(0).asNameExpr().setName("y");
        assertEquals("java.lang.String", typeOf(cu, 0));
        probes(cu).get(0).getArgument(0).asNameExpr().getName().setIdentifier("x");
        assertEquals("int", typeOf(cu, 0));
    }

    @Test
    void changingTheOverloadThatIsSelected() {
        CompilationUnit cu = parse("class A { int f(int i) { return 1; } String f(String s) { return s; }"
                + " void m() { probe(f(1)); } }");
        assertEquals("int", typeOf(cu, 0));
        probes(cu).get(0).getArgument(0).asMethodCallExpr().setArgument(0, new StringLiteralExpr("a"));
        assertEquals("java.lang.String", typeOf(cu, 0));
    }

    @Test
    void changingTheTypeOfALocalVariable() {
        CompilationUnit cu = parse("class A { void m() { int x = 0; probe(x); probe(x + 1); } }");
        assertEquals("int", typeOf(cu, 1));
        cu.findFirst(VariableDeclarator.class).get().setType("long");
        assertEquals("long", typeOf(cu, 0));
        assertEquals("long", typeOf(cu, 1));
    }

    @Test
    void changingTheInitializerOfVar() {
        CompilationUnit cu = parse("class A { void m() { var x = 1; var y = x; { probe(y); } } }");
        assertEquals("int", typeOf(cu, 0));
        cu.findFirst(IntegerLiteralExpr.class).get().replace(new StringLiteralExpr("a"));
        assertEquals("java.lang.String", typeOf(cu, 0));
    }

    @Test
    void addingAndRemovingALocalVariable() {
        CompilationUnit cu = parse("class A { int x; void m() { probe(x); } }");
        assertEquals("int", typeOf(cu, 0));
        BlockStmt body = cu.findFirst(BlockStmt.class).get();
        body.addStatement(0, statement("String x = null;"));
        assertEquals("java.lang.String", typeOf(cu, 0));
        body.getStatement(0).remove();
        assertEquals("int", typeOf(cu, 0));
    }

    @Test
    void changingAPatternVariable() {
        CompilationUnit cu = parse(
                "class A { String s; void m(Object o) {" + " if (!(o instanceof Integer s)) { return; } probe(s); } }");
        assertEquals("java.lang.Integer", typeOf(cu, 0));
        // the pattern variable is not introduced anymore
        cu.findFirst(ReturnStmt.class).get().remove();
        assertEquals("java.lang.String", typeOf(cu, 0));
    }

    @Test
    void changingTheConditionOfALoopThatNeverCompletes() {
        CompilationUnit cu = parse("class A { String s; void m(Object o) {"
                + " if (!(o instanceof Integer s)) { while (true) { } } probe(s); } }");
        assertEquals("java.lang.Integer", typeOf(cu, 0));
        // the statement can now complete normally, hence the pattern variable is not introduced anymore
        cu.findFirst(BooleanLiteralExpr.class).get().setValue(false);
        assertEquals("java.lang.String", typeOf(cu, 0));
    }

    @Test
    void wrappingAnExpression() {
        CompilationUnit cu = parse("class A { void m(int x) { probe(x); } }");
        assertEquals("int", typeOf(cu, 0));
        Expression x = probes(cu).get(0).getArgument(0);
        EnclosedExpr enclosed = new EnclosedExpr();
        x.replace(enclosed);
        enclosed.setInner(x);
        assertEquals("int", typeOf(cu, 0));
        cu.findFirst(MethodDeclaration.class).get().getParameter(0).setType("long");
        assertEquals("long", typeOf(cu, 0));
    }

    /** Java does not allow it, but it must not matter what was resolved before. */
    @Test
    void variableThatIsUsedInItsOwnInitializer() {
        CompilationUnit cu = parse("class A { long g(long a, long b) { return a; } int g(String a, int b) { return b; }"
                + " void m(int p) { var b = g((long) b, p); } }");
        resolveAll(cu);
        cu.findFirst(NameExpr.class, name -> name.getNameAsString().equals("p"))
                .get()
                .replace(new NameExpr("b"));
        assertEquals(resolveAll(cu.clone()), resolveAll(cu));
    }

    @Test
    void changingAField() {
        CompilationUnit cu = parse("class A { int x; void m() { probe(x); } }");
        assertEquals("int", typeOf(cu, 0));
        cu.findFirst(VariableDeclarator.class).get().setType("double");
        assertEquals("double", typeOf(cu, 0));
        cu.getClassByName("A").get().getMembers().remove(0);
        cu.getClassByName("A").get().addField("char", "x", Modifier.Keyword.PRIVATE);
        assertEquals("char", typeOf(cu, 0));
    }

    @Test
    void changingTheReturnTypeOfAMethod() {
        CompilationUnit cu = parse("class A { int f() { return 1; } void m() { probe(f()); probe(f() + 1); } }");
        assertEquals("int", typeOf(cu, 1));
        cu.findFirst(MethodDeclaration.class).get().setType("long");
        assertEquals("long", typeOf(cu, 0));
        assertEquals("long", typeOf(cu, 1));
    }

    @Test
    void changingASuperclassAndAnImport() {
        CompilationUnit cu =
                parse("import java.util.List; class B { int x; } class C { long x; } class A extends B { List l;"
                        + " void m() { probe(x); probe(l); } }");
        assertEquals("int", typeOf(cu, 0));
        assertEquals("java.util.List", typeOf(cu, 1));
        ClassOrInterfaceDeclaration a = cu.getClassByName("A").get();
        a.setExtendedType(0, StaticJavaParser.parseClassOrInterfaceType("C"));
        assertEquals("long", typeOf(cu, 0));
        cu.getImport(0).setName("java.awt.List");
        assertEquals("java.awt.List", typeOf(cu, 1));
    }

    @Test
    void changingAMemberOfALocalClass() {
        CompilationUnit cu = parse("class A { void m() { class L { int f() { return 1; } } probe(new L().f()); } }");
        assertEquals("int", typeOf(cu, 0));
        cu.findAll(MethodDeclaration.class).get(1).setType("String");
        assertEquals("java.lang.String", typeOf(cu, 0));
    }

    @Test
    void movingASubtree() {
        CompilationUnit cu = parse("class A { void m(int x) { probe(x); } void n(String x) { probe(1); } }");
        assertEquals("int", typeOf(cu, 0));
        Expression x = probes(cu).get(0).getArgument(0);
        x.remove();
        probes(cu).get(1).setArgument(0, x);
        assertEquals("java.lang.String", typeOf(cu, 1));
    }

    @Test
    void aCloneDoesNotKeepTheTypeOfTheOriginal() {
        CompilationUnit cu = parse("class A { void m(int x) { probe(x); } void n(String x) { probe(1); } }");
        assertEquals("int", typeOf(cu, 0));
        probes(cu).get(1).setArgument(0, probes(cu).get(0).getArgument(0).clone());
        assertEquals("java.lang.String", typeOf(cu, 1));
    }

    @Test
    void theTypeOfADetachedNodeIsStillAvailable() {
        CompilationUnit cu = parse("class A { void m(int x) { probe(x); } }");
        Expression x = probes(cu).get(0).getArgument(0);
        assertEquals("int", x.calculateResolvedType().describe());
        x.replace(new NullLiteralExpr());
        assertEquals("int", JavaParserFacade.get(typeSolverOf(cu)).getType(x).describe());
    }

    private static TypeSolver typeSolverOf(CompilationUnit cu) {
        // the facade that resolved the types of the compilation unit
        return ((JavaSymbolSolver) cu.getData(Node.SYMBOL_RESOLVER_KEY)).getTypeSolver();
    }

    @Test
    void theCacheIsNotSharedAmongTypeSolvers() {
        CompilationUnit cu = parse("class A { Foo f; void m() { probe(f); } }");
        NameExpr f = probes(cu).get(0).getArgument(0).asNameExpr();
        CombinedTypeSolver first = solverWith("class Foo { int a; }");
        CombinedTypeSolver second = solverWith("class Foo { int b; }");
        assertNotNull(JavaParserFacade.get(first)
                .getType(f)
                .asReferenceType()
                .getFieldType("a")
                .orElse(null));
        assertNotNull(JavaParserFacade.get(second)
                .getType(f)
                .asReferenceType()
                .getFieldType("b")
                .orElse(null));
        assertNotNull(JavaParserFacade.get(first)
                .getType(f)
                .asReferenceType()
                .getFieldType("a")
                .orElse(null));
    }

    private static CombinedTypeSolver solverWith(String type) {
        CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver());
        com.github.javaparser.symbolsolver.resolution.typesolvers.MemoryTypeSolver memory =
                new com.github.javaparser.symbolsolver.resolution.typesolvers.MemoryTypeSolver();
        solver.add(memory);
        CompilationUnit cu = StaticJavaParser.parse(type);
        memory.addDeclaration(
                "Foo",
                JavaParserFacade.get(solver).getTypeDeclaration(cu.getType(0).asClassOrInterfaceDeclaration()));
        return solver;
    }

    @Test
    void editingATypeUsedByAnotherCompilationUnit() {
        CompilationUnit other = StaticJavaParser.parse("class Foo { int a; }");
        CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver());
        com.github.javaparser.symbolsolver.resolution.typesolvers.MemoryTypeSolver memory =
                new com.github.javaparser.symbolsolver.resolution.typesolvers.MemoryTypeSolver();
        solver.add(memory);
        memory.addDeclaration(
                "Foo",
                JavaParserFacade.get(solver).getTypeDeclaration(other.getType(0).asClassOrInterfaceDeclaration()));
        CompilationUnit cu = StaticJavaParser.parse("class A { Foo f; int m() { return f.a; } }");
        Expression a = cu.findFirst(FieldAccessExpr.class).get();
        assertEquals("int", JavaParserFacade.get(solver).getType(a).describe());
        other.findFirst(VariableDeclarator.class).get().setType("long");
        assertEquals("long", JavaParserFacade.get(solver).getType(a).describe());
    }

    @Test
    void editsOutsideOfAnExpressionKeepItsType() {
        CompilationUnit cu = parse("class A { int x; void m() { probe(x + 1); foo(1, 2); } void n() { probe(x); } }");
        Expression first = probes(cu).get(0).getArgument(0);
        Expression second = probes(cu).get(1).getArgument(0);
        Object type = first.calculateResolvedType();
        second.calculateResolvedType();
        JavaParserFacade facade = JavaParserFacade.get(typeSolverOf(cu));
        // an unrelated expression of the same method, and the body of another method
        cu.findFirst(IntegerLiteralExpr.class, i -> i.getValue().equals("2"))
                .get()
                .setValue("3");
        cu.findAll(MethodDeclaration.class).get(1).getBody().get().addStatement("String x = null;");
        assertTrue(facade.isTypeCached(first));
        assertSame(type, first.calculateResolvedType());
        // a member with another name
        cu.getType(0).addField("int", "y");
        assertTrue(facade.isTypeCached(first));
        // the declaration of a type can change everything
        cu.getType(0).asClassOrInterfaceDeclaration().addExtendedType("Thread");
        assertFalse(facade.isTypeCached(first));
        assertEquals("int", first.calculateResolvedType().describe());
    }

    @Test
    void changingASourceFile(@TempDir Path dir) throws IOException {
        Path foo = dir.resolve("Foo.java");
        Files.write(foo, "class Foo { int a; }".getBytes());
        JavaParserTypeSolver sources = new JavaParserTypeSolver(dir);
        CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver(), sources);
        JavaParserFacade facade = JavaParserFacade.get(solver);
        CompilationUnit cu = StaticJavaParser.parse("class A { Foo f; Bar b; void m() { probe(f.a); probe(b.a); } }");
        assertEquals("int", facade.getType(probes(cu).get(0).getArgument(0)).describe());
        assertFalse(solver.tryToSolveType("Bar").isSolved());

        Files.write(foo, "class Foo { long a; }".getBytes());
        Path bar = dir.resolve("Bar.java");
        Files.write(bar, "class Bar { char a; }".getBytes());
        sources.invalidate(foo);
        sources.invalidate(bar);
        assertEquals("long", facade.getType(probes(cu).get(0).getArgument(0)).describe());
        assertEquals("char", facade.getType(probes(cu).get(1).getArgument(0)).describe());

        Files.delete(bar);
        sources.invalidate(bar);
        assertFalse(solver.tryToSolveType("Bar").isSolved());
    }

    @Test
    void addingATypeSolver() {
        CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver());
        CompilationUnit cu = StaticJavaParser.parse("import java.util.*; class A { void m(List x) { probe(x); } }");
        Expression x = probes(cu).get(0).getArgument(0);
        JavaParserFacade.get(solver).getType(x);
        solver.add(new ReflectionTypeSolver(false));
        assertFalse(JavaParserFacade.get(solver).isTypeCached(x));
    }

    @Test
    void theTypeSolversAreNotLeaked() throws InterruptedException {
        List<WeakReference<TypeSolver>> solvers = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            TypeSolver solver = new ReflectionTypeSolver();
            CompilationUnit cu = StaticJavaParser.parse(
                    "import java.util.*; class A { List<String> l; Object o = l.stream().map(s -> s.length()).findFirst(); }");
            JavaParserFacade.get(solver)
                    .getType(cu.findFirst(MethodCallExpr.class).get());
            solvers.add(new WeakReference<>(solver));
        }
        for (int i = 0; i < 50; i++) {
            System.gc();
            Thread.sleep(20);
            if (solvers.stream().allMatch(ref -> ref.get() == null)) {
                return;
            }
        }
        fail(solvers.stream().filter(ref -> ref.get() != null).count() + " type solvers are leaked");
    }

    // ---- rewriting the AST while it is being visited, as a transpiler does

    @Test
    void replacingAnInitializerKeepsTheTypesThatPrecedeIt() {
        CompilationUnit cu = parse("class A { void m() { probe(1); var x = 1; probe(x); var y = x + 1; probe(y); } }");
        Expression before = probes(cu).get(1).getArgument(0);
        ResolvedType type = before.calculateResolvedType();
        assertEquals("int", typeOf(cu, 2));
        cu.findAll(BinaryExpr.class).get(0).replace(expression("\"a\""));
        assertEquals("java.lang.String", typeOf(cu, 2));
        assertSame(type, before.calculateResolvedType());
    }

    @Test
    void replacingAnOperatorKeepsTheTypesOfItsOperands() {
        CompilationUnit cu = parse("class A { Object f(Object a, Object b) { return a; }"
                + " void m(String s) { var y = s.trim() + (s + 1); probe(y); } }");
        BinaryExpr operator = cu.findFirst(BinaryExpr.class).get();
        Expression left = operator.getLeft();
        Expression right = operator.getRight();
        ResolvedType leftType = left.calculateResolvedType();
        ResolvedType rightType = right.calculateResolvedType();
        assertEquals("java.lang.String", typeOf(cu, 0));
        MethodCallExpr call = new MethodCallExpr("f");
        operator.replace(call);
        call.addArgument(left);
        call.addArgument(right);
        assertEquals("java.lang.Object", typeOf(cu, 0));
        assertSame(leftType, left.calculateResolvedType());
        assertSame(rightType, right.calculateResolvedType());
    }

    @Test
    void aVariableIsVisibleInItsInitializer() {
        CompilationUnit cu = parse("class A { void m() { int x = (x = 1) + x; } }");
        Expression name = cu.findFirst(BinaryExpr.class).get().getRight();
        assertEquals("int", name.calculateResolvedType().describe());
        VariableDeclarator variable = cu.findFirst(VariableDeclarator.class).get();
        variable.setType("long");
        assertEquals("long", name.calculateResolvedType().describe());
        variable.getName().setIdentifier("y");
        assertThrows(RuntimeException.class, name::calculateResolvedType);
        variable.setName("x");
        assertEquals("long", name.calculateResolvedType().describe());
    }

    @Test
    void movingAnOperandInsideOfAConditionWithAPattern() {
        CompilationUnit cu = parse("class A { int s; boolean f(Object o) { return true; }"
                + " void m(Object o) { probe(o instanceof String s && f(s) || f(1)); } }");
        MethodCallExpr first = cu.findFirst(
                        MethodCallExpr.class, c -> c.toString().equals("f(s)"))
                .get();
        MethodCallExpr last = cu.findFirst(
                        MethodCallExpr.class, c -> c.toString().equals("f(1)"))
                .get();
        Expression name = first.getArgument(0);
        assertEquals("java.lang.String", name.calculateResolvedType().describe());
        first.setArgument(0, new NullLiteralExpr());
        last.setArgument(0, name);
        assertEquals("int", name.calculateResolvedType().describe());
    }

    private static final String TWO_SCOPES = "class A { int f(int i) { return i; } String f(String s) { return s; }"
            + " void m(int x) { probe(f(x + 1)); } void n(String x) { probe(f(x)); } }";

    @Test
    void movingAnOperandTwice() {
        CompilationUnit cu = parse(TWO_SCOPES);
        Expression x = cu.findFirst(BinaryExpr.class).get().getLeft();
        assertEquals("int", x.calculateResolvedType().describe());
        assertEquals("java.lang.String", typeOf(cu, 1));
        // the second move starts and ends in the same statement, but x was not resolved there
        MethodCallExpr target = probes(cu).get(1).getArgument(0).asMethodCallExpr();
        x.replace(new NullLiteralExpr());
        target.setArgument(0, x);
        target.setArgument(0, new NullLiteralExpr());
        target.setArgument(0, x);
        assertEquals("java.lang.String", x.calculateResolvedType().describe());
    }

    @Test
    void movingAPartOfAnExpressionThatWasMoved() {
        CompilationUnit cu = parse(TWO_SCOPES);
        BinaryExpr sum = cu.findFirst(BinaryExpr.class).get();
        Expression x = sum.getLeft();
        assertEquals("int", x.calculateResolvedType().describe());
        assertEquals("java.lang.String", typeOf(cu, 1));
        MethodCallExpr target = probes(cu).get(1).getArgument(0).asMethodCallExpr();
        sum.replace(new NullLiteralExpr());
        target.setArgument(0, sum);
        x.replace(new NullLiteralExpr());
        target.setArgument(0, x);
        assertEquals("java.lang.String", x.calculateResolvedType().describe());
    }

    @Test
    void changingAnExpressionWhileItIsDetached() {
        CompilationUnit cu = parse(TWO_SCOPES);
        MethodCallExpr call = probes(cu).get(0).getArgument(0).asMethodCallExpr();
        // the call itself is not resolved, only its argument is
        assertEquals("int", call.getArgument(0).calculateResolvedType().describe());
        assertEquals("java.lang.String", typeOf(cu, 1));
        Expression x = probes(cu).get(1).getArgument(0).asMethodCallExpr().getArgument(0);
        NullLiteralExpr placeholder = new NullLiteralExpr();
        call.replace(placeholder);
        x.replace(new NullLiteralExpr());
        call.setArgument(0, x);
        // the changes are examined now
        cu.findFirst(NullLiteralExpr.class).get().calculateResolvedType();
        placeholder.replace(call);
        assertEquals("int", x.calculateResolvedType().describe());
    }

    @Test
    void replacingAPatternAffectsTheOtherOperands() {
        CompilationUnit cu = parse("class A { int s; boolean f(Object o) { return true; }"
                + " void m(Object o) { probe(o instanceof String s && f(s)); } }");
        Expression name = cu.findFirst(MethodCallExpr.class, c -> c.toString().equals("f(s)"))
                .get()
                .getArgument(0);
        assertEquals("java.lang.String", name.calculateResolvedType().describe());
        BinaryExpr and = cu.findFirst(BinaryExpr.class).get();
        Expression pattern = and.getLeft();
        and.setLeft(new BooleanLiteralExpr(true));
        assertEquals("int", name.calculateResolvedType().describe());
        and.setLeft(pattern);
        assertEquals("java.lang.String", name.calculateResolvedType().describe());
    }

    /** It is not valid, and its types do not depend on the expression that is resolved first. */
    @Test
    void aVarThatUsesItselfHasNoType() {
        String code = "import java.util.*; class A { void m() { var z = new ArrayList<>(z.of()); z.get(0); } }";
        for (String first : new String[] {"z", "z.of()", "new ArrayList<>(z.of())", "z.get(0)"}) {
            CompilationUnit cu = parse(code);
            for (Expression expression :
                    cu.findAll(Expression.class, e -> e.toString().equals(first))) {
                try {
                    expression.calculateResolvedType();
                } catch (RuntimeException e) {
                    // It cannot be resolved
                }
            }
            assertEquals(resolveAll(parse(code)), resolveAll(cu), first);
        }
        // A member with the same name is not the variable
        CompilationUnit cu =
                parse("class A { void m() { var z = new Object() { int z; int f() { return z; } }; probe(z); }"
                        + " void probe(Object o) {} }");
        assertEquals(
                "int", cu.findAll(NameExpr.class).get(0).calculateResolvedType().describe());
        cu.findAll(NameExpr.class).get(1).calculateResolvedType();
    }

    // ---- random edits

    private static final String CODE = "import java.util.*; import java.util.function.*;"
            + " class B { protected long x; String s() { return null; } }"
            + " class A extends B { String y; int z; List<String> l;"
            + " int f(int i) { return i; } String f(String s) { return s; } long f(long s) { return s; }"
            + " int g(int a, int b) { return a; } long g(long a, long b) { return a; } String g(String a, Object b) { return a; }"
            + " Object m(Object o, int p) { int a = 1; var b = a + p; String c = \"c\"; probe(a + b); probe(f(b));"
            + "   if (!(o instanceof String y)) { return x; } probe(y); probe(c + x); for (int i = 0; i < z; i++) { probe(i); }"
            + "   for (var q : l) { probe(q.length()); } { long a2 = x; probe(a2); } probe(f(a) > 0 ? a : x);"
            + "   probe(l.stream().map(e -> e.length() + x).findFirst()); Supplier<String> u = () -> { return c; };"
            + "   class L { int g() { return a; } } probe(new L().g()); switch (z) { case 1: probe(z); } return y; }"
            + " void n(long y) { probe(y); probe(x); probe(z); var w = f(z); probe(w); probe(s()); }"
            + " <T> List<T> h(T t) { return null; } <T> T k(T t) { return t; } <T> void p(List<T> l, T t) {}"
            + " List<Object> o = h(z); List<Object> r(int a) { List<Object> t = k(h(a)); p(t, h(x)); p(h(a), y);"
            + "   Supplier<List<Object>> u = () -> h(a); t = z > 0 ? h(y) : k(h(x)); return h(a); }"
            + " static class N<P, Q> { N(P p, Function<? super P, ? extends Q> f) {} N(Supplier<Q> s) {} Q q() { return null; } }"
            + " N<Object, Object> n = new N<>(z, e -> h(e)); void v(int a) { var c = new N<>(a, e -> f(e)); probe(c.q());"
            + "   N<Integer, Object> d = new N<>(() -> h(x)); probe(new N<>(new N<>(() -> y), e -> e.q())); }"
            + " <P, Q> Function<P, Q> w(Function<P, Q> f) { return f; }"
            + " <P, Q, R> Function<P, R> t(Function<P, Q> f, Function<Q, R> g) { return null; }"
            + " Function<Integer, Object> i = w(e -> h(e)); Function<String, Object> j(int a) {"
            + "   Function<Integer, Object> d = t((var e) -> f(e), e -> h(e)); probe(t((String e) -> f(a), e -> f(e)));"
            + "   Comparator<List<Integer>> q = Comparator.comparing(e -> e.size() + z); return w(e -> k(f(e))); }"
            + " <P, M extends Map<P, List<P>>> M g(P p, Supplier<M> s) { return null; } void e(boolean b) {"
            + "   var m = g(z, () -> new TreeMap<>()); probe(m); m = g(f(z), TreeMap::new); probe(k(g(y, () -> k(new HashMap<>()))));"
            + "   Map<Integer, List<Integer>> r = g(z, () -> b ? new TreeMap<>() : new TreeMap<>()); probe(r); }"
            + " interface D<X extends Exception> { void go() throws X; } <X extends Exception> D<X> u(D<X> d) { return d; }"
            + " long q(int i) throws java.io.IOException { return i; } int q(String s) throws InterruptedException { return 1; }"
            + " void d(int a) { var c = u(() -> q(a)); probe(c); probe(u(() -> { try { q(y); } finally { q(z); } }));"
            + "   var i = u(() -> { try { q(a); q(y); } catch (java.io.IOException e) { } }); probe(i); } }";

    private static final String[] EXPRESSIONS = {
        "new ArrayList<>()",
        "new ArrayList<>(List.of())",
        "new ArrayList<>(List.of(x))",
        "new N<>(() -> x)",
        "new N<>(x, e -> e)",
        "new N<>(a, e -> new N<>(e, i -> h(i)))",
        "w(e -> h(e))",
        "t((Integer e) -> f(e), e -> h(e))",
        "t((var e) -> e, e -> f(e))",
        "new TreeMap<>()",
        "g(x, () -> new TreeMap<>())",
        "g(x, () -> new TreeMap<>((d, e) -> h(d)))",
        "g(a, HashMap::new)",
        "w((List<String> e) -> new ArrayList<>(e))",
        "u(() -> q(x))",
        "u(b ? () -> q(x) : () -> { })",
        "w(b ? e -> new ArrayList<>(e) : e -> null)",
        "u(switch (1) { case 1 -> () -> q(x); default -> { yield () -> { }; } })",
        "u(() -> { q(a); throw new Exception(); })",
        "q(y)",
        "1",
        "2L",
        "\"s\"",
        "x",
        "y",
        "z",
        "a",
        "b",
        "c",
        "f(x)",
        "f(y)",
        "f(1)",
        "(a)",
        "x + 1",
        "o",
        "null",
        "'c'",
        "o instanceof Integer y ? y : null",
        "h(a)",
        "k(h(z))"
    };
    private static final String[] STATEMENTS = {
        "int x = 0;",
        "String a = null;",
        "var z = 1;",
        "List<Object> z = new ArrayList<>(List.of(x));",
        "{ var z = new ArrayList<>(List.of()); probe(z.get(0)); }",
        "{ var z = new N<>(a, e -> f(e)); probe(z.q()); }",
        "N<String, Object> z = new N<>(x, e -> { return h(e); });",
        "{ Function<String, Object> z = w((var e) -> f(e)); probe(z); }",
        "Function<Integer, Object> z = t(e -> x, e -> h(e));",
        "{ var z = g(y, () -> { return new TreeMap<>(); }); probe(z.get(y)); }",
        "{ var z = u(() -> { if (b) { q(a); } }); probe(z); }",
        "throw new java.io.FileNotFoundException();",
        "try { q(z); } catch (Exception a) { throw a; }",
        "probe(x);",
        "probe(a + z);",
        "return null;",
        "{ long y = 1; probe(y); }",
        "if (o instanceof Integer x) { probe(x); } else { return null; }"
    };

    private static final int SEEDS = Integer.getInteger("randomEditSeeds", 100);
    // To split many seeds among several processes
    private static final int FIRST_SEED = Integer.getInteger("randomEditFirstSeed", 0);

    /** The oracle: whatever the edits, the cached types are the ones of a copy of the AST, that has no cached type. */
    @Test
    void randomEditsGiveTheSameTypesAsAFreshResolution() {
        for (int seed = FIRST_SEED; seed < FIRST_SEED + SEEDS; seed++) {
            Random random = new Random(seed);
            CompilationUnit cu = parse(CODE);
            resolveAll(cu);
            StringBuilder history = new StringBuilder();
            for (int step = 0; step < 12; step++) {
                // the changes are examined together at the next resolution, whatever their number and their interaction
                for (int edits = 1 + random.nextInt(4); edits > 0; edits--) {
                    history.append(edit(cu, random)).append('\n');
                }
                // not everything is resolved after each edit, so that entries of different ages coexist
                if (random.nextInt(3) == 0) {
                    probes(cu).forEach(Probes::typeOfProbe);
                }
                List<String> expected = resolveAll(cu.clone());
                assertEquals(expected, resolveAll(cu), "seed " + seed + " after\n" + history + cu);
            }
        }
    }

    private static List<String> resolveAll(CompilationUnit cu) {
        List<String> types = new ArrayList<>();
        for (Expression expression : cu.findAll(Expression.class)) {
            String type;
            try {
                type = expression.calculateResolvedType().describe();
            } catch (RuntimeException e) {
                type = e.getClass().getSimpleName();
            }
            // the position is described by the ancestors
            StringBuilder position = new StringBuilder();
            for (Node node = expression;
                    !(node instanceof MethodDeclaration) && node != null;
                    node = node.getParentNode().orElse(null)) {
                position.append(" in ").append(node);
            }
            types.add(expression + " -> " + type.replaceAll("Anonymous-[-0-9a-f]+", "Anonymous") + position);
        }
        // a node that was replaced is not in the same position among the children as a node that was parsed
        Collections.sort(types);
        return types;
    }

    private static <T> T any(List<T> list, Random random) {
        return list.get(random.nextInt(list.size()));
    }

    private static String edit(CompilationUnit cu, Random random) {
        List<MethodDeclaration> methods = cu.getClassByName("A").get().getMethods();
        switch (random.nextInt(14)) {
            case 10:
            case 11: {
                // what a transpiler does: the operands are moved to the call that replaces the operator
                List<BinaryExpr> binaries = cu.findAll(BinaryExpr.class);
                if (binaries.isEmpty()) {
                    return "nothing";
                }
                BinaryExpr old = any(binaries, random);
                String description = "replace the operator of " + old;
                boolean isAttachedFirst = random.nextBoolean();
                MethodCallExpr call = new MethodCallExpr("g");
                if (isAttachedFirst) {
                    old.replace(call);
                }
                call.addArgument(
                        random.nextBoolean() ? new CastExpr(PrimitiveType.longType(), old.getLeft()) : old.getLeft());
                if (random.nextInt(4) == 0) {
                    probes(cu).forEach(Probes::typeOfProbe);
                }
                call.addArgument(old.getRight());
                if (!isAttachedFirst) {
                    // the operator is still in place, without its operands
                    old.replace(call);
                }
                return description;
            }
            case 12: {
                List<Expression> all = cu.findAll(
                        Expression.class,
                        e -> !e.isVariableDeclarationExpr()
                                && !e.isPatternExpr()
                                && !(e.getParentNode().orElse(null) instanceof AssignExpr)
                                && !(e.getParentNode().orElse(null) instanceof UnaryExpr)
                                && !(e.getParentNode().orElse(null) instanceof ExpressionStmt));
                Expression first = any(all, random);
                Expression second = any(all, random);
                if (first == second || first.isAncestorOf(second) || second.isAncestorOf(first)) {
                    return "nothing";
                }
                String description = "swap " + first + " and " + second;
                NullLiteralExpr placeholder = new NullLiteralExpr();
                if (!first.replace(placeholder)) {
                    return "nothing";
                }
                if (random.nextInt(4) == 0) {
                    probes(cu).forEach(Probes::typeOfProbe);
                }
                second.replace(first);
                placeholder.replace(second);
                return description;
            }
            case 13: {
                Expression old = any(cu.findAll(NameExpr.class), random);
                Expression wrapper = new BinaryExpr(new NameExpr("x"), new NameExpr("y"), BinaryExpr.Operator.PLUS);
                String description = "wrap " + old;
                if (old.getParentNode().get() instanceof AssignExpr
                        || old.getParentNode().get() instanceof UnaryExpr
                        || !old.replace(wrapper)) {
                    return "nothing";
                }
                ((BinaryExpr) wrapper).setRight(old);
                return description;
            }
            case 0:
            case 1:
            case 2: {
                Expression old = any(
                        cu.findAll(
                                Expression.class,
                                e -> !e.isVariableDeclarationExpr()
                                        && !e.isPatternExpr()
                                        && !(e.getParentNode().orElse(null) instanceof AssignExpr)
                                        && !(e.isUnaryExpr())
                                        && !e.getParentNode()
                                                .filter(p -> p instanceof UnaryExpr)
                                                .isPresent()),
                        random);
                Expression replacement = expression(EXPRESSIONS[random.nextInt(EXPRESSIONS.length)]);
                String description = "replace " + old + " with " + replacement;
                Statement statement = old.findAncestor(Statement.class).orElse(null);
                boolean valid = !(statement != null
                        && statement.isExpressionStmt()
                        && statement.asExpressionStmt().getExpression() == old);
                return valid && old.replace(replacement) ? description : "nothing";
            }
            case 3: {
                BlockStmt block = any(cu.findAll(BlockStmt.class), random);
                String statement = STATEMENTS[random.nextInt(STATEMENTS.length)];
                int index = random.nextInt(block.getStatements().size() + 1);
                block.addStatement(index, statement(statement));
                return "insert " + statement + " at " + index;
            }
            case 4: {
                Statement statement = any(cu.findAll(Statement.class), random);
                String description = "remove " + statement;
                return statement
                                        .getParentNode()
                                        .filter(p -> p instanceof BlockStmt)
                                        .isPresent()
                                && statement.remove()
                        ? description
                        : "nothing";
            }
            case 5: {
                VariableDeclarator variable = any(cu.findAll(VariableDeclarator.class), random);
                String type = new String[] {"int", "String", "long", "Integer", "List<Object>", "List<Integer>"}
                        [random.nextInt(6)];
                variable.setType(type);
                return "set the type of " + variable.getNameAsString() + " to " + type;
            }
            case 6: {
                List<NameExpr> names = cu.findAll(NameExpr.class);
                NameExpr name = any(names, random);
                String newName = new String[] {"x", "y", "z", "a"}[random.nextInt(4)];
                String description = "rename " + name + " to " + newName;
                name.getName().setIdentifier(newName);
                return description;
            }
            case 7: {
                // move or clone an expression
                Expression source = any(cu.findAll(NameExpr.class), random);
                MethodCallExpr target = any(probes(cu), random);
                if (target.getArgument(0) == source
                        || target.findAncestor(MethodCallExpr.class).isPresent()) {
                    return "nothing";
                }
                if (random.nextBoolean()) {
                    String description = "copy " + source + " to " + target;
                    target.setArgument(0, source.clone());
                    return description;
                }
                // the very same node, that has a cached type
                String description = "move " + source + " to " + target;
                if (!source.replace(new NullLiteralExpr())) {
                    return "nothing";
                }
                target.setArgument(0, new EnclosedExpr(source));
                return description;
            }
            case 8: {
                Statement statement = any(cu.findAll(Statement.class), random);
                BlockStmt target = any(cu.findAll(BlockStmt.class), random);
                boolean valid = statement
                                .getParentNode()
                                .filter(p -> p instanceof BlockStmt)
                                .isPresent()
                        && statement != target
                        && !statement.isAncestorOf(target);
                if (!valid || !statement.remove()) {
                    return "nothing";
                }
                int index = random.nextInt(target.getStatements().size() + 1);
                target.addStatement(index, statement);
                return "move " + statement + " to " + index;
            }
            default: {
                MethodDeclaration method = any(methods, random);
                if (random.nextBoolean()) {
                    String type = random.nextBoolean() ? "String" : "int";
                    method.setType(type);
                    return "return type of " + method.getSignature() + " to " + type;
                }
                cu.getClassByName("B").get().getFields().get(0).getVariable(0).setType("Integer");
                return "type of B.x";
            }
        }
    }
}
