/*
 * Copyright (C) 2007-2010 Júlio Vilmar Gesser.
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
package com.github.javaparser.symbolsolver.resolution;

import static com.github.javaparser.StaticJavaParser.parseClassOrInterfaceType;
import static org.junit.jupiter.api.Assertions.*;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.type.ReferenceType;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.MemoryTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** A change of a member, or of an import, discards the types that depend on it and keeps the other ones. */
class DeclarationChangesTest {

    /** Two compilation units resolved by the same solver, that depend on each other. */
    private static final class Project {
        private final List<CompilationUnit> units = new ArrayList<>();
        private final CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver());

        private Project(CompilationUnit... parsed) {
            MemoryTypeSolver memory = new MemoryTypeSolver();
            solver.add(memory);
            for (CompilationUnit cu : parsed) {
                units.add(cu);
                for (TypeDeclaration<?> type : cu.getTypes()) {
                    memory.addDeclaration(
                            type.getNameAsString(), JavaParserFacade.get(solver).getTypeDeclaration(type));
                }
            }
        }

        private Project copy() {
            return new Project(units.stream().map(CompilationUnit::clone).toArray(CompilationUnit[]::new));
        }

        private JavaParserFacade facade() {
            return JavaParserFacade.get(solver);
        }

        private Expression probe(int index) {
            List<Expression> probes = new ArrayList<>();
            units.forEach(cu -> cu.findAll(com.github.javaparser.ast.expr.MethodCallExpr.class).stream()
                    .filter(call -> call.getNameAsString().equals("probe"))
                    .forEach(call -> probes.add(call.getArgument(0))));
            return probes.get(index);
        }

        private String type(int index) {
            return facade().getType(probe(index)).describe();
        }

        private boolean isCached(int index) {
            return facade().isTypeCached(probe(index));
        }

        /** It is not valid code: which one of the duplicates is selected is arbitrary, even without any cache. */
        private boolean hasDuplicates() {
            for (CompilationUnit cu : units) {
                for (TypeDeclaration<?> type : cu.findAll(TypeDeclaration.class)) {
                    List<String> names = new ArrayList<>();
                    type.getMethods().forEach(m -> names.add(m.getSignature().asString()));
                    type.getFields()
                            .forEach(f -> names.add("field " + f.getVariable(0).getName()));
                    type.getMembers().stream()
                            .filter(BodyDeclaration::isTypeDeclaration)
                            .forEach(t ->
                                    names.add("type " + t.asTypeDeclaration().getName()));
                    if (new HashSet<>(names).size() < names.size()) {
                        return true;
                    }
                }
            }
            return false;
        }

