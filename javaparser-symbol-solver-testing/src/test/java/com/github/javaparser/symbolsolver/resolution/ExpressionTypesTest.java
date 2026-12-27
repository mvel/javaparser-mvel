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

import org.junit.jupiter.api.Test;

/** Types of operators, arrays, conditional expressions and {@code this}, as computed by javac. */
class ExpressionTypesTest {

    private static final String VARS =
            "Integer I = 1; Long L = 1L; Double D = 1d; Character C = 'c'; Boolean Z = true; byte b = 1; short s = 1;"
                    + " long l = 1; boolean z = true; String str = null; ";

    @Test
    void arithmeticOnBoxedTypesIsPrimitive() {
        assertProbesInBody(
                VARS
                        + "probe(I + I); probe(x + I); probe(C + C); probe(I * L); probe(I - D); probe(L % I); probe(D / D);",
                "int",
                "int",
                "int",
                "long",
                "double",
                "long",
                "double");
    }

    @Test
    void bitwiseOperators() {
        assertProbesInBody(
                VARS + "probe(Z & z); probe(z | Z); probe(Z ^ Z); probe(I & I); probe(L | x); probe(b & b);",
                "boolean",
                "boolean",
                "boolean",
                "int",
                "long",
                "int");
    }

    @Test
    void bitwiseComplementIsPromoted() {
        assertProbesInBody(
                VARS + "probe(~b); probe(~I); probe(~s); probe(~l); probe(~L);", "int", "int", "int", "long", "long");
    }

    @Test
    void compoundAssignmentAndIncrementKeepTheTypeOfTheVariable() {
        assertProbesInBody(
                VARS + "probe(b += 2); probe(b++); probe(I++); probe(str += 1);",
                "byte",
                "byte",
                "java.lang.Integer",
                "java.lang.String");
    }

    @Test
    void stringConcatenation() {
        assertProbesInBody(
                VARS + "probe(str + x); probe(x + str); probe(null + str); probe(1 + 2 + str); probe(o + str);",
                "java.lang.String",
                "java.lang.String",
                "java.lang.String",
                "java.lang.String",
                "java.lang.String");
    }

    @Test
    void conditionalWithNullAndAPrimitive() {
        assertProbesInBody(
                VARS + "probe(z ? null : 1); probe(z ? 'c' : null); probe(z ? null : I); probe(z ? str : null);",
                "java.lang.Integer",
                "java.lang.Character",
                "java.lang.Integer",
                "java.lang.String");
    }

    @Test
    void deeplyNestedConditionals() {
        StringBuilder nested = new StringBuilder("1");
        for (int i = 0; i < 40; i++) {
            nested.insert(0, "x > " + i + " ? " + i + " : (").append(")");
        }
        assertProbesInBody("probe(" + nested + ");", "int");
    }

    @Test
    void cloneOfAnArray() {
        assertProbesInBody(
                "int[] a = null; String[][] sa = null; probe(a.clone()); probe(sa.clone()); probe(sa.clone()[0].length);"
                        + " probe(sa.clone()[0][0].length()); probe(a.getClass().getName()); probe(a.hashCode());",
                "int[]",
                "java.lang.String[][]",
                "int",
                "int",
                "java.lang.String",
                "int");
    }

    @Test
    void arrayInitializers() {
        assertProbesInBody(
                "int[] a = {1}; String[][] sa = {{\"a\"}}; Object n = new long[][] {{1}}; String t[] = {null};");
        com.github.javaparser.ast.CompilationUnit cu = parse(
                "class A { String[] f = {null}; void m() { int[][] a = {{1}}; Object n = new long[][] {{1}}; } }");
        org.junit.jupiter.api.Assertions.assertEquals(
                java.util.Arrays.asList("java.lang.String[]", "int[][]", "int[]", "long[][]", "long[]"),
                cu.findAll(com.github.javaparser.ast.expr.ArrayInitializerExpr.class).stream()
                        .map(e -> e.calculateResolvedType().describe())
                        .collect(java.util.stream.Collectors.toList()));
    }

    @Test
    void fieldsOfATypeVariable() {
        assertProbes(
                "class A<Q> { static class N { int v; N next; } <T extends N> void m(T t, java.util.List<T> l) {"
                        + " probe(t.v); probe(t.next.v); probe(l.get(0).v); } }",
                "int",
                "int",
                "int");
    }

    @Test
    void qualifiedThisOfAnInnerClass() {
        assertProbes(
                "class A { long x; class B { int x; class C { String x; void m() {"
                        + " probe(x); probe(this.x); probe(B.this.x); probe(A.this.x); probe(A.this); } } } }",
                "java.lang.String",
                "java.lang.String",
                "int",
                "long",
                "A");
    }

    @Test
    void qualifiedThisDoesNotMatchASuffixOfTheName() {
        assertProbes("class List { int v; class MyList { String v; void m() { probe(List.this.v); } } }", "int");
    }

    @Test
    void qualifiedThisInAnAnonymousSubclass() {
        assertProbes(
                "class A { int v; void m() { new A() { String w; void n() { probe(A.this.v); probe(A.this); } }; } }",
                "int",
                "A");
    }

    @Test
    void inheritedFieldWithAGenericArrayType() {
        assertProbes(
                "class B<T> { T[] arr; T val; java.util.List<T[]> l; }"
                        + " class A extends B<String> { void m() { probe(arr); probe(arr[0].length()); probe(val.length()); } }",
                "java.lang.String[]",
                "int",
                "int");
    }

    @Test
    void readingFromALowerBoundedList() {
        assertProbesInBody(
                "List<? super Integer> l = null; List<? extends Number> e = null; probe(l.get(0).hashCode());"
                        + " probe(e.get(0).intValue());",
                "int",
                "int");
    }
}
