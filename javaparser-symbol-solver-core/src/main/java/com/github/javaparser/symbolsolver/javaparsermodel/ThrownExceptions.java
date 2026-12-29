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

package com.github.javaparser.symbolsolver.javaparsermodel;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.stmt.CatchClause;
import com.github.javaparser.ast.stmt.ThrowStmt;
import com.github.javaparser.ast.stmt.TryStmt;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.logic.ConstructorResolutionLogic;
import com.github.javaparser.resolution.logic.MethodResolutionLogic;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.resolution.types.ResolvedType;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The checked exceptions that a statement or an expression can throw (JLS 11.2).
 */
public final class ThrownExceptions {

    private final TypeSolver typeSolver;

    private final JavaParserFacade facade;

    /**
     * What the parameters of the catch clauses can be, if they are thrown again without having been changed.
     */
    private final Map<String, Set<ResolvedType>> caught = new HashMap<>();

    private ThrownExceptions(TypeSolver typeSolver) {
        this.typeSolver = typeSolver;
        this.facade = JavaParserFacade.get(typeSolver);
    }

    /**
     * @param node the body of a lambda expression
     */
    public static Set<ResolvedType> of(Node node, TypeSolver typeSolver) {
        Set<ResolvedType> result = new LinkedHashSet<>();
        new ThrownExceptions(typeSolver).addAll(node, result);
        return result;
    }

    /**
     * @param parameterTypes the types that the functional method passes to the method, or to the constructor
     */
    public static Set<ResolvedType> of(
            MethodReferenceExpr reference,
            ResolvedType scope,
            List<ResolvedType> parameterTypes,
            TypeSolver typeSolver) {
        ThrownExceptions exceptions = new ThrownExceptions(typeSolver);
        Set<ResolvedType> result = new LinkedHashSet<>();
        if (!reference.getIdentifier().equals("new")) {
            MethodUsage method = exceptions.facade.toMethodUsage(reference, parameterTypes);
            exceptions.add(method.exceptionTypes(), method.getDeclaration(), result);
        } else if (scope.isReferenceType()
                && scope.asReferenceType().getTypeDeclaration().isPresent()) {
            SymbolReference<ResolvedConstructorDeclaration> constructor = ConstructorResolutionLogic.findMostApplicable(
                    scope.asReferenceType().getTypeDeclaration().get().getConstructors(), parameterTypes, typeSolver);
            if (!constructor.isSolved()) {
                throw new IllegalArgumentException("The constructor is not known: " + reference);
            }
            ResolvedConstructorDeclaration declaration = constructor.getCorrespondingDeclaration();
            exceptions.add(declaration.getSpecifiedExceptions(), declaration, result);
        }
        return result;
    }

    /**
     * Can the type parameter stand for an exception?
     */
    public static boolean isException(ResolvedTypeParameterDeclaration typeParameter, TypeSolver typeSolver) {
        return typeParameter.getBounds().stream()
                .filter(ResolvedTypeParameterDeclaration.Bound::isExtends)
                .map(bound -> bound.getType().erasure())
                .anyMatch(bound -> bound.isReferenceType()
                        && new ReferenceTypeImpl(typeSolver.solveType("java.lang.Throwable")).isAssignableBy(bound));
    }

