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
package com.github.javaparser.metamodel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The metamodels of the nodes that other projects add to those of JavaParser.
 */
public final class MetaModelRegistry {

    private static final MetaModelRegistry INSTANCE = new MetaModelRegistry();

    private final Map<String, List<BaseNodeMetaModel>> extensions = new ConcurrentHashMap<>();

    private MetaModelRegistry() {}

    public static MetaModelRegistry getInstance() {
        return INSTANCE;
    }

    public void register(String extensionName, List<BaseNodeMetaModel> models) {
        extensions.put(extensionName, Collections.unmodifiableList(new ArrayList<>(models)));
    }

    public void unregister(String extensionName) {
        extensions.remove(extensionName);
    }

    public List<BaseNodeMetaModel> getNodeMetaModels(String extensionName) {
        return extensions.getOrDefault(extensionName, Collections.emptyList());
    }

    public List<BaseNodeMetaModel> getAllNodeMetaModels() {
        List<BaseNodeMetaModel> all = new ArrayList<>();
        extensions.values().forEach(all::addAll);
        return Collections.unmodifiableList(all);
    }
}
