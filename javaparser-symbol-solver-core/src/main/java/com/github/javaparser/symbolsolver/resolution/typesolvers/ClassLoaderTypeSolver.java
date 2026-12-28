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

package com.github.javaparser.symbolsolver.resolution.typesolvers;

import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration;
import com.github.javaparser.resolution.model.SymbolReference;
import com.github.javaparser.symbolsolver.reflectionmodel.ReflectionFactory;
import com.github.javaparser.symbolsolver.utils.ModuleLayerHelper;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * This TypeSolver wraps a ClassLoader. It can solve all types that the given ClassLoader can load.
 * This is intended to be used with custom classloaders. To support typical cases based on reflection
 * just use the ReflectionTypeSolver
 *
 * @author Federico Tomassetti
 */
public class ClassLoaderTypeSolver implements TypeSolver {

    private TypeSolver parent;
    private ClassLoader classLoader;
    private HashMap<String, Set<String>> modulePackages;

    /*
     * The names in the packages java.* that do not correspond to any class. They are the same for all the class loaders,
     * and they never change, because only the JDK can define classes in such packages. They are looked up very often,
     * since each simple name could be the name of a class of java.lang, and a failure is expensive.
     */
    private static final Set<String> MISSING_JDK_CLASSES = ConcurrentHashMap.newKeySet();
    private static final int MAX_MISSING_JDK_CLASSES = 10_000;

    // The names that were not found are not cached: a class loader can define more classes later
    private final Map<String, ResolvedReferenceTypeDeclaration> foundTypes = new ConcurrentHashMap<>();
    // The declarations reference the root
    private volatile TypeSolver rootOfFoundTypes;

    public ClassLoaderTypeSolver(ClassLoader classLoader) {
        this.classLoader = classLoader;
        this.modulePackages = new HashMap<>();
    }

    /**
     * Create a ClassLoaderTypeSolver with a list of module layers to check when solving types in modules. If
     * moduleLayers is empty, tryToSolveTypeInModule will always return SymbolReference.unsolved
     *
     * @param classLoader the ClassLoader that should be used for type solving
     * @param moduleLayers MUST be {@code Iterable<java.lang.ModuleLayer>}. Object is only used in the signature for
     *                     Java 8 compatibility.
     */
    public ClassLoaderTypeSolver(ClassLoader classLoader, Iterable<Object> moduleLayers) {
        this(classLoader);
        setModulePackagesFromLayers(moduleLayers);
    }

    protected void setModulePackagesFromLayers(Iterable<Object> moduleLayers) {
        modulePackages = ModuleLayerHelper.getModulePackagesFromLayers(moduleLayers);
    }

    @Override
    public TypeSolver getParent() {
        return parent;
    }

    @Override
    public void setParent(TypeSolver parent) {
        Objects.requireNonNull(parent);
        if (this.parent != null) {
            throw new IllegalStateException("This TypeSolver already has a parent.");
        }
        if (parent == this) {
            throw new IllegalStateException("The parent of this TypeSolver cannot be itself.");
        }
        this.parent = parent;
    }

    protected boolean filterName(String name) {
        return true;
    }

    @Override
    public SymbolReference<ResolvedReferenceTypeDeclaration> tryToSolveTypeInModule(
            String qualifiedModuleName, String simpleTypeName) {
        if (filterName(qualifiedModuleName)) {
            if (classLoader == null) {
                throw new RuntimeException(
                        "The ClassLoaderTypeSolver has been probably loaded through the bootstrap class loader. This usage is not supported by the JavaSymbolSolver");
            }
            if (modulePackages.containsKey(qualifiedModuleName)) {
                Set<String> packages = modulePackages.get(qualifiedModuleName);

                for (String packageName : packages) {
                    String className = packageName + "." + simpleTypeName;
                    SymbolReference<ResolvedReferenceTypeDeclaration> maybeSolved = tryToSolveType(className);
                    if (maybeSolved.isSolved()) {
                        return maybeSolved;
                    }
                }
            }
            return SymbolReference.unsolved();
        }
        return SymbolReference.unsolved();
    }

