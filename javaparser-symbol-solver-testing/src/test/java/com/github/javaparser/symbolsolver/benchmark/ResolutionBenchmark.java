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
package com.github.javaparser.symbolsolver.benchmark;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.DataKey;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.IntegerLiteralExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.type.PrimitiveType;
import com.github.javaparser.ast.visitor.TreeVisitor;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The time taken to resolve types, for several structures of the code and several ways of using the resolver. It is not
 * a test: it is run by {@code scripts/benchmark-resolution.sh}, that compares several revisions. For that reason it uses
 * only what is available in all of them.
 * <p>
 * A revision whose cache does not notice the changes of the AST would return obsolete types after an edit. The cheapest
 * way of having the right ones is to remove them from the nodes, hence this is what {@link #edited} does for it.
 * <p>
 * Arguments: the root of the sources of the project to resolve, how many milliseconds to dedicate to each scenario (0 lists them) and,
 * optionally, a regular expression to select the scenarios, or "memory". The output is: scenario, median time in microseconds,
 * number of measurements, expressions resolved by one operation.
 */
public class ResolutionBenchmark {

    private static final boolean NOTICES_EDITS = Arrays.stream(JavaParserFacade.class.getMethods())
            .anyMatch(method -> method.getName().equals("invalidateTypes"));

    private static final Map<String, Supplier<IntSupplier>> SCENARIOS = new LinkedHashMap<>();
    private static Path sources;
    // The solver is weakly referenced by some of the caches
    private static Object keep;
    // What the current operation did that must not be measured
    private static long untimed;

    public static void main(String[] args) throws IOException {
        sources = Paths.get(args[0]);
        long budget = Long.parseLong(args[1]) * 1_000_000;
        String filter = args.length > 2 ? args[2] : ".*";
        addVisitScenarios();
        addColdScenarios();
        addRepeatedScenarios();
        addEditScenarios();
        addScenariosWithoutResolution();
        if (filter.equals("memory")) {
            measureMemory();
            return;
        }
        if (budget == 0) {
            SCENARIOS.keySet().forEach(System.out::println);
            return;
        }
        SCENARIOS.forEach((name, setUp) -> {
            if (name.matches(filter)) {
                measure(name, setUp, budget);
            }
        });
    }

    private static void measure(String name, Supplier<IntSupplier> setUp, long budget) {
        IntSupplier operation = setUp.get();
        long start = System.nanoTime();
        int resolved = 0;
        while (System.nanoTime() - start < 2 * budget) {
            resolved = operation.getAsInt();
        }
        List<Long> times = new ArrayList<>();
        start = System.nanoTime();
        while (System.nanoTime() - start < budget && times.size() < 100_000 || times.size() < 3) {
            untimed = 0;
            long before = System.nanoTime();
            resolved = operation.getAsInt();
            times.add(System.nanoTime() - before - untimed);
        }
        times.sort(null);
        System.out.printf("%s\t%.2f\t%d\t%d%n", name, times.get(times.size() / 2) / 1e3, times.size(), resolved);
        keep = null;
    }

    // ---- a visitor records the type of each node, as a transpiler does

    private static void addVisitScenarios() {
        for (int sections : new int[] {4, 8, 16, 32}) {
            String method = loops(sections);
            visit("method of " + lines(method) + " lines with nested loops, parents first", method, true);
        }
        visit("method of " + lines(loops(16)) + " lines with nested loops, children first", loops(16), false);
        for (int sections : new int[] {4, 8, 16, 32}) {
            String method = loops(sections);
            rewrite("method of " + lines(method) + " lines with nested loops", method, false);
        }
        rewrite("method of " + lines(loops(16)) + " lines, each var gets another type", loops(16), true);
        rewrite(
                "100 var, each inferred from the previous one",
                flat(100, i -> i == 0 ? "var v0 = p + 1;" : "var v" + i + " = v" + (i - 1) + " + 1;"),
                false);
        rewrite("sum of 100 terms", flat(1, i -> "int v = " + repeat(100, j -> "p", " + ") + ";"), false);
        for (int depth : new int[] {5, 10, 15, 20}) {
            visit(depth + " nested loops, each var uses the previous two", nestedLoops(depth), true);
        }
    }

    private static void visit(String name, String code, boolean isParentFirst) {
        SCENARIOS.put("visit: " + name, () -> {
            JavaParser parser = parser(solver());
            return () -> {
                CompilationUnit cu = parseUntimed(parser, code);
                Map<Node, ResolvedType> types = new IdentityHashMap<>();
                TreeVisitor visitor = new TreeVisitor() {
                    @Override
                    public void process(Node node) {
                        if (node instanceof Expression) {
                            try {
                                types.put(node, ((Expression) node).calculateResolvedType());
                            } catch (RuntimeException e) {
                                // it has no type, such as the name of a class
                            }
                        }
                    }
                };
                if (isParentFirst) {
                    visitor.visitPreOrder(cu);
                } else {
                    visitor.visitPostOrder(cu);
                }
                return types.size();
            };
        });
    }

    private static void rewrite(String name, String code, boolean isWidening) {
        SCENARIOS.put("rewrite: " + name, () -> {
            JavaParser parser = parser(solver());
            CompilationUnit example = parse(parser, code);
            new Rewriter(isWidening).rewrite(example);
            List<String> expected = types(parse(parser(solver()), example.toString()));
            List<String> actual = types(example);
            long obsolete = IntStream.range(0, expected.size())
                    .filter(i -> !expected.get(i).equals(actual.get(i)))
                    .count();
            if (obsolete > 0) {
                System.err.println(name + ": " + obsolete + " wrong types out of " + expected.size());
            }
            return () -> {
                CompilationUnit cu = parseUntimed(parser, code);
                Rewriter rewriter = new Rewriter(isWidening);
                rewriter.rewrite(cu);
                return rewriter.resolved;
            };
        });
    }

    /**
     * It does what the rewriter of a transpiler does: starting from the innermost nodes, the types of the operands decide what
     * an expression is replaced with, and which of them are converted.
     */
    private static class Rewriter {
        private final boolean isWidening;
        private int resolved;

        private Rewriter(boolean isWidening) {
            this.isWidening = isWidening;
        }

        private void rewrite(Node node) {
            for (Node child : new ArrayList<>(node.getChildNodes())) {
                rewrite(child);
            }
            if (node instanceof NameExpr && ((NameExpr) node).getNameAsString().equals("limit")) {
                node.replace(new MethodCallExpr("getLimit"));
            } else if (node instanceof BinaryExpr) {
                rewriteBinary((BinaryExpr) node);
            } else if (node instanceof AssignExpr) {
                typeOf(((AssignExpr) node).getTarget());
                typeOf(((AssignExpr) node).getValue());
            } else if (node instanceof MethodCallExpr) {
                ((MethodCallExpr) node).getScope().ifPresent(this::typeOf);
                ((MethodCallExpr) node).getArguments().forEach(this::typeOf);
            } else if (node instanceof VariableDeclarator) {
                ((VariableDeclarator) node).getInitializer().ifPresent(this::typeOf);
            }
        }

        private void rewriteBinary(BinaryExpr binary) {
            String left = typeOf(binary.getLeft());
            String right = typeOf(binary.getRight());
            String method = binary.getOperator() == BinaryExpr.Operator.PLUS
                    ? "add"
                    : binary.getOperator() == BinaryExpr.Operator.MINUS
                            ? "subtract"
                            : binary.getOperator() == BinaryExpr.Operator.MULTIPLY ? "multiply" : null;
            if (method == null) {
                return;
            }
            boolean isLong = isWidening || left.equals("long") || right.equals("long");
            MethodCallExpr call = new MethodCallExpr(method);
            binary.replace(call);
            call.addArgument(convert(binary.getLeft(), isLong && !left.equals("long")));
            call.addArgument(convert(binary.getRight(), isLong && !right.equals("long")));
            typeOf(call);
        }

        private Expression convert(Expression expression, boolean isNeeded) {
            return isNeeded ? new CastExpr(PrimitiveType.longType(), expression) : expression;
        }

        private String typeOf(Expression expression) {
            try {
                String type = expression.calculateResolvedType().describe();
                resolved++;
                return type;
            } catch (RuntimeException e) {
                // it has no type, such as the name of a class
                return "";
            }
        }
    }

    private static int lines(String code) {
        return code.split("\n").length;
    }

    /** A single method: each section nests from one to five levels, and has a var at each of them. */
    private static String loops(int sections) {
        StringBuilder code = new StringBuilder(
                "import java.util.*;\nclass A {\nint limit;\n"
                        + "int getLimit() { return limit; }\nint add(int a, int b) { return 0; }\nlong add(long a, long b) { return 0; }\n"
                        + "int multiply(int a, int b) { return 0; }\nlong multiply(long a, long b) { return 0; }\n"
                        + "int subtract(int a, int b) { return 0; }\nlong subtract(long a, long b) { return 0; }\n"
                        + "long m(int p, List<String> names, Map<String, List<Integer>> map) {\nlong total = 0;\nvar a = p + 1;\n");
        for (int i = 0; i < sections; i++) {
            String[] levels = {
                "for (int i# = 0; i# < limit; i#++) {\nvar b# = a + i#;\ntotal += b# * 2;\n",
                "for (String s# : names) {\nvar c# = s#.length() + b#;\ntotal = Math.max(total, c#);\n",
                "if (c# > a && map.containsKey(s#)) {\nvar d# = map.get(s#);\n",
                "while (d#.size() > i#) {\nvar e# = d#.get(i#) + c#;\ntotal += e# * b#;\n",
                "for (var f# : d#) {\nvar g# = f# + e#;\ntotal -= g# + s#.substring(i#).trim().length();\n"
            };
            int depth = i * 3 % levels.length + 1;
            for (int level = 0; level < depth; level++) {
                code.append(levels[level].replace("#", String.valueOf(i)));
            }
            code.append(repeat(depth, level -> "}\n", ""));
            code.append("var h# = total + a;\ntotal = h# - p;\n".replace("#", String.valueOf(i)));
        }
        return code.append("return total;\n}\n}\n").toString();
    }

    private static String nestedLoops(int depth) {
        return "class A {\nvoid m(int p) {\nvar v0 = p;\nvar v1 = p + 1;\n"
                + repeat(
                        depth,
                        i -> ("for (int i# = 0; i# < v" + (i + 1) + "; i#++) {\nvar v" + (i + 2) + " = v" + (i + 1)
                                        + " + v" + i + ";\n")
                                .replace("#", String.valueOf(i)),
                        "")
                + repeat(depth, i -> "}\n", "") + "}\n}\n";
    }

    // ---- everything is resolved once, starting from the source

    private static void addColdScenarios() {
        cold("snippet, a new solver each time", () -> SNIPPET, true);
        for (int size : new int[] {25, 100, 200}) {
            cold(size + " independent statements", () -> flat(size, i -> "int v" + i + " = f + p;"), false);
        }
        cold("500 independent statements", () -> flat(500, i -> "int v" + i + " = f + p;"), false);
        cold(
                "500 statements, each uses the previous variable",
                () -> flat(500, i -> i == 0 ? "int v0 = p;" : "int v" + i + " = v" + (i - 1) + " + f;"),
                false);
        cold(
                "200 var, each inferred from the previous one",
                () -> flat(200, i -> i == 0 ? "var v0 = p;" : "var v" + i + " = v" + (i - 1) + ";"),
                false);
        cold("100 nested blocks", () -> nested(100), false);
        cold("sum of 300 terms", () -> flat(1, i -> "int v = " + repeat(300, j -> "p", " + ") + ";"), false);
        cold(
                "chain of 100 calls",
                () -> flat(1, i -> "Object v = new StringBuilder()" + repeat(100, j -> ".append(p)", "") + ";"),
                false);
        cold("12 nested calls of an overloaded method", () -> flat(1, i -> nestedCalls(12)), false);
        cold("4 nested lambdas", () -> flat(1, i -> nestedLambdas(4)), false);
        cold(
                "40 streams with lambdas",
                () -> flat(
                        40,
                        i -> "Object v" + i + " = l.stream().filter(x -> x.length() > p).map(x -> x + f)"
                                + ".collect(Collectors.toList());"),
                false);
        cold("class with 300 fields and 300 methods", () -> wide(300), false);
        cold("field inherited through 40 classes", () -> hierarchy(40), false);
        cold("300 names that do not exist", () -> flat(300, i -> "use(unknown" + i % 10 + ");"), false);
        SCENARIOS.put("cold: a single type of 300 statements", () -> {
            JavaParser parser = parser(solver());
            String code = flat(300, i -> "int v" + i + " = f + p;");
            return () -> resolve(last(parse(parser, code).findAll(NameExpr.class)));
        });
        SCENARIOS.put("cold: 60 real source files", () -> () -> {
            TypeSolver solver = projectSolver();
            JavaParser parser = parser(solver);
            keep = solver;
            int resolved = 0;
            for (Path file : realFiles().subList(0, 60)) {
                resolved += resolveAll(parse(parser, read(file)));
            }
            return resolved;
        });
    }

    private static void cold(String name, Supplier<String> code, boolean isSolverNew) {
        SCENARIOS.put("cold: " + name, () -> {
            String source = code.get();
            TypeSolver shared = new CombinedTypeSolver(new ReflectionTypeSolver());
            return () -> {
                TypeSolver solver = isSolverNew ? new CombinedTypeSolver(new ReflectionTypeSolver()) : shared;
                keep = solver;
                return resolveAll(parse(parser(solver), source));
            };
        });
    }

    // ---- what is already known is asked again

    private static void addRepeatedScenarios() {
        SCENARIOS.put("again: all the types of 300 statements", () -> {
            CompilationUnit cu = resolved(flat(300, i -> "int v" + i + " = f + p;"));
            return () -> resolveAll(cu);
        });
        SCENARIOS.put("again: one type inside 200 nested blocks", () -> {
            CompilationUnit cu = resolved(nested(200));
            Expression innermost = last(cu.findAll(NameExpr.class));
            return () -> resolve(innermost);
        });
        SCENARIOS.put("again: 300 names that do not exist", () -> {
            CompilationUnit cu = resolved(flat(300, i -> "use(unknown" + i % 10 + ");"));
            return () -> resolveAll(cu);
        });
        SCENARIOS.put("again: declarations (resolve) of 200 calls", () -> {
            CompilationUnit cu = resolved(flat(200, i -> "f(p);"));
            List<MethodCallExpr> calls = cu.findAll(MethodCallExpr.class);
            return () -> {
                calls.forEach(MethodCallExpr::resolve);
                return calls.size();
            };
        });
    }

    // ---- something is edited before each request

    private static void addEditScenarios() {
        edit("a literal, then its statement", wide(300), cu -> literal(cu), cu -> resolve(statementOf(cu, 5)));
        edit("a literal, then everything", wide(300), cu -> literal(cu), ResolutionBenchmark::resolveAll);
        edit(
                "the 1st of 150 variables, then the last use",
                flat(150, i -> "int v" + i + " = v0;"),
                cu -> variable(cu),
                cu -> resolve(last(cu.findAll(NameExpr.class))));
        edit(
                "the 1st of 150 variables, then everything",
                flat(150, i -> "int v" + i + " = v0;"),
                cu -> variable(cu),
                ResolutionBenchmark::resolveAll);
        edit(
                "a literal under 200 blocks, then the same expression",
                nested(200),
                cu -> literal(cu),
                cu -> resolve(last(cu.findAll(NameExpr.class))));
        edit("a field nobody uses, then one type", wide(300), cu -> field(cu, 299), cu -> resolve(statementOf(cu, 5)));
        edit("a field nobody uses, then everything", wide(300), cu -> field(cu, 299), ResolutionBenchmark::resolveAll);
        edit(
                "a field used everywhere, then everything",
                wide(300),
                cu -> field(cu, 0),
                ResolutionBenchmark::resolveAll);
        edit(
                "a field nobody uses, then one type of a body of 300 statements",
                flat(300, i -> "int v" + i + " = p;"),
                cu -> field(cu, 0),
                cu -> resolve(last(cu.findAll(NameExpr.class))));
        edit(
                "an import nobody uses, then everything",
                wide(300),
                cu -> replaceImport(cu),
                ResolutionBenchmark::resolveAll);
        edit(
                "a method added and another removed, then everything",
                wide(300),
                cu -> replaceMethod(cu),
                ResolutionBenchmark::resolveAll);
        edit("the superclass, then one type", wide(300), cu -> superclass(cu), cu -> resolve(statementOf(cu, 5)));
        edit("the superclass, then everything", wide(300), cu -> superclass(cu), ResolutionBenchmark::resolveAll);
        SCENARIOS.put("edit: rewriting 200 expressions, one at a time", () -> {
            String code = flat(200, i -> "use(f + v);").replace("int m(", "long v; int m(");
            JavaParser parser = parser(solver());
            return () -> {
                CompilationUnit cu = parse(parser, code);
                int resolved = 0;
                for (MethodCallExpr call : cu.findAll(MethodCallExpr.class)) {
                    // as a transpiler does: the type of an expression decides what it is replaced with
                    resolved += resolve(call.getArgument(0));
                    call.setArgument(0, new MethodCallExpr("f", new NameExpr("p")));
                    edited(cu);
                    resolved += resolve(call.getArgument(0));
                }
                return resolved;
            };
        });
        SCENARIOS.put("edit: the same, adding a field each time", () -> {
            String code = flat(200, i -> "use(f + v);").replace("int m(", "long v; int m(");
            JavaParser parser = parser(solver());
            return () -> {
                CompilationUnit cu = parse(parser, code);
                int resolved = 0;
                for (MethodCallExpr call : cu.findAll(MethodCallExpr.class)) {
                    resolved += resolve(call.getArgument(0));
                    cu.getType(0).addField("int", "g" + resolved);
                    call.setArgument(0, new NameExpr("g" + resolved));
                    edited(cu);
                    resolved += resolve(call.getArgument(0));
                }
                return resolved;
            };
        });
        SCENARIOS.put("edit: a real source file, then everything", () -> {
            TypeSolver solver = projectSolver();
            Path file = sources.resolve("com/github/javaparser/symbolsolver/JavaSymbolSolver.java");
            CompilationUnit cu = parse(parser(solver), read(file));
            resolveAll(cu);
            int[] count = {0};
            return () -> {
                keep = solver;
                cu.findFirst(com.github.javaparser.ast.expr.StringLiteralExpr.class)
                        .get()
                        .setString("s" + count[0]++);
                edited(cu);
                return resolveAll(cu);
            };
        });
    }

    private interface Edit {
        void apply(CompilationUnit cu);
    }

    private interface Request {
        int apply(CompilationUnit cu);
    }

    private static void edit(String name, String code, Edit edit, Request request) {
        SCENARIOS.put("edit: " + name, () -> {
            CompilationUnit cu = resolved(code);
            for (int i = 0; i < 2; i++) {
                edit.apply(cu);
                edited(cu);
                check(cu);
            }
            return () -> {
                edit.apply(cu);
                edited(cu);
                return request.apply(cu);
            };
        });
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void edited(CompilationUnit cu) {
        if (NOTICES_EDITS) {
            return;
        }
        cu.walk(node -> {
            for (DataKey key : new ArrayList<>(node.getDataKeys())) {
                if (node.getData(key) instanceof ResolvedType) {
                    node.removeData(key);
                }
            }
        });
    }

    /** What is measured has to be right: the types have to be the ones of the same code parsed again. */
    private static void check(CompilationUnit cu) {
        List<String> expected = types(parse(parser(solver()), cu.toString()));
        List<String> actual = types(cu);
        if (!expected.equals(actual)) {
            throw new IllegalStateException("The types are obsolete");
        }
    }

    private static List<String> types(CompilationUnit cu) {
        return cu.findAll(Expression.class).stream()
                .map(expression -> {
                    try {
                        return expression.calculateResolvedType().describe();
                    } catch (RuntimeException e) {
                        return e.getClass().getSimpleName();
                    }
                })
                .collect(Collectors.toList());
    }

    // It changes at each call, so that each edit is a real one
    private static int counter;

    private static void literal(CompilationUnit cu) {
        last(cu.findAll(IntegerLiteralExpr.class)).setInt(counter++ % 1000);
    }

    private static void variable(CompilationUnit cu) {
        cu.findFirst(VariableDeclarator.class, v -> v.getNameAsString().equals("v0"))
                .get()
                .setType(counter++ % 2 == 0 ? "long" : "int");
    }

    private static void field(CompilationUnit cu, int index) {
        FieldDeclaration field = cu.getType(0).getFields().get(index);
        field.getVariable(0).setType(counter++ % 2 == 0 ? "long" : "int");
    }

    private static void replaceImport(CompilationUnit cu) {
        cu.getImport(0).setName("java.util.concurrent." + (counter++ % 2 == 0 ? "Future" : "Phaser"));
    }

    private static void replaceMethod(CompilationUnit cu) {
        BodyDeclaration<?> old = last(cu.getType(0).getMembers());
        old.remove();
        cu.getType(0).addMethod("added" + counter++ % 2);
    }

    private static void superclass(CompilationUnit cu) {
        cu.getType(0)
                .asClassOrInterfaceDeclaration()
                .setExtendedType(
                        0,
                        parser(new ReflectionTypeSolver())
                                .parseClassOrInterfaceType(counter++ % 2 == 0 ? "Thread" : "Number")
                                .getResult()
                                .get());
    }

    // ---- what is paid without using the resolver, or without benefiting from it

    private static void addScenariosWithoutResolution() {
        SCENARIOS.put("overhead: parsing a source file", () -> {
            JavaParser parser = parser(solver());
            String code = read(sources.resolve("com/github/javaparser/symbolsolver/JavaSymbolSolver.java"));
            return () -> parse(parser, code).getChildNodes().size();
        });
        SCENARIOS.put("overhead: 1000 edits, nothing was resolved", () -> {
            CompilationUnit cu = parse(parser(solver()), nested(100));
            return () -> renameNames(cu, 1000);
        });
        SCENARIOS.put("overhead: 1000 edits, everything was resolved", () -> {
            CompilationUnit cu = resolved(nested(100));
            return () -> renameNames(cu, 1000);
        });
        SCENARIOS.put("overhead: 1000 fields renamed", () -> {
            CompilationUnit cu = resolved(wide(100));
            List<FieldDeclaration> fields = cu.getType(0).getFields();
            return () -> {
                for (int i = 0; i < 1000; i++) {
                    fields.get(i % fields.size()).getVariable(0).setName("n" + i);
                }
                return 0;
            };
        });
        SCENARIOS.put("overhead: cloning a resolved AST", () -> {
            CompilationUnit cu = resolved(wide(300));
            return () -> cu.clone().getChildNodes().size();
        });
    }

    /** The heap retained by the project once resolved is printed instead of a time. */
    private static void measureMemory() {
        long before = usedHeap();
        TypeSolver solver = projectSolver();
        JavaParser parser = parser(solver);
        List<Object> units = new ArrayList<>();
        for (Path file : realFiles().subList(0, 60)) {
            units.add(parse(parser, read(file)));
        }
        long parsed = usedHeap();
        units.forEach(cu -> resolveAll((CompilationUnit) cu));
        long resolved = usedHeap();
        keep = Arrays.asList(solver, units);
        System.out.printf("memory: 60 files parsed (KB)\t%d\t1\t0%n", (parsed - before) / 1024);
        System.out.printf("memory: 60 files resolved (KB)\t%d\t1\t0%n", (resolved - before) / 1024);
    }

    private static long usedHeap() {
        for (int i = 0; i < 4; i++) {
            System.gc();
        }
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    private static int renameNames(CompilationUnit cu, int count) {
        List<NameExpr> names = cu.findAll(NameExpr.class);
        for (int i = 0; i < count; i++) {
            names.get(i % names.size()).setName(counter++ % 2 == 0 ? "p" : "q");
        }
        return 0;
    }

    // ---- the code

    private static final String SNIPPET = "import java.util.*; import java.util.stream.*; import java.math.*;"
            + " class E { String name; int age; Map<String, List<Integer>> m;"
            + " Object eval(String s, List<String> l, BigDecimal b, int i) {"
            + " var r = l.stream().filter(x -> x.length() > i).map(x -> x + s).collect(Collectors.toList());"
            + " int t = m.get(s).get(0) + age * 2; String u = name.trim().concat(s).substring(1, t);"
            + " if (u.isEmpty() && b.compareTo(BigDecimal.ONE) > 0) { return b.add(BigDecimal.valueOf(i)).multiply(b); }"
            + " return foo(r.size() + u.length()); } int foo(int x) { return Math.max(x, age); } }";

    private static String type(String members, String body) {
        return "import java.util.concurrent.Future; import java.util.*; import java.util.stream.*;"
                + " class A extends Object { int f; List<String> l; " + members
                + " int f(int i) { return i; } long f(long i) { return i; } String f(String s) { return s; }"
                + " void use(Object o) { } int add(int a, int b) { return a; } int m(int p) { " + body
                + " return 0; } }";
    }

    private static String repeat(int count, IntFunction<String> element, String separator) {
        return IntStream.range(0, count).mapToObj(element).collect(Collectors.joining(separator));
    }

    private static String flat(int statements, IntFunction<String> statement) {
        return type("", repeat(statements, statement, " "));
    }

    private static String nested(int depth) {
        return type("", repeat(depth, i -> "{ use(f + p + 1);", " ") + repeat(depth, i -> "}", " "));
    }

    private static String nestedCalls(int depth) {
        return "Object v = " + repeat(depth, i -> "f(", "") + "p" + repeat(depth, i -> ")", "") + ";";
    }

    private static String nestedLambdas(int depth) {
        return "Object v = " + repeat(depth, i -> "l.stream().map(x" + i + " -> ", "") + "x0.length() + p"
                + repeat(depth, i -> ").collect(Collectors.toList())", "") + ";";
    }

    /** The field f is used by all the methods, and the last field by none of them. */
    private static String wide(int count) {
        return type(
                repeat(
                        count,
                        i -> "int f" + i + "; int g" + i + "(int q) { int t = f" + i / 2
                                + " + f; return f(t) + q + 1; }",
                        " "),
                "use(f + 1);");
    }

    private static String hierarchy(int depth) {
        return "class C0 { long top; int call(int i) { return i; } } "
                + repeat(depth, i -> "class C" + (i + 1) + " extends C" + i + " { int n" + i + "; }", " ")
                + " class A extends C" + depth + " { void m() { "
                + repeat(20, i -> "long v" + i + " = top + call(1);", " ")
                + " } }";
    }

    // ---- utilities

    private static Expression statementOf(CompilationUnit cu, int method) {
        return cu.getType(0)
                .getMethods()
                .get(method)
                .findFirst(com.github.javaparser.ast.stmt.ReturnStmt.class)
                .get()
                .getExpression()
                .get();
    }

    private static <T> T last(List<T> list) {
        return list.get(list.size() - 1);
    }

    private static TypeSolver solver() {
        return new CombinedTypeSolver(new ReflectionTypeSolver());
    }

    private static ParserConfiguration configuration() {
        return new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17);
    }

    private static TypeSolver projectSolver() {
        // The sources come first: the classpath has the classes of the revision being measured, that can be different.
        // It is needed for the other ones, such as the ones of Guava.
        CombinedTypeSolver solver = new CombinedTypeSolver();
        solver.add(new JavaParserTypeSolver(sources, configuration()));
        Path core = Paths.get(sources.toString().replace("javaparser-symbol-solver-core", "javaparser-core"));
        if (!core.equals(sources)) {
            solver.add(new JavaParserTypeSolver(core, configuration()));
        }
        solver.add(new ReflectionTypeSolver(false));
        return solver;
    }

    private static List<Path> realFiles() {
        try (Stream<Path> files = Files.walk(sources.resolve("com/github/javaparser/symbolsolver"))) {
            return files.filter(path -> path.toString().endsWith(".java"))
                    .sorted()
                    .collect(Collectors.toList());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String read(Path file) {
        try {
            return new String(Files.readAllBytes(file));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JavaParser parser(TypeSolver solver) {
        return new JavaParser(configuration().setSymbolResolver(new JavaSymbolSolver(solver)));
    }

    private static CompilationUnit parse(JavaParser parser, String code) {
        return parser.parse(code).getResult().get();
    }

    private static CompilationUnit parseUntimed(JavaParser parser, String code) {
        long before = System.nanoTime();
        CompilationUnit cu = parse(parser, code);
        untimed += System.nanoTime() - before;
        return cu;
    }

    private static CompilationUnit resolved(String code) {
        CompilationUnit cu = parse(parser(solver()), code);
        resolveAll(cu);
        return cu;
    }

    private static int resolveAll(Node node) {
        int resolved = 0;
        for (Expression expression : node.findAll(Expression.class)) {
            resolved += resolve(expression);
        }
        return resolved;
    }

    private static int resolve(Expression expression) {
        try {
            return expression.calculateResolvedType() == null ? 0 : 1;
        } catch (RuntimeException | StackOverflowError e) {
            return 0;
        }
    }
}
