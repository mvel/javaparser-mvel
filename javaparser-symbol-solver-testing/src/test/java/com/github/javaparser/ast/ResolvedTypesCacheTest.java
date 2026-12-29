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

package com.github.javaparser.ast;

import static org.junit.jupiter.api.Assertions.*;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.TokenRange;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.observer.AstObserverAdapter;
import com.github.javaparser.ast.observer.ObservableProperty;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.visitor.GenericVisitor;
import com.github.javaparser.ast.visitor.VoidVisitor;
import com.github.javaparser.resolution.UnsolvedSymbolException;
import com.github.javaparser.resolution.types.ResolvedPrimitiveType;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * How much work is done to get a type and to change the AST. It is in this package to see when the changes are examined.
 */
class ResolvedTypesCacheTest {

    private static final int DEPTH = 20;

    /** Counts how many times a search, or a change, goes through it. */
    private static final class CountingBlock extends BlockStmt {
        private int visits;

        @Override
        public Optional<Node> getParentNode() {
            visits++;
            return super.getParentNode();
        }

        @Override
        Node parentOrNull() {
            visits++;
            return super.getParentNode().orElse(null);
        }
    }

    private static JavaParser parser() {
        return new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(new JavaSymbolSolver(new ReflectionTypeSolver())));
    }

    private static CompilationUnit parse(String code) {
        return parser().parse(code).getResult().get();
    }

    // From the outermost to the innermost
    private final List<CountingBlock> blocks = new ArrayList<>();

    /** Each of the nested blocks has the statement {@code use(f, v, Math.abs(p));}. */
    private CompilationUnit nestedBlocks() {
        CompilationUnit cu = parse("class A { int f; void m(int p) { long v = 0; } void use(Object... o) { } }");
        BlockStmt parent = cu.findFirst(MethodDeclaration.class).get().getBody().get();
        for (int i = 0; i < DEPTH; i++) {
            CountingBlock block = new CountingBlock();
            block.addStatement(use());
            parent.addStatement(block);
            blocks.add(block);
            parent = block;
        }
        resetVisits();
        return cu;
    }

    private static Statement use() {
        return parser().parseStatement("use(f, v, Math.abs(p));").getResult().get();
    }

    private static Object resolved(Node node) {
        return node.resolved;
    }

    private static int changes(Node node) {
        return node.changes;
    }

    private void resetVisits() {
        blocks.forEach(block -> block.visits = 0);
    }

    private int visits(int from, int to) {
        return blocks.subList(from, to).stream().mapToInt(block -> block.visits).sum();
    }

    private static List<String> resolveArguments(Statement use) {
        List<String> types = new ArrayList<>();
        for (Expression argument :
                use.asExpressionStmt().getExpression().asMethodCallExpr().getArguments()) {
            types.add(argument.calculateResolvedType().describe());
        }
        return types;
    }

    private static final List<String> TYPES = Arrays.asList("int", "long", "int");

    // ---- asking

    @Test
    void aKnownTypeIsReturnedWithoutVisitingTheParents() {
        nestedBlocks();
        Statement use = blocks.get(DEPTH - 1).getStatement(0);
        assertEquals(TYPES, resolveArguments(use));
        assertTrue(visits(0, DEPTH) > 0);
        resetVisits();
        assertEquals(TYPES, resolveArguments(use));
        assertEquals(0, visits(0, DEPTH));
    }

    @Test
    void aKnownTypeIsReturnedWithoutVisitingTheParentsWhileTheRestIsBeingRewritten() {
        nestedBlocks();
        Statement use = blocks.get(DEPTH - 1).getStatement(0);
        Statement other = blocks.get(0).getStatement(0);
        assertEquals(TYPES, resolveArguments(use));
        resolveArguments(other);
        other.findFirst(NameExpr.class).get().replace(new NullLiteralExpr());
        // the change is examined
        other.findFirst(NullLiteralExpr.class).get().calculateResolvedType();
        resetVisits();
        assertEquals(TYPES, resolveArguments(use));
        assertEquals(0, visits(0, DEPTH));
    }

    @Test
    void aSearchStopsAtTheFirstBlockThatKnowsTheAnswer() {
        nestedBlocks();
        CountingBlock middle = blocks.get(DEPTH / 2);
        assertEquals(TYPES, resolveArguments(middle.getStatement(0)));
        resetVisits();
        // none of the types in the inner block is known, but the ones it needs were already searched from outside of it
        assertEquals(TYPES, resolveArguments(blocks.get(DEPTH - 1).getStatement(0)));
        assertTrue(visits(DEPTH / 2 + 1, DEPTH) > 0);
        assertEquals(0, visits(0, DEPTH / 2));
    }

    @Test
    void aNewStatementUsesWhatIsKnownByItsBlock() {
        nestedBlocks();
        CountingBlock innermost = blocks.get(DEPTH - 1);
        resolveArguments(innermost.getStatement(0));
        innermost.addStatement(use());
        // the changes have to be examined, once
        resolveArguments(innermost.getStatement(0));
        resetVisits();
        assertEquals(TYPES, resolveArguments(innermost.getStatement(1)));
        assertEquals(0, visits(0, DEPTH - 1));
    }

    @Test
    void aNewVariableIsFoundBeforeWhatIsKnownByTheOuterBlocks() {
        nestedBlocks();
        CountingBlock innermost = blocks.get(DEPTH - 1);
        assertEquals(TYPES, resolveArguments(innermost.getStatement(0)));
        blocks.get(DEPTH / 2)
                .addStatement(
                        0,
                        parser().parseStatement("String f = null;").getResult().get());
        assertEquals(
                "java.lang.String", resolveArguments(innermost.getStatement(0)).get(0));
        assertEquals(
                "int",
                resolveArguments(blocks.get(DEPTH / 2 - 1).getStatement(0)).get(0));
    }

    @Test
    void theTypeOfAnArgumentIsUsedForTheCall() {
        CompilationUnit cu = parse("class A { void m(int p) { Math.max(Math.abs(p), 1); } }");
        MethodCallExpr max = cu.findFirst(MethodCallExpr.class).get();
        MethodCallExpr abs = max.getArgument(0).asMethodCallExpr();
        abs.calculateResolvedType();
        Object known = resolved(abs);
        assertEquals("int", max.calculateResolvedType().describe());
        assertSame(known, resolved(abs));
    }

    @Test
    void theTypesInTheHeaderOfAClassAreSearchedElsewhere() {
        CompilationUnit cu = parse(
                "class A extends @Ann(1 + Inner.X) Base { static class Inner { static int X; }"
                        + " void m() { use(Inner.X); } void use(Object o) { } } class Base { } @interface Ann { int value(); }");
        // the members of the class are not visible in its header
        FieldAccessExpr inHeader =
                cu.findFirst(BinaryExpr.class).get().getRight().asFieldAccessExpr();
        assertThrows(RuntimeException.class, inHeader::calculateResolvedType);
        Expression inBody = cu.findFirst(MethodCallExpr.class).get().getArgument(0);
        assertEquals("int", inBody.calculateResolvedType().describe());
    }

    @Test
    void circularStaticImportsGiveOnlyTheMembersOfTheImportedTypes(@TempDir Path dir) throws IOException {
        Path sources = Files.createDirectory(dir.resolve("p"));
        // javac: cannot find symbol, because what F1 imports is not a member of F1.M
        Files.write(sources.resolve("K.java"), "package p; class K { static int y; }".getBytes());
        Files.write(
                sources.resolve("F1.java"),
                "package p; import static p.F2.N.*; import static p.K.*; class F1 { static class M { } }".getBytes());
        Files.write(
                sources.resolve("F2.java"),
                "package p; import static p.F1.M.*; class F2 { static class N { Object o = y; } }".getBytes());
        CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver(), new JavaParserTypeSolver(dir));
        JavaParserFacade facade = JavaParserFacade.get(solver);
        CompilationUnit cu = parse("package p; import static p.F1.M.*; class G { Object o = y; }");
        NameExpr inG = cu.findFirst(NameExpr.class).get();
        assertThrows(UnsolvedSymbolException.class, () -> facade.getType(inG));
        Node f2 = solver.solveType("p.F2").toAst().get();
        NameExpr inF2 = f2.findFirst(NameExpr.class).get();
        assertThrows(UnsolvedSymbolException.class, () -> facade.getType(inF2));
        CompilationUnit imported =
                parse("package p; import static p.F1.M.*; import static p.K.*; class H { Object o = y; }");
        assertEquals(
                "int", facade.getType(imported.findFirst(NameExpr.class).get()).describe());
    }

    @Test
    void theNameOfATypeIsKnownToo() {
        CompilationUnit cu = parse("class A { void m(int p) { Math.abs(p); } }");
        Expression math = cu.findFirst(MethodCallExpr.class).get().getScope().get();
        Object type = math.calculateResolvedType();
        assertSame(type, math.calculateResolvedType());
        // a variable hides the type
        cu.getType(0).addField("String", "Math");
        assertEquals("java.lang.String", math.calculateResolvedType().describe());
    }

    // ---- changing

    @Test
    void theChangesAreExaminedOnlyWhenATypeIsAsked() {
        nestedBlocks();
        CountingBlock innermost = blocks.get(DEPTH - 1);
        Statement use = innermost.getStatement(0);
        resolveArguments(use);
        NameExpr f = use.findFirst(
                        NameExpr.class, name -> name.getNameAsString().equals("f"))
                .get();
        Object known = resolved(f);
        resetVisits();
        for (int i = 0; i < 1000; i++) {
            f.setName(i % 2 == 0 ? "v" : "p");
        }
        // the first change informs the ancestors, the other ones find out that they already know
        assertEquals(DEPTH, visits(0, DEPTH));
        assertSame(known, resolved(f), "nothing has to be discarded yet");
        assertNotEquals(0, changes(f));

        assertEquals("int", f.calculateResolvedType().describe());
        assertEquals("p", f.getNameAsString());
        assertNotSame(known, resolved(f));
        assertEquals(0, changes(f));
    }

    @Test
    void changingAnExpressionKeepsTheRest() {
        nestedBlocks();
        Statement outer = blocks.get(0).getStatement(0);
        Statement inner = blocks.get(DEPTH - 1).getStatement(0);
        resolveArguments(outer);
        resolveArguments(inner);
        Expression other = outer.findFirst(NameExpr.class).get();
        Object known = resolved(other);
        inner.findFirst(NameExpr.class).get().setName("v");
        resetVisits();
        assertEquals("long", resolveArguments(inner).get(0));
        // the variable is known by the innermost block; the other visits are the ones that reach the changed node
        assertSame(known, resolved(other));
        assertNotNull(resolved(blocks.get(DEPTH - 2)));
    }

    @Test
    void nothingIsMarkedInANewTree() {
        CompilationUnit cu = parse("class A { }");
        cu.getType(0).addField("int", "x");
        NameExpr detached = new NameExpr("a");
        detached.setName("b");
        assertEquals(0, changes(detached));
        assertNull(cu.owner);
    }

    @Test
    void aChangeMadeBeforeRemovingTheChangedNode() {
        CompilationUnit cu = parse("class A { String s; void m(Object o) {"
                + " if (!(o instanceof Integer s)) { return; } use(s); } void use(Object o) { } }");
        Expression s = cu.findFirst(MethodCallExpr.class).get().getArgument(0);
        assertEquals("java.lang.Integer", s.calculateResolvedType().describe());
        IfStmt ifStmt = cu.findFirst(IfStmt.class).get();
        // the first change removes the pattern variable, the second one removes the only trace of the first one
        ifStmt.getCondition().asUnaryExpr().getExpression().asEnclosedExpr().setInner(new BooleanLiteralExpr(true));
        ifStmt.setCondition(new BooleanLiteralExpr(false));
        assertEquals("java.lang.String", s.calculateResolvedType().describe());
    }

    @Test
    void aChangeOfADetachedNode() {
        CompilationUnit cu = parse("class A { void m(int p, String s) { use((p)); } void use(Object o) { } }");
        JavaParserFacade facade = JavaParserFacade.get(new ReflectionTypeSolver());
        EnclosedExpr enclosed = cu.findFirst(EnclosedExpr.class).get();
        assertEquals("int", facade.getType(enclosed).describe());
        enclosed.replace(new NullLiteralExpr());
        assertTrue(facade.isTypeCached(enclosed));
        enclosed.setInner(new StringLiteralExpr("a"));
        assertFalse(facade.isTypeCached(enclosed));
        assertEquals("java.lang.String", facade.getType(enclosed).describe());
    }

    @Test
    void aNodeChangedThenDetached() {
        CompilationUnit cu = parse("class A { void m(int p, String s) { use((p)); } void use(Object o) { } }");
        JavaParserFacade facade = JavaParserFacade.get(new ReflectionTypeSolver());
        EnclosedExpr enclosed = cu.findFirst(EnclosedExpr.class).get();
        assertEquals("int", facade.getType(enclosed).describe());
        enclosed.setInner(new StringLiteralExpr("a"));
        enclosed.replace(new NullLiteralExpr());
        assertEquals("java.lang.String", facade.getType(enclosed).describe());
    }

    @Test
    void aSubtreeMovedThroughAFragment() {
        CompilationUnit cu =
                parse("class A { void m(int p) { use(p); } void n(String p) { use(1); } void use(Object o) { } }");
        List<MethodCallExpr> uses = cu.findAll(MethodCallExpr.class);
        Expression p = uses.get(0).getArgument(0);
        assertEquals("int", p.calculateResolvedType().describe());
        uses.get(0).setArgument(0, new NullLiteralExpr());
        EnclosedExpr fragment = new EnclosedExpr(p);
        uses.get(1).setArgument(0, fragment);
        assertEquals("java.lang.String", p.calculateResolvedType().describe());
        assertEquals("java.lang.String", fragment.calculateResolvedType().describe());
    }

    @Test
    void aStatementMovedToAnotherMethod() {
        CompilationUnit cu = parse("class A { void m(int p) { use(p); } void n(String p) { } void use(Object o) { } }");
        Expression p = cu.findFirst(MethodCallExpr.class).get().getArgument(0);
        assertEquals("int", p.calculateResolvedType().describe());
        Statement use = p.findAncestor(Statement.class).get();
        use.remove();
        cu.findAll(MethodDeclaration.class).get(1).getBody().get().addStatement(use);
        assertEquals("java.lang.String", p.calculateResolvedType().describe());
    }

    @Test
    void aNameThatIsNotFoundIsSearchedInTheParentsOnlyOnce() {
        nestedBlocks();
        CountingBlock innermost = blocks.get(DEPTH - 1);
        innermost.addStatement(
                0, parser().parseStatement("use(nope);").getResult().get());
        innermost.addStatement(
                0, parser().parseStatement("use(nope);").getResult().get());
        Expression first = innermost.getStatement(0).findFirst(NameExpr.class).get();
        Expression second = innermost.getStatement(1).findFirst(NameExpr.class).get();
        assertThrows(RuntimeException.class, first::calculateResolvedType);
        assertTrue(visits(0, DEPTH - 1) > 0);
        resetVisits();
        assertThrows(RuntimeException.class, second::calculateResolvedType);
        assertEquals(0, visits(0, DEPTH - 1));
    }

    @Test
    void aChangeOfALocalVariableIsLazyAndDiscardsOnlyTheBodyOfItsMethod() {
        CompilationUnit cu = parse("class A { void m() { int x = 0; use(x); { use(x); } } void n(long x) { use(x); }"
                + " void use(Object o) { } }");
        List<Expression> names = new ArrayList<>();
        cu.findAll(MethodCallExpr.class).forEach(call -> names.add(call.getArgument(0)));
        names.forEach(Expression::calculateResolvedType);
        List<Object> known = new ArrayList<>();
        names.forEach(name -> known.add(resolved(name)));

        cu.findFirst(VariableDeclarationExpr.class).get().getVariable(0).setType("String");
        for (int i = 0; i < names.size(); i++) {
            assertSame(known.get(i), resolved(names.get(i)), "nothing has to be discarded yet");
        }

        // asking for a type of the other method is enough to discard the ones that are obsolete, and only them
        assertEquals("long", names.get(2).calculateResolvedType().describe());
        assertSame(known.get(2), resolved(names.get(2)));
        assertNull(resolved(names.get(0)));
        assertNull(resolved(names.get(1)));
        assertEquals("java.lang.String", names.get(0).calculateResolvedType().describe());
        assertEquals("java.lang.String", names.get(1).calculateResolvedType().describe());
    }

    @Test
    void aChangeOfAFieldIsLazyAndDoesNotVisitWhatDependsOnIt() {
        CompilationUnit cu = nestedBlocks();
        Statement use = blocks.get(DEPTH - 1).getStatement(0);
        assertEquals(TYPES, resolveArguments(use));
        Expression f = use.findFirst(NameExpr.class).get();
        Object known = resolved(f);
        resetVisits();
        FieldDeclaration field = cu.findFirst(FieldDeclaration.class).get();
        for (int i = 0; i < 1000; i++) {
            field.getVariable(0).setType(i % 2 == 0 ? "String" : "char");
        }
        assertEquals(0, visits(0, DEPTH));
        assertSame(known, resolved(f), "nothing has to be discarded yet");
        assertEquals("char", f.calculateResolvedType().describe());
    }

    /** An observer is called when the AST is not changed yet: what it resolves becomes obsolete immediately after. */
    @Test
    void anObserverResolvesTheTypesDuringAChange() {
        CompilationUnit cu = parse("class A { void m(int p, String s) { use(p); } void use(Object o) { } }");
        MethodCallExpr call = cu.findFirst(MethodCallExpr.class).get();
        NameExpr name = call.getArgument(0).asNameExpr();
        List<String> seen = new ArrayList<>();
        AstObserverAdapter observer = new AstObserverAdapter() {
            @Override
            public void propertyChange(Node node, ObservableProperty property, Object oldValue, Object newValue) {
                seen.add(name.calculateResolvedType().describe());
            }

            @Override
            public void listReplacement(NodeList<?> list, int index, Node oldNode, Node newNode) {
                seen.add(call.getArgument(0).calculateResolvedType().describe());
            }
        };
        name.getName().register(observer);
        name.getName().setIdentifier("s");
        assertEquals("java.lang.String", name.calculateResolvedType().describe());
        assertEquals(Arrays.asList("int"), seen);

        cu.findFirst(MethodDeclaration.class).get().getParameter(0).getType().register(observer);
        call.getArguments().register(observer);
        EnclosedExpr enclosed = new EnclosedExpr(new NameExpr("p"));
        call.setArgument(0, enclosed);
        assertEquals("int", enclosed.calculateResolvedType().describe());
        assertEquals("int", call.getArgument(0).calculateResolvedType().describe());
        assertEquals(Arrays.asList("int", "java.lang.String"), seen);
    }

    /** A node as those that other projects add: its setter does not notify the change, but attaches and detaches the child. */
    private static class SilentExpr extends Expression {

        private Expression inner;

        SilentExpr(TokenRange range, Expression inner) {
            super(range);
            setInner(inner);
        }

        void setInner(Expression inner) {
            if (this.inner != null) {
                this.inner.setParentNode(null);
            }
            this.inner = inner;
            setAsParentNodeOf(inner);
        }

        @Override
        public <R, A> R accept(GenericVisitor<R, A> v, A arg) {
            return v.visitExtensionNode(this, arg);
        }

        @Override
        public <A> void accept(VoidVisitor<A> v, A arg) {
            v.visitExtensionNode(this, arg);
        }
    }

    @Test
    void changingTheChildOfANodeThatDoesNotNotifyIt() {
        CompilationUnit cu = parse("class A { Object o = (1); Object q = 2; }");
        EnclosedExpr outer = cu.findFirst(EnclosedExpr.class).get();
        IntegerLiteralExpr one = outer.getInner().asIntegerLiteralExpr().clone();
        SilentExpr silent = new SilentExpr(outer.getInner().getTokenRange().get(), one);
        outer.setInner(silent);
        Expression other = cu.findFirst(
                        IntegerLiteralExpr.class, i -> i.getValue().equals("2"))
                .get();
        ResolvedTypesCache cache = new ResolvedTypesCache(this);
        cache.put(outer, true, ResolvedPrimitiveType.INT, cache.version());
        cache.put(other, true, ResolvedPrimitiveType.INT, cache.version());
        assertSame(ResolvedPrimitiveType.INT, cache.get(outer, true));

        silent.setInner(new StringLiteralExpr("a"));
        assertNull(cache.get(outer, true));
        assertSame(ResolvedPrimitiveType.INT, cache.get(other, true));
    }

    // ---- several resolvers

    @Test
    void theSolversSharingAnAstAreAllInformedOfAChange() {
        CompilationUnit cu = parse("class A { void m(int p) { long q = 0; use(p); use(q); } void use(Object o) { } }");
        JavaParserFacade first = JavaParserFacade.get(new ReflectionTypeSolver());
        JavaParserFacade second = JavaParserFacade.get(new ReflectionTypeSolver());
        List<MethodCallExpr> uses = cu.findAll(MethodCallExpr.class);
        NameExpr p = uses.get(0).getArgument(0).asNameExpr();
        NameExpr q = uses.get(1).getArgument(0).asNameExpr();
        assertEquals("int", first.getType(p).describe());
        assertEquals("long", second.getType(q).describe());
        p.setName("q");
        q.setName("p");
        assertEquals("int", second.getType(q).describe());
        assertEquals("long", first.getType(p).describe());
        // the first solver has already examined these changes for both of them
        p.setName("p");
        assertEquals("int", first.getType(p).describe());
        assertEquals("int", second.getType(p).describe());
        // a solver that never saw the AST before, and that has to be informed from now on
        p.setName("q");
        JavaParserFacade third = JavaParserFacade.get(new ReflectionTypeSolver());
        assertEquals("long", third.getType(p).describe());
        p.setName("p");
        assertEquals("int", third.getType(p).describe());
    }

    @Test
    void aSubtreeResolvedBySeveralSolversIsMoved() {
        CompilationUnit cu =
                parse("class A { void m(int p) { use(p + p); } void n(String p) { use(1); } void use(Object o) { } }");
        JavaParserFacade first = JavaParserFacade.get(new ReflectionTypeSolver());
        JavaParserFacade second = JavaParserFacade.get(new ReflectionTypeSolver());
        List<MethodCallExpr> uses = cu.findAll(MethodCallExpr.class);
        BinaryExpr sum = uses.get(0).getArgument(0).asBinaryExpr();
        first.getType(sum.getLeft());
        second.getType(sum.getRight());
        uses.get(1).setArgument(0, sum);
        assertEquals("java.lang.String", first.getType(sum.getLeft()).describe());
        assertEquals("java.lang.String", second.getType(sum.getRight()).describe());
    }

    @Test
    void aSubtreeResolvedBySeveralSolversIsMovedToAnotherCompilationUnit() {
        CompilationUnit cu = parse("class A { void m(int p) { use(p + p); } void use(Object o) { } }");
        CompilationUnit other = parse("class B { void n(String p) { use(1); } void use(Object o) { } }");
        JavaParserFacade first = JavaParserFacade.get(new ReflectionTypeSolver());
        JavaParserFacade second = JavaParserFacade.get(new ReflectionTypeSolver());
        BinaryExpr sum = cu.findFirst(BinaryExpr.class).get();
        first.getType(sum.getLeft());
        second.getType(sum.getRight());
        other.findFirst(MethodCallExpr.class).get().setArgument(0, sum);
        // the solver that is not the last one is asked first, so that it cannot benefit from the work of the other one
        assertEquals("java.lang.String", first.getType(sum.getLeft()).describe());
        assertEquals("java.lang.String", second.getType(sum.getRight()).describe());
        other.findFirst(MethodDeclaration.class).get().getParameter(0).setType("long");
        assertEquals("long", first.getType(sum.getLeft()).describe());
        assertEquals("long", second.getType(sum.getRight()).describe());
    }

    @Test
    void anotherResolverIsConfigured() {
        CompilationUnit cu = parse("class A { void m(int p) { use(p); } void use(Object o) { } }");
        Expression p = cu.findFirst(MethodCallExpr.class).get().getArgument(0);
        Object type = p.calculateResolvedType();
        assertSame(type, p.calculateResolvedType());
        int[] calls = {0};
        cu.setData(Node.SYMBOL_RESOLVER_KEY, new JavaSymbolSolver(new ReflectionTypeSolver()) {
            @Override
            public com.github.javaparser.resolution.types.ResolvedType calculateType(Expression expression) {
                calls[0]++;
                return super.calculateType(expression);
            }
        });
        assertEquals("int", p.calculateResolvedType().describe());
        assertEquals(1, calls[0]);
        cu.removeData(Node.SYMBOL_RESOLVER_KEY);
        assertThrows(IllegalStateException.class, p::calculateResolvedType);
    }

    @Test
    void aNewNodeInADetachedBlockHasNoResolver() {
        CompilationUnit cu = parse("class A { void m(int p) { { use(p); } } void use(Object o) { } }");
        cu.findFirst(MethodCallExpr.class).get().getArgument(0).calculateResolvedType();
        BlockStmt block = cu.findAll(BlockStmt.class).get(1);
        block.remove();
        block.addStatement("use(p);");
        Expression added = block.getStatement(1).findFirst(NameExpr.class).get();
        assertThrows(IllegalStateException.class, added::calculateResolvedType);
    }
}
