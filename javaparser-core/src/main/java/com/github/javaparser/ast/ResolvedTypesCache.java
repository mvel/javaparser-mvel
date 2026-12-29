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
package com.github.javaparser.ast;

import com.github.javaparser.ast.body.AnnotationMemberDeclaration;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.CompactConstructorDeclaration;
import com.github.javaparser.ast.body.ConstructorDeclaration;
import com.github.javaparser.ast.body.EnumConstantDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.InitializerDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.ArrayAccessExpr;
import com.github.javaparser.ast.expr.ArrayInitializerExpr;
import com.github.javaparser.ast.expr.AssignExpr;
import com.github.javaparser.ast.expr.BinaryExpr;
import com.github.javaparser.ast.expr.CastExpr;
import com.github.javaparser.ast.expr.ConditionalExpr;
import com.github.javaparser.ast.expr.EnclosedExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.FieldAccessExpr;
import com.github.javaparser.ast.expr.InstanceOfExpr;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.ast.expr.LiteralExpr;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.MethodReferenceExpr;
import com.github.javaparser.ast.expr.Name;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import com.github.javaparser.ast.expr.PatternExpr;
import com.github.javaparser.ast.expr.SimpleName;
import com.github.javaparser.ast.expr.SwitchExpr;
import com.github.javaparser.ast.expr.ThisExpr;
import com.github.javaparser.ast.expr.UnaryExpr;
import com.github.javaparser.ast.expr.VariableDeclarationExpr;
import com.github.javaparser.ast.observer.ObservableProperty;
import com.github.javaparser.ast.stmt.BlockStmt;
import com.github.javaparser.ast.stmt.DoStmt;
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt;
import com.github.javaparser.ast.stmt.ExpressionStmt;
import com.github.javaparser.ast.stmt.ForEachStmt;
import com.github.javaparser.ast.stmt.ForStmt;
import com.github.javaparser.ast.stmt.IfStmt;
import com.github.javaparser.ast.stmt.LocalClassDeclarationStmt;
import com.github.javaparser.ast.stmt.LocalRecordDeclarationStmt;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.github.javaparser.ast.stmt.Statement;
import com.github.javaparser.ast.stmt.SwitchEntry;
import com.github.javaparser.ast.stmt.SwitchStmt;
import com.github.javaparser.ast.stmt.ThrowStmt;
import com.github.javaparser.ast.stmt.TryStmt;
import com.github.javaparser.ast.stmt.WhileStmt;
import com.github.javaparser.resolution.SymbolResolver;
import com.github.javaparser.resolution.types.ResolvedType;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * What a symbol solver found out about an AST: the types of the expressions, and the outcome of the searches of a name.
 * It is stored in the nodes, so that it does not need to be computed again, nor to be searched for:
 *
 * <ul>
 *     <li>the type of an expression is returned without visiting any other node;</li>
 *     <li>the search of a name goes up from node to node, until it reaches a block or a type declaration that was
 *     already asked for the same name.</li>
 * </ul>
 *
 * <h2>Changes</h2>
 * A change of the AST only leaves a mark on the changed node, and it tells its ancestors that there is one. It goes up
 * only until the first ancestor that already knows it, so that a sequence of changes is cheap. The marks are examined
 * all together the next time that something is asked to the symbol solver. If nothing is asked, nothing is done.
 * <p>
 * It is not enough to discard what was found in the changed node and below it:
 *
 * <ul>
 *     <li>a change in an expression affects the ones it is part of, up to the outermost one, but not their other
 *     operands. An exception is, for instance, a lambda expression: the type of another argument selects the method,
 *     that in turn gives its type to the lambda expression;</li>
 *     <li>a change of the local variables, of the pattern variables or of the local classes affects what follows it in
 *     the body of the method, but not what precedes it;</li>
 *     <li>a change of a field, of a method, of a constructor, or of an import that is not on demand, affects the bodies
 *     that mention its name, in any compilation unit. Which ones is found out lazily, when a type of the body is asked.
 *     The types of the members are always explicit, hence there is no other way of depending on them, with an
 *     exception: a lambda expression depends on the method of a functional interface without naming it;</li>
 *     <li>any other change (the declaration of a type, an import on demand...) affects everything the symbol solver
 *     found, as the other compilation units can depend on it: it is a mere increment of a counter;</li>
 *     <li>moving a node affects the node and its descendants, unless it is an expression that remains in the same
 *     statement: this is the case of an operand when an operator is replaced with the call of a method.</li>
 * </ul>
 *
 * The node that is taken out of the AST by a change keeps its type.
 */
public final class ResolvedTypesCache {

    /**
     * The kinds of searches that go from a node to its ancestors.
     */
    public enum Lookup {
        SYMBOL,
        VALUE,
        TYPE
    }

    /**
     * The types of an expression. The instances are immutable, so that a node can be safely read while it is being
     * resolved by another thread.
     */
    private static final class Entry {

        private final ResolvedTypesCache owner;

        // Updated when the changes made in the meantime turn out to be irrelevant
        private volatile int version;

        private final ResolvedType typeWithLambdas;

        private final ResolvedType typeWithoutLambdas;

        // The type that is denoted by the expression, if it is the name of a type and not of a variable
        private final ResolvedType denotedType;

        // The resolver of the compilation unit of the node, if it is known
        private final SymbolResolver resolver;

        // See LastPlace, that is used for the nodes without an entry
        private Place lastPlace;

        // By ContextualKind
        private volatile Contextual calledMethod;

        private volatile Contextual method;

        private volatile Contextual methodWithTarget;

        private volatile Contextual methodForLambdas;

        private Entry(
                ResolvedTypesCache owner,
                int version,
                ResolvedType typeWithLambdas,
                ResolvedType typeWithoutLambdas,
                ResolvedType denotedType,
                SymbolResolver resolver) {
            this.owner = owner;
            this.version = version;
            this.typeWithLambdas = typeWithLambdas;
            this.typeWithoutLambdas = typeWithoutLambdas;
            this.denotedType = denotedType;
            this.resolver = resolver;
        }

        private Entry withContextualOf(Entry other) {
            if (other != null) {
                methodWithTarget = other.methodWithTarget;
                methodForLambdas = other.methodForLambdas;
                calledMethod = other.calledMethod;
                method = other.method;
            }
            return this;
        }

        private Contextual get(ContextualKind kind) {
            switch (kind) {
                case CALLED_METHOD:
                    return calledMethod;
                case METHOD:
                    return method;
                case METHOD_FOR_LAMBDAS:
                    return methodForLambdas;
                default:
                    return methodWithTarget;
            }
        }

        private void set(ContextualKind kind, Contextual contextual) {
            switch (kind) {
                case CALLED_METHOD:
                    calledMethod = contextual;
                    break;
                case METHOD:
                    method = contextual;
                    break;
                case METHOD_FOR_LAMBDAS:
                    methodForLambdas = contextual;
                    break;
                default:
                    methodWithTarget = contextual;
            }
        }
    }

    /**
     * Something that depends also on what is around the expression. It is valid until anything changes.
     */
    private static final class Contextual {

        private final Object value;

        private final int modifications;

        private Contextual(Object value, int modifications) {
            this.value = value;
            this.modifications = modifications;
        }
    }

