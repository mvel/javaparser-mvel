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
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.declarations.ResolvedTypeParameterDeclaration;
import com.github.javaparser.resolution.logic.ConflictingGenericTypesException;
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic;
import com.github.javaparser.resolution.logic.InferenceContext;
import com.github.javaparser.resolution.logic.InferenceVariableType;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.resolution.types.parametrization.TypeParameterSubstitution;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.javaparsermodel.LambdaBodies;
import com.github.javaparser.symbolsolver.javaparsermodel.ThrownExceptions;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * What the lambdas and the method references that are passed to a constructor say about the type arguments of its diamond
 * (JLS 18.2.1): {@code new Lazy<>(() -> 1)} is a {@code Lazy<Integer>}.
 * <p>
 * To know what a lambda returns the types of its parameters are needed, and they can depend on the type arguments, as in
 * {@code new Pair<>("", s -> s.length())}. Hence there are two steps: the first one does not consider such lambdas, and
 * gives the types to their parameters.
 */
public final class FunctionArguments {

    private FunctionArguments() {}

    /**
     * Is there, anywhere in the node, a lambda or a method reference that needs the types of its parameters?
     */
    public static boolean needsParameterTypes(Node node) {
        return node.findFirst(
                        Expression.class,
                        expression -> expression.isMethodReferenceExpr()
                                || expression.isLambdaExpr()
                                        && LambdaBodies.isImplicitlyTyped(expression.asLambdaExpr()))
                .isPresent();
    }

    /**
     * @param argument a lambda, a method reference, or a conditional expression with them
     * @param formalType the type of the parameter, with the inference variables
     * @param withLambdas false in the first step
     */
    static void add(
            InferenceContext context,
            Expression argument,
            ResolvedType formalType,
            boolean withCalls,
            boolean withLambdas,
            TypeSolver typeSolver) {
        if (argument.isEnclosedExpr()) {
            add(context, argument.asEnclosedExpr().getInner(), formalType, withCalls, withLambdas, typeSolver);
        } else if (argument.isConditionalExpr()) {
            add(context, argument.asConditionalExpr().getThenExpr(), formalType, withCalls, withLambdas, typeSolver);
            add(context, argument.asConditionalExpr().getElseExpr(), formalType, withCalls, withLambdas, typeSolver);
        } else {
            FunctionalInterfaceLogic.getParametrizedFunctionalMethod(formalType).ifPresent(method -> {
                if (argument.isLambdaExpr()) {
                    addLambda(context, argument.asLambdaExpr(), method, withCalls, withLambdas, typeSolver);
                } else if (argument.isMethodReferenceExpr()) {
                    addReference(context, argument.asMethodReferenceExpr(), method, withLambdas, typeSolver);
                }
            });
        }
    }

    /**
     * Considers only the types that the parameters of the lambdas are declared with.
     */
    static void addDeclaredParameters(
            InferenceContext context, Expression argument, ResolvedType formalType, TypeSolver typeSolver) {
        if (argument.isEnclosedExpr()) {
            addDeclaredParameters(context, argument.asEnclosedExpr().getInner(), formalType, typeSolver);
        } else if (argument.isLambdaExpr()) {
            FunctionalInterfaceLogic.getParametrizedFunctionalMethod(formalType)
                    .filter(method -> method.getNoParams()
                            == argument.asLambdaExpr().getParameters().size())
                    .ifPresent(method -> addDeclaredParameters(
                            context, argument.asLambdaExpr(), method, JavaParserFacade.get(typeSolver)));
        }
    }

    private static void addDeclaredParameters(
            InferenceContext context, LambdaExpr lambda, MethodUsage method, JavaParserFacade facade) {
        for (int i = 0; i < lambda.getParameters().size(); i++) {
            Parameter parameter = lambda.getParameter(i);
            if (!LambdaBodies.isInferredParameterType(parameter.getType())) {
                context.addSameType(method.getParamType(i), facade.convertToUsage(parameter.getType()));
            }
        }
    }

