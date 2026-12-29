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

import static com.github.javaparser.resolution.Navigator.demandParentNode;
import static com.github.javaparser.resolution.model.SymbolReference.solved;
import static com.github.javaparser.resolution.model.SymbolReference.unsolved;

import com.github.javaparser.ast.AccessSpecifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.ResolvedTypesCache;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.type.ClassOrInterfaceType;
import com.github.javaparser.ast.type.Type;
import com.github.javaparser.resolution.*;
import com.github.javaparser.resolution.declarations.*;
import com.github.javaparser.resolution.logic.ConstructorResolutionLogic;
import com.github.javaparser.resolution.logic.MethodResolutionLogic;
import com.github.javaparser.resolution.model.LambdaArgumentTypePlaceholder;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.resolution.model.typesystem.ReferenceTypeImpl;
import com.github.javaparser.resolution.types.ResolvedPrimitiveType;
import com.github.javaparser.resolution.types.ResolvedReferenceType;
import com.github.javaparser.resolution.types.ResolvedType;
import com.github.javaparser.resolution.types.parametrization.TypeParameterSubstitution;
import com.github.javaparser.symbolsolver.JavaSymbolSolver;
import com.github.javaparser.symbolsolver.javaparsermodel.contexts.FieldAccessContext;
import com.github.javaparser.symbolsolver.javaparsermodel.contexts.MethodReferenceExprContext;
import com.github.javaparser.symbolsolver.javaparsermodel.contexts.TypeDeclarationExtendsContext;
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.ArrayCloneMethodDeclaration;
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserAnonymousClassDeclaration;
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserEnumDeclaration;
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserParameterDeclaration;
import com.github.javaparser.symbolsolver.resolution.SymbolSolver;
import com.github.javaparser.symbolsolver.resolution.typeinference.MethodInference;
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver;
import com.github.javaparser.utils.Log;
import com.google.common.collect.MapMaker;
import java.util.*;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Class to be used by final users to solve symbols for JavaParser ASTs.
 *
 * @author Federico Tomassetti
 */
public class JavaParserFacade {

    // Start of static class

    /*
     * The facades reference their type solver, hence they have to be weakly referenced too, otherwise neither of them
     * could ever be garbage collected. A facade is kept alive by the symbol resolvers using it, and by the nodes with a
     * type that it resolved.
     * The type solvers are compared by identity, because the hash code of some of them changes when they are modified.
     */
    private static final ConcurrentMap<TypeSolver, JavaParserFacade> instances =
            new MapMaker().weakKeys().weakValues().makeMap();

    private static final String JAVA_LANG_STRING = String.class.getCanonicalName();

    /**
     * This method can be called concurrently, see issue #2668.
     * <br>This <strong>MUST NOT</strong> be misinterpreted as a signal that JavaParser is safe to use within a multi-threaded environment.
     * <br>
     * <br>Additional discussion and context from a user attempting multithreading can be found within issue #2671 .
     * <br>
     *
     * @see <a href="https://github.com/javaparser/javaparser/issues/2668">https://github.com/javaparser/javaparser/issues/2668</a>
     * @see <a href="https://github.com/javaparser/javaparser/issues/2671">https://github.com/javaparser/javaparser/issues/2671</a>
     */
    public static JavaParserFacade get(TypeSolver typeSolver) {
        TypeSolver root = typeSolver.getRoot();
        JavaParserFacade facade = instances.get(root);
        return facade != null ? facade : instances.computeIfAbsent(root, JavaParserFacade::new);
    }

    /**
     * This method is used to clear internal caches for the sake of releasing memory.
     * <p>
     * Synchronization only protects the instances registry; it does not make JavaParser thread-safe.
     * Each thread must use its own type solver and AST.
     *
     * @see #get(TypeSolver)
     */
    public static synchronized void clearInstances() {
        instances.clear();
    }

    // End of static class

    private final TypeSolver typeSolver;
    private final TypeExtractor typeExtractor;
    private final Solver symbolSolver;
    private final SymbolResolver symbolResolver;

    private final ResolvedTypesCache resolvedTypes;

    private FailureHandler failureHandler;

    private JavaParserFacade(TypeSolver typeSolver) {
        this.typeSolver = typeSolver.getRoot();
        this.symbolSolver = new SymbolSolver(typeSolver);
        this.typeExtractor = TypeExtractor.create(this.typeSolver, this);
        this.failureHandler = new FailureHandler();
        this.resolvedTypes = new ResolvedTypesCache(this);
        this.symbolResolver = new JavaSymbolSolver(this.typeSolver);
    }

    public TypeSolver getTypeSolver() {
        return typeSolver;
    }

    /**
     * Forget all the types that were resolved. It has to be called when the types known by the type solver change.
     * <p>
     * It is not necessary to call it after changing the AST: the types affected by the change are discarded
     * automatically.
     */
    public void invalidateTypes() {
        resolvedTypes.invalidateAll();
    }

    /**
     * @return true if the type of the node is already known, i.e. if {@link #getType(Node)} is immediate.
     */
    public boolean isTypeCached(Node node) {
        return resolvedTypes.get(node, true) != null
                || resolvedTypes.get(node, false) != null
                || resolvedTypes.getDenotedType(node) != null;
    }

    public Solver getSymbolSolver() {
        return symbolSolver;
    }

    public SymbolReference<? extends ResolvedValueDeclaration> solve(NameExpr nameExpr) {
        return symbolSolver.solveSymbol(nameExpr.getName().getId(), nameExpr);
    }

    public SymbolReference<? extends ResolvedValueDeclaration> solve(SimpleName nameExpr) {
        return symbolSolver.solveSymbol(nameExpr.getId(), nameExpr);
    }

    public SymbolReference<? extends ResolvedValueDeclaration> solve(Expression expr) {
        return expr.toNameExpr()
                .map(this::solve)
                .orElseThrow(() -> new IllegalArgumentException(expr.getClass().getCanonicalName()));
    }

    public SymbolReference<ResolvedMethodDeclaration> solve(MethodCallExpr methodCallExpr) {
        return solve(methodCallExpr, true);
    }

    public SymbolReference<ResolvedMethodDeclaration> solve(MethodReferenceExpr methodReferenceExpr) {
        return solve(methodReferenceExpr, true);
    }

    public SymbolReference<ResolvedConstructorDeclaration> solve(ObjectCreationExpr objectCreationExpr) {
        return solve(objectCreationExpr, true);
    }

    public SymbolReference<ResolvedConstructorDeclaration> solve(
            ExplicitConstructorInvocationStmt explicitConstructorInvocationStmt) {
        return solve(explicitConstructorInvocationStmt, true);
    }

