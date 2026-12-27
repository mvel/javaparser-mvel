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

import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodLikeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedParameterDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.logic.InferenceContext;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.resolution.types.ResolvedTypeVariable;
import com.github.javaparser.resolution.types.parametrization.TypeParameterSubstitution;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Creates the contexts to infer the type parameters of the methods.
 */
public final class MethodInference {

    private MethodInference() {}

    /**
     * Only the type parameters of the method are unknown. The ones of its type are known from the type of the scope.
     */
    public static InferenceContext of(ResolvedMethodLikeDeclaration method, TypeSolver typeSolver) {
        return of(method.getTypeParameters(), typeSolver);
    }

    public static InferenceContext of(List<ResolvedTypeParameterDeclaration> typeParameters, TypeSolver typeSolver) {
        return new InferenceContext(
                typeSolver, typeParameters, types -> LeastUpperBoundLogic.of().lub(types));
    }

    /**
     * Infers the type parameters of a method that is called.
     *
     * @param typeArguments the types of the type parameters that are already known, such as the ones of the type of the
     *                      scope and the explicit ones
     * @param arguments the expressions that are passed. It can be empty if they are not known.
     * @return the method with the known and the inferred types. The type parameters that depend on something else, such
     * as what is returned by a lambda or the type that is expected by the caller, are still there.
     */
    public static MethodUsage infer(
            ResolvedMethodDeclaration method,
            TypeParameterSubstitution typeArguments,
            List<ResolvedType> argumentTypes,
            List<Expression> arguments,
            TypeSolver typeSolver) {
        InferenceContext context =
                infer(method, method.getTypeParameters(), typeArguments, argumentTypes, arguments, typeSolver);

        TypeParameterSubstitution substitution = new TypeParameterSubstitution();
        typeArguments.getValues().forEach(value -> substitution.add(value.a, value.b));
        for (ResolvedTypeParameterDeclaration typeParameter : method.getTypeParameters()) {
            if (typeArguments.getValues().stream().noneMatch(value -> value.a.isSameAs(typeParameter))) {
                context.getInferredType(typeParameter).ifPresent(type -> substitution.add(typeParameter, type));
            }
        }
        return new MethodUsage(method).replaceTypeParameters(substitution);
    }

    /**
     * Infers the type arguments of a class instance creation with a diamond, e.g. {@code new ArrayList<>(strings)}.
     *
     * @return the type arguments, or nothing if some of them do not follow from the arguments of the constructor
     */
    public static Optional<List<ResolvedType>> inferDiamond(
            ResolvedConstructorDeclaration constructor,
            List<ResolvedType> argumentTypes,
            List<Expression> arguments,
            TypeSolver typeSolver) {
        List<ResolvedTypeParameterDeclaration> classTypeParameters =
                constructor.declaringType().getTypeParameters();
        InferenceContext context = infer(
                constructor,
                typeParametersOfDiamond(constructor),
                new TypeParameterSubstitution(),
                argumentTypes,
                arguments,
                typeSolver);
        List<ResolvedType> result = new ArrayList<>();
        for (ResolvedTypeParameterDeclaration typeParameter : classTypeParameters) {
            Optional<ResolvedType> inferredType = context.getInferredType(typeParameter);
            if (inferredType.isPresent()) {
                result.add(inferredType.get());
            } else if (isInside(constructor.declaringType(), arguments)
                    && argumentTypes.stream()
                            .anyMatch(type -> type.mention(Collections.singletonList(typeParameter)))) {
                // new Node<>(element) in the class Node<E>
                result.add(new ResolvedTypeVariable(typeParameter));
            }
        }
        return result.size() == classTypeParameters.size() ? Optional.of(result) : Optional.empty();
    }

    private static boolean isInside(ResolvedReferenceTypeDeclaration declaration, List<Expression> arguments) {
        return declaration
                .toAst()
                .filter(ast -> arguments.stream().anyMatch(ast::isAncestorOf))
                .isPresent();
    }

    private static InferenceContext infer(
            ResolvedMethodLikeDeclaration method,
            List<ResolvedTypeParameterDeclaration> typeParameters,
            TypeParameterSubstitution typeArguments,
            List<ResolvedType> argumentTypes,
            List<Expression> arguments,
            TypeSolver typeSolver) {
        InferenceContext context = of(typeParameters, typeSolver);
        // First the inference variables, because a method that calls itself can have its own type parameters among the
        // type arguments
        addArguments(
                context,
                method,
                typeParameters,
                formalType -> typeArguments.apply(context.addSingle(formalType)),
                argumentTypes,
                arguments,
                typeSolver);
        context.inferFromDeclaredBounds();
        return context;
    }

