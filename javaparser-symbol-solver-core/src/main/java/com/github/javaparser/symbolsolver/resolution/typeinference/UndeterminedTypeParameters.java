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

package com.github.javaparser.symbolsolver.resolution.typeinference;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.nodeTypes.NodeWithTypeArguments;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.AssociableToAST;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * The type of some expressions depends on where they are: the one of {@code Collections.emptyList()} is List&lt;T&gt;,
 * where T is unknown unless the expression is assigned to something, or passed to a method.
 */
public final class UndeterminedTypeParameters {

    private UndeterminedTypeParameters() {}

    /**
     * @return the type parameters that are still in the type of the expression because they could not be inferred
     */
    public static List<ResolvedTypeParameterDeclaration> of(
            Expression expression, ResolvedType type, TypeSolver typeSolver) {
        if (expression.isEnclosedExpr()) {
            return of(expression.asEnclosedExpr().getInner(), type, typeSolver);
        }
        if (expression.isConditionalExpr()) {
            ConditionalExpr conditional = expression.asConditionalExpr();
            List<ResolvedTypeParameterDeclaration> result =
                    new ArrayList<>(of(conditional.getThenExpr(), type, typeSolver));
            result.addAll(of(conditional.getElseExpr(), type, typeSolver));
            return result;
        }
        if (!type.isReferenceType() && !type.isTypeVariable() && !type.isArray()) {
            return Collections.emptyList();
        }
        if (expression.isMethodCallExpr()) {
            MethodCallExpr call = expression.asMethodCallExpr();
            if (!call.getTypeArguments().isPresent()) {
                SymbolReference<ResolvedMethodDeclaration> method =
                        JavaParserFacade.get(typeSolver).solve(call, false);
                if (method.isSolved()) {
                    ResolvedMethodDeclaration declaration = method.getCorrespondingDeclaration();
                    List<ResolvedTypeParameterDeclaration> result =
                            new ArrayList<>(mentioned(declaration.getTypeParameters(), declaration, type, call));
                    if (!declaration.getTypeParameters().isEmpty()) {
                        call.getArguments().forEach(argument -> result.addAll(of(argument, type, typeSolver)));
                    }
                    return result;
                }
            }
        } else if (expression.isObjectCreationExpr()) {
            ObjectCreationExpr creation = expression.asObjectCreationExpr();
            if (((NodeWithTypeArguments<?>) creation.getType()).isUsingDiamondOperator() && type.isReferenceType()) {
                Optional<ResolvedReferenceTypeDeclaration> declaration =
                        type.asReferenceType().getTypeDeclaration();
                if (declaration.isPresent()) {
                    return mentioned(declaration.get().getTypeParameters(), declaration.get(), type, creation);
                }
            }
        }
        return Collections.emptyList();
    }

    private static List<ResolvedTypeParameterDeclaration> mentioned(
            List<ResolvedTypeParameterDeclaration> typeParameters,
            AssociableToAST declaration,
            ResolvedType type,
            Node expression) {
        if (typeParameters.isEmpty() || !type.mention(typeParameters)) {
            return Collections.emptyList();
        }
        // Inside the declaration its type parameters are types like the other ones: a generic method can call itself
        // and pass what it received
        Optional<Node> ast = declaration.toAst();
        if (ast.isPresent() && ast.get().isAncestorOf(expression)) {
            return Collections.emptyList();
        }
        return typeParameters.stream()
                .filter(typeParameter -> type.mention(Collections.singletonList(typeParameter)))
                .collect(Collectors.toList());
    }
}
