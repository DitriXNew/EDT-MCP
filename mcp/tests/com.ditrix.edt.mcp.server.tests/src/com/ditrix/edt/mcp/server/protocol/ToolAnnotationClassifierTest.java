/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import static org.junit.Assert.*;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.jsonrpc.ToolAnnotations;

/**
 * Tests for {@link ToolAnnotationClassifier}.
 */
public class ToolAnnotationClassifierTest
{
    @Test
    public void testDestructiveTool()
    {
        ToolAnnotations a = ToolAnnotationClassifier.classify("delete_metadata");
        assertEquals("destructive tool must be destructiveHint=true",
            Boolean.TRUE, a.getDestructiveHint());
        assertEquals("destructive tool must be readOnlyHint=false",
            Boolean.FALSE, a.getReadOnlyHint());
    }

    @Test
    public void testAllDestructiveTools()
    {
        for (String name : new String[] {
            "delete_metadata",
            "update_database",
            "infobase_sessions",
            "rename_metadata_object",
            "delete_project",
            "cancel_job" })
        {
            ToolAnnotations a = ToolAnnotationClassifier.classify(name);
            assertEquals(name + " must be destructiveHint=true", Boolean.TRUE, a.getDestructiveHint());
            assertEquals(name + " must be readOnlyHint=false", Boolean.FALSE, a.getReadOnlyHint());
        }
    }

    /**
     * merge_rules in mode 'write' REPLACES the file named by basedOn, and what that file held is
     * gone with it. A client reading destructiveHint=false as "additive only" would perform that
     * without asking. Its own refusal of every OTHER replacement does not make this one
     * recoverable, and the hint is per tool, so its read half cannot soften it.
     */
    @Test
    public void testMergeRulesIsDestructiveBecauseItsWriteHalfReplacesAFile()
    {
        ToolAnnotations a = ToolAnnotationClassifier.classify("merge_rules");
        assertEquals("merge_rules must be destructiveHint=true", Boolean.TRUE,
            a.getDestructiveHint());
        assertEquals("merge_rules must be readOnlyHint=false", Boolean.FALSE,
            a.getReadOnlyHint());
    }

    @Test
    public void testRecoverableWritesAreNotDestructive()
    {
        // clean_project (a rebuild that discards only UNSAVED changes) and
        // import_configuration_from_xml (creates a NEW project, refuses to overwrite) mutate
        // state but cause no irreversible damage, so they are non-destructive writes, NOT
        // destructive. Marking them destructive would mislead clients about safe operations.
        for (String name : new String[] { "clean_project", "import_configuration_from_xml" })
        {
            ToolAnnotations a = ToolAnnotationClassifier.classify(name);
            assertEquals(name + " must be destructiveHint=false", Boolean.FALSE, a.getDestructiveHint());
            assertEquals(name + " must be readOnlyHint=false", Boolean.FALSE, a.getReadOnlyHint());
        }
    }

    @Test
    public void testReadOnlyTool()
    {
        ToolAnnotations a = ToolAnnotationClassifier.classify("get_edt_version");
        assertEquals("get_* tool must be readOnlyHint=true", Boolean.TRUE, a.getReadOnlyHint());
        assertEquals("get_* tool must be idempotentHint=true", Boolean.TRUE, a.getIdempotentHint());
        assertNull("read-only tool must not set destructiveHint", a.getDestructiveHint());
    }

    @Test
    public void testReadOnlyPrefixes()
    {
        for (String name : new String[] {
            "get_metadata_objects",
            "list_projects",
            "read_module_source",
            "search_in_code",
            "semantic_search",
            "find_references",
            "validate_query" })
        {
            ToolAnnotations a = ToolAnnotationClassifier.classify(name);
            assertEquals(name + " must be readOnlyHint=true", Boolean.TRUE, a.getReadOnlyHint());
            assertEquals(name + " must be idempotentHint=true", Boolean.TRUE, a.getIdempotentHint());
        }
    }

    @Test
    public void testReadsWithoutAReadPrefixAreReadOnly()
    {
        for (String name : new String[] {
            "go_to_definition",
            "debug_status",
            "wait_for_break" })
        {
            ToolAnnotations a = ToolAnnotationClassifier.classify(name);
            assertEquals(name + " must be readOnlyHint=true", Boolean.TRUE, a.getReadOnlyHint());
            assertEquals(name + " must be idempotentHint=true", Boolean.TRUE, a.getIdempotentHint());
            assertNull(name + " must not set destructiveHint", a.getDestructiveHint());
        }
    }

    @Test
    public void testDebuggeeMutatorsWithoutAWritePrefixStayWrites()
    {
        // the read list is by name, so the debug tools that DO change the debuggee must not ride it
        for (String name : new String[] {
            "evaluate_expression",
            "step",
            "resume",
            "debug_pause",
            "set_variable" })
        {
            assertEquals(name + " must stay readOnlyHint=false", Boolean.FALSE,
                ToolAnnotationClassifier.classify(name).getReadOnlyHint());
        }
    }

    @Test
    public void testOtherWriteTool()
    {
        ToolAnnotations a = ToolAnnotationClassifier.classify("write_module_source");
        assertEquals("write tool must be readOnlyHint=false", Boolean.FALSE, a.getReadOnlyHint());
        assertEquals("write tool must be destructiveHint=false", Boolean.FALSE, a.getDestructiveHint());
    }

    @Test
    public void testOpenWorldHintAlwaysFalse()
    {
        assertEquals(Boolean.FALSE,
            ToolAnnotationClassifier.classify("get_edt_version").getOpenWorldHint());
        assertEquals(Boolean.FALSE,
            ToolAnnotationClassifier.classify("write_module_source").getOpenWorldHint());
        assertEquals(Boolean.FALSE,
            ToolAnnotationClassifier.classify("delete_metadata").getOpenWorldHint());
    }

    @Test
    public void testNullToolNameIsConservativeWrite()
    {
        ToolAnnotations a = ToolAnnotationClassifier.classify(null);
        assertEquals(Boolean.FALSE, a.getReadOnlyHint());
        assertEquals(Boolean.FALSE, a.getDestructiveHint());
    }
}