    private static void addLambda(
            InferenceContext context,
            LambdaExpr lambda,
            MethodUsage method,
            boolean withCalls,
            boolean withLambdas,
            TypeSolver typeSolver) {
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        if (lambda.getParameters().size() != method.getNoParams()) {
            return;
        }
        addDeclaredParameters(context, lambda, method, facade);
        boolean isConsidered = withLambdas || !needsParameterTypes(lambda);
        addExceptions(context, method, isConsidered, () -> ThrownExceptions.of(lambda.getBody(), typeSolver));
        ResolvedType returnType = boundOf(method.returnType());
        if (returnType.isVoid()) {
            return;
        }
        if (!isConsidered) {
            context.markAsNotFree(returnType);
            return;
        }
        List<Expression> results = LambdaBodies.results(lambda).stream()
                .flatMap(FunctionArguments::operandsWithDiamonds)
                .collect(Collectors.toList());
        for (Expression result : results) {
            if (MethodInference.hasFunction(result)) {
                add(context, result, returnType, withCalls, withLambdas, typeSolver);
                continue;
            }
            try {
                ResolvedType type = facade.getType(result);
                context.addActualType(
                        returnType,
                        MethodInference.typeOfArgument(
                                context, result, type, returnType, withCalls, withLambdas, typeSolver));
            } catch (ConflictingGenericTypesException e) {
                throw e;
            } catch (RuntimeException e) {
                // It cannot be resolved, but it says what the type is
                context.markAsNotFree(returnType);
            }
        }
    }

    /**
     * If the functional method throws a type parameter, it is a supertype of the checked exceptions that the function
     * throws and that the functional method does not declare otherwise (JLS 18.2.5).
     *
     * @param isConsidered false if the function depends on the types of its parameters, that are not known yet
     */
    private static void addExceptions(
            InferenceContext context,
            MethodUsage method,
            boolean isConsidered,
            Supplier<Collection<ResolvedType>> thrownTypes) {
        List<ResolvedType> unknown = new ArrayList<>();
        List<ResolvedType> known = new ArrayList<>();
        for (ResolvedType type : method.exceptionTypes()) {
            ResolvedType exception = boundOf(type);
            (exception instanceof InferenceVariableType ? unknown : known).add(exception);
        }
        if (unknown.isEmpty()) {
            return;
        }
        unknown.forEach(context::markAsThrown);
        try {
            if (isConsidered) {
                for (ResolvedType exception : ThrownExceptions.without(thrownTypes.get(), known)) {
                    unknown.forEach(type -> context.addActualType(type, exception));
                }
                return;
            }
        } catch (RuntimeException e) {
            // Something in the body cannot be resolved
        }
        unknown.forEach(context::markAsNotFree);
    }

    /**
     * In {@code b ? new ArrayList<>() : list} each operand has the target of the whole expression (JLS 18.2.1).
     */
    private static Stream<Expression> operandsWithDiamonds(Expression result) {
        if (result.isEnclosedExpr()) {
            return operandsWithDiamonds(result.asEnclosedExpr().getInner());
        }
        if (result.isConditionalExpr()) {
            List<Expression> operands = Stream.of(
                            result.asConditionalExpr().getThenExpr(),
                            result.asConditionalExpr().getElseExpr())
                    .flatMap(FunctionArguments::operandsWithDiamonds)
                    .collect(Collectors.toList());
            if (operands.stream()
                    .anyMatch(operand -> operand.isObjectCreationExpr()
                            && operand.asObjectCreationExpr().getType().isUsingDiamondOperator())) {
                return operands.stream();
            }
        }
        return Stream.of(result);
    }

