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
package com.github.javaparser.ast.type;

import com.github.javaparser.TokenRange;
import com.github.javaparser.ast.AllFieldsConstructor;
import com.github.javaparser.ast.Generated;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.visitor.CloneVisitor;
import com.github.javaparser.ast.visitor.GenericVisitor;
import com.github.javaparser.ast.visitor.VoidVisitor;
import com.github.javaparser.metamodel.JavaParserMetaModel;
import com.github.javaparser.metamodel.VarTypeMetaModel;
import com.github.javaparser.resolution.Context;
import com.github.javaparser.resolution.UnsolvedSymbolException;
import com.github.javaparser.resolution.declarations.ResolvedTypeDeclaration;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedArrayType;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.resolution.types.ResolvedType;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * <h1>A type called "var" waiting for Java to infer it.</h1>
 * Examples:
 * <ol>
 * <li><b>var</b> a = 1;</li>
 * <li><b>var</b> a = new ArrayList&lt;String&gt;();</li>
 * </ol>
 */
public class VarType extends Type {

    private static final String JAVA_LANG_OBJECT = Object.class.getCanonicalName();

    @AllFieldsConstructor
    public VarType() {
        this(null);
    }

    /**
     * This constructor is used by the parser and is considered private.
     */
    @Generated("com.github.javaparser.generator.core.node.MainConstructorGenerator")
    public VarType(TokenRange tokenRange) {
        super(tokenRange);
        customInitialization();
    }

    @Override
    public VarType setAnnotations(NodeList<AnnotationExpr> annotations) {
        return (VarType) super.setAnnotations(annotations);
    }

    @Override
    public String asString() {
        return "var";
    }

    @Override
    @Generated("com.github.javaparser.generator.core.node.CloneGenerator")
    public VarType clone() {
        return (VarType) accept(CloneVisitor.create(), null);
    }

    @Override
    @Generated("com.github.javaparser.generator.core.node.GetMetaModelGenerator")
    public VarTypeMetaModel getMetaModel() {
        return JavaParserMetaModel.varTypeMetaModel;
    }

    @Override
    public ResolvedType resolve() {
        return getSymbolResolver().toResolvedType(this, ResolvedType.class);
    }

    @Override
    @Generated("com.github.javaparser.generator.core.node.AcceptGenerator")
    public <R, A> R accept(final GenericVisitor<R, A> v, final A arg) {
        return v.visit(this, arg);
    }

    @Override
    @Generated("com.github.javaparser.generator.core.node.AcceptGenerator")
    public <A> void accept(final VoidVisitor<A> v, final A arg) {
        v.visit(this, arg);
    }

    @Override
    @Generated("com.github.javaparser.generator.core.node.TypeCastingGenerator")
    public boolean isVarType() {
        return true;
    }

    @Override
    @Generated("com.github.javaparser.generator.core.node.TypeCastingGenerator")
    public VarType asVarType() {
        return this;
    }

    @Override
    @Generated("com.github.javaparser.generator.core.node.TypeCastingGenerator")
    public Optional<VarType> toVarType() {
        return Optional.of(this);
    }

    @Override
    @Generated("com.github.javaparser.generator.core.node.TypeCastingGenerator")
    public void ifVarType(Consumer<VarType> action) {
        action.accept(this);
    }

    // The `var` whose type is being inferred by the current thread
    private static final ThreadLocal<Set<VarType>> BEING_INFERRED =
            ThreadLocal.withInitial(() -> Collections.newSetFromMap(new IdentityHashMap<>()));

    @Override
    public ResolvedType convertToUsage(Context context) {
        return convertToUsage(context, Expression::calculateResolvedType);
    }

    /**
     * @param typeOf computes the type of the expression the variable is initialized with.
     */
    public ResolvedType convertToUsage(Context context, Function<Expression, ResolvedType> typeOf) {
        Set<VarType> beingInferred = BEING_INFERRED.get();
        if (isUsedInItsInitializer() || !beingInferred.add(this)) {
            // e.g. `var a = a;`, see JLS 14.4.1. It is not valid, but it can be met while the code is being edited.
            // It is found out before starting, or the types would depend on the expression that is resolved first.
            throw new UnsolvedSymbolException("Cannot infer the type of a `var` whose initializer refers to itself: "
                    + getParentNode().map(Node::toString).orElse(""));
        }
        try {
            return inferType(context, typeOf);
        } finally {
            beingInferred.remove(this);
            if (beingInferred.isEmpty()) {
                BEING_INFERRED.remove();
            }
        }
    }

