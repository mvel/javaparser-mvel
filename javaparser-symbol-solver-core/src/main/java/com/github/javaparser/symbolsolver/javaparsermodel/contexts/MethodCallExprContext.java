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

import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.resolution.Context;
import com.github.javaparser.resolution.MethodUsage;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.UnsolvedSymbolException;
import com.github.javaparser.resolution.declarations.*;
import com.github.javaparser.resolution.logic.FunctionalInterfaceLogic;
import com.github.javaparser.resolution.logic.InferenceContext;
import com.github.javaparser.resolution.logic.MethodResolutionLogic;
import com.github.javaparser.resolution.model.LambdaArgumentTypePlaceholder;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.model.typesystem.LazyType;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.*;
import com.github.javaparser.resolution.types.parametrization.TypeParameterSubstitution;
import com.github.javaparser.symbolsolver.javaparsermodel.CallTypes;
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFacade;
import com.github.javaparser.symbolsolver.resolution.typeinference.FunctionArguments;
import com.github.javaparser.symbolsolver.resolution.typeinference.MethodInference;
import java.util.*;
import java.util.stream.Collectors;

public class MethodCallExprContext extends ExpressionContext<MethodCallExpr> {

    ///
    /// Constructors
    ///

    public MethodCallExprContext(MethodCallExpr wrappedNode, TypeSolver typeSolver) {
        super(wrappedNode, typeSolver);
    }

    ///
    /// Public methods
    ///

    @Override
    public Optional<ResolvedType> solveGenericType(String name) {
        Optional<Expression> nodeScope = wrappedNode.getScope();
        if (!nodeScope.isPresent()) {
            return Optional.empty();
        }

        // Method calls can have generic types defined, for example: {@code expr.<T1, T2>method(x, y, z);} or {@code
        // super.<T, E>check2(val1, val2).}
        ResolvedType typeOfScope = JavaParserFacade.get(typeSolver).getType(nodeScope.get());
        Optional<ResolvedType> resolvedType = typeOfScope.asReferenceType().getGenericParameterByName(name);

        // TODO/FIXME: Consider if we should check if the result is present, else delegate "up" the context chain (e.g.
        // {@code solveGenericTypeInParent()})
        return resolvedType;
    }

    @Override
    public String toString() {
        return "MethodCallExprContext{wrapped=" + wrappedNode + "}";
    }

    @Override
    public Optional<MethodUsage> solveMethodAsUsage(String name, List<ResolvedType> argumentsTypes) {
        ResolvedType typeOfScope;
        if (wrappedNode.hasScope()) {
            Expression scope = wrappedNode.getScope().get();
            // Consider static method calls
            if (scope instanceof NameExpr) {
                String className = ((NameExpr) scope).getName().getId();
                SymbolReference<ResolvedTypeDeclaration> ref = solveType(className);
                if (ref.isSolved()) {
                    SymbolReference<ResolvedMethodDeclaration> m = MethodResolutionLogic.solveMethodInType(
                            ref.getCorrespondingDeclaration(), name, argumentsTypes);
                    if (m.isSolved()) {
                        return Optional.of(inferTypeParameters(
                                m.getCorrespondingDeclaration(), new TypeParameterSubstitution(), argumentsTypes));
                    }
                    throw new UnsolvedSymbolException(
                            ref.getCorrespondingDeclaration().toString(),
                            "Method '" + name + "' with parameterTypes " + argumentsTypes);
                }
            }

            // Scope is present -- search/solve within that type
            typeOfScope =
                    CallTypes.withTarget(scope, JavaParserFacade.get(typeSolver).getType(scope), typeSolver);
        } else {
            // Scope not present -- search/solve within itself.
            typeOfScope = JavaParserFacade.get(typeSolver).getTypeOfThisIn(wrappedNode);
        }

        // The type of a method reference or of a lambda is the one of the parameter, so it can mention the type
        // parameters of the type of the scope
        if (typeOfScope.isReferenceType()) {
            for (int i = 0;
                    i < argumentsTypes.size() && i < wrappedNode.getArguments().size();
                    i++) {
                if (isPolyExpression(wrappedNode.getArgument(i))) {
                    argumentsTypes.set(
                            i,
                            typeOfScope.asReferenceType().useThisTypeParametersOnTheGivenType(argumentsTypes.get(i)));
                }
            }
        }

        return solveMethodAsUsage(typeOfScope, name, argumentsTypes, this);
    }

    private static boolean isPolyExpression(Expression expression) {
        if (expression.isEnclosedExpr()) {
            return isPolyExpression(expression.asEnclosedExpr().getInner());
        }
        return expression.isLambdaExpr() || expression.isMethodReferenceExpr();
    }

