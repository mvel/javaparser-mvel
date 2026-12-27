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

import com.github.javaparser.ast.Node;
import java.util.List;

/**
 * Locates nodes in the AST by <b>identity</b>.
 * <p>
 * {@link Node#equals(Object)} is a structural comparison: two occurrences of the same statement are equal, although
 * different declarations are visible to them. It also visits the whole subtree. Ranges are not an alternative, as the
 * nodes that were not created by the parser have none.
 */
final class NodePositions {

    private NodePositions() {}

    /**
     * @return the index of the very same node in the given list, or -1.
     */
    static int indexOf(List<? extends Node> nodes, Node node) {
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i) == node) {
                return i;
            }
        }
        return -1;
    }

    /**
     * @return true if the node is the given root, or one of its descendants.
     */
    static boolean isWithin(Node root, Node node) {
        for (Node current = node;
                current != null;
                current = current.getParentNode().orElse(null)) {
            if (current == root) {
                return true;
            }
        }
        return false;
    }
}
