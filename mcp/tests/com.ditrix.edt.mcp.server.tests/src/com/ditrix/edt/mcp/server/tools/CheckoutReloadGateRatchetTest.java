/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

/**
 * Issue #922: a write admitted into a project this server just switched lands in the previous branch's model. The
 * checkout-reload refusal lives in the shared gates ({@code AbstractMetadataWriteTool.execute}, the cascade
 * pre-flight, {@code ProjectStateChecker.strictWriteErrorOrNull}); a tool that writes the model, or writes FROM it into
 * the work tree or the infobase, outside those gates bypasses it. This ratchet finds every such tool by what it does
 * and fails when one asks no reload-aware gate - the way three tools slipped past the first three rounds of #928.
 */
public class CheckoutReloadGateRatchetTest
{
    private static final String TOOLS_DIR =
        "mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/tools"; //$NON-NLS-1$

    /** What writing the model looks like in a tool's source. */
    private static final List<String> MODEL_WRITE_MARKERS = List.of(
        "BmTransactions.write(", //$NON-NLS-1$
        "forceExportToDisk(", //$NON-NLS-1$
        ".ensureExtended("); //$NON-NLS-1$

    /**
     * Tools that write the model, or write from it into the work tree or the infobase, through an API this ratchet
     * cannot see by a marker (LanguageTool, the external-object builder, the DCS writer, the infobase update).
     */
    private static final Set<String> MODEL_DERIVED_WRITERS = Set.of(
        "TranslateConfigurationTool", //$NON-NLS-1$
        "GenerateTranslationStringsTool", //$NON-NLS-1$
        "BuildExternalObjectsTool", //$NON-NLS-1$
        "DcsTool", //$NON-NLS-1$
        "WriteModuleSourceTool", //$NON-NLS-1$
        "UpdateDatabaseTool"); //$NON-NLS-1$

    /** Gates that ask the checkout-reload question. */
    private static final List<String> RELOAD_AWARE_GATES = List.of(
        "extends AbstractMetadataWriteTool", //$NON-NLS-1$
        "checkoutReloadErrorOrNull(", //$NON-NLS-1$
        "strictWriteErrorOrNull(", //$NON-NLS-1$
        "settleBeforeCascadeOrError(", //$NON-NLS-1$
        "modelBuildingErrorOrNull("); //$NON-NLS-1$

    /** {@code create_project} writes only the project it creates: no previous-branch model can be in it. */
    private static final Set<String> EXEMPT = Set.of("CreateProjectTool"); //$NON-NLS-1$

    // Match individual write delegates to the tool that admits the write. A new delegate with a write marker
    // must have its own gate or be accounted for here. A gate elsewhere in the same package is insufficient.
    private record WritePath(String tool, String gateOwner, List<String> delegates) { }

    private static final List<WritePath> DELEGATED_WRITES = List.of(
        new WritePath("AdoptMetadataObjectTool", "AdoptMetadataObjectTool",
            List.of("AdoptedUpdate", "AdoptionTransaction", "FormAdoptionFailure")),
        new WritePath("CloneMetadataObjectTool", "AbstractMetadataCloneTool", List.of("CloneWrite")),
        new WritePath("CloneMetadataSetTool", "AbstractMetadataCloneTool",
            List.of("CloneSetWrite", "CloneTemplateWrite")),
        new WritePath("CreateMetadataTool", "CreateMetadataService", List.of("CreateExternalRoot",
            "CreateMetadataMember", "CreateNestedSubsystem", "CreateOwnedForm", "CreatePredefinedItem",
            "CreateTopObject", "XdtoMemberCreation")),
        new WritePath("DeleteMetadataTool", "DeleteMetadataService", List.of("DeleteMetadataService",
            "FormObjectDelete", "PredefinedItemDelete", "XdtoMemberDelete")),
        new WritePath("ModifyMetadataTool", "ModifyMetadataService", List.of("MembershipWrite",
            "PredefinedModification", "PropertyModification", "PropertyStateEdit", "RoleModification",
            "SectionCommandEdit", "SubsystemModification", "XdtoModification")),
        new WritePath("DcsTool", "DcsDispatch", List.of("DcsFormMutation", "DcsListVerification",
            "DcsSchemaExport", "DcsSchemaMutation")),
        new WritePath("RenameMetadataObjectTool", "RenamePreflight", List.of("HeadlessRename")),
        new WritePath("ResyncToDiskTool", "ResyncToDiskTool",
            List.of("DanglingReferences", "ResaveTargets", "ResyncSweep")));

