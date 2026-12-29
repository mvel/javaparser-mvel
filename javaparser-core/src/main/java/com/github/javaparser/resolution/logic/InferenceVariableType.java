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
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.resolution.types.ResolvedTypeVariable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * An element using during type inference: a type parameter whose type is not known, and what is known about that type.
 *
 * @author Federico Tomassetti
 */
public class InferenceVariableType implements ResolvedType {

    /**
     * How the type to infer is related to another one.
     */
    enum BoundKind {

        /**
         * It is that type, e.g. T when a List&lt;String&gt; is passed to a List&lt;T&gt;.
         */
        EQUAL,
        /**
         * It is a supertype, e.g. T when a String is passed to a T, or a List&lt;String&gt; to a List&lt;? extends T&gt;.
         */
        LOWER,
        /**
         * It is a subtype, e.g. T when a Comparator&lt;Object&gt; is passed to a Comparator&lt;? super T&gt;.
         */
        UPPER;

        /**
         * How the other type is related to this one.
         */
        BoundKind reversed() {
            return this == EQUAL ? EQUAL : this == LOWER ? UPPER : LOWER;
        }
    }

    private final int id;

    private final TypeSolver typeSolver;

    private final Function<Set<ResolvedType>, ResolvedType> leastUpperBound;

    private ResolvedTypeParameterDeclaration correspondingTp;

    /**
     * They are in the order of the arguments, so that the result is always the same.
     */
    private final Map<BoundKind, Set<ResolvedType>> bounds = new EnumMap<>(BoundKind.class);

    public InferenceVariableType(int id, TypeSolver typeSolver) {
        this(id, typeSolver, null);
    }

    InferenceVariableType(int id, TypeSolver typeSolver, Function<Set<ResolvedType>, ResolvedType> leastUpperBound) {
        this.id = id;
        this.typeSolver = typeSolver;
        this.leastUpperBound = leastUpperBound;
        for (BoundKind kind : BoundKind.values()) {
            bounds.put(kind, new LinkedHashSet<>());
        }
    }

    @Override
    public String toString() {
        return "InferenceVariableType{" + "id=" + id + '}';
    }

    public void setCorrespondingTp(ResolvedTypeParameterDeclaration correspondingTp) {
        this.correspondingTp = correspondingTp;
    }

    ResolvedTypeParameterDeclaration getCorrespondingTp() {
        return correspondingTp;
    }

    public void registerEquivalentType(ResolvedType type) {
        addBound(BoundKind.EQUAL, type);
    }

    void addBound(BoundKind kind, ResolvedType type) {
        bounds.get(kind).add(type);
    }