    private void addAll(Node node, Set<ResolvedType> result) {
        if (node instanceof LambdaExpr || node instanceof MethodReferenceExpr || node instanceof BodyDeclaration) {
            return;
        }
        if (node instanceof TryStmt) {
            addTry((TryStmt) node, result);
            return;
        }
        node.getChildNodes().forEach(child -> addAll(child, result));
        if (node instanceof MethodCallExpr) {
            MethodCallExpr call = (MethodCallExpr) node;
            MethodUsage method = facade.solveMethodAsUsage(call);
            List<ResolvedTypeParameterDeclaration> typeParameters =
                    method.getDeclaration().getTypeParameters();
            if (method.exceptionTypes().stream().anyMatch(type -> type.mention(typeParameters))) {
                method = CallTypes.withoutTarget(call, method, typeSolver);
            }
            add(method.exceptionTypes(), method.getDeclaration(), result);
        } else if (node instanceof ObjectCreationExpr) {
            addCreation((ObjectCreationExpr) node, result);
        } else if (node instanceof ThrowStmt) {
            Expression exception = ((ThrowStmt) node).getExpression();
            while (exception.isEnclosedExpr()) {
                exception = exception.asEnclosedExpr().getInner();
            }
            if (exception.isNameExpr()
                    && caught.containsKey(exception.asNameExpr().getNameAsString())) {
                result.addAll(caught.get(exception.asNameExpr().getNameAsString()));
            } else {
                add(CallTypes.withTarget(exception, facade.getType(exception), typeSolver), result);
            }
        }
    }

    private void addCreation(ObjectCreationExpr creation, Set<ResolvedType> result) {
        SymbolReference<ResolvedConstructorDeclaration> constructor = facade.solve(creation);
        if (!constructor.isSolved()) {
            if (creation.getAnonymousClassBody().isPresent()
                    && creation.getArguments().isEmpty()) {
                // It implements an interface
                return;
            }
            throw new IllegalArgumentException("The constructor is not known: " + creation);
        }
        ResolvedConstructorDeclaration declaration = constructor.getCorrespondingDeclaration();
        List<ResolvedType> types = declaration.getSpecifiedExceptions();
        if (types.stream().anyMatch(ResolvedType::isTypeVariable)) {
            ResolvedType type = facade.getType(creation);
            if (CallTypes.isDiamond(creation)) {
                types = CallTypes.withoutTarget(creation, declaration, typeSolver)
                        .map(typeArguments -> types(declaration.getSpecifiedExceptions(), typeArguments::apply))
                        .orElse(types);
            } else if (type.isReferenceType()) {
                types = types(types, type.asReferenceType()::useThisTypeParametersOnTheGivenType);
            }
        }
        add(types, declaration, result);
    }

    private static List<ResolvedType> types(
            List<ResolvedType> types, java.util.function.UnaryOperator<ResolvedType> replacement) {
        return types.stream().map(replacement).collect(Collectors.toList());
    }

    private void addTry(TryStmt tryStmt, Set<ResolvedType> result) {
        Set<ResolvedType> thrown = new LinkedHashSet<>();
        for (Expression resource : tryStmt.getResources()) {
            addAll(resource, thrown);
            addClose(resource, thrown);
        }
        addAll(tryStmt.getTryBlock(), thrown);

        Set<ResolvedType> all = new LinkedHashSet<>();
        for (CatchClause catchClause : tryStmt.getCatchClauses()) {
            List<ResolvedType> types =
                    elements(facade.convertToUsage(catchClause.getParameter().getType()));
            addCatch(catchClause, types, thrown, all);
            thrown.removeIf(type -> types.stream().anyMatch(caughtType -> caughtType.isAssignableBy(type)));
        }
        all.addAll(thrown);
        tryStmt.getFinallyBlock().ifPresent(finallyBlock -> {
            if (LambdaBodies.neverCompletes(finallyBlock, typeSolver)) {
                // What was thrown before is lost
                all.clear();
            }
            addAll(finallyBlock, all);
        });
        result.addAll(all);
    }

    private void addCatch(
            CatchClause catchClause, List<ResolvedType> types, Set<ResolvedType> thrown, Set<ResolvedType> result) {
        String name = catchClause.getParameter().getNameAsString();
        if (!isEffectivelyFinal(catchClause)) {
            addAll(catchClause.getBody(), result);
            return;
        }
        Set<ResolvedType> rethrown = new LinkedHashSet<>();
        for (ResolvedType type : thrown) {
            for (ResolvedType caughtType : types) {
                if (caughtType.isAssignableBy(type)) {
                    rethrown.add(type);
                } else if (type.isAssignableBy(caughtType)) {
                    add(caughtType, rethrown);
                }
            }
        }
        // Another one with the same name cannot be visible
        caught.put(name, rethrown);
        addAll(catchClause.getBody(), result);
        caught.remove(name);
    }