    public SymbolReference<ResolvedConstructorDeclaration> solve(
            ExplicitConstructorInvocationStmt explicitConstructorInvocationStmt, boolean solveLambdas) {
        // The invocation is the first statement of a constructor: its type is the declaration of the constructor, that
        // can be a class, an enum or a record. Any other enclosing type is irrelevant.
        Optional<Node> enclosingType = explicitConstructorInvocationStmt
                .findAncestor(ConstructorDeclaration.class)
                .flatMap(Node::getParentNode);
        if (!(enclosingType.orElse(null) instanceof TypeDeclaration)) {
            return unsolved();
        }

        ResolvedReferenceTypeDeclaration enclosingTypeDeclaration =
                getTypeDeclaration((TypeDeclaration<?>) enclosingType.get());
        if (enclosingTypeDeclaration.isInterface()) {
            throw new IllegalStateException(
                    "Expected to be a class -- cannot call this() or super() within an interface.");
        }

        ResolvedReferenceTypeDeclaration typeDecl = null;
        if (explicitConstructorInvocationStmt.isThis()) {
            // this()
            typeDecl = enclosingTypeDeclaration;
        } else if (enclosingTypeDeclaration.isClass()) {
            // super()
            typeDecl = enclosingTypeDeclaration
                    .asClass()
                    .getSuperClass()
                    .flatMap(ResolvedReferenceType::getTypeDeclaration)
                    .orElse(null);
        }
        if (typeDecl == null) {
            return unsolved();
        }

        // Solve each of the arguments being passed into this constructor invocation.
        List<ResolvedType> argumentTypes = new LinkedList<>();
        List<LambdaArgumentTypePlaceholder> placeholders = new LinkedList<>();
        solveArguments(
                explicitConstructorInvocationStmt,
                explicitConstructorInvocationStmt.getArguments(),
                solveLambdas,
                argumentTypes,
                placeholders);

        // Determine which constructor is referred to, and return it.
        SymbolReference<ResolvedConstructorDeclaration> res =
                ConstructorResolutionLogic.findMostApplicable(typeDecl.getConstructors(), argumentTypes, typeSolver);
        for (LambdaArgumentTypePlaceholder placeholder : placeholders) {
            placeholder.setMethod(res);
        }

        return res;
    }

    public SymbolReference<ResolvedTypeDeclaration> solve(ThisExpr node) {
        // If 'this' is prefixed by a class eg. MyClass.this
        if (node.getTypeName().isPresent()) {
            return solveQualifiedThis(node, node.getTypeName().get().asString());
        }
        return solved(getTypeDeclaration(findContainingTypeDeclOrObjectCreationExpr(node)));
    }

    /**
     * The name qualifying {@code this} denotes one of the lexically enclosing classes (JLS 15.8.4), hence they have to
     * be considered before the other types with the same name.
     */
    SymbolReference<ResolvedTypeDeclaration> solveQualifiedThis(Node node, String className) {
        try {
            return solved(getTypeDeclaration(findContainingTypeDeclOrObjectCreationExpr(node, className)));
        } catch (IllegalStateException e) {
            // not an enclosing class
        }
        SymbolReference<ResolvedReferenceTypeDeclaration> clazz = typeSolver.tryToSolveType(className);
        if (clazz.isSolved()) {
            return solved(clazz.getCorrespondingDeclaration());
        }
        Optional<ClassOrInterfaceDeclaration> classByName =
                node.findCompilationUnit().flatMap(cu -> cu.getClassByName(className));
        if (classByName.isPresent()) {
            return solved(getTypeDeclaration(classByName.get()));
        }
        return solved(getTypeDeclaration(findContainingTypeDeclOrObjectCreationExpr(node)));
    }

    /**
     * Given a constructor call find out to which constructor declaration it corresponds.
     */
    public SymbolReference<ResolvedConstructorDeclaration> solve(
            ObjectCreationExpr objectCreationExpr, boolean solveLambdas) {
        List<ResolvedType> argumentTypes = new LinkedList<>();
        List<LambdaArgumentTypePlaceholder> placeholders = new LinkedList<>();

        solveArguments(
                objectCreationExpr, objectCreationExpr.getArguments(), solveLambdas, argumentTypes, placeholders);

        ResolvedReferenceTypeDeclaration typeDecl = null;
        if (objectCreationExpr.getAnonymousClassBody().isPresent()) {
            typeDecl = new JavaParserAnonymousClassDeclaration(objectCreationExpr, typeSolver);
        } else {
            ResolvedType classDecl =
                    JavaParserFacade.get(typeSolver).convert(objectCreationExpr.getType(), objectCreationExpr);
            if (classDecl.isReferenceType()
                    && classDecl.asReferenceType().getTypeDeclaration().isPresent()) {
                typeDecl = classDecl.asReferenceType().getTypeDeclaration().get();
            }
        }
        if (typeDecl == null) {
            return unsolved();
        }
        SymbolReference<ResolvedConstructorDeclaration> res =
                ConstructorResolutionLogic.findMostApplicable(typeDecl.getConstructors(), argumentTypes, typeSolver);
        for (LambdaArgumentTypePlaceholder placeholder : placeholders) {
            placeholder.setMethod(res);
        }
        return res;
    }

    /**
     * What is known about the functional interface that an argument with a lambda or a method reference is for.
     */
    private LambdaArgumentTypePlaceholder placeholderOf(Expression argument, int position) {
        List<LambdaExpr> lambdas = PossibleValues.of(argument).stream()
                .filter(Expression::isLambdaExpr)
                .map(Expression::asLambdaExpr)
                .collect(Collectors.toList());
        if (lambdas.isEmpty()) {
            return new LambdaArgumentTypePlaceholder(position);
        }
        Optional<Boolean> returnsValue = lambdas.stream()
                .map(lambda -> LambdaBodies.returnsValue(lambda, typeSolver))
                .filter(Optional::isPresent)
                .findFirst()
                .orElse(Optional.empty());
        return new LambdaArgumentTypePlaceholder(
                position, lambdas.get(0).getParameters().size(), returnsValue);
    }

    /**
     * In {@code b ? () -> {} : r} the variable says more about the parameter than the lambda does. Another call can
     * depend on the parameter too.
     */
    private static Optional<Expression> valueWithKnownType(Expression argument) {
        return PossibleValues.of(argument).stream()
                .filter(value -> !MethodInference.hasFunction(value)
                        && !value.isNullLiteralExpr()
                        && !value.isMethodCallExpr()
                        && !CallTypes.isDiamond(value))
                .findFirst();
    }

