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

import static com.github.javaparser.resolution.Navigator.demandParentNode;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.TypePatternExpr;
import com.github.javaparser.ast.nodeTypes.SwitchNode;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedValueDeclaration;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * @author Federico Tomassetti
 */
public class SwitchEntryContext extends AbstractJavaParserContext<SwitchEntry> {

    public SwitchEntryContext(SwitchEntry wrappedNode, TypeSolver typeSolver) {
        super(wrappedNode, typeSolver);
    }

    @Override
    public SymbolReference<? extends ResolvedValueDeclaration> solveSymbol(String name) {
        SwitchNode switchNode = (SwitchNode) demandParentNode(wrappedNode);
        ResolvedType type = JavaParserFacade.get(typeSolver).getType(switchNode.getSelector());
        if (type.isReferenceType()
                && type.asReferenceType().getTypeDeclaration().isPresent()) {
            ResolvedReferenceTypeDeclaration typeDeclaration =
                    type.asReferenceType().getTypeDeclaration().get();
            if (typeDeclaration.isEnum()) {
                if (type instanceof ReferenceTypeImpl) {
                    ReferenceTypeImpl referenceType = (ReferenceTypeImpl) type;
                    if (referenceType.getTypeDeclaration().isPresent()) {
                        ResolvedReferenceTypeDeclaration typeUsageTypeDeclaration =
                                referenceType.getTypeDeclaration().get();
                        if (typeUsageTypeDeclaration.asEnum().hasEnumConstant(name)) {
                            return SymbolReference.solved(
                                    typeUsageTypeDeclaration.asEnum().getEnumConstant(name));
                        }
                        if (typeUsageTypeDeclaration.hasField(name)) {
                            return SymbolReference.solved(typeUsageTypeDeclaration.getField(name));
                        }
                    } else {
                        // Consider IllegalStateException or similar?
                    }
                } else {
                    throw new UnsupportedOperationException();
                }
            }
        }

        // look for declaration in this and previous switch entry statements
        return solveSymbolOutsideOfLabels(switchNode, name);
    }

    /**
     * Solve a symbol used in the statements of this entry. The declarations made by the statements of this entry are
     * supposed to have been considered already.
     * <p>
     * The unqualified names of the constants of an enum are in scope only in the labels.
     */
    SymbolReference<? extends ResolvedValueDeclaration> solveSymbolInBody(String name) {
        return solveSymbolOutsideOfLabels((SwitchNode) demandParentNode(wrappedNode), name);
    }

    private SymbolReference<? extends ResolvedValueDeclaration> solveSymbolOutsideOfLabels(
            SwitchNode switchNode, String name) {
        // The scope of a variable declared in a statement group includes the groups that follow (JLS 6.3)
        if (wrappedNode.getType() == SwitchEntry.Type.STATEMENT_GROUP) {
            int position = NodePositions.indexOf(switchNode.getEntries(), wrappedNode);
            for (int i = position - 1; i >= 0; i--) {
                Optional<ResolvedValueDeclaration> declaration = StatementContext.findDeclarationIn(
                        switchNode.getEntry(i).getStatements(), name, typeSolver);
                if (declaration.isPresent()) {
                    return SymbolReference.solved(declaration.get());
                }
            }
        }

        return solveSymbolInParentContext(name);
    }

    @Override
    public SymbolReference<ResolvedTypeDeclaration> solveType(String name, List<ResolvedType> typeArguments) {
        SwitchNode switchNode = (SwitchNode) demandParentNode(wrappedNode);
        int position = NodePositions.indexOf(switchNode.getEntries(), wrappedNode);
        boolean isStatementGroup = wrappedNode.getType() == SwitchEntry.Type.STATEMENT_GROUP;
        for (int i = position; i >= (isStatementGroup ? 0 : position); i--) {
            Optional<SymbolReference<ResolvedTypeDeclaration>> localType =
                    StatementContext.solveLocalType(switchNode.getEntry(i).getStatements(), name, typeSolver);
            if (localType.isPresent()) {
                return localType.get();
            }
        }
        return solveTypeInParentContext(name, typeArguments);
    }

    @Override
    public SymbolReference<ResolvedMethodDeclaration> solveMethod(
            String name, List<ResolvedType> argumentsTypes, boolean staticOnly) {
        // TODO: Document why staticOnly is forced to be false.
        return solveMethodInParentContext(name, argumentsTypes, false);
    }

    @Override
    public List<TypePatternExpr> typePatternExprsExposedToChild(Node child) {
        return wrappedNode.getLabels().stream()
                .filter(label -> label.isComponentPatternExpr())
                .flatMap(label -> typePatternExprsDiscoveredInPattern(label.asComponentPatternExpr()).stream())
                .collect(Collectors.toList());
    }
}
