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
package com.github.javaparser.resolution.types.parametrization;

import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.types.ResolvedArrayType;
import com.github.javaparser.resolution.types.ResolvedLambdaConstraintType;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.resolution.types.ResolvedWildcard;
import com.github.javaparser.utils.Pair;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The types that replace some type parameters.
 * <p>
 * All of them are replaced at the same time, so that the types that are put are not replaced in turn: if {@code K} is
 * {@code V} and {@code V} is {@code K} then {@code Map<K, V>} is {@code Map<V, K>}. Replacing them one after the other
 * would give {@code Map<K, K>} or {@code Map<V, V>}.
 */
public class TypeParameterSubstitution {

    private final List<Pair<ResolvedTypeParameterDeclaration, ResolvedType>> values = new ArrayList<>();

    public static TypeParameterSubstitution of(Map<ResolvedTypeParameterDeclaration, ? extends ResolvedType> values) {
        TypeParameterSubstitution result = new TypeParameterSubstitution();
        values.forEach(result::add);
        return result;
    }

    public static TypeParameterSubstitution of(List<Pair<ResolvedTypeParameterDeclaration, ResolvedType>> values) {
        TypeParameterSubstitution result = new TypeParameterSubstitution();
        values.forEach(value -> result.add(value.a, value.b));
        return result;
    }

    public TypeParameterSubstitution add(ResolvedTypeParameterDeclaration typeParameter, ResolvedType value) {
        if (value == null) {
            throw new IllegalArgumentException("No type for " + typeParameter.getName());
        }
        values.add(new Pair<>(typeParameter, value));
        return this;
    }

    public List<Pair<ResolvedTypeParameterDeclaration, ResolvedType>> getValues() {
        return values;
    }

    public ResolvedType apply(ResolvedType type) {
        if (values.isEmpty()) {
            return type;
        }
        if (type.isTypeVariable()) {
            ResolvedTypeParameterDeclaration typeParameter = type.asTypeParameter();
            for (Pair<ResolvedTypeParameterDeclaration, ResolvedType> value : values) {
                if (value.a.isSameAs(typeParameter)) {
                    return value.b;
                }
            }
            return type;
        }
        if (type.isArray()) {
            ResolvedType componentType = type.asArrayType().getComponentType();
            ResolvedType replaced = apply(componentType);
            return replaced == componentType ? type : new ResolvedArrayType(replaced);
        }
        if (type.isWildcard()) {
            ResolvedWildcard wildcard = type.asWildcard();
            if (!wildcard.isBounded()) {
                return type;
            }
            ResolvedType replaced = apply(wildcard.getBoundedType());
            if (replaced == wildcard.getBoundedType()) {
                return type;
            }
            return wildcard.isExtends()
                    ? ResolvedWildcard.extendsBound(replaced)
                    : ResolvedWildcard.superBound(replaced);
        }
        if (type.isConstraint()) {
            return ResolvedLambdaConstraintType.bound(
                    apply(type.asConstraintType().getBound()));
        }
        if (type.isReferenceType()) {
            return type.asReferenceType().transformTypeParameters(this::apply);
        }
        return type;
    }
}
