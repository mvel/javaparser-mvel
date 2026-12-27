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

import com.github.javaparser.ast.DataKey;
import com.github.javaparser.ast.expr.LambdaExpr;
import com.github.javaparser.resolution.TypeSolver;
import com.github.javaparser.resolution.types.ResolvedType;
import com.google.common.collect.MapMaker;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The information inferred about a lambda expression.
 * <p>
 * It is stored in the lambda expression itself, so that it has the same life as the AST and as the type solver.
 *
 * @author Federico Tomassetti
 */
public class TypeInferenceCache {

    private static final class Record {
        private final Map<String, ResolvedType> parameterTypes = new ConcurrentHashMap<>();
        private volatile List<InferenceVariable> inferenceVariables;
    }

    // By type solver
    private static final DataKey<Map<TypeSolver, Record>> RECORDS = new DataKey<Map<TypeSolver, Record>>() {};

    private static Record recordOf(TypeSolver typeSolver, LambdaExpr lambdaExpr) {
        Map<TypeSolver, Record> records;
        synchronized (lambdaExpr) {
            if (!lambdaExpr.containsData(RECORDS)) {
                lambdaExpr.setData(RECORDS, new MapMaker().weakKeys().makeMap());
            }
            records = lambdaExpr.getData(RECORDS);
        }
        return records.computeIfAbsent(typeSolver, key -> new Record());
    }

    private static Optional<Record> findRecord(TypeSolver typeSolver, LambdaExpr lambdaExpr) {
        return lambdaExpr.findData(RECORDS).map(records -> records.get(typeSolver));
    }

    public static void addRecord(TypeSolver typeSolver, LambdaExpr lambdaExpr, String paramName, ResolvedType type) {
        recordOf(typeSolver, lambdaExpr).parameterTypes.put(paramName, type);
    }

    public static Optional<ResolvedType> retrieve(TypeSolver typeSolver, LambdaExpr lambdaExpr, String paramName) {
        return findRecord(typeSolver, lambdaExpr).map(record -> record.parameterTypes.get(paramName));
    }

    public static void recordInferenceVariables(
            TypeSolver typeSolver, LambdaExpr lambdaExpr, List<InferenceVariable> inferenceVariables) {
        recordOf(typeSolver, lambdaExpr).inferenceVariables = inferenceVariables;
    }

    public static Optional<List<InferenceVariable>> retrieveInferenceVariables(
            TypeSolver typeSolver, LambdaExpr lambdaExpr) {
        return findRecord(typeSolver, lambdaExpr).map(record -> record.inferenceVariables);
    }
}
