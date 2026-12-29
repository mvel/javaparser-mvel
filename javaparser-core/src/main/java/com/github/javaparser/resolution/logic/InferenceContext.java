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
package com.github.javaparser.resolution.logic;

import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.logic.InferenceVariableType.BoundKind;
import com.github.javaparser.resolution.model.LambdaArgumentTypePlaceholder;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.*;
import com.github.javaparser.resolution.types.parametrization.TypeParameterSubstitution;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Infers the types of some type parameters, usually the ones of a generic method that is called, by comparing the formal
 * types that mention them with the actual ones.
 * <p>
 * The type variables of the actual types are not unknown: they are types as all the other ones, even if they have the
 * same name as the type parameters to infer, or if they are the same ones because a generic method calls itself.
 *
 * @author Federico Tomassetti
 */
public class InferenceContext {

    private final TypeSolver typeSolver;

    /**
     * The type parameters to infer, or null if they are all the ones that the formal types mention.
     */
    private final List<ResolvedTypeParameterDeclaration> unknownTypeParameters;

    private final Function<Set<ResolvedType>, ResolvedType> leastUpperBound;

    private final List<InferenceVariableType> inferenceVariableTypes = new ArrayList<>();

    /**
     * The ones of the type parameters of the arguments.
     */
    private final List<InferenceVariableType> nestedVariables = new ArrayList<>();

    private final List<InferenceVariableType> notFree = new ArrayList<>();

    /**
     * The ones that a method throws.
     */
    private final List<InferenceVariableType> thrown = new ArrayList<>();

    private int nextInferenceVariableId = 0;

    /**
     * All the type parameters that the formal types mention have to be inferred.
     */
    public InferenceContext(TypeSolver typeSolver) {
        this(typeSolver, null, null);
    }

    /**
     * @param unknownTypeParameters the type parameters to infer
     * @param leastUpperBound the type to use when several arguments give different types to the same type parameter
     */
    public InferenceContext(
            TypeSolver typeSolver,
            List<ResolvedTypeParameterDeclaration> unknownTypeParameters,
            Function<Set<ResolvedType>, ResolvedType> leastUpperBound) {
        this.typeSolver = typeSolver;
        this.unknownTypeParameters = unknownTypeParameters;
        this.leastUpperBound = leastUpperBound;
    }

    private Optional<InferenceVariableType> findInferenceVariable(ResolvedTypeParameterDeclaration tp) {
        return inferenceVariableTypes.stream()
                .filter(variable -> tp.isSameAs(variable.getCorrespondingTp()))
                .findFirst();
    }

    private InferenceVariableType inferenceVariableTypeForTp(ResolvedTypeParameterDeclaration tp) {
        return findInferenceVariable(tp).orElseGet(() -> {
            InferenceVariableType variable =
                    new InferenceVariableType(nextInferenceVariableId++, typeSolver, leastUpperBound);
            variable.setCorrespondingTp(tp);
            inferenceVariableTypes.add(variable);
            return variable;
        });
    }

    /**
     * Something of the actual type is assigned to the formal one, e.g. it is an argument of a call.
     *
     * @return the formal type with the inference variables inserted
     */
    public ResolvedType addPair(ResolvedType formalType, ResolvedType actualType) {
        ResolvedType target = addSingle(formalType);
        addActualType(target, actualType);
        return target;
    }

    /**
     * As {@link #addPair}, for a formal type that already has the inference variables inserted. All its type variables
     * are known types.
     */
    public void addActualType(ResolvedType target, ResolvedType actualType) {
        addBounds(target, actualType, BoundKind.LOWER);
    }

    /**
     * As {@link #addActualType}, but the types are the same, or the actual one is what the formal wildcard stands for:
     * e.g. the type of an explicitly typed parameter of a lambda.
     */
    public void addSameType(ResolvedType target, ResolvedType actualType) {
        addBounds(target, actualType, BoundKind.EQUAL);
    }

    /**
     * As {@link #addActualType}, but it is the formal type that is assigned to the given one: e.g. what a functional
     * method passes to the referenced method.
     */
    public void addSuperType(ResolvedType target, ResolvedType superType) {
        addBounds(target, superType, BoundKind.UPPER);
    }

