/*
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

package com.github.javaparser.symbolsolver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.RecordDeclaration;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.symbolsolver.resolution.AbstractResolutionTest;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

/** A class that is declared in a method extends and implements what it says, as any other class does. */
class LocalClassAncestorsTest extends AbstractResolutionTest {

    private CompilationUnit parse(String body) {
        JavaParser parser = createParserWithResolver(defaultTypeSolver());
        parser.getParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17);
        return parser.parse("class Depot { Object check() { " + body + " } }")
                .getResult()
                .get();
    }

    private static List<String> describe(List<ResolvedReferenceType> types) {
        return types.stream().map(ResolvedReferenceType::describe).collect(Collectors.toList());
    }

    @Test
    void aLocalClassHasTheAncestorsItNames() {
        CompilationUnit cu =
                parse("class Shelf implements Comparable<Shelf> { public int compareTo(Shelf other) { return 0; } }"
                        + " class Rack extends Shelf { } return new Rack();");
        ClassOrInterfaceDeclaration shelf = cu.findFirst(ClassOrInterfaceDeclaration.class, c -> c.getNameAsString()
                        .equals("Shelf"))
                .get();
        ClassOrInterfaceDeclaration rack = cu.findFirst(ClassOrInterfaceDeclaration.class, c -> c.getNameAsString()
                        .equals("Rack"))
                .get();
        assertEquals(
                List.of("java.lang.Object", "java.lang.Comparable<Depot.Shelf>"),
                describe(shelf.resolve().getAncestors()));
        assertTrue(describe(rack.resolve().getAllAncestors())
                .containsAll(List.of("Depot.Shelf", "java.lang.Comparable<Depot.Shelf>")));
    }

    @Test
    void aLocalClassInheritsFieldsAndMethods() {
        CompilationUnit cu = parse("class Shelf { int bays; int width() { return 80; } }"
                + " class Rack extends Shelf { int size = bays + 1; int total() { return width() * size; } }"
                + " return new Rack().width();");
        NameExpr bays = cu.findFirst(NameExpr.class, n -> n.getNameAsString().equals("bays"))
                .get();
        assertEquals("int", bays.calculateResolvedType().describe());
        for (MethodCallExpr call : cu.findAll(MethodCallExpr.class)) {
            assertEquals("Depot.Shelf.width()", call.resolve().getQualifiedSignature());
        }
    }

    @Test
    void aLocalRecordHasTheInterfacesItNames() {
        CompilationUnit cu = parse(
                "record Label(String text) implements Comparable<Label> {"
                        + " public int compareTo(Label other) { return text.compareTo(other.text); } } return new Label(\"a\");");
        assertTrue(
                describe(cu.findFirst(RecordDeclaration.class).get().resolve().getAncestors())
                        .contains("java.lang.Comparable<Depot.Label>"));
    }

    @Test
    void aLocalClassDoesNotExtendItselfNorOneAfterIt() {
        CompilationUnit cu = parse("class Shelf extends Shelf { } class Rack extends Bay { } class Bay extends Rack { }"
                + " return null;");
        assertEquals(
                List.of(List.of(), List.of(), List.of("Depot.Rack")),
                cu.findAll(ClassOrInterfaceDeclaration.class).stream()
                        .skip(1)
                        .map(c -> describe(c.resolve().getAncestors()))
                        .collect(Collectors.toList()));
    }
}