    /**
     * @param withInferenceVariables replaces the type parameters in the types of the parameters
     */
    private static void addArguments(
            InferenceContext context,
            ResolvedMethodLikeDeclaration method,
            List<ResolvedTypeParameterDeclaration> typeParameters,
            UnaryOperator<ResolvedType> withInferenceVariables,
            List<ResolvedType> argumentTypes,
            List<Expression> arguments,
            TypeSolver typeSolver) {
        int params = method.getNumberOfParams();
        for (int i = 0; i < argumentTypes.size(); i++) {
            ResolvedType argumentType = argumentTypes.get(i);
            ResolvedParameterDeclaration param = method.getParam(Math.min(i, params - 1));
            ResolvedType formalType = param.getType();
            if (param.isVariadic() && !(argumentTypes.size() == params && isPassedAsArray(formalType, argumentType))) {
                formalType = formalType.asArrayType().getComponentType();
            }
            if (!formalType.mention(typeParameters)) {
                continue;
            }
            if (i < arguments.size()) {
                argumentType = typeOfArgument(context, arguments.get(i), argumentType, typeSolver);
            }
            if (formalType.isReferenceType()
                    && argumentType.isReferenceType()
                    && argumentType.asReferenceType().isRawType()) {
                // An unchecked conversion tells nothing about the type arguments (JLS 18.2.2)
                continue;
            }
            context.addActualType(withInferenceVariables.apply(formalType), argumentType);
        }
    }

    /**
     * What an argument leaves open is inferred together with the call that it is passed to.
     */
    private static ResolvedType typeOfArgument(
            InferenceContext context, Expression argument, ResolvedType argumentType, TypeSolver typeSolver) {
        Expression expression = argument;
        while (expression.isEnclosedExpr()) {
            expression = expression.asEnclosedExpr().getInner();
        }
        if (expression.isObjectCreationExpr()
                && expression.asObjectCreationExpr().getType().isUsingDiamondOperator()
                && argumentType.isReferenceType()
                && !argumentType.asReferenceType().isRawType()) {
            // In max(new ArrayList<>(integers), number) the list can be a List<Number>
            ObjectCreationExpr creation = expression.asObjectCreationExpr();
            SymbolReference<ResolvedConstructorDeclaration> constructor =
                    JavaParserFacade.get(typeSolver).solve(creation);
            if (constructor.isSolved()) {
                return typeOfDiamond(context, creation, constructor.getCorrespondingDeclaration(), typeSolver);
            }
        }
        return context.withUnknownTypeParameters(
                argumentType, UndeterminedTypeParameters.of(argument, argumentType, typeSolver));
    }

    private static ResolvedType typeOfDiamond(
            InferenceContext context,
            ObjectCreationExpr creation,
            ResolvedConstructorDeclaration constructor,
            TypeSolver typeSolver) {
        List<ResolvedTypeParameterDeclaration> typeParameters = typeParametersOfDiamond(constructor);
        TypeParameterSubstitution inferenceVariables = context.newInferenceVariables(typeParameters);
        List<ResolvedType> argumentTypes = creation.getArguments().stream()
                .map(argument -> JavaParserFacade.get(typeSolver).getType(argument))
                .collect(Collectors.toList());
        addArguments(
                context,
                constructor,
                typeParameters,
                inferenceVariables::apply,
                argumentTypes,
                creation.getArguments(),
                typeSolver);
        return inferenceVariables.apply(ReferenceTypeImpl.undeterminedParameters(constructor.declaringType()));
    }

    private static List<ResolvedTypeParameterDeclaration> typeParametersOfDiamond(
            ResolvedConstructorDeclaration constructor) {
        List<ResolvedTypeParameterDeclaration> typeParameters =
                new ArrayList<>(constructor.declaringType().getTypeParameters());
        typeParameters.addAll(constructor.getTypeParameters());
        return typeParameters;
    }

    /**
     * The argument can be the array itself, but an int[] is a single element of a T... because T cannot be int.
     */
    private static boolean isPassedAsArray(ResolvedType formalType, ResolvedType argumentType) {
        if (argumentType.isNull()) {
            return true;
        }
        return argumentType.isArray()
                && argumentType.asArrayType().getComponentType().isPrimitive()
                        == formalType.asArrayType().getComponentType().isPrimitive();
    }
}