    private void solveArguments(
            Node node,
            NodeList<Expression> args,
            boolean solveLambdas,
            List<ResolvedType> argumentTypes,
            List<LambdaArgumentTypePlaceholder> placeholders) {
        int i = 0;
        for (Expression parameterValue : args) {
            boolean hasFunction = MethodInference.hasFunction(parameterValue);
            Optional<Expression> knownValue = hasFunction ? valueWithKnownType(parameterValue) : Optional.empty();
            // In order to resolve a call with a lambda expr as an argument, the functional interface implemented
            // by that lambda must be determined. This is done by collecting the candidate functional methods in
            // scope and then excluding non-applicable methods if any of the following hold:
            //   1. The lambda and the candidate method do not have the same number of arguments/parameters
            //   2. The lambda has an explicit empty/void return statement `return;` in the body block, but the
            //      candidate method has a non-void return type.
            //   3. The lambda has an explicit non-void return statement, e.g. `return x;`, but the candidate
            //      method has a void return type.
            // For JavaParser to be able to perform the same filtering, we need to keep track of the number of
            // arguments to the lambda, as well as whether there is an explicit void/non-void return statement,
            // so this information is added to the `LambdaArgumentTypePlaceholder` in the block below.
            if (hasFunction && !knownValue.isPresent()) {
                LambdaArgumentTypePlaceholder placeholder = placeholderOf(parameterValue, i);
                argumentTypes.add(placeholder);
                placeholders.add(placeholder);
            } else {
                try {
                    argumentTypes.add(
                            JavaParserFacade.get(typeSolver).getType(knownValue.orElse(parameterValue), solveLambdas));
                } catch (Exception e) {
                    throw failureHandler.handle(
                            e,
                            String.format(
                                    "Unable to calculate the type of a parameter of a method call. Method call: %s, Parameter: %s",
                                    node, parameterValue));
                }
            }
            i++;
        }
    }

    /**
     * Given a method call find out to which method declaration it corresponds.
     */
    public SymbolReference<ResolvedMethodDeclaration> solve(MethodCallExpr methodCallExpr, boolean solveLambdas) {
        List<ResolvedType> argumentTypes = new LinkedList<>();
        List<LambdaArgumentTypePlaceholder> placeholders = new LinkedList<>();

        solveArguments(methodCallExpr, methodCallExpr.getArguments(), solveLambdas, argumentTypes, placeholders);

        SymbolReference<ResolvedMethodDeclaration> res = JavaParserFactory.getContext(methodCallExpr, typeSolver)
                .solveMethod(methodCallExpr.getName().getId(), argumentTypes, false);
        for (LambdaArgumentTypePlaceholder placeholder : placeholders) {
            placeholder.setMethod(res);
        }
        return res;
    }

    /**
     * Given a method reference find out to which method declaration it corresponds.
     */
    public SymbolReference<ResolvedMethodDeclaration> solve(
            MethodReferenceExpr methodReferenceExpr, boolean solveLambdas) {
        // pass empty argument list to be populated
        List<ResolvedType> argumentTypes = new LinkedList<>();
        return JavaParserFactory.getContext(methodReferenceExpr, typeSolver)
                .solveMethod(methodReferenceExpr.getIdentifier(), argumentTypes, false);
    }

    /**
     * Given a constructor reference (e.g. {@code Foo::new}) find out to which constructor declaration it
     * corresponds.
     */
    public SymbolReference<ResolvedConstructorDeclaration> solveConstructorReference(
            MethodReferenceExpr methodReferenceExpr) {
        // pass empty argument list to be populated
        List<ResolvedType> argumentTypes = new LinkedList<>();
        return ((MethodReferenceExprContext) JavaParserFactory.getContext(methodReferenceExpr, typeSolver))
                .solveConstructor(argumentTypes);
    }

    public SymbolReference<ResolvedAnnotationDeclaration> solve(AnnotationExpr annotationExpr) {
        Context context = JavaParserFactory.getContext(annotationExpr, typeSolver);
        SymbolReference<ResolvedTypeDeclaration> typeDeclarationSymbolReference =
                context.solveType(annotationExpr.getNameAsString());
        if (typeDeclarationSymbolReference.isSolved()) {
            ResolvedAnnotationDeclaration annotationDeclaration =
                    (ResolvedAnnotationDeclaration) typeDeclarationSymbolReference.getCorrespondingDeclaration();
            return solved(annotationDeclaration);
        }
        return unsolved();
    }

    public SymbolReference<ResolvedValueDeclaration> solve(FieldAccessExpr fieldAccessExpr) {
        return ((FieldAccessContext) JavaParserFactory.getContext(fieldAccessExpr, typeSolver))
                .solveField(fieldAccessExpr.getName().getId());
    }

    /**
     * Get the type associated with the node.
     * <p>
     * This method was originally intended to get the type of a value: any value has a type.
     * <p>
     * For example:
     * <pre>
     * int foo(int a) {
     *     return a; // when getType is invoked on "a" it returns the type "int"
     * }
     * </pre>
     * <p>
     * Now, users started using also of names of types itself, which do not have a type.
     * <p>
     * For example:
     * <pre>
     * class A {
     *     int foo(int a) {
     *         return A.someStaticField; // when getType is invoked on "A", which represents a class, it returns
     *             // the type "A" itself while it used to throw UnsolvedSymbolException
     * }
     * </pre>
     * <p>
     * To accommodate this usage and avoid confusion this method return
     * the type itself when used on the name of type.
     */
    public ResolvedType getType(Node node) {
        ResolvedType denotedType = resolvedTypes.getDenotedType(node);
        if (denotedType != null) {
            return denotedType;
        }
        int version = resolvedTypes.version();
        try {
            return getType(node, true);
        } catch (UnsolvedSymbolException e) {
            if (node instanceof NameExpr) {
                NameExpr nameExpr = (NameExpr) node;
                SymbolReference<ResolvedTypeDeclaration> typeDeclaration =
                        JavaParserFactory.getContext(node, typeSolver).solveType(nameExpr.getNameAsString());
                if (typeDeclaration.isSolved()
                        && typeDeclaration.getCorrespondingDeclaration() instanceof ResolvedReferenceTypeDeclaration) {
                    ResolvedReferenceTypeDeclaration resolvedReferenceTypeDeclaration =
                            (ResolvedReferenceTypeDeclaration) typeDeclaration.getCorrespondingDeclaration();
                    denotedType = ReferenceTypeImpl.undeterminedParameters(resolvedReferenceTypeDeclaration);
                    resolvedTypes.putDenotedType(node, denotedType, version);
                    return denotedType;
                }
            }
            throw failureHandler.handle(e);
        }
    }

    /*
     * Returns the resolved Type of the {@code Node}. If the node is a method call
     * expression and the flag activates lambda expression resolution, the type
     * of the arguments to the expression are looked up beforehand so that the type
     * resolution is as relevant as possible.
     */
    public ResolvedType getType(Node node, boolean solveLambdas) {
        ResolvedType cachedType = resolvedTypes.get(node, solveLambdas);
        if (cachedType != null) {
            return cachedType;
        }
        int version = resolvedTypes.version();

        if (solveLambdas && node instanceof MethodCallExpr) {
            for (Node arg : ((MethodCallExpr) node).getArguments()) {
                getType(arg, true);
            }
            // The type could have been resolved while resolving the arguments
            cachedType = resolvedTypes.get(node, true);
            if (cachedType != null) {
                return cachedType;
            }
        }
        ResolvedType type = getTypeConcrete(node, solveLambdas);
        if (type == null) {
            throw new IllegalStateException("Resolved type is null for node: " + node);
        }
        resolvedTypes.put(node, solveLambdas, type, version);
        Log.trace("getType on %s (solveLambdas=%s) -> %s", () -> node, () -> solveLambdas, () -> type);
        return type;
    }

