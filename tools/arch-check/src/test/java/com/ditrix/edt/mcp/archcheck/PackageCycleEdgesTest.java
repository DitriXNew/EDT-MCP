/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.archcheck;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

class PackageCycleEdgesTest
{
    @Test
    void longCycleIsOneComponentAndItsTailIsNot()
    {
        // a -> b -> c -> a is a cycle; d hangs off it; e -> e has no other package
        Map<String, Set<String>> graph = Map.of("a", Set.of("b"), "b", Set.of("c"), "c", Set.of("a", "d"),
            "d", Set.of(), "e", Set.of("a"));

        Map<String, Integer> component = PackageCycleEdges.stronglyConnectedComponents(graph);

        assertEquals(component.get("a"), component.get("b"));
        assertEquals(component.get("a"), component.get("c"));
        assertNotEquals(component.get("a"), component.get("d"));
        assertNotEquals(component.get("a"), component.get("e"));
        assertNotEquals(component.get("d"), component.get("e"));
    }

    @Test
    void twoSeparateCyclesStaySeparate()
    {
        Map<String, Set<String>> graph = Map.of("a", Set.of("b"), "b", Set.of("a", "c"), "c", Set.of("d"),
            "d", Set.of("c"));

        Map<String, Integer> component = PackageCycleEdges.stronglyConnectedComponents(graph);

        assertEquals(component.get("a"), component.get("b"));
        assertEquals(component.get("c"), component.get("d"));
        assertNotEquals(component.get("a"), component.get("c"));
    }
}
