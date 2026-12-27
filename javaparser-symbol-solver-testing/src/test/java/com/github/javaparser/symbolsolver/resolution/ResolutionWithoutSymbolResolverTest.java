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

import static com.github.javaparser.symbolsolver.resolution.Probes.probes;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The type solver that is being used has to resolve everything: neither the compilation units parsed by a
 * JavaParserTypeSolver, nor the ones given to a JavaParserFacade, necessarily have a symbol resolver.
 */
class ResolutionWithoutSymbolResolverTest {

    @TempDir
    Path dir;

    private void assertProbes(String code, String... expected) {
        CombinedTypeSolver solver = new CombinedTypeSolver(new ReflectionTypeSolver(), new JavaParserTypeSolver(dir));
        CompilationUnit cu = new JavaParser(
                        new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
                .parse(code)
                .getResult()
                .get();
        List<String> types = probes(cu).stream()
                .map(probe -> {
                    try {
                        return JavaParserFacade.get(solver)
                                .getType(probe.getArgument(0))
                                .describe();
                    } catch (RuntimeException e) {
                        return e.toString();
                    }
                })
                .collect(Collectors.toList());
        assertEquals(Arrays.asList(expected), types);
    }

    private void write(String type, String code) throws IOException {
        Files.write(dir.resolve(type + ".java"), code.getBytes());
    }

    @Test
    void recordOfAnotherSourceFile() throws IOException {
        write("Point", "record Point(int x, String y) { Point(int x) { this(x, null); } }");
        assertProbes(
                "class A { void m(Point p) { probe(p.x()); probe(p.y().length()); probe(new Point(1).x()); } }",
                "int",
                "int",
                "int");
    }

    @Test
    void localVariablesWithoutAnExplicitType() {
        assertProbes(
                "import java.util.*; class A { void m(List<String> l) { var a = 1; probe(a); for (var s : l) { probe(s); } } }",
                "int",
                "java.lang.String");
    }

    @Test
    void methodReferences() {
        assertProbes(
                "import java.util.*; class A { String f(int i) { return null; } void m(List<Integer> l, A o) {"
                        + " probe(l.stream().map(o::f).findFirst().get()); probe(l.stream().map(this::f).findFirst().get());"
                        + " probe(l.stream().map(Integer::byteValue).findFirst().get()); } }",
                "java.lang.String",
                "java.lang.String",
                "java.lang.Byte");
    }

    @Test
    void annotationsAndNestedTypes() throws IOException {
        write("Outer", "class Outer { static class In { int i; Outer out() { return null; } } In in; }");
        assertProbes("class A { void m(Outer o) { probe(o.in.i); probe(o.in.out().in); } }", "int", "Outer.In");
    }

    @Test
    void aVariableHidesATypeInAMethodReference() {
        assertProbes(
                "import java.util.*; class A { static class b { static int f(String s) { return 1; } }"
                        + " Integer f(String s) { return 1; } void m(List<String> l, A b) {"
                        + " probe(l.stream().map(b::f).findFirst().get()); } }",
                "java.lang.Integer");
    }
}