    /**
     * @param typeArguments the ones of the type of the scope
     */
    private MethodUsage inferTypeParameters(
            ResolvedMethodDeclaration method,
            TypeParameterSubstitution typeArguments,
            List<ResolvedType> argumentsTypes) {
        List<ResolvedTypeParameterDeclaration> typeParameters = method.getTypeParameters();
        wrappedNode
                .getTypeArguments()
                .filter(explicit -> explicit.size() == typeParameters.size())
                .ifPresent(explicit -> {
                    for (int i = 0; i < explicit.size(); i++) {
                        typeArguments.add(
                                typeParameters.get(i),
                                JavaParserFacade.get(typeSolver).convertToUsage(explicit.get(i)));
                    }
                });
        MethodUsage methodUsage =
                MethodInference.infer(method, typeArguments, argumentsTypes, wrappedNode.getArguments(), typeSolver);
        // Phase 2 (JLS §15.12.2.7): infer remaining type variables from poly-expression
        // arguments (method/constructor references).  After Phase 1 some type variables may
        // still be unresolved (e.g. K in groupingBy(Function<? super T, ? extends K>, ...)).
        // For each argument that was a method/constructor reference, we derive the actual
        // return type of the referenced callable and match it against the SAM's formal return
        // type to produce additional bindings.  Lambdas are skipped — their return type is
        // itself context-dependent and cannot be resolved here without full poly-expression
        // inference.
        return inferTypeVariablesFromPolyExpressionArguments(methodUsage, argumentsTypes);
    }

    @Override
    public SymbolReference<ResolvedMethodDeclaration> solveMethod(
            String name, List<ResolvedType> argumentsTypes, boolean staticOnly) {
        Collection<ResolvedReferenceTypeDeclaration> rrtds = findTypeDeclarations(wrappedNode.getScope());

        if (rrtds.isEmpty()) {
            // if the bounds of a type parameter are empty, then the bound is implicitly "extends Object"
            // we don't make this _ex_plicit in the data representation because that would affect codegen
            // and make everything generate like <T extends Object> instead of <T>
            // https://github.com/javaparser/javaparser/issues/2044
            rrtds = Collections.singleton(typeSolver.getSolvedJavaLangObject());
        }

        for (ResolvedReferenceTypeDeclaration rrtd : rrtds) {
            SymbolReference<ResolvedMethodDeclaration> res =
                    MethodResolutionLogic.solveMethodInType(rrtd, name, argumentsTypes, false);
            if (res.isSolved()) {
                return res;
            }
        }

        return SymbolReference.unsolved();
    }

    ///
    /// Private methods
    ///

    private Optional<MethodUsage> solveMethodAsUsage(
            ResolvedReferenceType refType, String name, List<ResolvedType> argumentsTypes, Context invokationContext) {
        if (!refType.getTypeDeclaration().isPresent()) {
            return Optional.empty();
        }

        Optional<MethodUsage> ref = ContextHelper.solveMethodAsUsage(
                refType.getTypeDeclaration().get(),
                name,
                argumentsTypes,
                invokationContext,
                refType.typeParametersValues());
        // The types of the parameters are not exactly known when some arguments have type parameters that depend on the
        // others, but the method can be found without them
        Optional<ResolvedMethodDeclaration> methodDeclaration = ref.isPresent()
                ? ref.map(MethodUsage::getDeclaration)
                : MethodResolutionLogic.solveMethodInType(
                                refType.getTypeDeclaration().get(), name, argumentsTypes)
                        .getDeclaration();
        if (methodDeclaration.isPresent()) {
            ResolvedMethodDeclaration method = methodDeclaration.get();
            TypeParameterSubstitution typeArguments = new TypeParameterSubstitution();
            for (ResolvedTypeParameterDeclaration typeParameter :
                    method.declaringType().getTypeParameters()) {
                ResolvedType erasure = new ResolvedTypeVariable(typeParameter).erasure();
                if (refType.isRawType()) {
                    typeArguments.add(typeParameter, erasure);
                } else {
                    refType.typeParamValue(typeParameter).ifPresent(type -> typeArguments.add(typeParameter, type));
                }
            }
            return Optional.of(inferTypeParameters(method, typeArguments, argumentsTypes));
        }
        return ref;
    }