    @Override
    public SymbolReference<ResolvedReferenceTypeDeclaration> tryToSolveType(String name) {
        TypeSolver root = getRoot();
        if (root != rootOfFoundTypes) {
            foundTypes.clear();
            rootOfFoundTypes = root;
        }
        ResolvedReferenceTypeDeclaration foundType = foundTypes.get(name);
        if (foundType != null) {
            return SymbolReference.solved(foundType);
        }
        if (MISSING_JDK_CLASSES.contains(name)) {
            return SymbolReference.unsolved();
        }
        SymbolReference<ResolvedReferenceTypeDeclaration> result = tryToSolveUncachedType(name);
        if (result.isSolved()) {
            foundTypes.put(name, result.getCorrespondingDeclaration());
        } else if (name.startsWith("java.") && filterName(name) && isMissingInJdk(name)) {
            if (MISSING_JDK_CLASSES.size() >= MAX_MISSING_JDK_CLASSES) {
                MISSING_JDK_CLASSES.clear();
            }
            MISSING_JDK_CLASSES.add(name);
        }
        return result;
    }

    /**
     * This class loader may not see the whole JDK, e.g. if its parent is the bootstrap class loader.
     */
    private static boolean isMissingInJdk(String name) {
        // The platform class loader, or the one of the extensions in Java 8
        ClassLoader jdk = ClassLoader.getSystemClassLoader().getParent();
        // The name of a nested class can be qualified by dots
        StringBuilder className = new StringBuilder(name);
        while (true) {
            try {
                Class.forName(className.toString(), false, jdk);
                return false;
            } catch (ClassNotFoundException e) {
                int lastDot = className.lastIndexOf(".");
                if (lastDot == -1) {
                    return true;
                }
                className.setCharAt(lastDot, '$');
            } catch (LinkageError e) {
                return false;
            }
        }
    }

    private SymbolReference<ResolvedReferenceTypeDeclaration> tryToSolveUncachedType(String name) {
        if (filterName(name)) {
            try {
                // Some implementations could return null when the class was loaded through the bootstrap classloader
                // see https://docs.oracle.com/javase/8/docs/api/java/lang/Class.html#getClassLoader--
                if (classLoader == null) {
                    throw new RuntimeException(
                            "The ClassLoaderTypeSolver has been probably loaded through the bootstrap class loader. This usage is not supported by the JavaSymbolSolver");
                }

                Class<?> clazz = classLoader.loadClass(name);
                return SymbolReference.solved(ReflectionFactory.typeDeclarationFor(clazz, getRoot()));
            } catch (NoClassDefFoundError e) {
                // We can safely ignore this one because it is triggered when there are package names which are almost
                // the
                // same as class name, with the exclusion of the case.
                // For example:
                // java.lang.NoClassDefFoundError: com/github/javaparser/printer/ConcreteSyntaxModel
                // (wrong name: com/github/javaparser/printer/concretesyntaxmodel)
                // note that this exception seems to be thrown only on certain platform (mac yes, linux no)
                return SymbolReference.unsolved();
            } catch (ClassNotFoundException e) {
                // it could be an inner class
                int lastDot = name.lastIndexOf('.');
                if (lastDot == -1) {
                    return SymbolReference.unsolved();
                }
                String parentName = name.substring(0, lastDot);
                String childName = name.substring(lastDot + 1);
                SymbolReference<ResolvedReferenceTypeDeclaration> parent = tryToSolveType(parentName);
                if (parent.isSolved()) {
                    Optional<ResolvedReferenceTypeDeclaration> innerClass =
                            parent.getCorrespondingDeclaration().internalTypes().stream()
                                    .filter(it -> it.getName().equals(childName))
                                    .findFirst();
                    return innerClass.map(SymbolReference::solved).orElseGet(() -> SymbolReference.unsolved());
                }
                return SymbolReference.unsolved();
            }
        } else {
            return SymbolReference.unsolved();
        }
    }
}
