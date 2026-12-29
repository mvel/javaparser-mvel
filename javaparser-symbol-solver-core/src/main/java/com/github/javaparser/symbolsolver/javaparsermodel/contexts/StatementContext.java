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

package com.github.javaparser.symbolsolver.javaparsermodel.contexts;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.TypePatternExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithStatements;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt;
import com.github.javaparser.ast.stmt.LocalEnumDeclarationStmt;
import com.github.javaparser.ast.stmt.LocalRecordDeclarationStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.WhileStmt;
import com.github.javaparser.resolution.Context;
import com.github.javaparser.resolution.SymbolDeclarator;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.model.Value;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory;
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserSymbolDeclaration;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * @author Federico Tomassetti
 */
public class StatementContext<N extends Statement> extends AbstractJavaParserContext<N> {

    public StatementContext(N wrappedNode, TypeSolver typeSolver) {
        super(wrappedNode, typeSolver);
    }

    /**
     * The scope of a local class is the block, or the switch block, that declares it (JLS 6.3).
     *
     * @param name the name of a class that is declared by one of the statements, or of a member of it.
     * @return empty if none of the statements declares it
     */
    static Optional<SymbolReference<ResolvedTypeDeclaration>> solveLocalType(
            List<Statement> statements, String name, TypeSolver typeSolver) {
        int dot = name.indexOf('.');
        String localName = dot == -1 ? name : name.substring(0, dot);
        for (Statement statement : statements) {
            TypeDeclaration<?> localType = null;
            if (statement instanceof LocalClassDeclarationStmt) {
                localType = ((LocalClassDeclarationStmt) statement).getClassDeclaration();
            } else if (statement instanceof LocalEnumDeclarationStmt) {
                localType = ((LocalEnumDeclarationStmt) statement).getEnumDeclaration();
            } else if (statement instanceof LocalRecordDeclarationStmt) {
                localType = ((LocalRecordDeclarationStmt) statement).getRecordDeclaration();
            }
            if (localType != null && localType.getNameAsString().equals(localName)) {
                return Optional.of(
                        dot == -1
                                ? SymbolReference.solved(
                                        JavaParserFacade.get(typeSolver).getTypeDeclaration(localType))
                                : JavaParserFactory.getContext(localType, typeSolver)
                                        .solveType(name.substring(dot + 1)));
            }
        }
        return Optional.empty();
    }

    /**
     * Solve a symbol used in the given statement, starting from the statements that precede it.
     */
    public static SymbolReference<? extends ResolvedValueDeclaration> solveInBlock(
            String name, TypeSolver typeSolver, Statement stmt) {
        Optional<Node> parentNode = stmt.getParentNode();
        if (!parentNode.isPresent()) {
            return SymbolReference.unsolved();
        }
        Optional<ResolvedValueDeclaration> declaration = findDeclarationBefore(stmt, name, typeSolver);
        if (declaration.isPresent()) {
            return SymbolReference.solved(declaration.get());
        }
        // if nothing is found we should ask the parent context
        return solveSymbolInParentOf(parentNode.get(), name, typeSolver);
    }

    /**
     * Same as {@link #solveInBlock(String, TypeSolver, Statement)}, but returns a {@link Value}.
     */
    public static Optional<Value> solveInBlockAsValue(String name, TypeSolver typeSolver, Statement stmt) {
        Optional<Node> parentNode = stmt.getParentNode();
        if (!parentNode.isPresent()) {
            return Optional.empty();
        }
        Optional<ResolvedValueDeclaration> declaration = findDeclarationBefore(stmt, name, typeSolver);
        if (declaration.isPresent()) {
            return declaration.map(Value::from);
        }
        // if nothing is found we should ask the parent context
        return solveSymbolAsValueInParentOf(parentNode.get(), name, typeSolver);
    }

    /**
     * Find the variable with the given name that is introduced by one of the statements preceding the given one, in the
     * same block. The closest declaration wins.
     * <p>
     * Only the variables declared by a local variable declaration statement (JLS 6.3) and the pattern variables
     * introduced by a statement (JLS 6.3.2) are in scope in the statements that follow. The variables declared in the
     * header of a loop, or by the resources of a try statement, are not.
     */
    static Optional<ResolvedValueDeclaration> findDeclarationBefore(
            Statement stmt, String name, TypeSolver typeSolver) {
        Node parentNode = stmt.getParentNode().orElse(null);
        if (!(parentNode instanceof NodeWithStatements)) {
            throw new IllegalArgumentException("The statement is not in a block");
        }
        List<Statement> statements = ((NodeWithStatements<?>) parentNode).getStatements();
        int position = NodePositions.indexOf(statements, stmt);
        if (position == -1) {
            throw new IllegalStateException("This node is not a statement within the current NodeWithStatements");
        }
        return findDeclarationIn(statements.subList(0, position), name, typeSolver);
    }