    @Test
    public void everyModelWriterAsksAReloadAwareGate() throws IOException
    {
        File dir = locate(TOOLS_DIR);
        assertNotNull("could not locate " + TOOLS_DIR + " from user.dir=" + System.getProperty("user.dir"), dir);
        Map<String, String> sources = readSources(dir);
        Set<String> writes = new HashSet<>();
        sources.forEach((name, text) -> {
            if (MODEL_WRITE_MARKERS.stream().anyMatch(text::contains))
            {
                writes.add(name);
            }
        });
        Set<String> writers = new HashSet<>(MODEL_DERIVED_WRITERS);
        for (WritePath path : DELEGATED_WRITES)
        {
            for (String delegate : path.delegates())
            {
                assertTrue("write delegate missing or marker changed: " + delegate, writes.remove(delegate));
            }
            writers.add(path.tool());
        }
        writers.addAll(writes);
        writers.removeAll(EXEMPT);

        List<String> ungated = new ArrayList<>();
        for (String writer : writers)
        {
            String tool = sources.get(writer);
            assertNotNull("listed writer not found (renamed?): " + writer, tool);
            String owner = DELEGATED_WRITES.stream().filter(path -> path.tool().equals(writer))
                .map(WritePath::gateOwner).findFirst().orElse(writer);
            String gate = sources.get(owner);
            assertNotNull("missing gate for " + writer + ": " + owner, gate);
            if (!usesGate(writer, tool, owner, sources) || RELOAD_AWARE_GATES.stream().noneMatch(gate::contains))
            {
                ungated.add(writer);
            }
        }
        assertTrue("the marker scan found too few writers to mean anything: " + writers, writers.size() >= 12);
        assertTrue("tools that write the model but ask no checkout-reload gate (#922): " + ungated, ungated.isEmpty());
    }

    private static boolean usesGate(String writer, String tool, String owner, Map<String, String> sources)
    {
        if (writer.equals(owner)) return true;
        if (writer.equals("DcsTool"))
        {
            return tool.contains("DcsCommands.executeCall(") && sources.get("DcsCommands").contains("DcsDispatch.Call");
        }
        if (writer.equals("RenameMetadataObjectTool")) return tool.contains("RenamePreflight.productionSettler()");
        return tool.contains("extends " + owner);
    }

    private static Map<String, String> readSources(File dir) throws IOException
    {
        Map<String, String> sources = new HashMap<>();
        try (var files = Files.walk(dir.toPath()))
        {
            for (var path : files.filter(file -> file.toString().endsWith(".java")).toList())
            {
                String file = path.getFileName().toString();
                String name = file.substring(0, file.length() - ".java".length());
                String text = Files.readString(path, StandardCharsets.UTF_8);
                assertTrue("ambiguous writer or gate owner: " + name, sources.putIfAbsent(name, text) == null);
            }
        }
        return sources;
    }

    /**
     * The shared write gate asks about {@code projectName}; {@code adopt_metadata_object} takes the BASE there and
     * writes into the EXTENSION, so it must ask about the extension itself.
     */
    @Test
    public void adoptionAsksAboutTheExtensionItWritesInto() throws IOException
    {
        File source = locate(TOOLS_DIR + "/impl/AdoptMetadataObjectTool.java"); //$NON-NLS-1$
        assertNotNull(source);
        String text = Files.readString(source.toPath(), StandardCharsets.UTF_8);
        assertTrue(text.contains("ProjectStateChecker.checkoutReloadErrorOrNull(target.getProject())")); //$NON-NLS-1$
    }

    private static File locate(String relative)
    {
        File dir = new File(System.getProperty("user.dir")); //$NON-NLS-1$
        for (int i = 0; i < 12 && dir != null; i++)
        {
            File candidate = new File(dir, relative);
            if (candidate.exists())
            {
                return candidate;
            }
            dir = dir.getParentFile();
        }
        return null;
    }
}
