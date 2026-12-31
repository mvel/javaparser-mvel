/*
 * Copyright (C) 2013-2026 The JavaParser Team.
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
import static org.junit.jupiter.api.Assertions.fail;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Issue #24: Symbol solver cannot resolve generic type parameters of local classes.
 * Tests var type inference, generic field access, and cross-lambda propagation
 * in the presence of local class declarations.
 */
class Issue24LocalClassGenericsTest {

    private JavaParser javaParser;

    @BeforeEach
    void setup() {
        JavaParserFacade.clearInstances();
        ParserConfiguration configuration = new ParserConfiguration()
                                                    .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                                                    .setSymbolResolver(new JavaSymbolSolver(new ReflectionTypeSolver()));
        javaParser = new JavaParser(configuration);
    }

    private CompilationUnit parse(String code) {
        return javaParser.parse(code).getResult().get();
    }

    @Test
    void forEachElementTypeFromLocalClassExtendingGenericCollection() {
        String code = "import java.util.ArrayList;\n"
                      + "class Top {\n"
                      + "    void eval() {\n"
                      + "        class A { int v = 1; }\n"
                      + "        class L extends ArrayList<A> {}\n"
                      + "        L l = new L();\n"
                      + "        for (var a : l) {\n"
                      + "            System.out.println(a.v);\n"
                      + "        }\n"
                      + "    }\n"
                      + "}";

        CompilationUnit cu = parse(code);
        FieldAccessExpr fieldAccess = cu.findFirst(FieldAccessExpr.class,
                                                   fa -> fa.getNameAsString().equals("v") && fa.getScope().toString().equals("a")).get();
        ResolvedType scopeType = fieldAccess.getScope().calculateResolvedType();
        assertEquals("A", scopeType.asReferenceType().getTypeDeclaration().get().getName());
    }

    @Test
    void genericFieldAccessThroughLocalClass() {
        String code = "class Top {\n"
                      + "    void eval() {\n"
                      + "        class A { int v = 1; }\n"
                      + "        class Box<X> { X item; }\n"
                      + "        Box<A> box = new Box<>();\n"
                      + "        System.out.println(box.item.v);\n"
                      + "    }\n"
                      + "}";

        CompilationUnit cu = parse(code);
        FieldAccessExpr boxItem = cu.findFirst(FieldAccessExpr.class,
                                               fa -> fa.getNameAsString().equals("item")).get();
        ResolvedType itemType = boxItem.calculateResolvedType();
        assertEquals("A", itemType.asReferenceType().getTypeDeclaration().get().getName());
    }

    @Test
    void forEachWithExplicitLocalClassType() {
        String code = "import java.util.ArrayList;\n"
                      + "class Top {\n"
                      + "    void eval() {\n"
                      + "        class A { int v = 1; }\n"
                      + "        class L extends ArrayList<A> {}\n"
                      + "        L l = new L();\n"
                      + "        for (A a : l) {\n"
                      + "            System.out.println(a.v);\n"
                      + "        }\n"
                      + "    }\n"
                      + "}";

        CompilationUnit cu = parse(code);
        FieldAccessExpr fieldAccess = cu.findFirst(FieldAccessExpr.class,
                                                   fa -> fa.getNameAsString().equals("v") && fa.getScope().toString().equals("a")).get();
        ResolvedType scopeType = fieldAccess.getScope().calculateResolvedType();
        assertEquals("A", scopeType.asReferenceType().getTypeDeclaration().get().getName());
    }

    @Test
    void crossLambdaTypePropagation() {
        String code = "import java.util.*;\n"
                      + "import java.util.stream.*;\n"
                      + "class Top {\n"
                      + "    String overloaded(String s) { return s; }\n"
                      + "    int overloaded(int i) { return i; }\n"
                      + "    void eval() {\n"
                      + "        List<String> list = new ArrayList<>();\n"
                      + "        list.stream().map(x -> x.trim()).map(x -> overloaded(x));\n"
                      + "    }\n"
                      + "}";

        CompilationUnit cu = parse(code);
        List<MethodCallExpr> overloadedCalls = cu.findAll(MethodCallExpr.class,
                                                          mc -> mc.getNameAsString().equals("overloaded"));
        assertEquals(1, overloadedCalls.size());
        assertEquals("java.lang.String", overloadedCalls.get(0).resolve().getReturnType().describe());
    }
}