    /**
     * Phase 2 of JLS §15.12.2.7 poly-expression type inference.
     *
     * <p>After Phase 1 has inferred type variables from concrete (non-poly) arguments, some
     * variables may still be unresolved — for example {@code K} in
     * {@code groupingBy(Function<? super T, ? extends K> classifier, ...)} when {@code classifier}
     * is a constructor or method reference.  This method performs a supplementary inference pass
     * over every argument position that was a method or constructor reference:
     *
     * <ol>
     *   <li>Determine the formal parameter type at that position in {@code methodUsage} (which
     *       already reflects Phase-1 substitutions, e.g. {@code Function<? super String, ? extends K>}).
     *   <li>Obtain the SAM of that functional interface type via
     *       {@link FunctionalInterfaceLogic#getFunctionalMethod}.</li>
     *   <li>Compute the <em>actual</em> return type of the referenced callable:
     *       <ul>
     *         <li>Constructor reference ({@code X::new}): the constructed type {@code X}.</li>
     *         <li>Method reference ({@code Foo::bar}): the declared return type of the matched
     *             method obtained via {@link JavaParserFacade#toMethodUsage}.</li>
     *       </ul>
     *   </li>
     *   <li>Match the SAM's formal return type (stripping any {@code ? extends} / {@code ? super}
     *       wrapper) against the actual return type to derive additional type-variable bindings.</li>
     * </ol>
     *
     * <p>Lambdas are <strong>not</strong> handled: their return type is itself context-dependent
     * and cannot be inferred without full poly-expression inference.
     *
     * @param methodUsage   the partially-resolved method usage (after Phase 1)
     * @param argumentsTypes the argument types as seen during method resolution; poly arguments
     *                       are represented by {@link LambdaArgumentTypePlaceholder}
     * @return a (possibly further refined) {@link MethodUsage} with additional type variables
     *         replaced by their inferred types
     */
    private MethodUsage inferTypeVariablesFromPolyExpressionArguments(
            MethodUsage methodUsage, List<ResolvedType> argumentsTypes) {
        NodeList<Expression> callArgs = wrappedNode.getArguments();
        if (callArgs == null || callArgs.isEmpty()) {
            return methodUsage;
        }

        // Determine how many positional (non-vararg) parameters to iterate over
        int paramCount = methodUsage.getDeclaration().hasVariadicParameter()
                ? methodUsage.getDeclaration().getNumberOfParams() - 1
                : methodUsage.getDeclaration().getNumberOfParams();

        List<ResolvedTypeParameterDeclaration> unknownTypeParameters =
                methodUsage.getDeclaration().getTypeParameters().stream()
                        .filter(tp -> !methodUsage
                                .typeParametersMap()
                                .getValueBySignature(tp.getQualifiedName())
                                .isPresent())
                        .collect(Collectors.toList());
        InferenceContext inferenceContext = MethodInference.of(unknownTypeParameters, typeSolver);

        for (int i = 0; i < Math.min(paramCount, Math.min(argumentsTypes.size(), callArgs.size())); i++) {
            // Identify poly-expression arguments directly from the AST: in solveMethodAsUsage,
            // method/constructor references are already resolved to their formal parameter type
            // (via getType(param, false)), so they do NOT appear as LambdaArgumentTypePlaceholder.
            // We therefore check the original AST node instead.
            Expression rawArg = callArgs.get(i);
            while (rawArg instanceof EnclosedExpr) {
                rawArg = ((EnclosedExpr) rawArg).getInner();
            }
            if (!rawArg.isMethodReferenceExpr()) {
                continue;
            }

            // Obtain the formal functional interface type with Phase-1 substitutions applied
            ResolvedType formalParamType = methodUsage.getParamType(i);
            Optional<MethodUsage> samOpt = FunctionalInterfaceLogic.getParametrizedFunctionalMethod(formalParamType);
            if (!samOpt.isPresent()) {
                continue;
            }
            MethodUsage sam = samOpt.get();

            ResolvedType samReturnType = sam.returnType();
            if (samReturnType.isVoid()) {
                continue;
            }

            // Unwrap a bounded wildcard on the SAM return type so that the inference can
            // bind the inner type variable.  E.g. "? extends K" → "K", "? super K" → "K".
            ResolvedType samReturnEffective = samReturnType;
            if (samReturnType.isWildcard() && samReturnType.asWildcard().isBounded()) {
                samReturnEffective = samReturnType.asWildcard().getBoundedType();
            }

            MethodReferenceExpr ref = rawArg.asMethodReferenceExpr();
            ResolvedType actualReturnType = null;

            if ("new".equals(ref.getIdentifier())) {
                // Constructor reference X::new always returns the constructed type X
                try {
                    actualReturnType = FunctionArguments.typeOfScope(ref, JavaParserFacade.get(typeSolver));
                } catch (Exception e) {
                    // Unable to resolve the constructed type — skip this argument
                }
            } else {
                // Method reference: resolve the actual method and use its declared return type.
                // Replace wildcard param types with their bounds before calling toMethodUsage so
                // that the method lookup can match the correct overload.
                try {
                    List<ResolvedType> samParamTypes = new ArrayList<>();
                    for (int j = 0; j < sam.getNoParams(); j++) {
                        ResolvedType pt = sam.getParamType(j);
                        if (pt.isWildcard() && pt.asWildcard().isBounded()) {
                            pt = pt.asWildcard().getBoundedType();
                        }
                        samParamTypes.add(pt);
                    }
                    actualReturnType = JavaParserFacade.get(typeSolver)
                            .toMethodUsage(ref, samParamTypes)
                            .returnType();
                } catch (Exception e) {
                    // Unable to resolve — skip this argument
                }
            }

            if (actualReturnType == null) {
                continue;
            }

            // Match the effective SAM return type against the actual return type to derive bindings
            try {
                inferenceContext.addPair(samReturnEffective, actualReturnType);
            } catch (Exception e) {
                // Mismatch or unsupported combination — skip this argument
            }
        }

        TypeParameterSubstitution substitution = new TypeParameterSubstitution();
        for (ResolvedTypeParameterDeclaration typeParameter : unknownTypeParameters) {
            inferenceContext.getInferredType(typeParameter).ifPresent(type -> substitution.add(typeParameter, type));
        }
        return methodUsage.replaceTypeParameters(substitution);
    }