    /**
     * It is stored in a statement, or in the declaration of a variable, to recognize the expressions that were taken out
     * of it and then put back, e.g. as the arguments of a call that replaces an operator: their types do not change.
     * When what is stored in the statement is discarded, this is discarded too, hence the place is not the same anymore.
     */
    private static final class Place {}

    /**
     * The place that a node was taken out of.
     */
    private static final class LastPlace {

        private final Place place;

        private LastPlace(Place place) {
            this.place = place;
        }
    }

    /**
     * The outcomes of the searches that reached a block or a type declaration.
     */
    private static final class Lookups {

        private final ResolvedTypesCache owner;

        private volatile int version;

        private final Map<Lookup, Map<String, Object>> results = new EnumMap<>(Lookup.class);

        private volatile KnownResolver resolver;

        private Lookups(ResolvedTypesCache owner, int version) {
            this.owner = owner;
            this.version = version;
        }

        private synchronized Object get(Lookup kind, String name) {
            Map<String, Object> resultsByName = results.get(kind);
            return resultsByName == null ? null : resultsByName.get(name);
        }

        private synchronized void put(Lookup kind, String name, Object result) {
            results.computeIfAbsent(kind, key -> new HashMap<>(4)).put(name, result);
        }

        /**
         * Forget the names that changed since the version of this object.
         */
        private synchronized void update(int newVersion) {
            int oldVersion = version;
            for (Map<String, Object> resultsByName : results.values()) {
                resultsByName.keySet().removeIf(name -> owner.isLookupAffected(name, oldVersion));
            }
            version = newVersion;
        }

        private synchronized void forget(Lookup kind) {
            results.remove(kind);
        }

        private SymbolResolver knownResolver() {
            KnownResolver known = resolver;
            return known != null && known.detachments == owner.detachments.get() ? known.resolver : null;
        }

        private void remember(SymbolResolver newResolver) {
            if (knownResolver() == null) {
                resolver = new KnownResolver(newResolver, owner.detachments.get());
            }
        }
    }

    /**
     * The resolver of the compilation unit that contains a node. It is valid until something is detached.
     */
    private static final class KnownResolver {

        private final SymbolResolver resolver;

        private final int detachments;

        private KnownResolver(SymbolResolver resolver, int detachments) {
            this.resolver = resolver;
            this.detachments = detachments;
        }
    }

    // Keeps the symbol solver alive as long as there is a node having a type resolved by it
    @SuppressWarnings({"unused", "FieldCanBeLocal"})
    private final Object symbolSolver;

    private final AtomicInteger version = new AtomicInteger();

    // What is older than this version is obsolete, whatever it depends on
    private volatile int oldestValidVersion;

    // The version in which a declaration with the given name changed. It has only the ones after oldestValidVersion.
    private final Map<String, Integer> lastChanges = new ConcurrentHashMap<>();

    private static final int MAX_LAST_CHANGES = 10_000;

    // How many times something changed, whatever it was
    private final AtomicInteger modifications = new AtomicInteger();

    // How many times a node with something stored was detached
    private final AtomicInteger detachments = new AtomicInteger();

    // The roots of the ASTs having marks that were not examined yet
    private List<WeakReference<Node>> changedRoots = new ArrayList<>();

    private volatile boolean changed;

    // An AST can be shared among symbol solvers used by different threads
    private static final Object MARKS_LOCK = new Object();

    /**
     * @param symbolSolver the object that resolves the types, that is going to be referenced by this cache.
     */
    public ResolvedTypesCache(Object symbolSolver) {
        this.symbolSolver = symbolSolver;
    }

    private ResolvedTypesCache() {
        this(null);
    }

    /**
     * @param solveLambdas true to get the type resolved considering the lambda expressions.
     * @return the type of the node, or null if it is unknown.
     */
    public ResolvedType get(Node node, boolean solveLambdas) {
        examineChanges();
        Entry entry = validEntry(node);
        if (entry == null) {
            return null;
        }
        return solveLambdas || entry.typeWithLambdas != null ? entry.typeWithLambdas : entry.typeWithoutLambdas;
    }

    private Entry validEntry(Node node) {
        Object resolved = node.resolved;
        if (!(resolved instanceof Entry)) {
            return null;
        }
        Entry entry = (Entry) resolved;
        return entry.owner == this && isUpToDate(node, entry) ? entry : null;
    }

    /**
     * Is what was stored in the node, by this cache, still valid? The declarations that changed in the meantime are
     * examined only now, and only for the part of the AST that is needed.
     */
    private boolean isUpToDate(Node node, Object stored) {
        int storedVersion = storedVersion(stored);
        if (storedVersion == version.get()) {
            return true;
        }
        if (storedVersion < oldestValidVersion) {
            return false;
        }
        Node unit = unitOf(node);
        if (unit != null) {
            updateUnit(unit);
        } else if (node instanceof TypeDeclaration) {
            ((Lookups) stored).update(version.get());
        }
        return storedVersion(stored) == version.get();
    }

    /**
     * The outermost body, or expression that is not in a body, that contains the node. The types in a unit depend on
     * each other in many ways, but they depend on what is outside of it only through the names that it mentions: the
     * types of the members are always explicit.
     *
     * @return null if the node is not in an expression, nor in the body of a method, constructor or initializer.
     */
    private static Node unitOf(Node node) {
        Node unit = null;
        for (Node current = node; current != null; current = current.parentOrNull()) {
            if (current instanceof Expression || isBody(current)) {
                unit = current;
            }
        }
        return unit;
    }

    /**
     * Discard what is stored in the unit if it mentions something that changed, otherwise declare that it is up to date.
     */
    private void updateUnit(Node unit) {
        int newVersion = version.get();
        List<Node> nodes = new ArrayList<>();
        Set<String> names = new HashSet<>();
        int oldest = newVersion;
        Deque<Node> toVisit = new ArrayDeque<>();
        toVisit.push(unit);
        while (!toVisit.isEmpty()) {
            Node node = toVisit.pop();
            addMentionedName(node, names);
            int storedVersion = storedVersion(node.resolved);
            if (storedVersion >= oldestValidVersion && storedVersion < newVersion) {
                nodes.add(node);
                oldest = Math.min(oldest, storedVersion);
            }
            node.getChildNodes().forEach(toVisit::push);
        }
        boolean isAffected = false;
        for (String name : names) {
            isAffected = isAffected || isChanged(name, oldest);
        }
        for (Node node : nodes) {
            Object resolved = node.resolved;
            int storedVersion = storedVersion(resolved);
            if (storedVersion < oldest || storedVersion >= newVersion) {
                continue;
            }
            if (isAffected) {
                node.resolved = null;
            } else if (resolved instanceof Entry) {
                ((Entry) resolved).version = newVersion;
            } else {
                ((Lookups) resolved).update(newVersion);
            }
        }
    }

    /**
     * @return the version of an object stored by this cache, or -1.
     */
    private int storedVersion(Object resolved) {
        if (resolved instanceof Entry && ((Entry) resolved).owner == this) {
            return ((Entry) resolved).version;
        }
        return resolved instanceof Lookups && ((Lookups) resolved).owner == this ? ((Lookups) resolved).version : -1;
    }

    private boolean isChanged(String name, int sinceVersion) {
        Integer lastChange = lastChanges.get(name);
        return lastChange != null && lastChange > sinceVersion;
    }