    boolean hasBounds() {
        return bounds.values().stream().anyMatch(types -> !types.isEmpty());
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof InferenceVariableType)) return false;
        InferenceVariableType that = (InferenceVariableType) o;
        return id == that.id;
    }

    @Override
    public int hashCode() {
        return id;
    }

    @Override
    public String describe() {
        return "InferenceVariable_" + id;
    }

    @Override
    public boolean isAssignableBy(ResolvedType other) {
        throw new UnsupportedOperationException();
    }

    /**
     * @return the type variable that this one stands for.
     */
    private ResolvedType typeVariable() {
        return correspondingTp == null
                ? new ReferenceTypeImpl(typeSolver.getSolvedJavaLangObject())
                : new ResolvedTypeVariable(correspondingTp);
    }

    /**
     * @return the type that has been inferred, or the type variable if nothing is known about it
     */
    public ResolvedType equivalentType() {
        return equivalentType(new HashSet<>());
    }

    /**
     * @param visiting the inference variables that are being resolved, as they can depend on each other
     */
    ResolvedType equivalentType(Set<InferenceVariableType> visiting) {
        return equivalentType(resolvedBounds(visiting));
    }

    /**
     * Does nothing say what its type is?
     */
    boolean isFree() {
        return resolvedBounds(new HashSet<>()).values().stream().allMatch(Set::isEmpty);
    }

    /**
     * Is nothing known but supertypes, and is the given type a subtype of all of them?
     */
    boolean hasOnlySuperTypesOf(ResolvedType type) {
        Map<BoundKind, Set<ResolvedType>> resolvedBounds = resolvedBounds(new HashSet<>());
        return resolvedBounds.get(BoundKind.EQUAL).isEmpty()
                && resolvedBounds.get(BoundKind.LOWER).isEmpty()
                && resolvedBounds.get(BoundKind.UPPER).stream().allMatch(upper -> isSubtype(type, upper));
    }

    boolean isSameAsOneOf(Collection<InferenceVariableType> variables) {
        Set<InferenceVariableType> same = new LinkedHashSet<>();
        addEqualVariables(same, new HashSet<>());
        return same.stream().anyMatch(variables::contains);
    }

    int numberOfBounds() {
        return bounds.values().stream().mapToInt(Set::size).sum();
    }

    /**
     * Calls the consumer with the pairs of bounds such that the first one is a supertype of the second one, if that says
     * something about other inference variables.
     */
    void forEachDependentPair(BiConsumer<ResolvedType, ResolvedType> consumer) {
        Set<InferenceVariableType> same = new LinkedHashSet<>();
        addEqualVariables(same, new HashSet<>());
        List<ResolvedType> superTypes = boundsOf(same, BoundKind.EQUAL, BoundKind.UPPER);
        if (superTypes.isEmpty()) {
            return;
        }
        for (ResolvedType type : boundsOf(same, BoundKind.EQUAL, BoundKind.LOWER)) {
            boolean isDependent = InferenceContext.mentionsInferenceVariables(type);
            for (ResolvedType superType : superTypes) {
                if (superType != type && (isDependent || InferenceContext.mentionsInferenceVariables(superType))) {
                    consumer.accept(superType, type);
                }
            }
        }
    }

    private static List<ResolvedType> boundsOf(Set<InferenceVariableType> variables, BoundKind... kinds) {
        return variables.stream()
                .flatMap(variable -> Arrays.stream(kinds).flatMap(kind -> variable.bounds.get(kind).stream()))
                .filter(type -> !variables.contains(type))
                .distinct()
                .collect(Collectors.toList());
    }

    /**
     * @return false if the inferred type is not one that all the bounds allow
     */
    boolean isConsistent() {
        if (!hasBounds()) {
            return true;
        }
        Map<BoundKind, Set<ResolvedType>> resolvedBounds = resolvedBounds(new HashSet<>());
        ResolvedType type = equivalentType(resolvedBounds);
        return resolvedBounds.get(BoundKind.EQUAL).stream().allMatch(type::equals)
                && resolvedBounds.get(BoundKind.LOWER).stream().allMatch(lower -> isSubtype(lower, type))
                && resolvedBounds.get(BoundKind.UPPER).stream().allMatch(upper -> isSubtype(type, upper));
    }

    private static boolean isSubtype(ResolvedType type, ResolvedType superType) {
        // A boxed type is not a subtype of another one, although its values can be assigned in some cases
        return type.equals(superType)
                || superType.isReferenceType() && superType.asReferenceType().isJavaLangObject()
                || superType.isAssignableBy(type);
    }

    /**
     * @return the bounds of this inference variable and of the ones that are the same type, without other inference
     * variables
     */
    private Map<BoundKind, Set<ResolvedType>> resolvedBounds(Set<InferenceVariableType> visiting) {
        Set<InferenceVariableType> added = new LinkedHashSet<>();
        addEqualVariables(added, visiting);
        visiting.addAll(added);
        Map<BoundKind, Set<ResolvedType>> resolvedBounds = new EnumMap<>(BoundKind.class);
        for (BoundKind kind : BoundKind.values()) {
            Set<ResolvedType> resolvedTypes = resolvedTypes(added, kind, visiting);
            if (kind != BoundKind.EQUAL) {
                addBoundsOfRelatedVariables(resolvedTypes, added, kind, visiting);
            }
            resolvedBounds.put(kind, resolvedTypes);
        }
        visiting.removeAll(added);
        return resolvedBounds;
    }

    /**
     * @return the bounds of the inference variables that are not inference variables themselves
     */
    private static Set<ResolvedType> resolvedTypes(
            Set<InferenceVariableType> variables, BoundKind kind, Set<InferenceVariableType> visiting) {
        Set<ResolvedType> resolvedTypes = new LinkedHashSet<>();
        for (InferenceVariableType variable : variables) {
            for (ResolvedType type : variable.bounds.get(kind)) {
                if (!(type instanceof InferenceVariableType)) {
                    resolvedTypes.add(InferenceContext.resolve(type, visiting));
                }
            }
        }
        return resolvedTypes;
    }

    /**
     * What is a subtype of a subtype is a subtype too, and the same for the supertypes. Each inference variable is
     * considered once: there can be many ways to get to it, as every one is related to all the other ones in
     * {@code new ArrayList<>(new ArrayList<>(new ArrayList<>(list)))}.
     */
    private static void addBoundsOfRelatedVariables(
            Set<ResolvedType> resolvedTypes,
            Set<InferenceVariableType> variables,
            BoundKind kind,
            Set<InferenceVariableType> visiting) {
        Set<InferenceVariableType> visited = new HashSet<>(visiting);
        List<Set<InferenceVariableType>> related = new ArrayList<>();
        Deque<InferenceVariableType> toVisit = new ArrayDeque<>();
        addVariables(toVisit, variables, kind);
        while (!toVisit.isEmpty()) {
            Set<InferenceVariableType> same = new LinkedHashSet<>();
            toVisit.poll().addEqualVariables(same, visited);
            if (same.isEmpty()) {
                continue;
            }
            visited.addAll(same);
            related.add(same);
            Set<ResolvedType> equalTypes = resolvedTypes(same, BoundKind.EQUAL, with(visiting, same));
            resolvedTypes.addAll(equalTypes);
            if (select(equalTypes, false).isEmpty()) {
                resolvedTypes.addAll(resolvedTypes(same, kind, with(visiting, same)));
                addVariables(toVisit, same, kind);
            }
        }
        if (resolvedTypes.isEmpty()) {
            // It is all that is known
            for (Set<InferenceVariableType> same : related) {
                resolvedTypes.addAll(resolvedTypes(same, kind.reversed(), with(visiting, same)));
            }
        }
    }

    private static void addVariables(
            Deque<InferenceVariableType> result, Set<InferenceVariableType> variables, BoundKind kind) {
        for (InferenceVariableType variable : variables) {
            for (ResolvedType type : variable.bounds.get(kind)) {
                if (type instanceof InferenceVariableType) {
                    result.add((InferenceVariableType) type);
                }
            }
        }
    }

    private static Set<InferenceVariableType> with(
            Set<InferenceVariableType> visiting, Set<InferenceVariableType> others) {
        Set<InferenceVariableType> result = new HashSet<>(visiting);
        result.addAll(others);
        return result;
    }

    /**
     * What is known about an inference variable is also known about the ones that are the same type.
     */
    private void addEqualVariables(Set<InferenceVariableType> variables, Set<InferenceVariableType> visiting) {
        if (visiting.contains(this) || !variables.add(this)) {
            return;
        }
        for (ResolvedType type : bounds.get(BoundKind.EQUAL)) {
            if (type instanceof InferenceVariableType) {
                ((InferenceVariableType) type).addEqualVariables(variables, visiting);
            }
        }
    }

    private ResolvedType equivalentType(Map<BoundKind, Set<ResolvedType>> bounds) {
        // A type variable can be one that has not been inferred in the argument, such as the one of `new
        // ArrayList<>()`.
        // For that reason the other types are more reliable, unless it is only known that they are supertypes.
        for (BoundKind kind : Arrays.asList(BoundKind.EQUAL, BoundKind.LOWER)) {
            Set<ResolvedType> types = select(bounds.get(kind), false);
            if (!types.isEmpty()) {
                return types.size() == 1 ? types.iterator().next() : mostGeneral(types);
            }
        }
        return Stream.of(
                        select(bounds.get(BoundKind.EQUAL), true),
                        select(bounds.get(BoundKind.LOWER), true),
                        select(bounds.get(BoundKind.UPPER), false),
                        select(bounds.get(BoundKind.UPPER), true))
                .flatMap(Set::stream)
                .findFirst()
                .orElseGet(this::typeVariable);
    }

    private static Set<ResolvedType> select(Set<ResolvedType> types, boolean typeVariables) {
        return types.stream()
                .filter(type -> type.isTypeVariable() == typeVariables)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Several arguments can give a type to the same type parameter, e.g. {@code Math.max(a, b)}. If one of the types can
     * be assigned by all the other ones, that is their least upper bound.
     */
    private ResolvedType mostGeneral(Set<ResolvedType> types) {
        if (types.stream().allMatch(ResolvedType::isReferenceType)) {
            List<ResolvedType> candidates = types.stream()
                    .filter(candidate -> types.stream().allMatch(candidate::isAssignableBy))
                    .collect(Collectors.toList());
            // Map.Entry<?, ?> and Map.Entry<? extends K, ? extends V> are assignable to each other as far as it can be
            // known, but only the first one contains the other
            Optional<ResolvedType> mostGeneral = Stream.concat(
                            candidates.stream().filter(InferenceVariableType::hasOnlyUnboundedWildcards),
                            candidates.stream())
                    .findFirst();
            if (mostGeneral.isPresent()) {
                return mostGeneral.get();
            }
        }
        ResolvedType result = leastUpperBound == null ? null : leastUpperBound.apply(types);
        if (result == null) {
            throw new IllegalStateException("The type can be any of " + types);
        }
        return result;
    }

    private static boolean hasOnlyUnboundedWildcards(ResolvedType type) {
        List<ResolvedType> typeArguments = type.asReferenceType().typeParametersValues();
        return !typeArguments.isEmpty()
                && typeArguments.stream()
                        .allMatch(argument ->
                                argument.isWildcard() && !argument.asWildcard().isBounded());
    }
}
