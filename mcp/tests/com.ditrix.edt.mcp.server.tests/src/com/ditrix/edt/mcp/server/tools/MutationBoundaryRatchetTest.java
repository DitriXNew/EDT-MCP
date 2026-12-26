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

    private static final String RENAME = "tools/rename/RenameExecution.java"; //$NON-NLS-1$

    private static final String APPLYING = "progress.enter(RenameProgress.Phase.APPLYING);"; //$NON-NLS-1$

    /** The mutating calls per source, and the admission token that must precede each in its method. */
    private record Boundary(String source, String mutation, String admission)
    {
    }

    private static final List<Boundary> BOUNDARIES = List.of(
        new Boundary(RENAME, APPLYING, ADMIT),
        new Boundary(RENAME, "refactoring.perform();", ADMIT), //$NON-NLS-1$
        new Boundary("tools/metadata/write/DeleteMetadataService.java", "return write.perform();", ADMIT), //$NON-NLS-1$ //$NON-NLS-2$
        new Boundary("tools/metadata/write/DeleteRefactoring.java", "refactoring.perform();", ADMIT), //$NON-NLS-1$ //$NON-NLS-2$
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
        "tools/rename/RenameExecution.java", 1, //$NON-NLS-1$
        "tools/metadata/write/DeleteMetadataService.java", 1, //$NON-NLS-1$
        "tools/metadata/write/DeleteRefactoring.java", 1, //$NON-NLS-1$
        "tools/impl/StepTool.java", 1, //$NON-NLS-1$
        "utils/DebugPause.java", 2, //$NON-NLS-1$
        "tools/impl/InfobaseExtensionsTool.java", 1); //$NON-NLS-1$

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
        String gate = compact(Files.readString(
            sources().resolve("tools/metadata/write/DeleteMetadataService.java"), StandardCharsets.UTF_8)); //$NON-NLS-1$
        assertTrue("the gate admits every write that does not admit itself", gate.contains(compact( //$NON-NLS-1$
            "if (!(write instanceof AdmitsItself)) { " + ADMIT + " } return write.perform();"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Only the refactoring delete can still be refused after the consent, so only it admits itself. */
    @Test
    public void onlyTheRefactoringDeleteAdmitsItself() throws IOException
    {
        try (Stream<Path> files = Files.walk(sources().resolve("tools"))) //$NON-NLS-1$
        {
            List<String> owners = new ArrayList<>();
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) //$NON-NLS-1$
            {
                if (Files.readString(file, StandardCharsets.UTF_8).contains("& DeleteMetadataService.AdmitsItself)")) //$NON-NLS-1$
                {
                    owners.add(file.getFileName().toString());
                }
            }
            assertEquals(List.of("MdClassDelete.java"), owners); //$NON-NLS-1$
        }
    }

    private static String compact(String source)
    {
        return source.replaceAll("\\s+", ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void theExtensionsToolBindsTheLifecycleCallbackToTheAdmission() throws IOException
    {
        String tool = Files.readString(sources().resolve("tools/impl/InfobaseExtensionsTool.java"), //$NON-NLS-1$
            StandardCharsets.UTF_8);
        assertEquals("the lifecycle's mutationEntered callback is the admission, exactly once", 1, //$NON-NLS-1$
            count(tool, "}, () -> enterMutation(steps))")); //$NON-NLS-1$
        int entry = tool.indexOf("void enterMutation(OperationJob.Steps steps)"); //$NON-NLS-1$
        int commit = tool.indexOf("if (!steps.commit(", entry); //$NON-NLS-1$
        assertTrue("the job commits before the write is admitted", entry > 0 && commit > entry //$NON-NLS-1$
            && commit < tool.indexOf(ADMIT, entry));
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

    /** Every exception is explicit and count-pinned; capped tools cannot invent uncertainty from a phase/catch. */
    private record MarkerOwner(int sites, String reason)
    {
    }

    private static final Map<String, MarkerOwner> MARKER_OWNERS = Map.ofEntries(
        Map.entry("protocol/ToolResult.java", new MarkerOwner(4, //$NON-NLS-1$
            "Tool failure constructors and the wire key for an unknown mutation outcome.")), //$NON-NLS-1$
        Map.entry("protocol/MutationMarkers.java", new MarkerOwner(13, //$NON-NLS-1$
            "Generic serialization, idempotent canonical wording, strongest-state preservation and the marker read back.")), //$NON-NLS-1$
        Map.entry("tools/base/AbstractMetadataWriteTool.java", new MarkerOwner(1, //$NON-NLS-1$
            "Legacy unbudgeted writers; budgeted delete uses ToolWaitBudget first.")), //$NON-NLS-1$
        Map.entry("utils/WriteScope.java", new MarkerOwner(2, //$NON-NLS-1$
            "Recorded export or opaque write evidence; recorded commit takes precedence.")), //$NON-NLS-1$
        Map.entry("tools/impl/BuildExternalObjectsTool.java", new MarkerOwner(1, //$NON-NLS-1$
            "Build/export evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/impl/CleanProjectTool.java", new MarkerOwner(12, //$NON-NLS-1$
            "Clean/restart outcome evidence (MODEL I7/I9), independent of catch phase.")), //$NON-NLS-1$
        Map.entry("tools/metadata/clone/CloneProblems.java", new MarkerOwner(3, //$NON-NLS-1$
            "Clone transaction and external-file evidence, and a rollback that left files it could not remove; " //$NON-NLS-1$
            + "independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/impl/CreateProjectTool.java", new MarkerOwner(3, //$NON-NLS-1$
            "Import/restart evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/metadata/write/FormBatchDelete.java", new MarkerOwner(1, //$NON-NLS-1$
            "Reads an existing marker in batch aggregation; no marker construction.")), //$NON-NLS-1$
        Map.entry("tools/impl/DeleteProjectTool.java", new MarkerOwner(1, //$NON-NLS-1$
            "Project deletion evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/exportxml/ExportState.java", new MarkerOwner(1, //$NON-NLS-1$
            "Export owner: native entry without observed publication/root refusal; entered/settled model.")), //$NON-NLS-1$
        Map.entry("tools/impl/ImportExistingProjectTool.java", new MarkerOwner(1, //$NON-NLS-1$
            "Project import evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/impl/InfobaseExtensionsTool.java", new MarkerOwner(1, //$NON-NLS-1$
            "Output schema declaration only; no marker construction.")), //$NON-NLS-1$
        Map.entry("tools/impl/InfobaseSessionsTool.java", new MarkerOwner(4, //$NON-NLS-1$
            "Session termination evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/launch/StandaloneStartResult.java", new MarkerOwner(1, //$NON-NLS-1$
            "Standalone port-reassignment evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/resync/ResaveTargets.java", new MarkerOwner(1, //$NON-NLS-1$
            "Disk resave evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/impl/RevalidateObjectsTool.java", new MarkerOwner(2, //$NON-NLS-1$
            "Revalidation owner: entered without build/validation settlement; deadline or observation failure.")), //$NON-NLS-1$
        Map.entry("tools/extension/BaseProjectChange.java", new MarkerOwner(1, //$NON-NLS-1$
            "Base change (#1080): a failure that escaped its own labelling after EDT was asked.")), //$NON-NLS-1$
        Map.entry("tools/extension/BaseProjectWrite.java", new MarkerOwner(1, //$NON-NLS-1$
            "Parent change/restart evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/git/GitRepositoryJobs.java", new MarkerOwner(1, //$NON-NLS-1$
            "git job (#1080): a push, pull or merge killed after it started.")), //$NON-NLS-1$
        Map.entry("tools/impl/SetExtensionObjectMappingTool.java", new MarkerOwner(2, //$NON-NLS-1$
            "Mapping transaction evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/impl/SetInfobaseCredentialsTool.java", new MarkerOwner(1, //$NON-NLS-1$
            "Credential binding evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/impl/StandaloneServerTool.java", new MarkerOwner(6, //$NON-NLS-1$
            "Standalone lifecycle evidence; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/launch/UpdateDatabaseTool.java", new MarkerOwner(4, //$NON-NLS-1$
            "Database API entry evidence, and a returned state other than UPDATED; independent tool outside " //$NON-NLS-1$
            + "this cap model.")), //$NON-NLS-1$
        Map.entry("tools/impl/WriteModuleSourceTool.java", new MarkerOwner(4, //$NON-NLS-1$
            "Module write evidence, plus its job (#1341): a lost job record, and a job failure after the write " //$NON-NLS-1$
            + "started and its marker; independent tool outside this cap model.")), //$NON-NLS-1$
        Map.entry("tools/impl/AskWorkmateTool.java", new MarkerOwner(2, //$NON-NLS-1$
            "Workmate job: a failure or an empty answer after the request was sent, when its tools may have written.")), //$NON-NLS-1$
        Map.entry("tools/move/MovePlan.java", new MarkerOwner(1,
            "The move writer could not verify the saved state of a module after recovery.")),
        Map.entry("utils/BackgroundJobPolling.java", new MarkerOwner(1, //$NON-NLS-1$
            "The answer of a FAILED job snapshot that carries the unknown-outcome marker.")), //$NON-NLS-1$
        Map.entry("utils/CleanProjectJobs.java", new MarkerOwner(6, //$NON-NLS-1$
            "clean_project job answers: the commit point of the owner decides which failure carries the unknown-outcome marker.")), //$NON-NLS-1$
        Map.entry("utils/CliReflectionErrors.java", new MarkerOwner(1, //$NON-NLS-1$
            "Translation API entry evidence for both LanguageTool tools; a LanguageTool pre-write refusal stays unmarked.")), //$NON-NLS-1$
        Map.entry("utils/CloneCallEvidence.java", new MarkerOwner(1, //$NON-NLS-1$
            "Removes uncertainty after observing clone commit evidence.")), //$NON-NLS-1$
        Map.entry("utils/CommittedCloneInventory.java", new MarkerOwner(1, //$NON-NLS-1$
            "Removes uncertainty after observing clone commit evidence.")), //$NON-NLS-1$
        Map.entry("utils/EdtDialogs.java", new MarkerOwner(1, //$NON-NLS-1$
            "Independent dialog commit evidence, outside the capped tool paths.")), //$NON-NLS-1$
        Map.entry("utils/git/GitCheckoutJobs.java", new MarkerOwner(2, //$NON-NLS-1$
            "Checkout job (#1080): a lost job record and a finished job with no answer.")), //$NON-NLS-1$
        Map.entry("tools/impl/SwitchGitBranchTool.java", new MarkerOwner(6, //$NON-NLS-1$
            "A checkout once scheduled that timed out, was interrupted, threw or ended without a clean status.")), //$NON-NLS-1$
        Map.entry("tools/launch/LaunchJobs.java", new MarkerOwner(2, //$NON-NLS-1$
            "Launch job (#1080): a lost job record and a dispatch that threw after EDT may have the launch.")), //$NON-NLS-1$
        Map.entry("tools/launch/RestartTermination.java", new MarkerOwner(2, //$NON-NLS-1$
            "A launch failure after a restartIfRunning stop: an unconfirmed stop, or EDT may have the new launch.")), //$NON-NLS-1$
        Map.entry("utils/LanguageToolJobs.java", new MarkerOwner(2, //$NON-NLS-1$
            "LanguageTool job (#1080): a lost job record and the call that failed after entry.")), //$NON-NLS-1$
        Map.entry("utils/ImportJobAnswers.java", new MarkerOwner(3, //$NON-NLS-1$
            "Import jobs' answer renderer: import API entry evidence of both import tools, outside this cap model.")), //$NON-NLS-1$
        Map.entry("utils/HeadlessInfobaseUpdate.java", new MarkerOwner(2, //$NON-NLS-1$
            "Independent database update protocol, outside the six capped tools.")), //$NON-NLS-1$
        Map.entry("tools/base/MetadataWriteJobs.java", new MarkerOwner(3, //$NON-NLS-1$
            "Metadata-write job (#582): a lost job record, a job failure after tryCommit " //$NON-NLS-1$
            + "and its marked failure.")), //$NON-NLS-1$
        Map.entry("tools/base/OperationJob.java", new MarkerOwner(2, //$NON-NLS-1$
            "Operation jobs (#1080): a job lost, stopped or failed after the commit, and an unmarked error a tool cannot prove.")), //$NON-NLS-1$
        Map.entry("tools/base/MetadataBatchRunner.java", new MarkerOwner(2, //$NON-NLS-1$
            "The FAILED snapshot and a cancellation that left no account.")), //$NON-NLS-1$
        Map.entry("tools/base/MetadataBatchJob.java", new MarkerOwner(3, //$NON-NLS-1$
            "A lost job record and the failure and marker after the first write.")), //$NON-NLS-1$
        Map.entry("tools/base/MetadataBatchResult.java", new MarkerOwner(1, //$NON-NLS-1$
            "A stopped batch whose first step has an unknown outcome.")), //$NON-NLS-1$
        Map.entry("tools/base/MetadataBatchSteps.java", new MarkerOwner(1, //$NON-NLS-1$
            "A step that threw before reporting its outcome.")), //$NON-NLS-1$
        Map.entry("utils/TemplateContentSupport.java", new MarkerOwner(1, //$NON-NLS-1$
            "A failed write whose template file rollback failed too: the file may keep this call's content.")), //$NON-NLS-1$
        Map.entry("utils/WriteOutcome.java", new MarkerOwner(1, //$NON-NLS-1$
            "Reads the unknown-outcome marker of a finished write answer; no marker construction.")), //$NON-NLS-1$
        Map.entry("utils/ToolWaitBudget.java", new MarkerOwner(3, //$NON-NLS-1$
            "One bounded-outcome classifier; observed evidence suppresses retry advice; consent delegates."))); //$NON-NLS-1$

    private static final Pattern UNKNOWN_CONSTRUCTION = Pattern.compile(
        "\\b(?:errorWithUnknownMutationOutcome|markErrorWithUnknownMutationOutcome|" //$NON-NLS-1$
            + "markErrorAfterAdmittedMutation)\\s*\\(|\\.(?:put|add|addProperty)\\s*\\([^;]*?" //$NON-NLS-1$
            + "(?:\"mutationOutcomeUnknown\"|KEY_MUTATION_OUTCOME_UNKNOWN)|\\bMcpConstants\\.OUTCOME_UNKNOWN\\b"); //$NON-NLS-1$

    private static final Pattern UNKNOWN_REFERENCE = Pattern.compile(UNKNOWN_CONSTRUCTION.pattern()
        + "|\"mutationOutcomeUnknown\"|\\bKEY_MUTATION_OUTCOME_UNKNOWN\\b"); //$NON-NLS-1$

    @Test
    public void unknownMutationMarkersHaveOnlyExplicitOwners() throws IOException
    {
        Map<String, Integer> actual = new java.util.TreeMap<>();
        Path root = sources();
        try (Stream<Path> files = Files.walk(root))
        {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) //$NON-NLS-1$
            {
                String code = withoutComments(Files.readString(file, StandardCharsets.UTF_8));
                int sites = 0;
                Matcher matcher = UNKNOWN_REFERENCE.matcher(code);
                while (matcher.find()) sites++;
                if (sites > 0) actual.put(root.relativize(file).toString().replace('\\', '/'), sites);
            }
        }
        Map<String, Integer> expected = new java.util.TreeMap<>();
        MARKER_OWNERS.forEach((source, owner) -> {
            assertTrue(source, !owner.reason().isBlank());
            expected.put(source, owner.sites());
        });
        assertEquals("marker owners/sites changed: use ToolWaitBudget or justify an explicit exception", //$NON-NLS-1$
            expected, actual);
    }

    @Test
    public void cappedToolsNeverConstructUnknownMutationMarkers() throws IOException
    {
        for (String tool : List.of("Step", "DebugPause", "WaitForBreak", "DeleteMetadata", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            "RenameMetadataObject", "InfobaseExtensions")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String code = withoutComments(Files.readString(sources().resolve("tools/impl/" + tool + "Tool.java"), //$NON-NLS-1$ //$NON-NLS-2$
                StandardCharsets.UTF_8));
            if ("DeleteMetadata".equals(tool)) //$NON-NLS-1$
            {
                code += withoutComments(Files.readString(sources().resolve(
                    "tools/metadata/write/DeleteMetadataService.java"), StandardCharsets.UTF_8)); //$NON-NLS-1$
            }
            assertTrue(tool + " must use the atomic admission classifier", //$NON-NLS-1$
                !UNKNOWN_CONSTRUCTION.matcher(code).find());
        }
    }

    private static String withoutComments(String source)
    {
        // Scan linearly: a regex over long Java string literals can overflow the stack in a full-suite JVM.
        StringBuilder code = new StringBuilder(source.length());
        char quote = 0;
        for (int i = 0; i < source.length(); i++)
        {
            char c = source.charAt(i);
            char next = i + 1 < source.length() ? source.charAt(i + 1) : 0;
            if (quote != 0)
            {
                code.append(c);
                if (c == '\\' && next != 0) code.append(source.charAt(++i));
                else if (c == quote) quote = 0;
            }
            else if (source.startsWith("\"\"\"", i)) //$NON-NLS-1$
            {
                int end = source.indexOf("\"\"\"", i + 3); //$NON-NLS-1$
                end = end < 0 ? source.length() : end + 3;
                code.append(source, i, end);
                i = end - 1;
            }
            else if (c == '"' || c == '\'')
            {
                quote = c;
                code.append(c);
            }
            else if (c == '/' && (next == '/' || next == '*'))
            {
                int end = next == '/' ? source.indexOf('\n', i + 2) : source.indexOf("*/", i + 2); //$NON-NLS-1$
                i = end < 0 ? source.length() : next == '/' ? end - 1 : end + 1;
                code.append(' ');
            }
            else code.append(c);
        }
        return code.toString();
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