    private static boolean isEffectivelyFinal(CatchClause catchClause) {
        Parameter parameter = catchClause.getParameter();
        return parameter.isFinal()
                || parameter.getType().isUnionType()
                || !catchClause
                        .getBody()
                        .findFirst(
                                AssignExpr.class,
                                assignment -> assignment.getTarget().isNameExpr()
                                        && assignment
                                                .getTarget()
                                                .asNameExpr()
                                                .getNameAsString()
                                                .equals(parameter.getNameAsString()))
                        .isPresent();
    }

    /** The resource is closed at the end (JLS 14.20.3). */
    private void addClose(Expression resource, Set<ResolvedType> result) {
        ResolvedType type = resource.isVariableDeclarationExpr()
                ? facade.getType(resource.asVariableDeclarationExpr().getVariable(0))
                : facade.getType(resource);
        ResolvedType closed = type.isReferenceType() ? type : type.erasure();
        if (!closed.isReferenceType()) {
            return;
        }
        ResolvedReferenceTypeDeclaration declaration =
                closed.asReferenceType().getTypeDeclaration().get();
        SymbolReference<ResolvedMethodDeclaration> close =
                MethodResolutionLogic.solveMethodInType(declaration, "close", Collections.emptyList());
        ResolvedMethodDeclaration method = close.getCorrespondingDeclaration();
        ResolvedReferenceType declaringType = closed.asReferenceType().getAllAncestors().stream()
                .filter(ancestor -> ancestor.getQualifiedName()
                        .equals(method.declaringType().getQualifiedName()))
                .findFirst()
                .orElse(closed.asReferenceType());
        add(types(method.getSpecifiedExceptions(), declaringType::useThisTypeParametersOnTheGivenType), method, result);
    }

    private void add(List<ResolvedType> types, ResolvedMethodLikeDeclaration method, Set<ResolvedType> result) {
        List<ResolvedTypeParameterDeclaration> unknown = new ArrayList<>(method.getTypeParameters());
        unknown.addAll(method.declaringType().getTypeParameters());
        for (int i = 0; i < types.size(); i++) {
            ResolvedType type = types.get(i);
            if (type.isWildcard() && type.asWildcard().isExtends()) {
                type = type.asWildcard().getBoundedType();
            }
            boolean isUnknown = type.isWildcard() || type.isTypeVariable() && type.mention(unknown);
            // Without a type argument it can be anything that the bound allows
            add(isUnknown ? method.getSpecifiedException(i).erasure() : type, result);
        }
    }

    private void add(ResolvedType type, Set<ResolvedType> result) {
        elements(type).stream().filter(this::isChecked).forEach(result::add);
    }

    private static List<ResolvedType> elements(ResolvedType type) {
        return type.isUnionType() ? type.asUnionType().getElements() : Collections.singletonList(type);
    }

    /** JLS 11.1.1 */
    private boolean isChecked(ResolvedType type) {
        return !type.isNull() && !isA(type, RuntimeException.class) && !isA(type, Error.class);
    }

    private boolean isA(ResolvedType type, Class<?> superType) {
        return new ReferenceTypeImpl(typeSolver.solveType(superType.getCanonicalName())).isAssignableBy(type);
    }

    /**
     * @return the exceptions that are not a subtype of one of the given types
     */
    public static List<ResolvedType> without(Collection<ResolvedType> exceptions, List<ResolvedType> superTypes) {
        return exceptions.stream()
                .filter(exception -> superTypes.stream().noneMatch(superType -> superType.isAssignableBy(exception)))
                .collect(Collectors.toList());
    }
}