    /**
     * The method that is called, with the types that follow from the arguments and also from the place where the call is.
     */
    MethodUsage solveMethodWithTarget(MethodCallExpr call) {
        return contextual(
                ResolvedTypesCache.ContextualKind.METHOD_WITH_TARGET,
                call,
                () -> CallTypes.withTarget(call, solveMethodWithoutTarget(call), true, typeSolver));
    }

    /**
     * As {@link #solveMethodWithTarget}, but without considering the lambdas whose parameters do not have a type yet:
     * it is what gives them one (JLS 18.5.2.2).
     */
    public MethodUsage solveMethodForLambdas(MethodCallExpr call) {
        return contextual(
                ResolvedTypesCache.ContextualKind.METHOD_FOR_LAMBDAS,
                call,
                () -> CallTypes.withTarget(call, solveMethodAsUsage(call), false, typeSolver));
    }

    /**
     * The types that the diamond of a class instance creation, and the constructor, stand for in the place where it is.
     * The ones that are not known are missing.
     */
    TypeParameterSubstitution solveDiamondWithTarget(ObjectCreationExpr creation) {
        return contextual(
                ResolvedTypesCache.ContextualKind.METHOD_WITH_TARGET,
                creation,
                () -> CallTypes.typeArgumentsOfDiamond(creation, true, typeSolver));
    }

    /**
     * As {@link #solveDiamondWithTarget}, but without considering the lambdas whose parameters do not have a type yet.
     */
    TypeParameterSubstitution solveDiamondForLambdas(ObjectCreationExpr creation) {
        return contextual(
                ResolvedTypesCache.ContextualKind.METHOD_FOR_LAMBDAS,
                creation,
                () -> CallTypes.typeArgumentsOfDiamond(creation, false, typeSolver));
    }

    /**
     * The method with the types that follow from the arguments only.
     */
    MethodUsage solveMethodWithoutTarget(MethodCallExpr call) {
        return contextual(ResolvedTypesCache.ContextualKind.METHOD, call, () -> solveMethodAsUsage(call));
    }

    /**
     * The declaration of the method that is called. It is meant for the calls with many arguments, as each of them asks
     * for it.
     */
    ResolvedMethodDeclaration calledMethod(MethodCallExpr call) {
        MethodUsage method = (MethodUsage) resolvedTypes.getContextual(ResolvedTypesCache.ContextualKind.METHOD, call);
        if (method != null) {
            return method.getDeclaration();
        }
        return contextual(ResolvedTypesCache.ContextualKind.CALLED_METHOD, call, () -> solve(call, false)
                .getCorrespondingDeclaration());
    }

    @SuppressWarnings("unchecked")
    private <T> T contextual(ResolvedTypesCache.ContextualKind kind, Expression call, Supplier<T> compute) {
        Object known = resolvedTypes.getContextual(kind, call);
        if (known != null) {
            return (T) known;
        }
        int modifications = resolvedTypes.modifications();
        T value = compute.get();
        resolvedTypes.putContextual(kind, call, value, modifications);
        return value;
    }

    /**
     * Search a name from the given context, unless the outcome is already known. It is meant to be used by the contexts
     * to continue a search in their parent: this way the search stops at the first block, or type declaration, that was
     * already asked for the same name.
     */
    @SuppressWarnings("unchecked")
    public <T> T lookup(ResolvedTypesCache.Lookup kind, Context context, String name, Supplier<T> search) {
        Node scope = context.getWrappedNode();
        if (!ResolvedTypesCache.storesLookups(scope)
                // It has the same node as the context of the body, but it does not find the same types
                || context instanceof TypeDeclarationExtendsContext) {
            return search.get();
        }
        Object known = resolvedTypes.getLookup(kind, scope, name);
        if (known != null) {
            return (T) known;
        }
        int version = resolvedTypes.version();
        T result = search.get();
        resolvedTypes.putLookup(kind, scope, name, result, version);
        return result;
    }

    private static boolean isNotInferred(ResolvedType type) {
        return withoutInferenceBounds(type).isTypeVariable();
    }

    /**
     * The scope of a method reference such as {@code foo::bar} is always parsed as a type.
     *
     * @return true if it is the simple name of a variable.
     */
    public boolean isVariable(TypeExpr typeExpr) {
        if (!typeExpr.getType().isClassOrInterfaceType()) {
            return false;
        }
        ClassOrInterfaceType type = typeExpr.getType().asClassOrInterfaceType();
        return !type.getScope().isPresent()
                && !type.getTypeArguments().isPresent()
                && symbolSolver.solveSymbol(type.getNameAsString(), typeExpr).isSolved();
    }

    /**
     * @return true if it is the name, either simple or qualified, of a variable.
     */
    private boolean denotesExpression(TypeExpr typeExpr) {
        if (isVariable(typeExpr)) {
            return true;
        }
        if (!typeExpr.getType().isClassOrInterfaceType()) {
            return false;
        }
        ClassOrInterfaceType type = typeExpr.getType().asClassOrInterfaceType();
        return type.getScope().isPresent()
                && !JavaParserFactory.getContext(type, typeSolver)
                        .solveType(type.getNameWithScope())
                        .isSolved();
    }

    /**
     * @param paramTypes the types of the parameters of the function type
     * @return the referenced method, with its type parameters and the ones of its type inferred (JLS §15.13.1)
     */
    /**
     * The types whose members a call, access or method reference on a scope of type {@code type} looks up.
     * <p>
     * The type is reduced to the type(s) carrying the members: the bound of a wildcard, of a type variable (followed
     * through type variables bounding type variables) or of a lambda parameter constraint, {@code Object} for an
     * array, an unbounded wildcard or an unbounded type variable, and the common ancestor of a union type. The type
     * arguments are kept, e.g. {@code Box<String>} for {@code ? extends Box<String>}. Several types are returned for
     * a type variable bounded by an intersection (JLS §4.4).
     * <p>
     * When none of these types is a class, i.e. when they are only interfaces, {@code Object} is added to them: an
     * interface has the public instance methods of {@code Object} as members (JLS §9.2). Its other methods, e.g. the
     * protected {@code clone()}, are not members then; callers drop them with
     * {@link #isMemberOfReceivers(ResolvedMethodDeclaration, Collection)}. The result is therefore never empty.
     * <p>
     * Approximation: {@code ? super X} is reduced to {@code X}, which is lenient. By capture conversion (JLS §5.1.10)
     * such a scope has the type of a fresh type variable whose upper bound is the bound declared for the type
     * parameter, usually {@code Object}, and {@code X} is only its lower bound, so the members of {@code X} are not
     * members of the scope. For example, {@code l.get(0).run()} on a {@code List<? super Runnable> l} resolves
     * here, while javac rejects it.
     */
    public Collection<ResolvedReferenceType> findReceiverTypes(ResolvedType type) {
        Collection<ResolvedReferenceType> result = collectReceiverTypes(type);
        // An interface has the public instance methods of Object as members (JLS §9.2), and Object is the bound
        // of a type variable declared without one (JLS §4.4). A class receiver already inherits them from its
        // superclass. With no receiver, or only interfaces, add Object explicitly. Object then brings its
        // protected methods too: the callers drop them with isMemberOfReceivers().
        if (result.stream().noneMatch(JavaParserFacade::isClassReceiver)) {
            result = new ArrayList<>(result);
            result.add(new ReferenceTypeImpl(typeSolver.getSolvedJavaLangObject()));
        }
        return result;
    }