        private List<String> types() {
            List<String> types = new ArrayList<>();
            for (CompilationUnit cu : units) {
                for (Expression expression : cu.findAll(Expression.class)) {
                    String type;
                    try {
                        type = facade().getType(expression).describe();
                    } catch (RuntimeException e) {
                        type = e.getClass().getSimpleName();
                    } catch (StackOverflowError e) {
                        type = "StackOverflowError";
                    }
                    types.add(expression + " in "
                            + expression.getParentNode().map(Node::toString).orElse("") + " -> "
                            + type.replaceAll("Anonymous-[-0-9a-f]+", "Anonymous"));
                }
            }
            Collections.sort(types);
            return types;
        }
    }

    private static final JavaParser PARSER =
            new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17));

    private static CompilationUnit parse(String code) {
        return PARSER.parse(code).getResult().get();
    }

    private static BodyDeclaration<?> member(String code) {
        return PARSER.parseBodyDeclaration(code).getResult().get();
    }

    private static final String A = "class A { int x; int y; void probe(Object o) { }"
            + " void m() { probe(x); } void n() { probe(y); } int f(Object o) { return 1; } void o() { probe(f(null)); } }";

    @Test
    void changingAFieldKeepsWhatDoesNotMentionIt() {
        Project project = new Project(parse(A));
        project.types();
        project.units.get(0).getType(0).getFields().get(0).getVariable(0).setType("long");
        assertTrue(project.isCached(1));
        assertTrue(project.isCached(2));
        assertFalse(project.isCached(0));
        assertEquals("long", project.type(0));
    }

    @Test
    void addingAnOverloadKeepsWhatDoesNotMentionIt() {
        Project project = new Project(parse(A));
        project.types();
        project.units.get(0).getType(0).addMember(member("String f(String s) { return s; }"));
        assertTrue(project.isCached(0));
        assertTrue(project.isCached(1));
        assertFalse(project.isCached(2));
        assertEquals("java.lang.String", project.type(2));
    }

    @Test
    void renamingAMemberAffectsTheOldNameAndTheNewOne() {
        Project project =
                new Project(parse("class B { long x; String z; }"), parse(A.replace("class A", "class A extends B")));
        project.types();
        project.units.get(1).getType(0).getFields().get(0).getVariable(0).setName("z");
        assertEquals("long", project.type(0));
        assertTrue(project.isCached(1));
        project.units.get(1).getType(0).getFields().get(1).remove();
        assertTrue(project.isCached(0));
        assertFalse(project.isCached(1));
        assertThrows(RuntimeException.class, () -> project.type(1));
    }

    @Test
    void anImportAffectsTheSignaturesThatMentionIt() {
        Project project = new Project(
                parse("import java.util.List; class B { List x; int y; static void w(List l) { probe(l); } }"),
                parse("class C { B b; void m() { probe(b.x); } void n() { probe(b.y); } void probe(Object o) { } }"));
        project.types();
        assertEquals("java.util.List", project.type(1));
        ImportDeclaration list = project.units.get(0).getImport(0);
        list.setName("java.awt.List");
        // the field is not mentioned by the import, and the other compilation unit does not mention the type
        assertEquals("java.awt.List", project.type(1));
        assertEquals("java.awt.List", project.type(0));
        assertTrue(project.isCached(2));
        project.units.get(0).addImport("java.util.Map");
        assertTrue(project.isCached(0));
        assertTrue(project.isCached(1));
        assertTrue(project.isCached(2));
    }

    @Test
    void aLambdaDependsOnAMethodThatItDoesNotMention() {
        Project project = new Project(
                parse("interface F { void call(int i); }"),
                parse("class C { void g(F f) { } int k; void m() { g(p -> probe(p)); } void n() { probe(k); }"
                        + " void probe(Object o) { } }"));
        project.types();
        assertTrue(project.type(0).endsWith("int"), project.type(0));
        project.units
                .get(0)
                .findFirst(MethodDeclaration.class)
                .get()
                .getParameter(0)
                .setType("String");
        assertTrue(project.type(0).endsWith("String"), project.type(0));
        assertTrue(project.isCached(1));
    }

    @Test
    void aBodyDependsOnItsOwnSignature() {
        Project project = new Project(
                parse(
                        "class C { java.util.function.Function<String, Integer> f = a -> { probe(a); return 1; };"
                                + " <T extends Number> void m(T t) { var v = t; probe(v); } int probe(Object o) { return 1; } }"));
        project.types();
        TypeDeclaration<?> c = project.units.get(0).getType(0);
        c.getFields().get(0).getVariable(0).setType("java.util.function.Function<Long, Integer>");
        c.getMethods().get(0).getParameter(0).setType("int");
        assertTrue(project.type(0).contains("Long"), project.type(0));
        assertEquals("int", project.type(1));
    }

    @Test
    void theAnnotationOfAFunctionalInterfaceMatters() {
        Project project = new Project(
                parse("interface F { void a(int i); void b(int i); }"),
                parse("class C { long g(F f) { return 1; } String g(Object f) { return null; } void probe(Object o) { }"
                        + " void m() { probe(g(p -> { })); } }"));
        project.types();
        TypeDeclaration<?> f = project.units.get(0).getType(0);
        f.addMarkerAnnotation("FunctionalInterface");
        assertEquals(project.copy().types(), project.types());
        f.getAnnotation(0).setName("Deprecated");
        assertEquals(project.copy().types(), project.types());
        f.getAnnotation(0).setName("FunctionalInterface");
        assertEquals(project.copy().types(), project.types());
    }

    @Test
    void aMethodReferenceDependsOnAMethodThatItDoesNotMention() {
        Project project = new Project(
                parse("interface G<R> { R get(int i); }"),
                parse(
                        "class C { <R> R h(G<R> g) { return null; } Integer s(int i) { return i; }"
                                + " String s(String i) { return i; } void m() { probe(h(this::s)); } void probe(Object o) { } }"));
        project.types();
        assertEquals("java.lang.Integer", project.type(0));
        project.units
                .get(0)
                .findFirst(MethodDeclaration.class)
                .get()
                .getParameter(0)
                .setType("String");
        assertEquals("java.lang.String", project.type(0));
    }

    @Test
    void aMethodInALambdaDependsOnWhatTheLambdaDependsOn() {
        Project project = new Project(
                parse("interface F { Object call(int i); }"),
                parse("class C { F f = p -> new Object() { void u() { probe(p); } }; void probe(Object o) { } }"));
        project.types();
        assertTrue(project.type(0).endsWith("int"), project.type(0));
        project.units
                .get(0)
                .findFirst(MethodDeclaration.class)
                .get()
                .getParameter(0)
                .setType("String");
        assertTrue(project.type(0).endsWith("String"), project.type(0));
    }

    // ---- random changes

    private static final String FIRST = "import java.util.List; import static java.lang.Math.max;"
            + " interface F { String call(int i); default int other() { return 1; } }"
            + " enum E { P, Q(v -> v.length()); E() { } E(java.util.function.Function<String, Integer> g) { } int e; }"
            + " class B<T> { protected long x; T t; List<String> l; String s() { return null; } int f(Object o) throws java.io.IOException { return 1; }"
            + "   static int k; class I { int x; int in() { return x; } } B() { } B(F f) { } }";

    private static final String SECOND = "import java.util.Map; import static java.lang.Math.*;"
            + " class A extends B<String> { int y; F g = i -> \"\" + i; Map<String, Integer> l2; F h = this::s2; E e = E.P;"
            + " String s2(int i) { return s() + x; } void probe(Object o) { }"
            + " void m(int p, F q) { probe(x); probe(t); probe(f(p)); var w = l.get(0); probe(w); probe(q.call(1)); }"
            + " void n() { probe(y); F f = z -> { probe(z); return s(); }; probe(f.call(2)); probe(k); probe(max(1, y)); }"
            + " void o() { probe(new B<String>(j -> { probe(j); return \"\"; }).x); probe(l2.get(\"a\")); probe(e.e); }"
            + " Object anonymous = new Object() { int y; int u() { probe(y); return y; } };"
            + " class I2 extends I { void v() { probe(x); probe(in()); class L { int y; void r() { probe(y); } } } }"
            + " @Deprecated int last() { for (var c : l) { probe(c); } l.forEach(c -> probe(c)); return y; }"
            + " interface D<X extends Exception> { void go() throws X; } <X extends Exception> D<X> u(D<X> d) { return d; }"
            + " class R implements AutoCloseable { public void close() throws java.sql.SQLException { } }"
            + " void thrown() { var c = u(() -> f(1)); probe(c); var d = u(() -> { try (R r = new R()) { s(); } }); probe(d); } }";

    private static final String[] MEMBERS = {
        "int x;",
        "String y;",
        "long k;",
        "char t;",
        "int max(long a, int b) { return 1; }",
        "long f(int i) { return i; }",
        "String f(F i) { return null; }",
        "Integer s() { return 1; }",
        "int s2(long i) { return 1; }",
        "Long call(int i) { return null; }",
        "List<Integer> l;",
        "Map<Integer, Integer> l2;",
        "{ int q = 1; }",
        "class I { String x; long in() { return 1; } }"
    };
    private static final String[] TYPES = {
        "int", "String", "long", "List<Integer>", "Map<String, Long>", "F", "E", "B<Integer>"
    };
    private static final String[] NAMES = {"x", "y", "t", "s", "f", "k", "call", "l", "max", "g", "s2", "in"};
    private static final String[] IMPORTS = {
        "java.util.List", "java.awt.List", "java.util.Map", "java.util.Map.Entry", "other.Unknown"
    };

    private static final int SEEDS = Integer.getInteger("randomEditSeeds", 100);
    private static final int FIRST_SEED = Integer.getInteger("randomEditFirstSeed", 0);

    /** The oracle: whatever the changes, the cached types are the ones of a copy that has no cached type. */
    @Test
    void randomChangesGiveTheSameTypesAsAFreshResolution() {
        for (int seed = FIRST_SEED; seed < FIRST_SEED + SEEDS; seed++) {
            Random random = new Random(seed);
            Project project = new Project(parse(FIRST), parse(SECOND));
            project.types();
            StringBuilder history = new StringBuilder();
            for (int step = 0; step < 8; step++) {
                for (int changes = 1 + random.nextInt(3); changes > 0; changes--) {
                    history.append(change(project, random)).append('\n');
                }
                // so that entries of different ages coexist
                for (int i = random.nextInt(4); i > 0; i--) {
                    try {
                        project.type(random.nextInt(12));
                    } catch (RuntimeException | StackOverflowError e) {
                        // it can be invalid code
                    }
                }
                if (random.nextInt(3) > 0 && !project.hasDuplicates()) {
                    assertEquals(
                            project.copy().types(),
                            project.types(),
                            "seed " + seed + " after\n" + history + project.units);
                }
            }
        }
    }

    private static <T> T any(List<T> list, Random random) {
        return list.get(random.nextInt(list.size()));
    }

    private static String any(String[] values, Random random) {
        return values[random.nextInt(values.length)];
    }

    private static String change(Project project, Random random) {
        CompilationUnit cu = any(project.units, random);
        TypeDeclaration<?> type = any(cu.findAll(TypeDeclaration.class), random);
        List<BodyDeclaration<?>> members = new ArrayList<>(type.getMembers());
        BodyDeclaration<?> member = members.isEmpty() ? null : any(members, random);
        String name = any(NAMES, random);
        String newType = any(TYPES, random);
        switch (random.nextInt(11)) {
            case 0: {
                String code = any(MEMBERS, random);
                type.getMembers().add(random.nextInt(members.size() + 1), (BodyDeclaration) member(code));
                return "add " + code + " to " + type.getNameAsString();
            }
            case 1:
                if (member == null || member.toString().contains("probe(Object")) {
                    return "nothing";
                }
                member.remove();
                return "remove " + member;
            case 2:
            case 3:
                if (member instanceof MethodDeclaration
                        && !((MethodDeclaration) member).getNameAsString().equals("probe")) {
                    if (random.nextBoolean()) {
                        ((MethodDeclaration) member).getName().setIdentifier(name);
                    } else {
                        ((MethodDeclaration) member).setName(name);
                    }
                    return "rename a method to " + name;
                } else if (member != null && member.isFieldDeclaration()) {
                    member.asFieldDeclaration().getVariable(0).setName(name);
                    return "rename a field to " + name;
                }
                return "nothing";
            case 4:
                if (member instanceof MethodDeclaration) {
                    ((MethodDeclaration) member).setType(newType);
                    return "a method returns " + newType;
                }
                return "nothing";
            case 5:
                if (member instanceof com.github.javaparser.ast.body.CallableDeclaration
                        && !((com.github.javaparser.ast.body.CallableDeclaration<?>) member)
                                .getParameters()
                                .isEmpty()) {
                    ((com.github.javaparser.ast.body.CallableDeclaration<?>) member)
                            .getParameter(0)
                            .setType(newType);
                    return "a parameter of " + member + " is " + newType;
                }
                return "nothing";
            case 6:
                if (member != null && member.isFieldDeclaration()) {
                    member.asFieldDeclaration().getVariable(0).setType(newType);
                    return "a field is " + newType;
                }
                return "nothing";
            case 7:
                cu.addImport(any(IMPORTS, random));
                return "add an import to " + project.units.indexOf(cu) + ": " + cu.getImports();
            case 8: {
                if (cu.getImports().isEmpty()) {
                    return "nothing";
                }
                ImportDeclaration declaration = any(cu.getImports(), random);
                if (random.nextBoolean()) {
                    declaration.remove();
                } else {
                    declaration.setName(any(IMPORTS, random));
                    declaration.setStatic(false);
                }
                return "change an import: " + cu.getImports();
            }
            case 9:
                if (member instanceof MethodDeclaration) {
                    NodeList<ReferenceType> exceptions = ((MethodDeclaration) member).getThrownExceptions();
                    if (exceptions.isEmpty()) {
                        exceptions.add(parseClassOrInterfaceType(random.nextBoolean() ? "Exception" : "Error"));
                    } else {
                        exceptions.remove(0);
                    }
                    return "a method throws " + exceptions;
                }
                return "nothing";
            default: {
                // a type, or a member with its cached types, is moved
                if (member == null || random.nextInt(3) > 0 || member.toString().contains("probe(Object")) {
                    return "nothing";
                }
                TypeDeclaration<?> target = any(any(project.units, random).findAll(TypeDeclaration.class), random);
                if (target == member || member.isAncestorOf(target) || target.isEnumDeclaration()) {
                    return "nothing";
                }
                member.remove();
                target.addMember(member);
                return "move " + member + " to " + target.getNameAsString();
            }
        }
    }
}
