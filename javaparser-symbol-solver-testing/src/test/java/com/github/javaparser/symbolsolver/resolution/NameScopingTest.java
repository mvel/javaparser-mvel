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
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.resolution.UnsolvedSymbolException;
import org.junit.jupiter.api.Test;

/** Which declaration a simple name refers to, JLS 6.3 and 6.4. */
class NameScopingTest {

    @Test
    void identicalStatementsAreNotConfused() {
        // the first statement comes before the local variable, the second one after it
        assertProbesInBody("probe(x); String x = null; probe(x);", "int", "java.lang.String");
    }

    @Test
    void identicalStatementsAreNotConfusedWhenResolvingTheDeclaration() {
        CompilationUnit cu = parse("class A { int x; void m() { probe(x); String x = null; probe(x); } }");
        assertEquals(
                "int",
                probes(cu)
                        .get(0)
                        .getArgument(0)
                        .asNameExpr()
                        .resolve()
                        .getType()
                        .describe());
        assertEquals(
                "java.lang.String",
                probes(cu)
                        .get(1)
                        .getArgument(0)
                        .asNameExpr()
                        .resolve()
                        .getType()
                        .describe());
    }

    @Test
    void identicalStatementsInASwitchEntry() {
        assertProbesInBody("switch (x) { case 1: probe(x); String x = null; probe(x); }", "int", "java.lang.String");
    }

    @Test
    void loopVariablesAreNotVisibleAfterTheLoop() {
        assertProbesInBody(
                "for (String x : new String[0]) { probe(x); } probe(x);"
                        + " for (long x = 0; x < 1; x++) { probe(x); } probe(x);",
                "java.lang.String",
                "int",
                "long",
                "int");
    }

    @Test
    void resourcesAreNotVisibleAfterTheTryStatement() {
        assertProbesInBody(
                "try (java.io.StringReader x = null) { probe(x); } probe(x);", "java.io.StringReader", "int");
    }

    @Test
    void patternVariableOfANegatedInstanceOf() {
        assertProbesInBody(
                "if (!(o instanceof Integer n)) { return; } probe(n); probe(n.intValue()); { probe(n); }",
                "java.lang.Integer",
                "int",
                "java.lang.Integer");
    }

    @Test
    void patternVariableOfALoop() {
        assertProbesInBody(
                "while (!(o instanceof String s)) { probe(o); } probe(s);", "java.lang.Object", "java.lang.String");
    }

    @Test
    void patternVariableInTheThenStatement() {
        assertProbesInBody(
                "if (o instanceof String x && x.length() > 1) { probe(x); } else { probe(x); }"
                        + " if (o instanceof String x) probe(x);",
                "java.lang.String",
                "int",
                "java.lang.String");
    }

    @Test
    void patternVariablesDoNotRequireRanges() {
        // nodes created programmatically have no range
        CompilationUnit cu =
                parse("class A { int x; void m(Object o) { if (o instanceof String x) { probe(x); } else { probe(x); }"
                        + " probe(o instanceof String x && probe(x)); } }");
        cu.walk(node -> node.setRange(null));
        assertEquals("java.lang.String", typeOfProbe(probes(cu).get(0)));
        assertEquals("int", typeOfProbe(probes(cu).get(1)));
        assertEquals("java.lang.String", typeOfProbe(probes(cu).get(3)));
    }

    @Test
    void enumConstantsAreOnlyInScopeInSwitchLabels() {
        assertProbes(
                "class A { enum E { P, Q; int v; }"
                        + " void m(E e, String P, String v) { switch (e) { case P: probe(P); probe(v); break;"
                        + " case Q: probe(e); } } }",
                "java.lang.String",
                "java.lang.String",
                "A.E");
    }

    @Test
    void variablesOfAnArrowEntryAreNotVisibleInTheOthers() {
        assertProbesInBody(
                "switch (x) { case 1 -> { String x = null; probe(x); } default -> probe(x); }",
                "java.lang.String",
                "int");
    }

    @Test
    void theHistoryOfTheStaticImportsIsNotShared() {
        assertProbes(
                "import static java.lang.Math.*; import static java.io.File.separator;"
                        + " class A { void m() { probe(separator); probe(PI); probe(separator); probe(E); } }",
                "java.lang.String",
                "double",
                "java.lang.String",
                "double");
    }

    @Test
    void anUnsolvableStaticImportDoesNotBreakLaterResolutions() {
        CompilationUnit broken = parse(
                "import static java.lang.Math.*; import static foo.Missing.*; class A { void m() { probe(z); } }");
        typeOfProbe(probes(broken).get(0));
        assertProbes("import static java.lang.Math.*; class A { void m() { probe(PI); } }", "double");
    }

    @Test
    void theScopeOfACallIsNotConfusedWithAnEqualArgument() {
        assertProbesInBody(
                "String s = null; probe(s.concat(s)); probe(s.concat(s).concat(s.concat(s)));",
                "java.lang.String",
                "java.lang.String");
    }

    @Test
    void forInitializedWithAnObjectCreation() {
        assertProbesInBody("for (new Object(); x < 1; ) { probe(x); }", "int");
    }

    @Test
    void aVarReferringToItselfIsNotSolved() {
        for (String body : new String[] {"var a = a; probe(a);", "var a = b; var b = a; probe(a);"}) {
            CompilationUnit cu = parse("class A { void m() { " + body + " } }");
            assertThrows(
                    UnsolvedSymbolException.class,
                    () -> probes(cu).get(0).getArgument(0).calculateResolvedType());
        }
    }

    @Test
    void statementsAddedAfterParsing() {
        CompilationUnit cu = parse("class A { int x; void m() { probe(x); } }");
        BlockStmt body = cu.findFirst(BlockStmt.class).get();
        body.addStatement("String x = null;");
        body.addStatement("probe(x);");
        assertEquals(
                "java.lang.String",
                probes(cu)
                        .get(1)
                        .getArgument(0)
                        .asNameExpr()
                        .resolve()
                        .getType()
                        .describe());
        assertEquals("x", ((NameExpr) probes(cu).get(1).getArgument(0)).getNameAsString());
    }
}