    private Collection<ResolvedReferenceType> collectReceiverTypes(ResolvedType type) {
        if (type.isReferenceType()) {
            return Collections.singletonList(type.asReferenceType());
        }
        if (type.isWildcard()) {
            if (type.asWildcard().isExtends() || type.asWildcard().isSuper()) {
                return collectReceiverTypes(type.asWildcard().getBoundedType());
            }
            return Collections.singletonList(new ReferenceTypeImpl(typeSolver.getSolvedJavaLangObject()));
        }
        if (type.isArray()) {
            // members of an array are those of Object
            return Collections.singletonList(new ReferenceTypeImpl(typeSolver.getSolvedJavaLangObject()));
        }
        if (type.isTypeVariable()) {
            Collection<ResolvedReferenceType> result = new ArrayList<>();
            for (ResolvedTypeParameterDeclaration.Bound bound :
                    type.asTypeParameter().getBounds()) {
                result.addAll(collectReceiverTypes(bound.getType()));
            }
            return result;
        }
        if (type.isConstraint()) {
            // A ResolvedLambdaConstraintType wraps the inferred bound of an implicit lambda parameter, e.g. `a`
            // in `Comparator.comparing(a -> a.getName())`; the bound may be `? super A` or a type variable.
            return collectReceiverTypes(type.asConstraintType().getBound());
        }
        if (type.isUnionType()) {
            return type.asUnionType()
                    .getCommonAncestor()
                    .filter(commonAncestor ->
                            commonAncestor.getTypeDeclaration().isPresent())
                    .map(Collections::singletonList)
                    .orElseThrow(() -> new UnsolvedSymbolException(
                            "No common ancestor available for UnionType" + type.describe()));
        }
        throw new UnsupportedOperationException("Cannot resolve members of non-reference type: "
                + type.getClass().getCanonicalName());
    }

    /**
     * The member methods of the type to search for a method reference (JLS §15.13.1): the declared and inherited
     * methods of {@link #findReceiverTypes(ResolvedType)}, where for an array clone() is public and returns the
     * array type (JLS §10.7). When the receivers are only interfaces, the methods of Object are restricted to its
     * public instance methods (JLS §9.2), so that e.g. {@code Runnable::clone} is not resolved.
     */
    private Set<MethodUsage> getMethodsOfScopeType(ResolvedType type) {
        Collection<ResolvedReferenceType> receivers = findReceiverTypes(type);
        Set<MethodUsage> methods = new LinkedHashSet<>();
        for (ResolvedReferenceType receiver : receivers) {
            for (MethodUsage method : receiver.getAllMethodsAsUsages()) {
                if (isMemberOfReceivers(method.getDeclaration(), receivers)) {
                    methods.add(method);
                }
            }
        }
        if (type.isArray()) {
            Set<MethodUsage> arrayMethods = new LinkedHashSet<>();
            for (MethodUsage method : methods) {
                arrayMethods.add(ArrayCloneMethodDeclaration.forReceiver(method, type));
            }
            return arrayMethods;
        }
        return methods;
    }

    /**
     * Whether {@code method}, found by looking up a member of {@code receivers} (as returned by
     * {@link #findReceiverTypes(ResolvedType)}), is a member of the type they stand for.
     * <p>
     * When the receivers are only interfaces, besides {@code Object}, the type has the methods of {@code Object}
     * only if they are public instance methods (JLS §9.2). This is also the case for a type variable bounded by
     * interfaces only, whose members are those of a notional interface (JLS §4.4, §4.9). The protected methods of
     * {@code Object}, e.g. {@code clone()}, are then not members, while they are for a class, an array (JLS §10.7)
     * or a type variable without a bound. Access control (JLS §6.6) is not checked.
     */
    public static boolean isMemberOfReceivers(
            ResolvedMethodDeclaration method, Collection<ResolvedReferenceType> receivers) {
        if (!method.declaringType().isJavaLangObject()
                || (method.accessSpecifier() == AccessSpecifier.PUBLIC && !method.isStatic())) {
            return true;
        }
        boolean onlyInterfaces = receivers.stream().anyMatch(receiver -> !receiver.isJavaLangObject())
                && receivers.stream()
                        .filter(receiver -> !receiver.isJavaLangObject())
                        .noneMatch(JavaParserFacade::isClassReceiver);
        return !onlyInterfaces;
    }

    /**
     * Whether a receiver is known to be a class, which inherits the methods of {@code Object} from its superclass.
     * A receiver without a type declaration is handled as an interface.
     */
    private static boolean isClassReceiver(ResolvedReferenceType receiver) {
        return receiver.getTypeDeclaration()
                .map(declaration -> !declaration.isInterface())
                .orElse(false);
    }

    public MethodUsage toMethodUsage(MethodReferenceExpr methodReferenceExpr, List<ResolvedType> paramTypes) {
        ResolvedMethodDeclaration method =
                findReferencedMethod(methodReferenceExpr, paramTypes).getDeclaration();
        Expression scope = methodReferenceExpr.getScope();
        ResolvedType receiver = withoutInferenceBounds(getType(scope));
        List<ResolvedType> argumentTypes = paramTypes;
        if (scope.isTypeExpr() && !denotesExpression(scope.asTypeExpr()) && !method.isStatic()) {
            // The first parameter is the receiver, and gives the type arguments that Map.Entry::getKey does not have
            Type scopeType = scope.asTypeExpr().getType();
            boolean hasTypeArguments = scopeType.isClassOrInterfaceType()
                    && scopeType.asClassOrInterfaceType().getTypeArguments().isPresent();
            if (!hasTypeArguments && !paramTypes.isEmpty()) {
                receiver = withoutInferenceBounds(paramTypes.get(0));
            }
            argumentTypes = paramTypes.subList(Math.min(1, paramTypes.size()), paramTypes.size());
        }
        TypeParameterSubstitution typeArguments = new TypeParameterSubstitution();
        Collection<ResolvedReferenceType> receivers =
                receiver.isPrimitive() || receiver.isNull() ? Collections.emptyList() : findReceiverTypes(receiver);
        for (ResolvedReferenceType type : receivers) {
            if (!type.isRawType()) {
                for (ResolvedTypeParameterDeclaration typeParameter :
                        method.declaringType().getTypeParameters()) {
                    type.typeParamValue(typeParameter)
                            .ifPresent(argument -> typeArguments.add(typeParameter, argument));
                }
            }
        }
        return MethodInference.infer(method, typeArguments, argumentTypes, Collections.emptyList(), typeSolver);
    }