    private static void addReference(
            InferenceContext context,
            MethodReferenceExpr reference,
            MethodUsage method,
            boolean withLambdas,
            TypeSolver typeSolver) {
        JavaParserFacade facade = JavaParserFacade.get(typeSolver);
        ResolvedType returnType = boundOf(method.returnType());
        addExceptions(
                context,
                method,
                withLambdas || method.getNoParams() == 0,
                () -> ThrownExceptions.of(
                        reference, typeOfScope(reference, facade), parameterTypes(context, method), typeSolver));
        try {
            if (reference.getIdentifier().equals("new")) {
                if (!returnType.isVoid()) {
                    context.addActualType(returnType, createdType(context, reference, method, facade));
                }
                return;
            }
            exactMethod(reference, method.getNoParams(), facade)
                    .ifPresent(referenced -> addParameters(context, reference, method, referenced, facade));
            if (returnType.isVoid()) {
                return;
            }
            if (!withLambdas && method.getNoParams() > 0) {
                context.markAsNotFree(returnType);
                return;
            }
            List<ResolvedType> parameterTypes = parameterTypes(context, method);
            MethodUsage referenced = facade.toMethodUsage(reference, parameterTypes);
            ResolvedType actualType = referenced.returnType();
            List<ResolvedTypeParameterDeclaration> typeParameters =
                    referenced.getDeclaration().getTypeParameters();
            NodeList<Type> explicit = reference.getTypeArguments().orElse(new NodeList<>());
            if (explicit.isNonEmpty() && explicit.size() == typeParameters.size()) {
                TypeParameterSubstitution typeArguments = new TypeParameterSubstitution();
                for (int i = 0; i < explicit.size(); i++) {
                    typeArguments.add(typeParameters.get(i), facade.convertToUsage(explicit.get(i)));
                }
                actualType = typeArguments.apply(actualType);
            } else if (parameterTypes.isEmpty()) {
                // Nothing but the returned type says what the type parameters are, as in Collections::emptyList
                actualType = context.newInferenceVariables(typeParameters).apply(actualType);
            }
            context.addActualType(returnType, actualType);
        } catch (ConflictingGenericTypesException e) {
            throw e;
        } catch (RuntimeException e) {
            context.markAsNotFree(returnType);
        }
    }

    private static List<ResolvedType> parameterTypes(InferenceContext context, MethodUsage method) {
        return method.getParamTypes().stream()
                .map(type -> context.resolve(boundOf(type)))
                .collect(Collectors.toList());
    }

    /**
     * @return what a reference to a constructor creates: a raw type if the type arguments are not written
     */
    public static ResolvedType typeOfScope(MethodReferenceExpr reference, JavaParserFacade facade) {
        Expression scope = reference.getScope();
        return scope.isTypeExpr() ? facade.convertToUsage(scope.asTypeExpr().getType()) : facade.getType(scope);
    }

    /**
     * {@code ArrayList::new} is as {@code new ArrayList<>()}
     */
    private static ResolvedType createdType(
            InferenceContext context, MethodReferenceExpr reference, MethodUsage method, JavaParserFacade facade) {
        ResolvedType type = typeOfScope(reference, facade);
        if (!type.isReferenceType()
                || !type.asReferenceType().isRawType()
                || !type.asReferenceType().getTypeDeclaration().isPresent()) {
            return type;
        }
        ResolvedReferenceTypeDeclaration declaration =
                type.asReferenceType().getTypeDeclaration().get();
        TypeParameterSubstitution typeArguments = context.newInferenceVariables(declaration.getTypeParameters());
        ResolvedType createdType = typeArguments.apply(ReferenceTypeImpl.undeterminedParameters(declaration));
        List<ResolvedConstructorDeclaration> constructors = declaration.isInterface()
                ? Collections.emptyList()
                : declaration.getConstructors().stream()
                        .filter(constructor -> constructor.getNumberOfParams() == method.getNoParams())
                        .filter(constructor -> !constructor.hasVariadicParameter())
                        .collect(Collectors.toList());
        if (constructors.size() == 1 && constructors.get(0).getTypeParameters().isEmpty()) {
            for (int i = 0; i < method.getNoParams(); i++) {
                context.addActualType(
                        typeArguments.apply(constructors.get(0).getParam(i).getType()),
                        boundOf(method.getParamType(i)));
            }
        } else if (method.getNoParams() > 0) {
            // The one that is called depends on types that are not known yet
            context.markAsNotFree(createdType);
        }
        return createdType;
    }

