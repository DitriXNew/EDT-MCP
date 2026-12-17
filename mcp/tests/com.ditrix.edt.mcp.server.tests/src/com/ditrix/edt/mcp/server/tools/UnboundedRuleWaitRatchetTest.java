// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * #1352: a workspace rule is waited for with a bound. A {@code workspace.run(...)} or {@code beginRule(...)} whose
 * monitor is {@code null} or a {@code NullProgressMonitor} waits for the rule until its holder lets go, and a build
 * can hold it for minutes. Such a call fails this test unless {@link #ALLOWED} names it with its reason; bound a new
 * one through {@code BoundedRule} and a {@code WriteStartGate} instead.
 */
public class UnboundedRuleWaitRatchetTest
{
    /** An allowed unbounded wait: the number of such calls in the source, and why it may wait. */
    private record Allowed(int calls, String reason)
    {
    }

    /** Every unbounded rule wait left in production, per source. */
    private static final Map<String, Allowed> ALLOWED = Map.of(
        "McpCoreStartup.java", new Allowed(1, //$NON-NLS-1$
            "plug-in startup, no tool call waits on it; it runs before the server answers anything"), //$NON-NLS-1$
        // TODO(#1352, integrator): the sibling change bounds the next two; remove them when it lands.
        "tools/impl/DeleteProjectTool.java", new Allowed(1, //$NON-NLS-1$
            "sibling of #1352: delete_project, bounded in the other half of the issue"), //$NON-NLS-1$
        "utils/WorkspaceProjectImport.java", new Allowed(1, //$NON-NLS-1$
            "sibling of #1352: import_existing_project, bounded in the other half of the issue")); //$NON-NLS-1$

    /** A call that waits for a workspace rule: a workspace operation or a job manager's beginRule. */
    private static final Pattern RULE_WAIT = Pattern.compile(
        "(?:[wW]orkspace(?:\\(\\))?\\s*\\.\\s*run|\\.\\s*beginRule)\\s*\\("); //$NON-NLS-1$

    private static Path sources()
    {
        return com.ditrix.edt.mcp.server.SourceTree.root()
            .resolve("mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server"); //$NON-NLS-1$
    }

    @Test
    public void everyUnboundedRuleWaitIsAllowedWithAReason() throws IOException
    {
        Map<String, Integer> found = new TreeMap<>();
        Path root = sources();
        try (Stream<Path> files = Files.walk(root))
        {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) //$NON-NLS-1$
            {
                int calls = unboundedCalls(withoutComments(Files.readString(file, StandardCharsets.UTF_8)));
                if (calls > 0)
                {
                    found.put(root.relativize(file).toString().replace('\\', '/'), calls);
                }
            }
        }
        Map<String, Integer> allowed = new TreeMap<>();
        ALLOWED.forEach((source, entry) -> allowed.put(source, entry.calls()));
        assertEquals("unbounded rule waits (null or NullProgressMonitor monitor) differ from the allow-list; bound "
            + "a new one with BoundedRule and a WriteStartGate, and drop an entry whose wait was bounded", //$NON-NLS-1$
            allowed, found);
    }

    @Test
    public void everyAllowedEntryGivesAReason()
    {
        ALLOWED.forEach((source, entry) -> assertTrue(source, entry.reason().length() > 20));
    }

    @Test
    public void theScanSeesTheShapesItGuards()
    {
        assertEquals(1, unboundedCalls("workspace.run(op, rule, IWorkspace.AVOID_UPDATE, null);")); //$NON-NLS-1$
        assertEquals(1, unboundedCalls("file.getWorkspace().run(op,\n    rule, 0, new NullProgressMonitor());")); //$NON-NLS-1$
        assertEquals(1, unboundedCalls("Job.getJobManager().beginRule(rule, null);")); //$NON-NLS-1$
        assertEquals(1, unboundedCalls("jobs.beginRule(rule, new NullProgressMonitor());")); //$NON-NLS-1$
        assertEquals(1, unboundedCalls("workspace.run(monitor -> { a(b(c)); }, null);")); //$NON-NLS-1$
        assertEquals(0, unboundedCalls("workspace.run(op, rule, IWorkspace.AVOID_UPDATE, gate.monitor());")); //$NON-NLS-1$
        assertEquals(0, unboundedCalls("jobs.beginRule(rule, gate.monitor());")); //$NON-NLS-1$
        assertEquals(0, unboundedCalls(withoutComments("// workspace.run(op, rule, 0, null);\n"))); //$NON-NLS-1$
    }

    /** The calls whose last argument is {@code null} or a new {@code NullProgressMonitor}. */
    static int unboundedCalls(String source)
    {
        int count = 0;
        Matcher call = RULE_WAIT.matcher(source);
        while (call.find())
        {
            List<String> arguments = arguments(source, call.end());
            if (!arguments.isEmpty())
            {
                String monitor = arguments.get(arguments.size() - 1).replaceAll("\\s+", ""); //$NON-NLS-1$ //$NON-NLS-2$
                if (monitor.equals("null") || monitor.equals("newNullProgressMonitor()")) //$NON-NLS-1$ //$NON-NLS-2$
                {
                    count++;
                }
            }
        }
        return count;
    }

    /** The top-level arguments of the call whose opening parenthesis ends at {@code from}. */
    private static List<String> arguments(String source, int from)
    {
        List<String> arguments = new ArrayList<>();
        int depth = 0;
        int start = from;
        for (int i = from; i < source.length(); i++)
        {
            char c = source.charAt(i);
            if (c == '(' || c == '{' || c == '[')
            {
                depth++;
            }
            else if ((c == ')' || c == '}' || c == ']') && depth > 0)
            {
                depth--;
            }
            else if (c == ')')
            {
                arguments.add(source.substring(start, i));
                return arguments;
            }
            else if (c == ',' && depth == 0)
            {
                arguments.add(source.substring(start, i));
                start = i + 1;
            }
        }
        return List.of();
    }

    private static String withoutComments(String source)
    {
        return source.replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }
}