    /**
     * Uses the bounds of the type parameters to infer the ones that no argument mentions: in
     * {@code <E, C extends Collection<E>> E first(C collection)} the type of C gives the one of E.
     */
    public void inferFromDeclaredBounds() {
        for (ResolvedTypeParameterDeclaration unknown : unknownTypeParameters) {
            if (getInferredType(unknown).isPresent()) {
                continue;
            }
            for (InferenceVariableType known : new ArrayList<>(inferenceVariableTypes)) {
                if (!known.hasBounds() || isRawType(known.equivalentType())) {
                    // The supertypes of a raw type are erased (JLS 4.8)
                    continue;
                }
                InferenceContext boundContext =
                        new InferenceContext(typeSolver, Collections.singletonList(unknown), leastUpperBound);
                for (ResolvedTypeParameterDeclaration.Bound bound :
                        known.getCorrespondingTp().getBounds()) {
                    if (bound.isExtends() && bound.getType().isReferenceType()) {
                        try {
                            boundContext.addPair(bound.getType(), known.equivalentType());
                        } catch (ConflictingGenericTypesException e) {
                            // It says nothing about the type parameter
                        }
                    }
                }
                boundContext.getInferredType(unknown).ifPresent(type -> inferenceVariableTypeForTp(unknown)
                        .addBound(BoundKind.EQUAL, type));
            }
        }
    }

    private static boolean isRawType(ResolvedType type) {
        return type.isReferenceType() && type.asReferenceType().isRawType();
    }

    /**
     * Can the types that have been inferred be used in all the places that gave something to know about them?
     */
    public boolean isConsistent() {
        return Stream.concat(inferenceVariableTypes.stream(), nestedVariables.stream())
                .allMatch(InferenceVariableType::isConsistent);
    }

    /**
     * What is assigned to an inference variable goes also where the value of that type goes: if a List&lt;E&gt; is passed
     * to a T that has to be a List&lt;Object&gt;, then E is Object (JLS 18.3).
     */
    public void incorporate() {
        List<InferenceVariableType> variables = new ArrayList<>(inferenceVariableTypes);
        variables.addAll(nestedVariables);
        int previous = -1;
        int current = numberOfBounds(variables);
        // Each step adds only parts of the known types, hence it ends
        while (current != previous) {
            for (InferenceVariableType variable : variables) {
                variable.forEachDependentPair((superType, type) -> addBounds(superType, type, BoundKind.LOWER));
            }
            previous = current;
            current = numberOfBounds(variables);
        }
    }

    /**
     * Something says what the type is, although it is not a bound: what a lambda returns, which is not considered here, or
     * the type parameter itself, in a method that calls itself.
     */
    public void markAsNotFree(ResolvedType type) {
        if (type instanceof InferenceVariableType) {
            notFree.add((InferenceVariableType) type);
        } else if (type.isReferenceType()) {
            type.asReferenceType().typeParametersValues().forEach(this::markAsNotFree);
        } else if (type.isArray()) {
            markAsNotFree(type.asArrayType().getComponentType());
        } else if (type.isWildcard() && type.asWildcard().isBounded()) {
            markAsNotFree(type.asWildcard().getBoundedType());
        }
    }

    /**
     * The type is in the throws clause of the method that is called, or of a functional method (JLS 18.1.3).
     */
    public void markAsThrown(ResolvedType type) {
        if (type instanceof InferenceVariableType) {
            thrown.add((InferenceVariableType) type);
        }
    }

    /**
     * A type parameter that nothing gives a type to is its own bound, usually Object (JLS 18.4). The ones of the
     * arguments come first, because the type of the call can depend on them: the elements of asList(List.of(), List.of(1))
     * are a List&lt;Object&gt; and a List&lt;Integer&gt;.
     */
    public void determineFreeVariables() {
        if (unknownTypeParameters != null) {
            // The ones that no argument mentions do not have a variable yet
            unknownTypeParameters.forEach(this::inferenceVariableTypeForTp);
        }
        List<InferenceVariableType> variables = new ArrayList<>(nestedVariables);
        // The arguments of the arguments were added last
        Collections.reverse(variables);
        variables.addAll(inferenceVariableTypes);
        for (InferenceVariableType variable : variables) {
            if (variable.getCorrespondingTp() == null || variable.isSameAsOneOf(notFree)) {
                continue;
            }
            if (variable.isSameAsOneOf(thrown) && isRuntimeException(variable)) {
                variable.registerEquivalentType(runtimeException());
            } else if (!isSelfBounded(variable.getCorrespondingTp()) && variable.isFree()) {
                variable.registerEquivalentType(boundOf(variable.getCorrespondingTp()));
            }
        }
    }