    private MethodUsage findReferencedMethod(MethodReferenceExpr methodReferenceExpr, List<ResolvedType> paramTypes) {
        // JLS §15.13.1: "A method reference expression consists of a ReferenceType or Primary,
        // followed by :: and a method name."
        // We need to evaluate the scope to determine what we're referencing.
        Expression scope = methodReferenceExpr.getScope();
        ResolvedType typeOfScope = withoutInferenceBounds(getType(scope));

        // MethodReference:
        //   ExpressionName :: [TypeArguments] Identifier
        //   Primary :: [TypeArguments] Identifier
        //   ReferenceType :: [TypeArguments] Identifier
        //   super :: [TypeArguments] Identifier
        //   TypeName . super :: [TypeArguments] Identifier
        //   ClassType :: [TypeArguments] new
        //   ArrayType :: new
        //
        // Unsupported scope types are rejected by findReceiverTypes() in getMethodsOfScopeType().

        // JLS §15.12.2.1: "Identify Potentially Applicable Methods"
        // "The class or interface determined by compile-time step 1 (§15.12.1) is searched
        // for all member methods that are potentially applicable to this method invocation."
        //
        // getAllMethodsAsUsages() returns member methods (declared and inherited) with the scope type's
        // arguments already substituted, so e.g. Class<Sub>::cast reports Sub rather than the type
        // variable T. This lets poly inference for pipelines like list.stream().map(Sub.class::cast)
        // refine Stream<Base> to Stream<Sub> without any consumer-side compensation (see #4989, #5080).
        Set<MethodUsage> allMethods = getMethodsOfScopeType(typeOfScope);
        String methodName = methodReferenceExpr.getIdentifier();

        // Filter methods by name.
        List<MethodUsage> candidateMethods =
                allMethods.stream().filter(m -> m.getName().equals(methodName)).collect(Collectors.toList());

        if (candidateMethods.isEmpty()) {
            throw new UnsolvedSymbolException("Cannot find method '" + methodName + "' in type " + typeOfScope);
        }

        // JLS §15.13.1: Method references have different forms based on their scope:
        //
        // Form 1: ReferenceType :: [TypeArguments] Identifier
        //   Example: String::length, Integer::parseInt
        //   Two possible interpretations:
        //   a) Static method: All function type parameters map to method parameters
        //      Example: Integer::parseInt with Function<String,Integer>
        //               → parseInt(String) is static, paramTypes = [String]
        //               → ALL paramTypes go to method parameters: [String]
        //
        //   b) Unbound instance method: First function type parameter is the receiver type
        //      Example: String::length with Function<String,Integer>
        //               → length() is instance, paramTypes = [String] where String is receiver
        //               → ONLY remaining paramTypes go to method parameters: []
        //
        // Form 2: Primary :: [TypeArguments] Identifier
        //   Example: foo::convert where foo is an expression
        //   Only instance methods (bound to the Primary expression result)
        //   ALL function type parameters map to method parameters
        //   Example: foo::convert with Function<Integer,String>
        //            → convert(int) is instance, paramTypes = [Integer]
        //            → ALL paramTypes go to method parameters: [Integer]
        //            → The receiver is foo (already bound at reference creation time)
        Optional<MethodUsage> result;

        if (scope.isTypeExpr() && !denotesExpression(scope.asTypeExpr())) {
            // JLS §15.13.1: "If the method reference expression has the form ReferenceType ::
            // [TypeArguments] Identifier, the potentially applicable methods are:"
            //
            // This is FORM 1: The scope is a type name (e.g., String, Integer, Foo)
            //
            // Two distinct cases must be tried:
            // Case 1a: Static method - all paramTypes are method parameters
            // Case 1b: Unbound instance method - first paramType is receiver, rest are method parameters

            // CASE 1a: Try static methods first
            // JLS §15.13.1: For static methods, "the arity of m is k, and the type of each
            // parameter matches the corresponding parameter type of the function type"
            // This means: ALL paramTypes map to method parameters
            List<MethodUsage> staticMethods = candidateMethods.stream()
                    .filter(m -> m.getDeclaration().isStatic())
                    .collect(Collectors.toList());

            if (!staticMethods.isEmpty()) {
                // JLS §15.12.2: Apply the method resolution process (phases 1-3)
                // Pass ALL paramTypes because they all map to method parameters
                result = MethodResolutionLogic.findMostApplicableUsage(
                        staticMethods, methodName, paramTypes, typeSolver);

                if (result.isPresent()) {
                    return result.get();
                }
            }

            // CASE 1b: Try unbound instance methods
            // JLS §15.13.1: For unbound instance methods with ReferenceType scope:
            // "The arity of m is n, where m has n formal parameters and the function type has n+1 parameter types"
            // This means: First paramType is the receiver type, remaining paramTypes are method parameters
            if (!paramTypes.isEmpty()) {
                List<MethodUsage> instanceMethods = candidateMethods.stream()
                        .filter(m -> !m.getDeclaration().isStatic())
                        .collect(Collectors.toList());

                if (!instanceMethods.isEmpty()) {
                    // Split paramTypes: first is receiver, rest are method parameters
                    // Example: Function<String, Integer> has paramTypes = [String, Integer]
                    //          For String::concat, first param (String) is receiver
                    //          Remaining params ([Integer]) go to method parameters
                    List<ResolvedType> methodParams = paramTypes.subList(1, paramTypes.size());

                    // JLS §15.12.2.2-4: Apply phases 1-3 of method resolution
                    // Pass only the method parameters (excluding receiver type)
                    result = MethodResolutionLogic.findMostApplicableUsage(
                            instanceMethods, methodName, methodParams, typeSolver);

                    if (result.isPresent()) {
                        return result.get();
                    }
                }
            }
        } else {
            // JLS §15.13.1: "If the method reference expression has the form
            // Primary :: [TypeArguments] Identifier"
            //
            // This is FORM 2: The scope is an expression (e.g., foo, myString, System.out)
            //
            // CRITICAL: In this form, the expression is evaluated and becomes the BOUND RECEIVER
            // at method reference creation time, not at invocation time.
            //
            // "The potentially applicable methods are the member methods of the type
            // of the Primary that are not static"
            //
            // For bound instance methods: ALL functional interface parameters map to method parameters
            // The receiver is NOT part of paramTypes - it's already bound to the expression result
            //
            // Example from failing test:
            //   Foo foo = new Foo();
            //   Optional<Integer> priority = Optional.of(4);
            //   priority.map(foo::convert).orElse("0");
            //
            // Analysis:
            //   - scope = foo (a Primary expression, not a type)
            //   - foo is evaluated → becomes bound receiver
            //   - map() expects Function<Integer, String>
            //   - paramTypes = [Integer] (from Function's parameter type)
            //   - convert(int) signature: takes 1 parameter
            //   - ALL paramTypes [Integer] go to method parameters
            //   - Match: convert(int) with [Integer] ✓
            List<MethodUsage> instanceMethods = candidateMethods.stream()
                    .filter(m -> !m.getDeclaration().isStatic())
                    .collect(Collectors.toList());

            if (instanceMethods.isEmpty()) {
                throw new UnsolvedSymbolException("No non-static methods named '" + methodName + "' found in type "
                        + typeOfScope + " (method reference with expression scope must reference instance methods)");
            }

            // JLS §15.12.2.2-4: Apply the three-phase method resolution
            // IMPORTANT: Pass ALL paramTypes - they ALL go to method parameters
            // The receiver (foo) is already bound and is NOT part of paramTypes
            result = MethodResolutionLogic.findMostApplicableUsage(instanceMethods, methodName, paramTypes, typeSolver);

            if (result.isPresent()) {
                return result.get();
            }
        }

        // The types of the parameters can be unknown, e.g. in Comparator.comparing(Person::getName).thenComparing(...).
        // The
        // method is known anyway if there is only one with the expected number of parameters.
        if (paramTypes.stream().anyMatch(JavaParserFacade::isNotInferred)) {
            boolean isTypeScope = scope.isTypeExpr() && !denotesExpression(scope.asTypeExpr());
            List<MethodUsage> methodsByArity = candidateMethods.stream()
                    .filter(m -> m.getNoParams()
                            == paramTypes.size()
                                    - (isTypeScope && !m.getDeclaration().isStatic() ? 1 : 0))
                    .collect(Collectors.toList());
            if (methodsByArity.size() == 1) {
                return methodsByArity.get(0);
            }
        }

        // JLS §15.12.2.5: "Choosing the Most Specific Method"
        // If we cannot find a most specific method, the reference is ambiguous or no applicable method exists
        throw new UnsupportedOperationException(
                "Unable to resolve method reference " + methodReferenceExpr + " with param types "
                        + paramTypes + ". Candidates found: "
                        + candidateMethods.size() + " method(s) named '"
                        + methodName + "' in type " + typeOfScope);
    }