    private boolean isUsedInItsInitializer() {
        Node parent = getParentNode().orElse(null);
        if (!(parent instanceof VariableDeclarator)) {
            return false;
        }
        String name = ((VariableDeclarator) parent).getNameAsString();
        Deque<Node> nodes = new ArrayDeque<>();
        ((VariableDeclarator) parent).getInitializer().ifPresent(nodes::push);
        while (!nodes.isEmpty()) {
            Node node = nodes.pop();
            if (node instanceof NameExpr && ((NameExpr) node).getNameAsString().equals(name)) {
                return true;
            }
            for (Node child : node.getChildNodes()) {
                // An anonymous class can have its own variables with that name
                if (!(child instanceof BodyDeclaration)) {
                    nodes.push(child);
                }
            }
        }
        return false;
    }

    private ResolvedType inferType(Context context, Function<Expression, ResolvedType> typeOf) {
        Node parent = getParentNode().get();
        if (!(parent instanceof VariableDeclarator)) {
            throw new IllegalStateException("Trying to resolve a `var` which is not in a variable declaration.");
        }
        final VariableDeclarator variableDeclarator = (VariableDeclarator) parent;
        Optional<Expression> initializer = variableDeclarator.getInitializer();
        if (!initializer.isPresent()) {
            // When a `var` type decl has no initializer it may be part of a
            // for-each statement (e.g. `for(var i : expr)`).
            Optional<ForEachStmt> forEachStmt = forEachStmtWithVariableDeclarator(variableDeclarator);
            if (forEachStmt.isPresent()) {
                Expression iterable = forEachStmt.get().getIterable();
                ResolvedType iterType = typeOf.apply(iterable);
                if (iterType instanceof ResolvedArrayType) {
                    // The type of a variable in a for-each loop with an array
                    // is the component type of the array.
                    return ((ResolvedArrayType) iterType).getComponentType();
                }
                if (iterType.isReferenceType()) {
                    ResolvedReferenceType refType = iterType.asReferenceType();
                    if (!refType.isRawType()) {
                        Optional<ResolvedType> elementType = findIterableTypeArgument(refType);
                        if (elementType.isPresent()) {
                            return elementType.get();
                        }
                    }
                    // Raw type, not Iterable, or raw Iterable — fall back to Object
                    Optional<ResolvedTypeDeclaration> oObjectDeclaration =
                            context.solveType(JAVA_LANG_OBJECT).getDeclaration();
                    return oObjectDeclaration
                            .map(decl -> ReferenceTypeImpl.undeterminedParameters(decl.asReferenceType()))
                            .orElseThrow(() -> new UnsupportedOperationException());
                }
            }
        }
        return initializer
                .map(typeOf)
                .orElseThrow(() -> new IllegalStateException("Cannot resolve `var` which has no initializer."));
    }

    private static final String JAVA_LANG_ITERABLE = Iterable.class.getCanonicalName();

    /**
     * Find the type argument of {@code Iterable<X>} in the given type or its ancestors.
     */
    private static Optional<ResolvedType> findIterableTypeArgument(ResolvedReferenceType type) {
        if (type.getQualifiedName().equals(JAVA_LANG_ITERABLE)) {
            List<ResolvedType> params = type.typeParametersValues();
            return params.isEmpty() ? Optional.empty() : Optional.of(params.get(0));
        }
        for (ResolvedReferenceType ancestor : type.getAllAncestors()) {
            if (ancestor.getQualifiedName().equals(JAVA_LANG_ITERABLE)) {
                List<ResolvedType> params = ancestor.typeParametersValues();
                return params.isEmpty() ? Optional.empty() : Optional.of(params.get(0));
            }
        }
        return Optional.empty();
    }


    private Optional<ForEachStmt> forEachStmtWithVariableDeclarator(VariableDeclarator variableDeclarator) {
        Optional<Node> node = variableDeclarator.getParentNode();
        if (!node.isPresent() || !(node.get() instanceof VariableDeclarationExpr)) {
            return Optional.empty();
        }
        node = node.get().getParentNode();
        if (!node.isPresent() || !(node.get() instanceof ForEachStmt)) {
            return Optional.empty();
        }
        return Optional.of((ForEachStmt) node.get());
    }
}