    /**
     * What throws nothing that has to be declared throws a RuntimeException, if its bounds allow it (JLS 18.4).
     */
    private boolean isRuntimeException(InferenceVariableType variable) {
        ResolvedType runtimeException = runtimeException();
        return variable.hasOnlySuperTypesOf(runtimeException)
                && variable.getCorrespondingTp().getBounds().stream()
                        .filter(ResolvedTypeParameterDeclaration.Bound::isExtends)
                        .allMatch(bound -> bound.getType().erasure().isAssignableBy(runtimeException));
    }

    private ResolvedType runtimeException() {
        return new ReferenceTypeImpl(typeSolver.solveType(RuntimeException.class.getCanonicalName()));
    }

    /**
     * In {@code E extends Enum<E>} the bound is not a type without E, and javac keeps the type parameter.
     */
    private static boolean isSelfBounded(ResolvedTypeParameterDeclaration typeParameter) {
        return typeParameter.getBounds().stream()
                .anyMatch(bound -> bound.getType().mention(Collections.singletonList(typeParameter)));
    }

    private ResolvedType boundOf(ResolvedTypeParameterDeclaration typeParameter) {
        if (typeParameter.getBounds().isEmpty()) {
            return new ReferenceTypeImpl(typeSolver.getSolvedJavaLangObject());
        }
        return new ResolvedTypeVariable(typeParameter).erasure();
    }

    private static int numberOfBounds(List<InferenceVariableType> variables) {
        return variables.stream()
                .mapToInt(InferenceVariableType::numberOfBounds)
                .sum();
    }

    static boolean mentionsInferenceVariables(ResolvedType type) {
        if (type instanceof InferenceVariableType) {
            return true;
        }
        if (type.isReferenceType()) {
            return type.asReferenceType().typeParametersValues().stream()
                    .anyMatch(InferenceContext::mentionsInferenceVariables);
        }
        if (type.isArray()) {
            return mentionsInferenceVariables(type.asArrayType().getComponentType());
        }
        return type.isWildcard()
                && type.asWildcard().isBounded()
                && mentionsInferenceVariables(type.asWildcard().getBoundedType());
    }

    /**
     * @return the type with the inference variables inserted
     */
    public ResolvedType addSingle(ResolvedType type) {
        if (type.isTypeVariable()) {
            ResolvedTypeParameterDeclaration tp = type.asTypeParameter();
            return isUnknown(tp) ? inferenceVariableTypeForTp(tp) : type;
        }
        return transform(type, this::addSingle);
    }

    private boolean isUnknown(ResolvedTypeParameterDeclaration tp) {
        return unknownTypeParameters == null || unknownTypeParameters.stream().anyMatch(tp::isSameAs);
    }

    /**
     * @return the type that has been inferred for the type parameter, if anything is known about it
     */
    public Optional<ResolvedType> getInferredType(ResolvedTypeParameterDeclaration tp) {
        return findInferenceVariable(tp)
                .filter(InferenceVariableType::hasBounds)
                .map(InferenceVariableType::equivalentType)
                .filter(type ->
                        !type.isTypeVariable() || !type.asTypeParameter().isSameAs(tp));
    }

    /**
     * @return the type with the inference variables replaced by the types that have been inferred
     */
    public ResolvedType resolve(ResolvedType type) {
        return resolve(type, new HashSet<>());
    }

    static ResolvedType resolve(ResolvedType type, Set<InferenceVariableType> visiting) {
        if (type instanceof InferenceVariableType) {
            return ((InferenceVariableType) type).equivalentType(visiting);
        }
        return transform(type, inner -> resolve(inner, visiting));
    }