    protected ResolvedType getBinaryTypeConcrete(
            Node left, Node right, boolean solveLambdas, BinaryExpr.Operator operator) {
        ResolvedType leftType = withoutInferenceBounds(getType(left, solveLambdas));
        ResolvedType rightType = withoutInferenceBounds(getType(right, solveLambdas));

        // JLS 15.18.1. String Concatenation Operator +
        // If only one operand expression is of type String, then string conversion (§5.1.11) is performed on the other
        // operand to produce a string at run time.
        //
        // The result of string concatenation is a reference to a String object that is the concatenation of the two
        // operand strings. The characters of the left-hand operand precede the characters of the right-hand operand in
        // the newly created string.

        if (operator == BinaryExpr.Operator.PLUS) {
            boolean isLeftString = leftType.isReferenceType()
                    && leftType.asReferenceType().getQualifiedName().equals(JAVA_LANG_STRING);
            boolean isRightString = rightType.isReferenceType()
                    && rightType.asReferenceType().getQualifiedName().equals(JAVA_LANG_STRING);
            if (isLeftString || isRightString) {
                return isLeftString ? leftType : rightType;
            }
        }

        // JLS 5.6.2. Binary Numeric Promotion
        //
        // Widening primitive conversion (§5.1.2) is applied to convert either or both operands as specified by the
        // following rules:
        //
        // * If either operand is of type double, the other is converted to double.
        // * Otherwise, if either operand is of type float, the other is converted to float.
        // * Otherwise, if either operand is of type long, the other is converted to long.
        // * Otherwise, both operands are converted to type int.

        // The boxed types are unboxed first.
        Optional<ResolvedPrimitiveType> leftPrimitive = toPrimitive(leftType);
        Optional<ResolvedPrimitiveType> rightPrimitive = toPrimitive(rightType);
        if (leftPrimitive.isPresent() && rightPrimitive.isPresent()) {
            if (leftPrimitive.get().isNumeric() && rightPrimitive.get().isNumeric()) {
                return leftPrimitive.get().bnp(rightPrimitive.get());
            }
            // JLS 15.22.2. Boolean Logical Operators &, ^, and |
            if (leftPrimitive.get().isBoolean() && rightPrimitive.get().isBoolean()) {
                return ResolvedPrimitiveType.BOOLEAN;
            }
        }

        if (rightType.isAssignableBy(leftType)) {
            return rightType;
        }
        return leftType;
    }

    private static Optional<ResolvedPrimitiveType> toPrimitive(ResolvedType type) {
        if (type.isPrimitive()) {
            return Optional.of(type.asPrimitive());
        }
        return type.isReferenceType() ? type.asReferenceType().toUnboxedType() : Optional.empty();
    }

    /**
     * The type of the parameters of a lambda can be a constraint, possibly on a wildcard. The operators have to consider
     * the type that is constrained.
     */
    static ResolvedType withoutInferenceBounds(ResolvedType type) {
        ResolvedType result = type;
        while (true) {
            if (result.isConstraint()) {
                result = result.asConstraintType().getBound();
            } else if (result.isWildcard() && result.asWildcard().isBounded()) {
                result = result.asWildcard().getBoundedType();
            } else {
                return result;
            }
        }
    }

    /**
     * Should return more like a TypeApplication: a TypeDeclaration and possible typeParametersValues or array
     * modifiers.
     */
    private ResolvedType getTypeConcrete(Node node, boolean solveLambdas) {
        if (node == null) throw new IllegalArgumentException();
        return node.accept(typeExtractor, solveLambdas);
    }

    /**
     * Where a node has an interface/class/enum declaration as its ancestor, return the nearest one.
     * <p>
     * NOTE: See {@link #findContainingTypeDeclOrObjectCreationExpr} if wanting to include anonymous inner classes.
     * <p>
     * For example, these all return X:
     * {@code public interface X { ... node here ... }}
     * {@code public class X { ... node here ... }}
     * {@code public enum X { ... node here ... }}
     *
     * @param node The Node whose ancestors will be traversed,
     * @return The first class/interface/enum declaration in the Node's ancestry.
     */
    protected TypeDeclaration<?> findContainingTypeDecl(Node node) {
        Node parent = node;
        while (true) {
            parent = demandParentNode(parent);
            if (parent instanceof TypeDeclaration) {
                return (TypeDeclaration<?>) parent;
            }
        }
    }

    /**
     * Where a node has an interface/class/enum declaration -- or an object creation expression (anonymous inner class)
     * -- as its ancestor, return the nearest one.
     * <p>
     * NOTE: See {@link #findContainingTypeDecl} if wanting to not include anonymous inner classes.
     * <p>
     * For example, these all return X:
     * <ul>
     *     <li>{@code public interface X { ... node here ... }}</li>
     *     <li>{@code public class X { ... node here ... }}</li>
     *     <li>{@code public enum X { ... node here ... }}</li>
     *     <li><pre>{@code
     *     new ActionListener() {
     *          ... node here ...
     *          public void actionPerformed(ActionEvent e) {
     *               ... or node here ...
     *          }
     *     }
     *     }</pre></li>
     * </ul>
     * <p>
     *
     * @param node The Node whose ancestors will be traversed,
     * @return The first class/interface/enum declaration -- or object creation expression (anonymous inner class) -- in
     * the Node's ancestry.
     */
    protected Node findContainingTypeDeclOrObjectCreationExpr(Node node) {
        Node parent = node;
        boolean detachFlag = false;
        while (true) {
            parent = demandParentNode(parent);
            if (parent instanceof BodyDeclaration) {
                if (parent instanceof TypeDeclaration) {
                    return parent;
                }
                detachFlag = true;
            }
            if (parent instanceof ObjectCreationExpr) {
                if (detachFlag) {
                    return parent;
                }
            }
        }
    }