    private Optional<MethodUsage> solveMethodAsUsage(
            ResolvedTypeVariable tp, String name, List<ResolvedType> argumentsTypes, Context invokationContext) {
        List<ResolvedTypeParameterDeclaration.Bound> bounds =
                tp.asTypeParameter().getBounds();

        if (bounds.isEmpty()) {
            // if the bounds of a type parameter are empty, then the bound is implicitly "extends Object"
            // we don't make this _ex_plicit in the data representation because that would affect codegen
            // and make everything generate like <T extends Object> instead of <T>
            // https://github.com/javaparser/javaparser/issues/2044
            bounds = Collections.singletonList(ResolvedTypeParameterDeclaration.Bound.extendsBound(
                    new ReferenceTypeImpl(typeSolver.getSolvedJavaLangObject())));
            ;
        }

        for (ResolvedTypeParameterDeclaration.Bound bound : bounds) {
            Optional<MethodUsage> methodUsage =
                    solveMethodAsUsage(bound.getType(), name, argumentsTypes, invokationContext);
            if (methodUsage.isPresent()) {
                return methodUsage;
            }
        }

        return Optional.empty();
    }

    private Optional<MethodUsage> solveMethodAsUsage(
            ResolvedType type, String name, List<ResolvedType> argumentsTypes, Context invokationContext) {
        if (type instanceof ResolvedReferenceType) {
            return solveMethodAsUsage((ResolvedReferenceType) type, name, argumentsTypes, invokationContext);
        }
        if (type instanceof LazyType) {
            ResolvedType concreteType = type.isTypeVariable()
                    ? new ResolvedTypeVariable(type.asTypeParameter())
                    : type.isArray()
                            ? type.asArrayType()
                            : type.isWildcard() ? type.asWildcard() : type.asReferenceType();
            return solveMethodAsUsage(concreteType, name, argumentsTypes, invokationContext);
        }
        if (type instanceof ResolvedTypeVariable) {
            return solveMethodAsUsage((ResolvedTypeVariable) type, name, argumentsTypes, invokationContext);
        }
        if (type instanceof ResolvedWildcard) {
            ResolvedWildcard wildcardUsage = (ResolvedWildcard) type;
            if (wildcardUsage.isSuper()) {
                return solveMethodAsUsage(wildcardUsage.getBoundedType(), name, argumentsTypes, invokationContext);
            }
            if (wildcardUsage.isExtends()) {
                return solveMethodAsUsage(wildcardUsage.getBoundedType(), name, argumentsTypes, invokationContext);
            }
            return solveMethodAsUsage(
                    new ReferenceTypeImpl(typeSolver.getSolvedJavaLangObject()),
                    name,
                    argumentsTypes,
                    invokationContext);
        }
        if (type instanceof ResolvedLambdaConstraintType) {
            ResolvedLambdaConstraintType constraintType = (ResolvedLambdaConstraintType) type;
            return solveMethodAsUsage(constraintType.getBound(), name, argumentsTypes, invokationContext);
        }
        if (type instanceof ResolvedArrayType) {
            // An array inherits methods from Object not from it's component type
            return solveMethodAsUsage(
                    new ReferenceTypeImpl(typeSolver.getSolvedJavaLangObject()),
                    name,
                    argumentsTypes,
                    invokationContext);
        }
        if (type instanceof ResolvedUnionType) {
            Optional<ResolvedReferenceType> commonAncestor = type.asUnionType().getCommonAncestor();
            if (commonAncestor.isPresent()) {
                return solveMethodAsUsage(commonAncestor.get(), name, argumentsTypes, invokationContext);
            }
            throw new UnsupportedOperationException("no common ancestor available for " + type.describe());
        }
        throw new UnsupportedOperationException("type usage: " + type.getClass().getCanonicalName());
    }
}