    /**
     * An argument can be a call of a generic method whose type parameters could not be inferred without knowing where its
     * result goes, e.g. {@code stream.collect(Collectors.toList())}. They have to be inferred together with the ones of
     * the method it is passed to.
     *
     * @param typeParameters the type parameters of the argument that are not known
     * @return the type with new inference variables inserted
     */
    public ResolvedType withUnknownTypeParameters(
            ResolvedType actualType, List<ResolvedTypeParameterDeclaration> typeParameters) {
        return newInferenceVariables(typeParameters).apply(actualType);
    }

    /**
     * @return the replacement of the type parameters by new inference variables
     */
    public TypeParameterSubstitution newInferenceVariables(List<ResolvedTypeParameterDeclaration> typeParameters) {
        TypeParameterSubstitution substitution = new TypeParameterSubstitution();
        for (ResolvedTypeParameterDeclaration typeParameter : typeParameters) {
            InferenceVariableType variable =
                    new InferenceVariableType(nextInferenceVariableId++, typeSolver, leastUpperBound);
            variable.setCorrespondingTp(typeParameter);
            nestedVariables.add(variable);
            substitution.add(typeParameter, variable);
        }
        return substitution;
    }

    /**
     * Applies the transformation to the types that are inside the given one.
     */
    private static ResolvedType transform(
            ResolvedType type, java.util.function.UnaryOperator<ResolvedType> transformation) {
        if (type.isReferenceType()) {
            return type.asReferenceType().transformTypeParameters(transformation::apply);
        }
        if (type.isArray()) {
            return new ResolvedArrayType(transformation.apply(type.asArrayType().getComponentType()));
        }
        if (type.isWildcard() && type.asWildcard().isBounded()) {
            ResolvedType bound = transformation.apply(type.asWildcard().getBoundedType());
            return type.asWildcard().isExtends()
                    ? ResolvedWildcard.extendsBound(bound)
                    : ResolvedWildcard.superBound(bound);
        }
        if (type.isConstraint()) {
            return ResolvedLambdaConstraintType.bound(
                    transformation.apply(type.asConstraintType().getBound()));
        }
        return type;
    }

    /**
     * Compares the types and gives the inference variables of the formal one the bounds that follow from that.
     *
     * @param kind LOWER if the actual type is a subtype of the formal one, UPPER if it is a supertype, EQUAL if they are
     *             the same
     */
    private void addBounds(ResolvedType formalType, ResolvedType actualType, BoundKind kind) {
        if (actualType.isNull() || actualType.isVoid() || actualType instanceof LambdaArgumentTypePlaceholder) {
            // It says nothing about the formal type
        } else if (actualType.isConstraint()) {
            addBounds(formalType, actualType.asConstraintType().getBound(), kind);
        } else if (actualType instanceof InferenceVariableType && !formalType.isWildcard()) {
            if (!actualType.equals(formalType)) {
                addBound((InferenceVariableType) actualType, formalType, kind.reversed());
                if (formalType instanceof InferenceVariableType) {
                    addBound((InferenceVariableType) formalType, actualType, kind);
                }
            }
        } else if (formalType instanceof InferenceVariableType) {
            addBound((InferenceVariableType) formalType, actualType, kind);
        } else if (formalType.isWildcard()) {
            addBoundsOfWildcard(formalType.asWildcard(), actualType);
        } else if (formalType.isArray()) {
            if (actualType.isArray()) {
                ResolvedType formalComponent = formalType.asArrayType().getComponentType();
                ResolvedType actualComponent = actualType.asArrayType().getComponentType();
                if (formalComponent.isPrimitive() == actualComponent.isPrimitive()) {
                    addBounds(formalComponent, actualComponent, kind);
                }
            }
        } else if (formalType.isReferenceType()) {
            addBoundsOfReferenceType(formalType.asReferenceType(), actualType, kind);
        }
    }

