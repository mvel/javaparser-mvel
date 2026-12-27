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

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Asserts the types of the expressions wrapped in {@code probe(...)} calls, in source order.
 * All the expected types in the tests using this class are the ones computed by javac.
 */
final class Probes {

    private Probes() {}

    static CompilationUnit parse(String code) {
        ParserConfiguration configuration = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(new JavaSymbolSolver(new ReflectionTypeSolver()));
        return new JavaParser(configuration)
                .parse(code)
                .getResult()
                .orElseThrow(() -> new IllegalArgumentException("Does not parse: " + code));
    }

    static List<MethodCallExpr> probes(CompilationUnit cu) {
        return cu.findAll(MethodCallExpr.class, call -> call.getNameAsString().equals("probe"));
    }

    static String typeOfProbe(MethodCallExpr probe) {
        try {
            return probe.getArgument(0).calculateResolvedType().describe();
        } catch (RuntimeException | StackOverflowError e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    static void assertProbes(String code, String... expected) {
        List<String> actual =
                probes(parse(code)).stream().map(Probes::typeOfProbe).collect(Collectors.toList());
        assertEquals(Arrays.asList(expected), actual);
    }

    /** Wraps the given statements in a method of a class having an {@code int x} field. */
    static void assertProbesInBody(String body, String... expected) {
        assertProbes(
                "import java.util.*; import java.util.function.*; class A { int x; void m(Object o) { " + body + " } }",
                expected);
    }
}