    /**
     * @return the only method that the reference can be for (JLS 15.13.1): it gives a type to the parameters of the
     * functional method
     */
    private static Optional<ResolvedMethodDeclaration> exactMethod(
            MethodReferenceExpr reference, int numberOfParameters, JavaParserFacade facade) {
        ResolvedType scope = facade.getType(reference.getScope());
        if (!scope.isReferenceType()) {
            return Optional.empty();
        }
        List<ResolvedMethodDeclaration> methods = scope.asReferenceType()
                .getTypeDeclaration()
                .map(declaration -> declaration.getAllMethods().stream()
                        .map(MethodUsage::getDeclaration)
                        .filter(method -> method.getName().equals(reference.getIdentifier()))
                        .limit(2)
                        .collect(Collectors.toList()))
                .orElse(Collections.emptyList());
        return methods.size() == 1
                        && !methods.get(0).hasVariadicParameter()
                        && methods.get(0).getTypeParameters().isEmpty()
                        && numberOfParameters - methods.get(0).getNumberOfParams() <= 1
                        && numberOfParameters >= methods.get(0).getNumberOfParams()
                ? Optional.of(methods.get(0))
                : Optional.empty();
    }

    private static void addParameters(
            InferenceContext context,
            MethodReferenceExpr reference,
            MethodUsage method,
            ResolvedMethodDeclaration referenced,
            JavaParserFacade facade) {
        ResolvedType scope = facade.getType(reference.getScope());
        TypeParameterSubstitution typeArguments = new TypeParameterSubstitution();
        boolean isOpen = isTypeWithoutArguments(reference.getScope(), scope, facade);
        if (isOpen) {
            // In List::size the list can have any type argument
            ResolvedReferenceTypeDeclaration declaration =
                    scope.asReferenceType().getTypeDeclaration().get();
            typeArguments = context.newInferenceVariables(declaration.getTypeParameters());
            scope = typeArguments.apply(ReferenceTypeImpl.undeterminedParameters(declaration));
            isOpen = declaration
                    .getQualifiedName()
                    .equals(referenced.declaringType().getQualifiedName());
        }
        // In String::length the first parameter is what the method is called on
        int offset = method.getNoParams() - referenced.getNumberOfParams();
        if (offset == 1) {
            context.addSuperType(boundOf(method.getParamType(0)), scope);
        }
        for (int i = 0; i < referenced.getNumberOfParams(); i++) {
            ResolvedType type = referenced.getParam(i).getType();
            if (isOpen || !type.mention(referenced.declaringType().getTypeParameters())) {
                context.addSuperType(boundOf(method.getParamType(i + offset)), typeArguments.apply(type));
            }
        }
    }

    private static boolean isTypeWithoutArguments(Expression scope, ResolvedType type, JavaParserFacade facade) {
        return scope.isTypeExpr()
                && scope.asTypeExpr().getType().isClassOrInterfaceType()
                && !scope.asTypeExpr()
                        .getType()
                        .asClassOrInterfaceType()
                        .getTypeArguments()
                        .isPresent()
                && !facade.isVariable(scope.asTypeExpr())
                && type.isReferenceType()
                && type.asReferenceType()
                        .getTypeDeclaration()
                        .filter(declaration -> !declaration.getTypeParameters().isEmpty())
                        .isPresent();
    }

    /**
     * Does one of the functions return something whose type has the given property?
     */
    static boolean returns(
            Expression argument, Predicate<ResolvedType> property, boolean withLambdas, TypeSolver typeSolver) {
        if (argument.isEnclosedExpr()) {
            return returns(argument.asEnclosedExpr().getInner(), property, withLambdas, typeSolver);
        }
        if (argument.isConditionalExpr()) {
            return returns(argument.asConditionalExpr().getThenExpr(), property, withLambdas, typeSolver)
                    || returns(argument.asConditionalExpr().getElseExpr(), property, withLambdas, typeSolver);
        }
        if (!argument.isLambdaExpr() || !withLambdas && needsParameterTypes(argument)) {
            return false;
        }
        return LambdaBodies.results(argument.asLambdaExpr()).stream()
                .filter(result -> !MethodInference.hasFunction(result))
                .anyMatch(result -> {
                    try {
                        return property.test(JavaParserFacade.get(typeSolver).getType(result));
                    } catch (RuntimeException e) {
                        return false;
                    }
                });
    }

    /**
     * An argument with a wildcard stands for its bound (JLS 9.9).
     */
    private static ResolvedType boundOf(ResolvedType type) {
        return type.isWildcard() && type.asWildcard().isBounded()
                ? type.asWildcard().getBoundedType()
                : type;
    }
}