    /**
     * Find the variable with the given name that is introduced by the last of the given statements to do so.
     */
    static Optional<ResolvedValueDeclaration> findDeclarationIn(
            List<Statement> statements, String name, TypeSolver typeSolver) {
        for (int i = statements.size() - 1; i >= 0; i--) {
            Statement statement = statements.get(i);
            if (statement instanceof ExpressionStmt) {
                Expression expression = ((ExpressionStmt) statement).getExpression();
                if (expression instanceof VariableDeclarationExpr) {
                    for (VariableDeclarator variable : ((VariableDeclarationExpr) expression).getVariables()) {
                        if (variable.getNameAsString().equals(name)) {
                            return Optional.of(JavaParserSymbolDeclaration.localVar(variable, typeSolver));
                        }
                    }
                }
            } else if (statement instanceof IfStmt
                    || statement instanceof WhileStmt
                    || statement instanceof DoStmt
                    || statement instanceof ForStmt) {
                Context context = JavaParserFactory.getContext(statement, typeSolver);
                for (TypePatternExpr pattern : ((StatementContext<?>) context).getIntroducedTypePatterns()) {
                    if (pattern.getNameAsString().equals(name)) {
                        return Optional.of(JavaParserSymbolDeclaration.patternVar(pattern, typeSolver));
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static SymbolReference<? extends ResolvedValueDeclaration> solveSymbolInParentOf(
            Node parentNode, String name, TypeSolver typeSolver) {
        Context parentContext = JavaParserFactory.getContext(parentNode, typeSolver);
        if (parentContext instanceof SwitchEntryContext) {
            return ((SwitchEntryContext) parentContext).solveSymbolInBody(name);
        }
        return searchSymbol(parentContext, name, typeSolver);
    }

    private static Optional<Value> solveSymbolAsValueInParentOf(Node parentNode, String name, TypeSolver typeSolver) {
        Context parentContext = JavaParserFactory.getContext(parentNode, typeSolver);
        if (parentContext instanceof SwitchEntryContext) {
            return ((SwitchEntryContext) parentContext)
                    .solveSymbolInBody(name)
                    .getDeclaration()
                    .map(Value::from);
        }
        return searchValue(parentContext, name, typeSolver);
    }

    @Override
    public Optional<Value> solveSymbolAsValue(String name) {
        Optional<ResolvedValueDeclaration> declaration = findDeclarationHereOrInHeaderOfParent(name);
        if (declaration.isPresent()) {
            return declaration.map(Value::from);
        }
        Node parentNode = wrappedNode.getParentNode().orElse(null);
        if (parentNode == null) {
            return Optional.empty();
        }
        if (parentNode instanceof NodeWithStatements) {
            return solveInBlockAsValue(name, typeSolver, wrappedNode);
        }
        return solveSymbolAsValueInParentOf(parentNode, name, typeSolver);
    }

    /**
     * Look among the variables declared by this very statement, e.g. {@code double a=0, b=a;}, and among the pattern
     * variables that the parent node makes available to this statement, e.g. {@code if (a instanceof String s) s.trim();}
     */
    private Optional<ResolvedValueDeclaration> findDeclarationHereOrInHeaderOfParent(String name) {
        SymbolDeclarator symbolDeclarator = JavaParserFactory.getSymbolDeclarator(wrappedNode, typeSolver);
        SymbolReference<ResolvedValueDeclaration> symbolReference = solveWith(symbolDeclarator, name);
        if (symbolReference.isSolved()) {
            return symbolReference.getDeclaration();
        }
        Node parentNode = wrappedNode.getParentNode().orElse(null);
        // The patterns exposed by a block are the ones introduced by the preceding statements
        if (parentNode == null || parentNode instanceof BlockStmt) {
            return Optional.empty();
        }
        return findExposedPatternInParentContext(parentNode, name)
                .getDeclaration()
                .map(ResolvedValueDeclaration.class::cast);
    }

    @Override
    public SymbolReference<? extends ResolvedValueDeclaration> solveSymbol(String name) {
        Optional<ResolvedValueDeclaration> declaration = findDeclarationHereOrInHeaderOfParent(name);
        if (declaration.isPresent()) {
            return SymbolReference.solved(declaration.get());
        }
        if (wrappedNode.getParentNode().orElse(null) instanceof NodeWithStatements) {
            return solveInBlock(name, typeSolver, wrappedNode);
        }
        return solveSymbolInParentContext(name);
    }

    @Override
    public SymbolReference<ResolvedMethodDeclaration> solveMethod(
            String name, List<ResolvedType> argumentsTypes, boolean staticOnly) {
        // TODO: Document why staticOnly is forced to be false.
        return solveMethodInParentContext(name, argumentsTypes, false);
    }

    public List<TypePatternExpr> getIntroducedTypePatterns() {
        return Collections.emptyList();
    }
}
