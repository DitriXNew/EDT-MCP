/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.junit.Test;

/**
 * MODEL.md I6 by source: every mutating platform call of a tool under a wait cap is preceded, in its own method,
 * by the one atomic admission ({@code ToolWaitBudget.beginMutation()}, or the lifecycle's {@code mutationEntered}
 * callback the extensions tool binds to it); and no admission exists that this registry does not name, so a new
 * boundary cannot appear unreviewed.
 */
public class MutationBoundaryRatchetTest
{
    private static final String ADMIT = "ToolWaitBudget.beginMutation();"; //$NON-NLS-1$

    private static final String RENAME = "tools/rename/MetadataRenameService.java"; //$NON-NLS-1$

    private static final String APPLYING = "progress.enter(RenameProgress.Phase.APPLYING);"; //$NON-NLS-1$

    /** The mutating calls per source, and the admission token that must precede each in its method. */
    private record Boundary(String source, String mutation, String admission)
    {
    }

    private static final List<Boundary> BOUNDARIES = List.of(
        new Boundary(RENAME, APPLYING, ADMIT),
        new Boundary(RENAME, "refactoring.perform();", ADMIT), //$NON-NLS-1$
        new Boundary("tools/impl/DeleteMetadataTool.java", "return write.perform();", ADMIT), //$NON-NLS-1$ //$NON-NLS-2$
        new Boundary("tools/impl/StepTool.java", "registry.clearSnapshot(appId);", ADMIT), //$NON-NLS-1$ //$NON-NLS-2$
        new Boundary("tools/impl/StepTool.java", "stepper.stepOver();", ADMIT), //$NON-NLS-1$ //$NON-NLS-2$
        new Boundary("tools/impl/StepTool.java", "stepper.stepInto();", ADMIT), //$NON-NLS-1$ //$NON-NLS-2$
        new Boundary("tools/impl/StepTool.java", "stepper.stepReturn();", ADMIT), //$NON-NLS-1$ //$NON-NLS-2$
        new Boundary("utils/DebugPause.java", "target.suspend();", ADMIT), //$NON-NLS-1$ //$NON-NLS-2$
        new Boundary("utils/DebugPause.java", "thread.suspend();", ADMIT), //$NON-NLS-1$ //$NON-NLS-2$
        new Boundary("utils/InfobaseExtensionLifecycle.java", "backend.delete(", "mutationEntered.run();"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        new Boundary("utils/InfobaseExtensionLifecycle.java", "backend.load(", "mutationEntered.run();"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        new Boundary("utils/InfobaseExtensionLifecycle.java", "backend.flags(", "mutationEntered.run();"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        new Boundary("utils/InfobaseExtensionLifecycle.java", "backend.update(", "mutationEntered.run();")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** Every admission call site in production, per source: exactly the ones the registry's boundaries need. */
    private static final Map<String, Integer> ADMISSIONS = Map.of(
        "tools/rename/MetadataRenameService.java", 1, //$NON-NLS-1$
        "tools/impl/DeleteMetadataTool.java", 1, //$NON-NLS-1$
        "tools/impl/StepTool.java", 1, //$NON-NLS-1$
        "utils/DebugPause.java", 2); //$NON-NLS-1$

    private static final Pattern METHOD = Pattern.compile(
        "^    (?:(?:public|protected|private|static|final|synchronized|default)\\s+)*" //$NON-NLS-1$
            + "[\\w<>\\[\\], .?]+\\s+\\w+\\([^;]*$"); //$NON-NLS-1$

    private static Path sources()
    {
        return com.ditrix.edt.mcp.server.SourceTree.root()
            .resolve("mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server"); //$NON-NLS-1$
    }

    @Test
    public void everyMutationIsPrecededByTheAdmissionInItsMethod() throws IOException
    {
        List<String> violations = new ArrayList<>();
        for (Boundary boundary : BOUNDARIES)
        {
            List<String> lines = Files.readAllLines(sources().resolve(boundary.source()), StandardCharsets.UTF_8);
            int found = 0;
            for (int i = 0; i < lines.size(); i++)
            {
                if (!lines.get(i).contains(boundary.mutation()) || lines.get(i).trim().startsWith("//")) continue; //$NON-NLS-1$
                found++;
                boolean admitted = false;
                for (int j = i - 1; j >= 0 && !METHOD.matcher(lines.get(j)).find(); j--)
                {
                    if (lines.get(j).trim().equals(boundary.admission()))
                    {
                        admitted = true;
                        break;
                    }
                }
                if (!admitted) violations.add(boundary.source() + ":" + (i + 1) + " " + boundary.mutation()); //$NON-NLS-1$ //$NON-NLS-2$
            }
            assertTrue("the registry names a mutation the source no longer has: " + boundary, found > 0); //$NON-NLS-1$
        }
        assertEquals("mutations without an admission before them in their method", List.of(), violations); //$NON-NLS-1$
    }

    @Test
    public void theRenameAndDeleteAdmissionIsTheStatementRightBeforeTheBoundary() throws IOException
    {
        assertImmediatelyBefore(RENAME, APPLYING);
        assertImmediatelyBefore("tools/impl/DeleteMetadataTool.java", "return write.perform();"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theExtensionsToolBindsTheLifecycleCallbackToTheAdmission() throws IOException
    {
        String tool = Files.readString(sources().resolve("tools/impl/InfobaseExtensionsTool.java"), //$NON-NLS-1$
            StandardCharsets.UTF_8);
        assertEquals("the lifecycle's mutationEntered callback is the admission, exactly once", 1, //$NON-NLS-1$
            count(tool, "}, ToolWaitBudget::beginMutation)")); //$NON-NLS-1$
        assertEquals("one lifecycle execution in the tool", 1, count(tool, "InfobaseExtensionLifecycle.execute(")); //$NON-NLS-1$ //$NON-NLS-2$
        String lifecycle = Files.readString(sources().resolve("utils/InfobaseExtensionLifecycle.java"), //$NON-NLS-1$
            StandardCharsets.UTF_8);
        assertEquals("one mutation boundary in the lifecycle", 1, count(lifecycle, "mutationEntered.run();")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void noAdmissionExistsOutsideTheRegistry() throws IOException
    {
        Path root = sources();
        try (Stream<Path> files = Files.walk(root))
        {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) //$NON-NLS-1$
            {
                String name = root.relativize(file).toString().replace('\\', '/');
                if (name.equals("utils/ToolWaitBudget.java")) continue; //$NON-NLS-1$
                int admissions = count(Files.readString(file, StandardCharsets.UTF_8), ADMIT);
                assertEquals("admissions in " + name, ADMISSIONS.getOrDefault(name, 0).intValue(), admissions); //$NON-NLS-1$
            }
        }
    }

    private static void assertImmediatelyBefore(String source, String boundary) throws IOException
    {
        List<String> lines = Files.readAllLines(sources().resolve(source), StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++)
        {
            if (!lines.get(i).trim().equals(boundary)) continue;
            int j = i - 1;
            while (j >= 0 && (lines.get(j).trim().isEmpty() || lines.get(j).trim().startsWith("//"))) j--; //$NON-NLS-1$
            assertEquals(source + ":" + (i + 1), ADMIT, lines.get(j).trim()); //$NON-NLS-1$
            return;
        }
        throw new AssertionError(source + " has no " + boundary); //$NON-NLS-1$
    }

    private static int count(String text, String token)
    {
        Matcher m = Pattern.compile(Pattern.quote(token)).matcher(text);
        int n = 0;
        while (m.find()) n++;
        return n;
    }
}
