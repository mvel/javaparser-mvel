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

import com.github.javaparser.resolution.Context;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParametrizable;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.resolution.types.parametrization.TypeParameterSubstitution;
import com.github.javaparser.symbolsolver.core.resolution.MethodUsageResolutionCapability;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * @author Federico Tomassetti
 */
public class ContextHelper {

    private ContextHelper() {
        // prevent instantiation
    }

    public static Optional<MethodUsage> solveMethodAsUsage(
            ResolvedTypeDeclaration typeDeclaration,
            String name,
            List<ResolvedType> argumentsTypes,
            Context invokationContext,
            List<ResolvedType> typeParameters) {

        if (typeDeclaration instanceof MethodUsageResolutionCapability) {
            return ((MethodUsageResolutionCapability) typeDeclaration)
                    .solveMethodAsUsage(name, argumentsTypes, invokationContext, typeParameters);
        }
        throw new UnsupportedOperationException(typeDeclaration.toString());
    }

    /**
     * The usage of a method of a type that has the given type arguments (none if it is a raw type).
     */
    public static MethodUsage usageOf(
            ResolvedMethodDeclaration method,
            ResolvedTypeParametrizable declaringType,
            List<ResolvedType> typeArguments) {
        return new MethodUsage(method)
                .replaceTypeParameters(substitution(declaringType.getTypeParameters(), typeArguments));
    }

    /**
     * The type arguments of an ancestor of a type that has the given ones: if the type is {@code A<K, V> extends B<V>}
     * and its type arguments are {@code <String, Integer>}, the ones of B are {@code <Integer>}.
     */
    public static List<ResolvedType> typeArgumentsOf(
            ResolvedReferenceType ancestor, ResolvedTypeParametrizable type, List<ResolvedType> typeArguments) {
        if (typeArguments.size() < type.getTypeParameters().size()) {
            // The ancestors of a raw type are raw too
            return Collections.emptyList();
        }
        TypeParameterSubstitution substitution = substitution(type.getTypeParameters(), typeArguments);
        return ancestor.typeParametersValues().stream().map(substitution::apply).collect(Collectors.toList());
    }

    private static TypeParameterSubstitution substitution(
            List<ResolvedTypeParameterDeclaration> typeParameters, List<ResolvedType> typeArguments) {
        TypeParameterSubstitution substitution = new TypeParameterSubstitution();
        for (int i = 0; i < typeParameters.size() && i < typeArguments.size(); i++) {
            substitution.add(typeParameters.get(i), typeArguments.get(i));
        }
        return substitution;
    }
}