    /**
     * @param key the name of a variable, or the name of a type, possibly qualified, followed by the number of its
     *            arguments.
     */
    private boolean isLookupAffected(String key, int sinceVersion) {
        int end = key.indexOf('<');
        for (String name : (end == -1 ? key : key.substring(0, end)).split("\\.")) {
            if (isChanged(name, sinceVersion)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return a token to be passed to the methods that store something, to be obtained before starting to compute it.
     */
    public int version() {
        examineChanges();
        return version.get();
    }

    /**
     * @param versionBeforeResolution the value of {@link #version()} before the resolution of the type. A type that was
     *                                resolved while the declarations were changing is already obsolete.
     */
    public void put(Node node, boolean solveLambdas, ResolvedType type, int versionBeforeResolution) {
        own(node);
        Object resolved = node.resolved;
        Entry old = resolved instanceof Entry
                        && ((Entry) resolved).owner == this
                        && ((Entry) resolved).version == versionBeforeResolution
                ? (Entry) resolved
                : null;
        node.resolved = new Entry(
                        this,
                        versionBeforeResolution,
                        solveLambdas ? type : old != null ? old.typeWithLambdas : null,
                        solveLambdas ? old != null ? old.typeWithoutLambdas : null : type,
                        null,
                        old != null ? old.resolver : null)
                .withContextualOf(old);
    }

    /**
     * @return the type whose name is the given expression, or null if it is unknown. Such an expression does not have a
     * type, hence {@link #get(Node, boolean)} does not return it.
     */
    public ResolvedType getDenotedType(Node node) {
        examineChanges();
        Entry entry = validEntry(node);
        return entry == null ? null : entry.denotedType;
    }

    /**
     * @see #put(Node, boolean, ResolvedType, int)
     */
    public void putDenotedType(Node node, ResolvedType type, int versionBeforeResolution) {
        own(node);
        node.resolved = new Entry(this, versionBeforeResolution, null, null, type, null);
    }

    /**
     * What is stored for a call apart from its type.
     */
    public enum ContextualKind {

        /**
         * The declaration of the method
         */
        CALLED_METHOD,
        /**
         * The method with the types that follow from the arguments
         */
        METHOD,
        /**
         * The method with the types that follow from the place of the call
         */
        METHOD_WITH_TARGET,
        /**
         * As the previous one, but without the lambdas that need it to have the types of their parameters
         */
        METHOD_FOR_LAMBDAS
    }

    /**
     * @return a token to be passed to {@link #putContextual}, to be obtained before starting to compute the value.
     */
    public int modifications() {
        examineChanges();
        return modifications.get();
    }

    /**
     * @return what was stored for an expression, if nothing changed in the meantime, or null.
     */
    public Object getContextual(ContextualKind kind, Node node) {
        int current = modifications();
        Entry entry = validEntry(node);
        if (entry == null) {
            return null;
        }
        Contextual contextual = entry.get(kind);
        return contextual != null && contextual.modifications == current ? contextual.value : null;
    }

    /**
     * Store something that depends also on what is around the expression, unlike its type.
     *
     * @param modificationsBefore the value of {@link #modifications()} before the computation of the value.
     */
    public void putContextual(ContextualKind kind, Node node, Object value, int modificationsBefore) {
        int currentVersion = version();
        if (modifications() != modificationsBefore) {
            return;
        }
        Entry entry = validEntry(node);
        if (entry == null) {
            own(node);
            entry = new Entry(this, currentVersion, null, null, null, null);
            node.resolved = entry;
        }
        entry.set(kind, new Contextual(value, modificationsBefore));
    }

    /**
     * Are the searches that reach the given node stored?
     */
    public static boolean storesLookups(Node scope) {
        return scope instanceof BlockStmt || scope instanceof TypeDeclaration;
    }

    /**
     * @param scope a node such that {@link #storesLookups(Node)} is true.
     * @return the outcome of the search of the given name starting from the given node, or null if it is unknown.
     */
    public Object getLookup(Lookup kind, Node scope, String name) {
        examineChanges();
        Lookups lookups = validLookups(scope);
        return lookups != null && lookups.owner == this ? lookups.get(kind, name) : null;
    }

    /**
     * @param versionBeforeSearch the value of {@link #version()} before the search.
     */
    public void putLookup(Lookup kind, Node scope, String name, Object result, int versionBeforeSearch) {
        own(scope);
        Object resolved = scope.resolved;
        Lookups lookups;
        if (resolved instanceof Lookups
                && ((Lookups) resolved).owner == this
                && ((Lookups) resolved).version == versionBeforeSearch) {
            lookups = (Lookups) resolved;
        } else {
            lookups = new Lookups(this, versionBeforeSearch);
            scope.resolved = lookups;
        }
        lookups.put(kind, name, result);
    }

    /**
     * Discard everything.
     */
    public synchronized void invalidateAll() {
        int newVersion = version.get() + 1;
        oldestValidVersion = newVersion;
        lastChanges.clear();
        version.set(newVersion);
        modifications.incrementAndGet();
    }

    /**
     * Discard, before their next use, the types that depend on the members or on the imports with the given names.
     */
    private synchronized void invalidate(Set<String> names) {
        if (lastChanges.size() + names.size() > MAX_LAST_CHANGES) {
            invalidateAll();
            return;
        }
        int newVersion = version.get() + 1;
        names.forEach(name -> lastChanges.put(name, newVersion));
        version.set(newVersion);
        modifications.incrementAndGet();
    }

    /**
     * Declare that the types depend on the declarations of the AST with the given node, even if no type is ever
     * requested for its nodes.
     */
    public void dependsOn(Node node) {
        own(node);
    }

    /**
     * The type of an expression, according to the resolver of its compilation unit. The compilation unit is searched for
     * only if the type is unknown.
     */
    public static ResolvedType typeOf(Expression expression) {
        Node node = expression;
        Object resolved = node.resolved;
        if (resolved instanceof Entry && ((Entry) resolved).resolver != null) {
            ResolvedTypesCache cache = ((Entry) resolved).owner;
            cache.examineChanges();
            if (node.resolved == resolved && cache.validEntry(expression) != null) {
                return ((Entry) resolved).resolver.calculateType(expression);
            }
        }
        SymbolResolver resolver = expression.getSymbolResolver();
        ResolvedType type;
        try {
            type = resolver.calculateType(expression);
        } catch (RuntimeException e) {
            // The next expression of the same block does not have to search for it, even if no type can be resolved
            rememberResolver(node, resolver);
            throw e;
        }
        resolved = node.resolved;
        if (resolved instanceof Entry && ((Entry) resolved).resolver != resolver) {
            Entry entry = (Entry) resolved;
            node.resolved = new Entry(
                            entry.owner,
                            entry.version,
                            entry.typeWithLambdas,
                            entry.typeWithoutLambdas,
                            entry.denotedType,
                            resolver)
                    .withContextualOf(entry);
            rememberResolver(node, resolver);
        }
        return type;
    }

    private static void rememberResolver(Node node, SymbolResolver resolver) {
        for (Node current = node; current != null; current = current.parentOrNull()) {
            Lookups lookups = validLookups(current);
            if (lookups != null) {
                lookups.remember(resolver);
                return;
            }
        }
    }

    /**
     * The resolver of the compilation unit that contains the given node. The search goes up only until the first node
     * that already knows it.
     */
    static SymbolResolver resolverOf(Node node) {
        Lookups closest = null;
        Node current = node;
        while (true) {
            Lookups lookups = validLookups(current);
            if (lookups != null) {
                SymbolResolver known = lookups.knownResolver();
                if (known != null) {
                    return known;
                }
                closest = closest == null ? lookups : closest;
            }
            Node parent = current.parentOrNull();
            if (parent == null) {
                break;
            }
            current = parent;
        }
        if (!(current instanceof CompilationUnit)) {
            throw new IllegalStateException("The node is not inserted in a CompilationUnit");
        }
        if (!current.containsData(Node.SYMBOL_RESOLVER_KEY)) {
            throw new IllegalStateException(
                    "Symbol resolution not configured: to configure consider setting a SymbolResolver in the ParserConfiguration");
        }
        SymbolResolver resolver = current.getData(Node.SYMBOL_RESOLVER_KEY);
        if (closest != null) {
            closest.remember(resolver);
        }
        return resolver;
    }

    private static Lookups validLookups(Node node) {
        if (!(node.resolved instanceof Lookups)) {
            return null;
        }
        ((Lookups) node.resolved).owner.examineChanges();
        Object resolved = node.resolved;
        return resolved instanceof Lookups && ((Lookups) resolved).owner.isUpToDate(node, resolved)
                ? (Lookups) resolved
                : null;
    }

    // ---- which nodes have something to be discarded
    /*
     * Node.owner is the cache whose results are stored in the node or in its descendants, if any. Invariant: if it is a
     * given cache, then the owner of all the ancestors is either the same or SEVERAL, and the cache is among the
     * dependent ones of the compilation unit.
     */
    private static final ResolvedTypesCache SEVERAL = new ResolvedTypesCache();

    private void own(Node node) {
        Node root = node;
        while (true) {
            if (root.owner == this) {
                break;
            }
            Node parent = root.parentOrNull();
            if (parent == null) {
                register(root);
                break;
            }
            root = parent;
        }
        for (Node current = node; current != null && current.owner != this; current = current.parentOrNull()) {
            current.owner = current.owner == null ? this : SEVERAL;
        }
    }

    private void register(Node root) {
        boolean isNew = !(root instanceof CompilationUnit) || !((CompilationUnit) root).hasDependentCache(this);
        if (isNew && (root.changes & BELOW) != 0) {
            // This cache was not told about these changes
            synchronized (MARKS_LOCK) {
                examineChanges(root);
            }
        }
        if (isNew && root instanceof CompilationUnit) {
            ((CompilationUnit) root).addDependentCache(this);
        }
    }

    private static Set<ResolvedTypesCache> ownersOf(Node node) {
        if (node.owner == null) {
            return Collections.emptySet();
        }
        if (node.owner != SEVERAL) {
            return Collections.singleton(node.owner);
        }
        Set<ResolvedTypesCache> owners = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Node> nodes = new ArrayDeque<>();
        nodes.push(node);
        while (!nodes.isEmpty()) {
            Node current = nodes.pop();
            if (current.owner == SEVERAL) {
                if (current.resolved instanceof Entry) {
                    owners.add(((Entry) current.resolved).owner);
                } else if (current.resolved instanceof Lookups) {
                    owners.add(((Lookups) current.resolved).owner);
                }
                current.getChildNodes().forEach(nodes::push);
            } else if (current.owner != null) {
                owners.add(current.owner);
            }
        }
        return owners;
    }

    // ---- marking the changes
    // The flags in Node.changes. These ones concern the node itself.
    private static final int CHANGED = 1;

    /**
     * The variables or the types in scope outside of the node are changed.
     */
    private static final int SCOPE = 2;

    /**
     * There are statements added or removed. It matters because they can prevent a statement from completing.
     */
    private static final int STATEMENTS = 4;

    /**
     * The node is in another position.
     */
    private static final int MOVED = 8;

    /**
     * The members of a type, or the imports, are changed: which ones is stored in the compilation unit.
     */
    private static final int MEMBERS = 64;

    private static final int MARKS = CHANGED | SCOPE | STATEMENTS | MOVED | MEMBERS;

    /**
     * There are marks in the node or in its descendants. Invariant: if it is set, it is set for all the ancestors.
     */
    private static final int BELOW = 16;

    /**
     * The same, about the marks having SCOPE or STATEMENTS.
     */
    private static final int SCOPE_BELOW = 32;

    private static void mark(Node node, int marks) {
        node.changes |= marks;
        tellAncestors(node, (marks & (SCOPE | STATEMENTS)) == 0 ? BELOW : BELOW | SCOPE_BELOW);
    }

    private static void tellAncestors(Node node, int below) {
        Node current = node;
        while ((current.changes & below) != below) {
            boolean isKnownByCaches = (current.changes & BELOW) != 0;
            current.changes |= below;
            Node parent = current.parentOrNull();
            if (parent == null) {
                if (!isKnownByCaches) {
                    notifyChanges(current);
                }
                return;
            }
            current = parent;
        }
    }

    private static void notifyChanges(Node root) {
        if (root instanceof CompilationUnit) {
            ((CompilationUnit) root).getDependentCaches().forEach(cache -> cache.addChangedRoot(root));
        } else {
            ownersOf(root).forEach(cache -> cache.addChangedRoot(root));
        }
    }

    private void addChangedRoot(Node root) {
        synchronized (MARKS_LOCK) {
            changedRoots.add(new WeakReference<>(root));
            changed = true;
        }
    }

    /**
     * To be called when a node is taken away from its parent.
     */
    static void onDetached(Node node, Node oldParent) {
        if (canChangeSilently(oldParent, node)) {
            onChange(oldParent, null, node, null);
        }
        if (node.owner != null) {
            ownersOf(node).forEach(cache -> cache.detachments.incrementAndGet());
            if (node instanceof Expression) {
                Place place = placeOf(oldParent);
                // If it was not examined after the previous move, it is still resolved according to the previous place
                setLastPlace(node, (node.changes & MOVED) == 0 || lastPlace(node) == place ? place : null);
            }
        }
        if ((node.changes & BELOW) == 0) {
            return;
        }
        if ((node.changes & SCOPE_BELOW) != 0 && !isMember(node, oldParent)) {
            // The changes of the node cannot be reached anymore from the old parent, but they affect it
            mark(oldParent, CHANGED | SCOPE | STATEMENTS);
        }
        notifyChanges(node);
    }

    private static Place lastPlace(Node node) {
        Object resolved = node.resolved;
        return resolved instanceof Entry
                ? ((Entry) resolved).lastPlace
                : resolved instanceof LastPlace ? ((LastPlace) resolved).place : null;
    }

    private static void setLastPlace(Node node, Place place) {
        if (node.resolved instanceof Entry) {
            ((Entry) node.resolved).lastPlace = place;
        } else {
            node.resolved = place == null ? null : new LastPlace(place);
        }
    }

    /**
     * @param parent the parent of an expression.
     * @return null if the type of the expression can depend on its position inside the statement, e.g. because of a
     * pattern variable or of the parameters of a lambda expression.
     */
    private static Place placeOf(Node parent) {
        Node current = parent;
        Set<Place> places = new HashSet<>();
        while (current instanceof Expression && isTransparent((Expression) current)) {
            Node next = current.parentOrNull();
            if (next == null) {
                places.add(lastPlace(current));
            } else if ((current.changes & MOVED) != 0) {
                places.add(lastPlace(current));
            }
            current = next;
        }
        if (current != null) {
            places.add(placeStoredIn(current));
        }
        return places.size() == 1 ? places.iterator().next() : null;
    }

    private static Place placeStoredIn(Node node) {
        boolean hasOneExpression = node instanceof VariableDeclarator
                || node instanceof ExpressionStmt
                || node instanceof ReturnStmt
                || node instanceof ThrowStmt
                || node instanceof IfStmt
                || node instanceof WhileStmt
                || node instanceof DoStmt;
        if (!hasOneExpression || node.owner == null) {
            return null;
        }
        if (node.resolved == null) {
            node.resolved = new Place();
        }
        return node.resolved instanceof Place ? (Place) node.resolved : null;
    }

    /**
     * Are the names that are visible in the operands the same that are visible outside of the expression?
     */
    private static boolean isTransparent(Expression expression) {
        if (expression instanceof BinaryExpr) {
            BinaryExpr.Operator operator = ((BinaryExpr) expression).getOperator();
            return operator != BinaryExpr.Operator.AND && operator != BinaryExpr.Operator.OR;
        }
        return expression instanceof MethodCallExpr
                || expression instanceof FieldAccessExpr
                || expression instanceof ArrayAccessExpr
                || expression instanceof ObjectCreationExpr
                || expression instanceof CastExpr
                || expression instanceof EnclosedExpr
                || expression instanceof AssignExpr
                || expression instanceof UnaryExpr
                        && ((UnaryExpr) expression).getOperator() != UnaryExpr.Operator.LOGICAL_COMPLEMENT;
    }

    /**
     * Does the type of the expression, or of a part of it, depend on what is around the expression?
     */
    private static boolean isContextDependent(Node expression) {
        Deque<Node> nodes = new ArrayDeque<>();
        nodes.push(expression);
        while (!nodes.isEmpty()) {
            Node node = nodes.pop();
            if (node instanceof LambdaExpr
                    || node instanceof MethodReferenceExpr
                    || node instanceof SwitchExpr
                    || node instanceof ArrayInitializerExpr
                    || node instanceof ObjectCreationExpr
                            && (((ObjectCreationExpr) node)
                                            .getAnonymousClassBody()
                                            .isPresent()
                                    || ((ObjectCreationExpr) node).getType().isUsingDiamondOperator())) {
                return true;
            }
            node.getChildNodes().forEach(nodes::push);
        }
        return false;
    }

    /**
     * To be called when a node gets a new parent.
     */
    static void onAttached(Node node) {
        Node parent = node.parentOrNull();
        if (canChangeSilently(parent, node)) {
            onChange(parent, null, null, node);
        }
        if (node.owner == null && (node.changes & BELOW) == 0) {
            return;
        }
        for (ResolvedTypesCache owner : ownersOf(node)) {
            owner.own(parent);
        }
        if (node.owner != null) {
            node.changes |= MOVED | BELOW;
        }
        tellAncestors(parent, node.changes & (BELOW | SCOPE_BELOW));
    }

    /**
     * The setters of nodes that other projects add may not notify that they replace a child. For the ones that do notify it, this
     * leaves the same marks again. The nodes with a part that nothing else depends on, see {@link #isIndependentPart},
     * are excluded because they always notify, and it is not known here which part the child was.
     */
    private static boolean canChangeSilently(Node parent, Node child) {
        return !(child instanceof Comment)
                && !(parent instanceof CallableDeclaration)
                && !(parent instanceof InitializerDeclaration)
                && !(parent instanceof CompactConstructorDeclaration)
                && !(parent instanceof VariableDeclarator);
    }

    /**
     * To be called before changing a property of a node.
     *
     * @param property the property, or null if it is an element of a list of nodes.
     */
    static void onChange(Node node, ObservableProperty property, Object oldValue, Object newValue) {
        if (node.owner == null && node.parentOrNull() == null && !(node instanceof CompilationUnit)) {
            // This is the case of the nodes being created
            return;
        }
        if (property == ObservableProperty.RANGE
                || property == ObservableProperty.COMMENT
                || property == ObservableProperty.COMMENTED_NODE
                || !(node instanceof TypeDeclaration)
                        && (property == ObservableProperty.ANNOTATIONS
                                || oldValue instanceof AnnotationExpr
                                || newValue instanceof AnnotationExpr)
                || isIndependentPart(node, property)) {
            return;
        }
        if (rememberChangedDeclarations(node, property, oldValue, newValue)) {
            mark(node, MEMBERS);
            return;
        }
        int marks = CHANGED;
        if (isLoop(node) || containsStatements(oldValue) || containsStatements(newValue)) {
            // Whether a loop can complete normally depends on its condition
            marks |= STATEMENTS;
        }
        if ((node.changes & SCOPE) == 0
                && (introducesVariables(oldValue)
                        || introducesVariables(newValue)
                        || isDeclarationAffected(node, null, property, (marks & STATEMENTS) != 0))) {
            marks |= SCOPE;
        }
        mark(node, marks);
        if (node instanceof VariableDeclarator && property != ObservableProperty.INITIALIZER) {
            // A variable is visible in its own initializer
            ((VariableDeclarator) node).getInitializer().ifPresent(i -> mark(i, CHANGED | SCOPE));
        }
    }

    // ---- examining the changes
    private void examineChanges() {
        if (!changed) {
            return;
        }
        synchronized (MARKS_LOCK) {
            modifications.incrementAndGet();
            List<WeakReference<Node>> roots = changedRoots;
            changedRoots = new ArrayList<>();
            for (WeakReference<Node> reference : roots) {
                Node root = reference.get();
                if (root != null) {
                    examineChanges(root);
                }
            }
            changed = false;
        }
    }

    private static void examineChanges(Node subtree) {
        List<Node> marked = takeMarkedNodes(subtree);
        if (marked.isEmpty()) {
            return;
        }
        // It can have been attached to another AST in the meantime
        Node root = subtree.findRootNode();
        boolean isInCompilationUnit = root instanceof CompilationUnit;
        ChangedDeclarations declarations = new ChangedDeclarations();
        for (Node node : marked) {
            int marks = node.changes & MARKS;
            node.changes &= ~MARKS;
            // The types are kept in a fragment under construction, e.g. in an expression that is being wrapped before
            // putting it back
            if ((marks & MOVED) != 0 && isInCompilationUnit) {
                discardMoved(node);
            } else if ((marks & MOVED) != 0) {
                for (Node ancestor = node.parentOrNull(); ancestor != null; ancestor = ancestor.parentOrNull()) {
                    if (lastPlace(ancestor) != lastPlace(node)) {
                        setLastPlaceOfAncestor(ancestor);
                    }
                }
            }
            if ((marks & CHANGED) != 0) {
                discardAffectedBy(node, (marks & SCOPE) != 0, (marks & STATEMENTS) != 0, declarations);
            }
        }
        if (isInCompilationUnit) {
            CompilationUnit cu = (CompilationUnit) root;
            if (cu.changedDeclarations != null) {
                declarations.addAll(cu.changedDeclarations);
                cu.changedDeclarations = null;
            }
            declarations.discardTypes(cu);
        }
    }

    /**
     * The ancestor contains something that comes from another place.
     */
    private static void setLastPlaceOfAncestor(Node ancestor) {
        if (ancestor.resolved instanceof Entry || ancestor.resolved instanceof LastPlace) {
            setLastPlace(ancestor, null);
        }
    }

    /**
     * An expression that was put back in the same statement is still valid. A new expression can contain some of them.
     */
    private static void discardMoved(Node node) {
        if (node.owner == null) {
            return;
        }
        Place place = lastPlace(node);
        if (!(node instanceof Expression)
                || !isTransparentOrLeaf((Expression) node)
                || place != null && place != placeOf(node.parentOrNull())
                || isContextDependent(node)) {
            discard(node);
        } else if (place == null) {
            node.resolved = null;
            node.getChildNodes().forEach(ResolvedTypesCache::discardMoved);
        }
    }

    private static boolean isTransparentOrLeaf(Expression expression) {
        return isTransparent(expression)
                || expression instanceof NameExpr
                || expression instanceof ThisExpr
                || expression instanceof LiteralExpr;
    }

    private static List<Node> takeMarkedNodes(Node subtree) {
        List<Node> marked = new ArrayList<>();
        Deque<Node> nodes = new ArrayDeque<>();
        nodes.push(subtree);
        while (!nodes.isEmpty()) {
            Node node = nodes.pop();
            if ((node.changes & BELOW) == 0) {
                continue;
            }
            node.changes &= ~(BELOW | SCOPE_BELOW);
            if ((node.changes & MARKS) != 0) {
                marked.add(node);
            }
            for (Node child : node.getChildNodes()) {
                nodes.push(child);
            }
        }
        return marked;
    }

    private static void discardAffectedBy(
            Node node, boolean changesScope, boolean changesStatements, ChangedDeclarations declarations) {
        // The outermost node whose descendants are affected
        Node affected = null;
        // The innermost declaration of a member, or of an import, that contains the node
        Node member = null;
        Node child = null;
        Node current = node;
        // The variables that are visible inside of the same expression change
        boolean changesInnerScope = changesScope && !isOnlyVariable(node);
        while (true) {
            if (member == null && (current instanceof BodyDeclaration || current instanceof ImportDeclaration)) {
                member = current;
            }
            if (current instanceof Expression || current instanceof ExplicitConstructorInvocationStmt) {
                affected = current;
            } else if (current instanceof SwitchStmt && (child == null || !(child instanceof SwitchEntry))) {
                // The labels depend on the type of the selector
                affected = current;
            }
            if (child != null) {
                if (isDeclarationAffected(current, child, null, changesStatements)) {
                    changesScope = true;
                    // A variable is visible in its own initializer
                    changesInnerScope |=
                            !isOnlyVariable(current) || !(child instanceof Expression) || isUsedIn(child, current);
                }
                if (isLoop(current) && child instanceof Expression) {
                    changesStatements = true;
                }
            }
            Node parent = current.parentOrNull();
            if (parent == null || isBody(current)) {
                break;
            }
            child = current;
            current = parent;
        }
        if (current instanceof CompilationUnit) {
            if (affected instanceof AnnotationExpr && !(affected.parentOrNull() instanceof TypeDeclaration)) {
                // Nothing depends on an annotation, except for the one that declares a functional interface
                discard(affected);
            } else {
                declarations.add(member);
            }
        } else if (changesScope) {
            if (affected != null) {
                discardExpression(node, affected, changesInnerScope);
            }
            discardWhatFollows(node, affected, current);
        } else if (affected != null) {
            discardExpression(node, affected, false);
        }
    }

    /**
     * Java does not allow it if the type of the variable is inferred, but there can be such an initializer while an AST
     * is being changed.
     */
    private static boolean isUsedIn(Node initializer, Node variable) {
        String name = ((VariableDeclarator) variable).getNameAsString();
        Deque<Node> nodes = new ArrayDeque<>();
        nodes.push(initializer);
        while (!nodes.isEmpty()) {
            Node node = nodes.pop();
            if (node instanceof NameExpr && ((NameExpr) node).getNameAsString().equals(name)) {
                return true;
            }
            node.getChildNodes().forEach(nodes::push);
        }
        return false;
    }

    private static boolean isOnlyVariable(Node node) {
        Node parent = node.parentOrNull();
        return node instanceof VariableDeclarator
                && parent instanceof VariableDeclarationExpr
                && ((VariableDeclarationExpr) parent).getVariables().size() == 1;
    }

    /**
     * The types of the operands do not depend on each other, with the exception of the ones, such as a lambda expression,
     * whose type depends on the method that is called.
     *
     * @param changed a node that is in the outermost expression.
     */
    private static void discardExpression(Node changed, Node outermost, boolean changesScope) {
        for (Node node = changed; ; node = node.parentOrNull()) {
            boolean hasIndependentOperands = node instanceof Expression
                            && (isTransparentOrLeaf((Expression) node)
                                    || node instanceof BinaryExpr
                                    || node instanceof UnaryExpr
                                    || node instanceof ConditionalExpr
                                    || node instanceof VariableDeclarationExpr)
                    || node instanceof VariableDeclarator
                    || node instanceof SimpleName;
            if (changesScope || !hasIndependentOperands) {
                discard(outermost);
                return;
            }
            if (node == outermost) {
                break;
            }
        }
        Node child = null;
        for (Node node = changed; ; node = node.parentOrNull()) {
            if (node.resolved instanceof Entry) {
                node.resolved = null;
            }
            for (Node operand : node.getChildNodes()) {
                if (operand != child && operand.owner != null && isContextDependent(operand)) {
                    discard(operand);
                }
            }
            if (node == outermost) {
                return;
            }
            child = node;
        }
    }

    /**
     * A variable is visible only after its declaration. Hence, a change of the local variables affects what follows it,
     * but not what precedes it. It matters when an AST is rewritten while it is being visited: what precedes is already
     * resolved, and it is going to be used again.
     */
    private static void discardWhatFollows(Node changed, Node expression, Node body) {
        if (expression == null) {
            // Which one of its children changed is unknown
            discardContentOf(changed);
        }
        Node child = expression == null ? changed : expression;
        while (child != body) {
            Node parent = child.parentOrNull();
            List<? extends Node> siblings = parent instanceof BlockStmt
                    ? ((BlockStmt) parent).getStatements()
                    : parent instanceof SwitchEntry
                            ? ((SwitchEntry) parent).getStatements()
                            : parent instanceof SwitchStmt ? ((SwitchStmt) parent).getEntries() : null;
            if (child instanceof LocalClassDeclarationStmt || child instanceof LocalRecordDeclarationStmt) {
                discardContentOf(parent);
            } else if (siblings != null && (child instanceof Statement || child instanceof SwitchEntry)) {
                for (int i = siblings.size() - 1; i >= 0 && siblings.get(i) != child; i--) {
                    discard(siblings.get(i));
                }
            } else if (!(child instanceof Statement) && !(parent instanceof ExpressionStmt)) {
                // The variables declared by a part of a statement, e.g. by a condition, are visible in the other ones
                discardContentOf(parent);
            }
            child = parent;
        }
    }

    private static void discardContentOf(Node body) {
        Object lookups = body.resolved;
        ResolvedTypesCache owner = body.owner;
        discard(body);
        if (lookups instanceof Lookups) {
            // The local classes are searched in the body, the variables only outside of it
            ((Lookups) lookups).forget(Lookup.TYPE);
            body.resolved = lookups;
            body.owner = owner;
        }
    }

    /**
     * Discard what is stored in a node and in its descendants.
     */
    private static void discard(Node subtree) {
        Deque<Node> nodes = new ArrayDeque<>();
        nodes.push(subtree);
        while (!nodes.isEmpty()) {
            Node node = nodes.pop();
            if (node.owner != null) {
                node.owner = null;
                node.resolved = null;
                for (Node child : node.getChildNodes()) {
                    nodes.push(child);
                }
            }
        }
    }

    // ---- the changes of the declarations
    /**
     * The members and the imports that changed. The types that depend on them are recognized by name, see
     * {@link #unitOf(Node)}.
     */
    static final class ChangedDeclarations {

        /**
         * It is not the name of anything. It stands for the abstract method of a functional interface, that lambda
         * expressions and method references depend on without naming it.
         */
        private static final String FUNCTIONAL_METHOD = "->";

        private boolean isEverythingAffected;

        private final Set<String> members = new HashSet<>();

        private final Set<String> imports = new HashSet<>();

        private void addAll(ChangedDeclarations other) {
            isEverythingAffected |= other.isEverythingAffected;
            members.addAll(other.members);
            imports.addAll(other.imports);
        }

        /**
         * @param declaration a member, or an import, that is in a compilation unit. Null if something else changed.
         */
        private void add(Node declaration) {
            if (declaration instanceof ImportDeclaration) {
                addNames(declaration, null);
                return;
            }
            Node type = declaration == null ? null : declaration.parentOrNull();
            if (!(type instanceof TypeDeclaration)) {
                // It can be a member of an enum constant with a body
                isEverythingAffected = true;
                return;
            }
            addNames(declaration, type);
            // The body depends on the signature, and the initializer on the type of the field
            discard(declaration);
        }

        /**
         * @param type the declaring type of a member.
         */
        private void addNames(Object declaration, Node type) {
            if (declaration instanceof NodeList) {
                ((NodeList<?>) declaration).forEach(element -> addNames(element, type));
            } else if (declaration instanceof ImportDeclaration) {
                ImportDeclaration importDeclaration = (ImportDeclaration) declaration;
                if (importDeclaration.isAsterisk()) {
                    isEverythingAffected = true;
                } else {
                    imports.add(importDeclaration.getName().getIdentifier());
                }
            } else if (declaration instanceof FieldDeclaration) {
                ((FieldDeclaration) declaration).getVariables().forEach(v -> members.add(v.getNameAsString()));
            } else if (declaration instanceof MethodDeclaration) {
                members.add(((MethodDeclaration) declaration).getNameAsString());
                if (!(type instanceof ClassOrInterfaceDeclaration)
                        || ((ClassOrInterfaceDeclaration) type).isInterface()) {
                    members.add(FUNCTIONAL_METHOD);
                }
            } else if (declaration instanceof ConstructorDeclaration) {
                members.add(((ConstructorDeclaration) declaration).getNameAsString());
                members.add(FUNCTIONAL_METHOD);
            } else if (declaration instanceof EnumConstantDeclaration) {
                members.add(((EnumConstantDeclaration) declaration).getNameAsString());
            } else if (declaration instanceof AnnotationMemberDeclaration) {
                members.add(((AnnotationMemberDeclaration) declaration).getNameAsString());
            } else if (declaration != null && !(declaration instanceof InitializerDeclaration)) {
                // The types are inherited, and mentioned by the signatures of any compilation unit
                isEverythingAffected = true;
            }
        }

        private void discardTypes(CompilationUnit cu) {
            if (imports.contains("FunctionalInterface")) {
                isEverythingAffected = true;
            }
            if (!isEverythingAffected && !imports.isEmpty()) {
                cu.getTypes().forEach(this::addMembersThatMentionTheImports);
                members.addAll(imports);
            }
            if (isEverythingAffected) {
                cu.getDependentCaches().forEach(ResolvedTypesCache::invalidateAll);
            } else if (!members.isEmpty()) {
                cu.getDependentCaches().forEach(cache -> cache.invalidate(members));
            }
        }

        private void addMembersThatMentionTheImports(TypeDeclaration<?> type) {
            for (Node child : type.getChildNodes()) {
                if (child instanceof TypeDeclaration) {
                    addMembersThatMentionTheImports((TypeDeclaration<?>) child);
                } else if (signatureMentionsTheImports(child)) {
                    // If it is not a member it is a part of the header of the type
                    add(child instanceof BodyDeclaration ? child : null);
                }
            }
        }

        private boolean signatureMentionsTheImports(Node signature) {
            Set<String> names = new HashSet<>();
            Deque<Node> nodes = new ArrayDeque<>();
            nodes.push(signature);
            while (!nodes.isEmpty()) {
                Node node = nodes.pop();
                if (isBody(node) || node instanceof AnnotationExpr) {
                    continue;
                }
                addMentionedName(node, names);
                node.getChildNodes().forEach(nodes::push);
            }
            return !Collections.disjoint(names, imports);
        }
    }

    private static void addMentionedName(Node node, Set<String> names) {
        if (node instanceof SimpleName) {
            names.add(((SimpleName) node).getIdentifier());
        } else if (node instanceof Name) {
            names.add(((Name) node).getIdentifier());
        } else if (node instanceof LambdaExpr) {
            names.add(ChangedDeclarations.FUNCTIONAL_METHOD);
        } else if (node instanceof MethodReferenceExpr) {
            names.add(ChangedDeclarations.FUNCTIONAL_METHOD);
            names.add(((MethodReferenceExpr) node).getIdentifier());
        } else if (node instanceof TryStmt && ((TryStmt) node).getResources().isNonEmpty()) {
            // What it throws
            names.add("close");
        }
    }

    private static boolean isMember(Node node, Node parent) {
        return node instanceof BodyDeclaration && parent instanceof TypeDeclaration
                || node instanceof ImportDeclaration && parent instanceof CompilationUnit;
    }

    /**
     * The names that are going to disappear from the AST have to be stored: the declarations that have a mark are found
     * in the AST when the changes are examined, but not under their previous name.
     *
     * @return true if there is nothing else to be known about the change: it adds or removes members or imports.
     */
    private static boolean rememberChangedDeclarations(
            Node node, ObservableProperty property, Object oldValue, Object newValue) {
        Object removed = null;
        Object added = null;
        Node type = null;
        String oldName = null;
        if (node instanceof TypeDeclaration
                ? property == ObservableProperty.MEMBERS
                        || property == ObservableProperty.ENTRIES
                        || property == null && (hasMembers(oldValue) || hasMembers(newValue))
                : node instanceof CompilationUnit
                        && (property == ObservableProperty.IMPORTS
                                || property == null && (hasImports(oldValue) || hasImports(newValue)))) {
            type = node;
            removed = oldValue;
            added = newValue;
        } else if (node instanceof SimpleName || node instanceof Name) {
            if (property == ObservableProperty.IDENTIFIER && declares(node.parentOrNull())) {
                oldName = (String) oldValue;
            }
        } else if (property == ObservableProperty.NAME && declares(node)) {
            oldName = oldValue instanceof SimpleName
                    ? ((SimpleName) oldValue).getIdentifier()
                    : oldValue instanceof Name ? ((Name) oldValue).getIdentifier() : null;
        } else if (node instanceof FieldDeclaration && oldValue instanceof VariableDeclarator) {
            oldName = ((VariableDeclarator) oldValue).getNameAsString();
        } else if (!(node instanceof FieldDeclaration && property == ObservableProperty.VARIABLES)
                && !(node instanceof ImportDeclaration && property == ObservableProperty.ASTERISK)) {
            return false;
        }
        CompilationUnit cu = compilationUnitOfDeclaration(node);
        if (cu == null) {
            return false;
        }
        synchronized (MARKS_LOCK) {
            if (cu.changedDeclarations == null) {
                cu.changedDeclarations = new ChangedDeclarations();
            }
            ChangedDeclarations changes = cu.changedDeclarations;
            if (type != null) {
                changes.addNames(removed, type);
                changes.addNames(added, type);
            } else if (oldName != null) {
                boolean isImport = node instanceof ImportDeclaration || node instanceof Name;
                (isImport ? changes.imports : changes.members).add(oldName);
            } else if (property == ObservableProperty.ASTERISK) {
                changes.isEverythingAffected = true;
            } else if (property == ObservableProperty.VARIABLES && oldValue instanceof NodeList) {
                for (Object variable : (NodeList<?>) oldValue) {
                    changes.members.add(((VariableDeclarator) variable).getNameAsString());
                }
            }
        }
        return type != null;
    }

    private static boolean hasMembers(Object value) {
        return value instanceof BodyDeclaration
                || value instanceof NodeList
                        && !((NodeList<?>) value).isEmpty()
                        && ((NodeList<?>) value).get(0) instanceof BodyDeclaration;
    }

    private static boolean hasImports(Object value) {
        return value instanceof ImportDeclaration
                || value instanceof NodeList
                        && !((NodeList<?>) value).isEmpty()
                        && ((NodeList<?>) value).get(0) instanceof ImportDeclaration;
    }

    private static boolean declares(Node node) {
        return node instanceof CallableDeclaration
                || node instanceof EnumConstantDeclaration
                || node instanceof AnnotationMemberDeclaration
                || node instanceof ImportDeclaration
                || node instanceof VariableDeclarator && node.parentOrNull() instanceof FieldDeclaration;
    }

    /**
     * @return null if the declaration is local, or if it is detached.
     */
    private static CompilationUnit compilationUnitOfDeclaration(Node node) {
        for (Node current = node; current != null; current = current.parentOrNull()) {
            if (current instanceof CompilationUnit) {
                return (CompilationUnit) current;
            }
            if (current instanceof Expression || current instanceof Statement) {
                return null;
            }
        }
        return null;
    }

    // ---- what depends on what
    /**
     * Is the property a part of a declaration which nothing outside of it depends on?
     */
    private static boolean isIndependentPart(Node node, ObservableProperty property) {
        if (property == ObservableProperty.BODY) {
            return node instanceof CallableDeclaration
                    || node instanceof InitializerDeclaration
                    || node instanceof CompactConstructorDeclaration;
        }
        return property == ObservableProperty.INITIALIZER
                && node instanceof VariableDeclarator
                && node.parentOrNull() instanceof FieldDeclaration;
    }

    /**
     * Is the node such an independent part? Nothing outside of it depends on its content.
     */
    private static boolean isBody(Node node) {
        Node parent = node.parentOrNull();
        if (node instanceof BlockStmt) {
            return parent instanceof CallableDeclaration
                    || parent instanceof InitializerDeclaration
                    || parent instanceof CompactConstructorDeclaration;
        }
        return node instanceof Expression
                && parent instanceof VariableDeclarator
                && parent.parentOrNull() instanceof FieldDeclaration;
    }

    /**
     * Does a change in the given child of a node, or in the node itself if the child is null, affect the declarations
     * that are visible outside of the node?
     */
    private static boolean isDeclarationAffected(
            Node node, Node child, ObservableProperty property, boolean changesStatements) {
        if (node instanceof VariableDeclarator) {
            VariableDeclarator variable = (VariableDeclarator) node;
            boolean isInitializer =
                    child == null ? property == ObservableProperty.INITIALIZER : child instanceof Expression;
            return !isInitializer || isInferred(variable);
        }
        if (node instanceof ForEachStmt) {
            // The type of the variable can be inferred from the iterable expression
            if (child != null && !(child instanceof Expression)) {
                return false;
            }
            VariableDeclarationExpr variable = ((ForEachStmt) node).getVariable();
            return variable == null || variable.getVariables().stream().anyMatch(ResolvedTypesCache::isInferred);
        }
        if (node instanceof IfStmt || isLoop(node)) {
            // Which pattern variables are introduced depends on the condition, and on the statements that complete
            // normally
            return (changesStatements || child == null || child instanceof Expression) && introducesVariables(node);
        }
        return node instanceof BodyDeclaration || node instanceof Parameter || node instanceof PatternExpr;
    }

    private static boolean isLoop(Node node) {
        return node instanceof WhileStmt || node instanceof DoStmt || node instanceof ForStmt;
    }

    private static boolean isInferred(VariableDeclarator variable) {
        return variable.getType() == null
                || variable.getType().isVarType()
                || variable.getType().isUnknownType();
    }

    private static boolean containsStatements(Object value) {
        if (value instanceof NodeList) {
            for (Object element : (NodeList<?>) value) {
                if (element instanceof Statement) {
                    return true;
                }
            }
            return false;
        }
        return value instanceof Statement;
    }

    /**
     * Are there variables or types, declared by the given nodes, that are visible outside of them?
     */
    private static boolean introducesVariables(Object value) {
        if (value instanceof NodeList) {
            for (Object element : (NodeList<?>) value) {
                if (introducesVariables(element)) {
                    return true;
                }
            }
            return false;
        }
        if (value instanceof ExpressionStmt) {
            return ((ExpressionStmt) value).getExpression() instanceof VariableDeclarationExpr;
        }
        if (value instanceof LocalClassDeclarationStmt || value instanceof LocalRecordDeclarationStmt) {
            return true;
        }
        if (value instanceof IfStmt) {
            return containsPattern(((IfStmt) value).getCondition());
        }
        if (value instanceof WhileStmt) {
            return containsPattern(((WhileStmt) value).getCondition());
        }
        if (value instanceof DoStmt) {
            return containsPattern(((DoStmt) value).getCondition());
        }
        if (value instanceof ForStmt) {
            return containsPattern(((ForStmt) value).getCompare().orElse(null));
        }
        if (value instanceof VariableDeclarationExpr || value instanceof VariableDeclarator) {
            return true;
        }
        return value instanceof Expression && containsPattern((Expression) value);
    }

    /**
     * Is there a pattern variable that can be in scope outside of the expression? See JLS 6.3.1: it depends only on these
     * operators, there is no need to visit their operands.
     */
    private static boolean containsPattern(Node expression) {
        if (expression instanceof BinaryExpr) {
            return containsPattern(((BinaryExpr) expression).getLeft())
                    || containsPattern(((BinaryExpr) expression).getRight());
        }
        if (expression instanceof UnaryExpr) {
            return containsPattern(((UnaryExpr) expression).getExpression());
        }
        if (expression instanceof EnclosedExpr) {
            return containsPattern(((EnclosedExpr) expression).getInner());
        }
        return expression instanceof PatternExpr
                || expression instanceof InstanceOfExpr
                        && ((InstanceOfExpr) expression).getPattern().isPresent();
    }
}
