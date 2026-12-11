/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.archcheck;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.tngtech.archunit.core.domain.Dependency;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

/**
 * Reports every package-to-package edge that lies inside a strongly connected component of the
 * package graph. One violation per edge, worded without counts or line numbers, so the frozen
 * baseline stays stable while unrelated code changes; a new edge on a cycle is a new violation.
 */
final class PackageCycleEdges
{
    private PackageCycleEdges()
    {
    }

    static ArchCondition<JavaClass> notCloseAPackageCycle(String root)
    {
        return new ArchCondition<>("not close a package dependency cycle") //$NON-NLS-1$
        {
            private final Map<String, Set<String>> graph = new TreeMap<>();

            @Override
            public void init(Collection<JavaClass> allObjectsToTest)
            {
                graph.clear(); // the rule is a shared constant: each evaluation starts from an empty graph
                for (JavaClass origin : allObjectsToTest)
                {
                    String from = origin.getPackageName();
                    if (!isOwn(from, root))
                        continue;
                    Set<String> targets = graph.computeIfAbsent(from, k -> new TreeSet<>());
                    for (Dependency dependency : origin.getDirectDependenciesFromSelf())
                    {
                        String to = dependency.getTargetClass().getBaseComponentType().getPackageName();
                        if (isOwn(to, root) && !to.equals(from))
                            targets.add(to);
                    }
                }
            }

            @Override
            public void check(JavaClass item, ConditionEvents events)
            {
                // all work happens in finish(): the violation is a property of the whole graph
            }

            @Override
            public void finish(ConditionEvents events)
            {
                Map<String, Integer> component = stronglyConnectedComponents(graph);
                graph.forEach((from, targets) -> targets.forEach(to -> {
                    if (component.get(from).equals(component.get(to)))
                        events.add(SimpleConditionEvent.violated(from,
                            "Package " + from + " depends on " + to + ", which reaches it back")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                }));
            }
        };
    }

    private static boolean isOwn(String packageName, String root)
    {
        return packageName.equals(root) || packageName.startsWith(root + '.');
    }

    /** Tarjan's algorithm, iterative; returns the component index of every node. */
    static Map<String, Integer> stronglyConnectedComponents(Map<String, Set<String>> graph)
    {
        Set<String> nodes = new TreeSet<>(graph.keySet());
        graph.values().forEach(nodes::addAll);
        Map<String, Integer> index = new HashMap<>();
        Map<String, Integer> low = new HashMap<>();
        Map<String, Integer> component = new HashMap<>();
        Deque<String> stack = new ArrayDeque<>();
        Set<String> onStack = new TreeSet<>();
        int[] counter = {0, 0};

        for (String start : nodes)
        {
            if (index.containsKey(start))
                continue;
            Deque<Object[]> work = new ArrayDeque<>();
            work.push(new Object[] {start, graph.getOrDefault(start, Set.of()).iterator()});
            index.put(start, counter[0]);
            low.put(start, counter[0]++);
            stack.push(start);
            onStack.add(start);
            while (!work.isEmpty())
            {
                Object[] frame = work.peek();
                String node = (String)frame[0];
                @SuppressWarnings("unchecked")
                Iterator<String> next = (Iterator<String>)frame[1];
                if (next.hasNext())
                {
                    String target = next.next();
                    if (!index.containsKey(target))
                    {
                        index.put(target, counter[0]);
                        low.put(target, counter[0]++);
                        stack.push(target);
                        onStack.add(target);
                        work.push(new Object[] {target, graph.getOrDefault(target, Set.of()).iterator()});
                    }
                    else if (onStack.contains(target))
                    {
                        low.put(node, Math.min(low.get(node), index.get(target)));
                    }
                    continue;
                }
                work.pop();
                if (!work.isEmpty())
                {
                    String parent = (String)work.peek()[0];
                    low.put(parent, Math.min(low.get(parent), low.get(node)));
                }
                if (low.get(node).equals(index.get(node)))
                {
                    String member;
                    do
                    {
                        member = stack.pop();
                        onStack.remove(member);
                        component.put(member, counter[1]);
                    }
                    while (!member.equals(node));
                    counter[1]++;
                }
            }
        }
        return component;
    }
}