    private void addBound(InferenceVariableType variable, ResolvedType actualType, BoundKind kind) {
        if (actualType.isTypeVariable() && actualType.asTypeParameter().isSameAs(variable.getCorrespondingTp())) {
            // Either the argument is a lambda whose type depends on the type to infer, or a method that calls itself
            // with
            // the same type
            markAsNotFree(variable);
            return;
        }
        if (actualType.isPrimitive()) {
            variable.addBound(kind, boxed(actualType));
        } else if (kind == BoundKind.LOWER && actualType.isWildcard()) {
            // The type of an expression: a value of type ? extends T is a T
            if (actualType.asWildcard().isExtends()) {
                variable.addBound(kind, actualType.asWildcard().getBoundedType());
            } else {
                variable.addBound(BoundKind.EQUAL, actualType);
            }
        } else {
            variable.addBound(kind, actualType);
        }
    }

    private void addBoundsOfWildcard(ResolvedWildcard formalType, ResolvedType actualType) {
        if (!formalType.isBounded()) {
            return;
        }
        BoundKind kind = formalType.isExtends() ? BoundKind.LOWER : BoundKind.UPPER;
        if (!actualType.isWildcard()) {
            addBounds(formalType.getBoundedType(), actualType, kind);
        } else if (actualType.asWildcard().isBounded()
                && actualType.asWildcard().isExtends() == formalType.isExtends()) {
            addBounds(formalType.getBoundedType(), actualType.asWildcard().getBoundedType(), kind);
        }
    }

    private void addBoundsOfReferenceType(ResolvedReferenceType formalType, ResolvedType actualType, BoundKind kind) {
        if (actualType.isPrimitive()) {
            addBoundsOfReferenceType(formalType, boxed(actualType), kind);
        } else if (actualType.isWildcard()) {
            if (actualType.asWildcard().isExtends()) {
                addBoundsOfReferenceType(formalType, actualType.asWildcard().getBoundedType(), kind);
            }
        } else if (actualType.isTypeVariable()) {
            // The type arguments can be the ones of its bounds: T extends List<String> is a List<String>
            for (ResolvedTypeParameterDeclaration.Bound bound :
                    actualType.asTypeParameter().getBounds()) {
                if (bound.isExtends() && bound.getType().isReferenceType() && kind != BoundKind.UPPER) {
                    asSuper(bound.getType().asReferenceType(), formalType)
                            .ifPresent(type -> addBoundsOfTypeArguments(formalType, type));
                }
            }
        } else if (actualType.isReferenceType()) {
            ResolvedReferenceType actualReferenceType = actualType.asReferenceType();
            Optional<ResolvedReferenceType> actualSuperType = asSuper(actualReferenceType, formalType);
            if (actualSuperType.isPresent()) {
                addBoundsOfTypeArguments(formalType, actualSuperType.get());
                return;
            }
            Optional<ResolvedReferenceType> formalSuperType = asSuper(formalType, actualReferenceType);
            if (formalSuperType.isPresent()) {
                addBoundsOfTypeArguments(formalSuperType.get(), actualReferenceType);
            } else if (!formalType.isJavaLangObject() && !actualReferenceType.isJavaLangObject()) {
                throw new ConflictingGenericTypesException(formalType, actualType);
            }
        }
    }

    private void addBoundsOfTypeArguments(ResolvedReferenceType formalType, ResolvedReferenceType actualType) {
        List<ResolvedType> formalArguments = formalType.typeParametersValues();
        List<ResolvedType> actualArguments = actualType.typeParametersValues();
        if (formalType.isRawType() || actualType.isRawType() || formalArguments.size() != actualArguments.size()) {
            return;
        }
        for (int i = 0; i < formalArguments.size(); i++) {
            addBounds(formalArguments.get(i), actualArguments.get(i), BoundKind.EQUAL);
        }
    }

    /**
     * @return the type seen as the given one, that is one of its ancestors: List&lt;String&gt; as Collection is
     * Collection&lt;String&gt;
     */
    private static Optional<ResolvedReferenceType> asSuper(
            ResolvedReferenceType type, ResolvedReferenceType superType) {
        String qualifiedName = superType.getQualifiedName();
        if (type.getQualifiedName().equals(qualifiedName)) {
            return Optional.of(type);
        }
        return type.getAllAncestors().stream()
                .filter(ancestor -> ancestor.getQualifiedName().equals(qualifiedName))
                .findFirst();
    }

    private ResolvedType boxed(ResolvedType type) {
        return new ReferenceTypeImpl(typeSolver.solveType(type.asPrimitive().getBoxTypeQName()));
    }
}
