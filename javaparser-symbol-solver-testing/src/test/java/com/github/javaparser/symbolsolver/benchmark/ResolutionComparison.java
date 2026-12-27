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
import com.github.javaparser.Range;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import com.sun.source.tree.AnnotationTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.IdentifierTree;
import com.sun.source.tree.MemberSelectTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.TreePath;
import com.sun.source.util.TreePathScanner;
import com.sun.source.util.Trees;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.type.TypeKind;
import javax.lang.model.type.TypeMirror;
import javax.tools.Diagnostic;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Prints the types of all the expressions of a project, according to the symbol solver and according to javac. It is not
 * a test: it is run by {@code scripts/compare-resolution.sh}, that compares what two revisions find. For that reason it
 * uses only what is available in both of them.
 * <p>
 * Arguments: the roots of the sources, separated by {@link File#pathSeparator}; optionally, the root of other sources
 * that they use, such as the generated ones, whose expressions are not printed. The output is:
 * position, kind of expression, code, type found by the symbol solver, type found by javac (empty if it has none, as for
 * the name of a class).
 */
public class ResolutionComparison {

    public static void main(String[] args) throws IOException {
        List<Path> roots =
                Arrays.stream(args[0].split(File.pathSeparator)).map(Paths::get).collect(Collectors.toList());
        List<Path> files = new ArrayList<>();
        for (Path root : roots) {
            try (Stream<Path> all = Files.walk(root)) {
                all.filter(path -> path.toString().endsWith(".java")).sorted().forEach(files::add);
            }
        }
        String sourcePath = args[0];
        if (args.length > 1) {
            roots.add(Paths.get(args[1]));
            sourcePath += File.pathSeparator + args[1];
        }
        Map<Path, Map<String, String>> expected = typesOfJavac(sourcePath, files);

        // The positions of javac count a tab as a single character
        ParserConfiguration configuration = new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setTabSize(1);
        CombinedTypeSolver solver = new CombinedTypeSolver();
        roots.forEach(root -> solver.add(new JavaParserTypeSolver(root, configuration)));
        solver.add(new ReflectionTypeSolver(false));
        JavaParser parser = new JavaParser(configuration.setSymbolResolver(new JavaSymbolSolver(solver)));
        PrintStream out = new PrintStream(System.out, false, "UTF-8");
        for (Path file : files) {
            CompilationUnit cu = parser.parse(file).getResult().get();
            for (Expression expression : cu.findAll(Expression.class)) {
                String type;
                try {
                    type = expression.calculateResolvedType().describe();
                } catch (RuntimeException | StackOverflowError e) {
                    type = "UNRESOLVED";
                }
                Range range = expression.getRange().get();
                String position = range.begin.line + ":" + range.begin.column + "-" + range.end.line + ":"
                        + (range.end.column + 1);
                String code = expression.toString().replaceAll("\\s+", " ");
                out.println(String.join(
                        "\t",
                        file.getFileName() + ":" + position,
                        expression.getClass().getSimpleName(),
                        code.substring(0, Math.min(code.length(), 120)),
                        type,
                        expected.get(file).getOrDefault(position, "")));
            }
        }
        out.flush();
    }

    private static Map<Path, Map<String, String>> typesOfJavac(String sourcePath, List<Path> files) throws IOException {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        StandardJavaFileManager fileManager = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8);
        List<String> options = Arrays.asList("-proc:none", "-nowarn", "--release", "17", "-sourcepath", sourcePath);
        JavacTask task = (JavacTask) compiler.getTask(
                new StringWriter(),
                fileManager,
                diagnostic -> {
                    if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                        System.err.println("javac: " + diagnostic);
                    }
                },
                options,
                null,
                fileManager.getJavaFileObjectsFromFiles(
                        files.stream().map(Path::toFile).collect(Collectors.toList())));
        List<CompilationUnitTree> units = new ArrayList<>();
        task.parse().forEach(units::add);
        task.analyze();
        Trees trees = Trees.instance(task);
        Map<Path, Map<String, String>> types = new HashMap<>();
        for (CompilationUnitTree unit : units) {
            types.put(Paths.get(unit.getSourceFile().toUri()), typesOfJavac(unit, trees));
        }
        return files.stream().collect(Collectors.toMap(file -> file, file -> types.get(file.toAbsolutePath())));
    }

    private static Map<String, String> typesOfJavac(CompilationUnitTree unit, Trees trees) {
        Map<String, String> types = new HashMap<>();
        SourcePositions positions = trees.getSourcePositions();
        new TreePathScanner<Void, Void>() {
            @Override
            public Void scan(Tree tree, Void argument) {
                if (tree instanceof ExpressionTree && !(tree instanceof AnnotationTree)) {
                    TreePath path = new TreePath(getCurrentPath(), tree);
                    long end = positions.getEndPosition(unit, tree);
                    TypeMirror type = trees.getTypeMirror(path);
                    if (end >= 0 && isValue(type) && !isNameOfTypeOrMethod(tree, trees.getElement(path))) {
                        types.put(
                                position(positions.getStartPosition(unit, tree)) + "-" + position(end),
                                type.toString());
                    }
                }
                return super.scan(tree, argument);
            }

            private String position(long offset) {
                return unit.getLineMap().getLineNumber(offset) + ":"
                        + (offset
                                - unit.getLineMap()
                                        .getStartPosition(unit.getLineMap().getLineNumber(offset))
                                + 1);
            }
        }.scan(unit, null);
        return types;
    }

    private static boolean isValue(TypeMirror type) {
        return type != null
                && type.getKind() != TypeKind.ERROR
                && type.getKind() != TypeKind.EXECUTABLE
                && type.getKind() != TypeKind.PACKAGE
                && type.getKind() != TypeKind.OTHER;
    }

    private static boolean isNameOfTypeOrMethod(Tree tree, Element element) {
        if (!(tree instanceof IdentifierTree || tree instanceof MemberSelectTree) || element == null) {
            return false;
        }
        switch (element.getKind()) {
            case PACKAGE:
            case TYPE_PARAMETER:
                return true;
            default:
                return element.getKind().isClass()
                        || element.getKind().isInterface()
                        || element instanceof ExecutableElement;
        }
    }
}