    /**
     * Where a node has an interface/class/enum declaration -- or an object creation expression in an inner class
     * references an outer class -- as its ancestor, return the declaration corresponding to the class name specified.
     */
    protected Node findContainingTypeDeclOrObjectCreationExpr(Node node, String className) {
        // An anonymous class has no name, the named classes enclosing it come first
        String suffix = "." + className;
        for (Node parent = node.getParentNode().orElse(null);
                parent != null;
                parent = parent.getParentNode().orElse(null)) {
            if (parent instanceof TypeDeclaration) {
                TypeDeclaration<?> typeDeclaration = (TypeDeclaration<?>) parent;
                if (typeDeclaration.getNameAsString().equals(className)
                        || typeDeclaration
                                .getFullyQualifiedName()
                                .map(name -> name.equals(className) || name.endsWith(suffix))
                                .orElse(false)) {
                    return parent;
                }
            }
        }
        Node parent = node;
        boolean detachFlag = false;
        while (true) {
            parent = demandParentNode(parent);
            if (parent instanceof BodyDeclaration) {
                detachFlag = true;
            }
            if (detachFlag
                    && parent instanceof ObjectCreationExpr
                    && ((ObjectCreationExpr) parent).getType().getNameAsString().equals(className)) {
                return parent;
            }
        }
    }

    /**
     * Convert a {@link Type} into the corresponding {@link ResolvedType}.
     *
     * @param type      The type to be converted.
     * @param context   The current context.
     *
     * @return The type resolved.
     */
    protected ResolvedType convertToUsage(Type type, Context context) {
        if (context == null) {
            throw new NullPointerException("Context should not be null");
        }
        if (LambdaBodies.isInferredParameterType(type)) {
            return new JavaParserParameterDeclaration(
                            (Parameter) type.getParentNode().get(), typeSolver)
                    .getType();
        }
        if (type.isVarType()) {
            // The initializer has to be resolved by this facade, not by the symbol resolver of the AST, if any
            return type.asVarType()
                    .convertToUsage(
                            context,
                            initializer -> CallTypes.withTarget(initializer, getType(initializer), typeSolver));
        }
        return type.convertToUsage(context);
    }

    /**
     * Convert a {@link Type} into the corresponding {@link ResolvedType}.
     *
     * @param type The type to be converted.
     *
     * @return The type resolved.
     */
    public ResolvedType convertToUsage(Type type) {
        return convertToUsage(type, JavaParserFactory.getContext(type, typeSolver));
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

    public ResolvedType convert(Type type, Node node) {
        return convert(type, JavaParserFactory.getContext(node, typeSolver));
    }

    public ResolvedType convert(Type type, Context context) {
        return convertToUsage(type, context);
    }

    public MethodUsage solveMethodAsUsage(MethodCallExpr call) {
        List<ResolvedType> params = new ArrayList<>();
        if (call.getArguments() != null) {
            for (Expression param : call.getArguments()) {
                // getTypeConcrete(Node node, boolean solveLambdas)
                try {
                    params.add(getType(param, false));
                } catch (Exception e) {
                    throw failureHandler.handle(
                            e,
                            String.format("Error calculating the type of parameter %s of method call %s", param, call));
                }
                // params.add(getTypeConcrete(param, false));
            }
        }
        Context context = JavaParserFactory.getContext(call, typeSolver);
        Optional<MethodUsage> methodUsage =
                context.solveMethodAsUsage(call.getName().getId(), params);
        if (!methodUsage.isPresent()) {
            throw new UnsolvedSymbolException("Method '" + call.getName() + "' cannot be resolved in context " + call
                    + " (line: " + call.getRange().map(r -> "" + r.begin.line).orElse("??") + ") " + context
                    + ". Parameter types: " + params);
        }
        // The clone method of an array returns the type of the array (JLS 10.7)
        if (params.isEmpty()
                && call.getNameAsString().equals("clone")
                && call.getScope().isPresent()) {
            ResolvedType scopeType = getType(call.getScope().get(), false);
            if (scopeType.isArray()) {
                return methodUsage.get().replaceReturnType(scopeType);
            }
        }
        return methodUsage.get();
    }

    public ResolvedReferenceTypeDeclaration getTypeDeclaration(Node node) {
        if (node instanceof TypeDeclaration) {
            return getTypeDeclaration((TypeDeclaration) node);
        }
        if (node instanceof ObjectCreationExpr) {
            return new JavaParserAnonymousClassDeclaration((ObjectCreationExpr) node, typeSolver);
        }
        throw new IllegalArgumentException();
    }

    public ResolvedReferenceTypeDeclaration getTypeDeclaration(
            ClassOrInterfaceDeclaration classOrInterfaceDeclaration) {
        return getTypeDeclaration((TypeDeclaration<?>) classOrInterfaceDeclaration);
    }

    /**
     * "this" inserted in the given point, which type would have?
     */
    public ResolvedType getTypeOfThisIn(Node node) {
        // TODO consider static methods
        if (node instanceof ClassOrInterfaceDeclaration) {
            return new ReferenceTypeImpl(getTypeDeclaration((ClassOrInterfaceDeclaration) node));
        }
        if (node instanceof RecordDeclaration) {
            return new ReferenceTypeImpl(getTypeDeclaration((RecordDeclaration) node));
        }
        if (node instanceof EnumDeclaration) {
            JavaParserEnumDeclaration enumDeclaration =
                    new JavaParserEnumDeclaration((EnumDeclaration) node, typeSolver);
            return new ReferenceTypeImpl(enumDeclaration);
        }
        if (node instanceof ObjectCreationExpr
                && ((ObjectCreationExpr) node).getAnonymousClassBody().isPresent()) {
            JavaParserAnonymousClassDeclaration anonymousDeclaration =
                    new JavaParserAnonymousClassDeclaration((ObjectCreationExpr) node, typeSolver);
            return new ReferenceTypeImpl(anonymousDeclaration);
        }
        return getTypeOfThisIn(demandParentNode(node));
    }

    public ResolvedReferenceTypeDeclaration getTypeDeclaration(TypeDeclaration<?> typeDeclaration) {
        // The types that are resolved from now on can depend on the declaration
        resolvedTypes.dependsOn(typeDeclaration);
        return symbolResolver.toTypeDeclaration(typeDeclaration);
    }

    /**
     * Convert a {@link Class} into the corresponding {@link ResolvedType}.
     *
     * @param clazz The class to be converted.
     *
     * @return The class resolved.
     *
     * @deprecated instead consider SymbolSolver.classToResolvedType(Class<?> clazz)
     */
    @Deprecated
    public ResolvedType classToResolvedType(Class<?> clazz) {
        Solver symbolSolver = new SymbolSolver(new ReflectionTypeSolver());
        return symbolSolver.classToResolvedType(clazz);
    }
}
