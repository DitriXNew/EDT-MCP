/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.metadata.write.ModificationRequest;
import com.ditrix.edt.mcp.server.tools.metadata.write.SectionCommandEdit;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceTestEdits;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceTestSections;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Tests for the command-interface surface of {@link ModifyMetadataTool} (issue #666): the declared
 * {@code commands} payload, its refusals, the success shape, the answer to a write that committed but
 * could not be read back, and the members every answer carries whichever path the edit took (issue #1049).
 */
public class ModifyMetadataCommandInterfaceTest
{
    private static final String OWNER = CommandInterfaceTestEdits.OWNER;

    private static final String SECTION = CommandInterfaceTestEdits.SECTION_FQN;

    /** What every answer about an edit says, whichever path the edit took; a refusal has none of them. */
    private static final String[] EDIT_MEMBERS = { "fqn", "commands", "persisted" }; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    /** What every such answer adds for an adopted section of an extension, and never for an own one. */
    private static final String[] STATE_MEMBERS = { "extensionState", "stateSwitched" }; //$NON-NLS-1$ //$NON-NLS-2$

    @Test
    public void testMainSectionSchemaAndPayloadValidation()
    {
        JsonObject commands = JsonParser.parseString(new ModifyMetadataTool().getInputSchema()).getAsJsonObject()
            .getAsJsonObject("properties").getAsJsonObject("commands"); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject field = commands.getAsJsonObject("items").getAsJsonObject("properties") //$NON-NLS-1$ //$NON-NLS-2$
            .getAsJsonObject("mainSection"); //$NON-NLS-1$
        assertEquals(JsonParser.parseString("['add','remove']"), field.get("enum")); //$NON-NLS-1$ //$NON-NLS-2$
        List<JsonObject> entries = new ArrayList<>();
        String refused = ModificationRequest.parseCommandsArg(Map.of("commands", //$NON-NLS-1$
            "[{command:'CommonCommand.Print', mainSection:'replace'}]"), entries); //$NON-NLS-1$
        assertTrue(refused, refused.contains("replace")); //$NON-NLS-1$
        assertTrue(refused, refused.contains("'add' or 'remove'")); //$NON-NLS-1$
        assertTrue(entries.isEmpty());
    }

    @Test
    public void testMainSectionCounterIncludesAnUnchangedAddAndLeavesOldResponsesAlone()
    {
        for (boolean present : new boolean[] { false, true })
        {
            List<JsonObject> entries = new ArrayList<>();
            assertNull(ModificationRequest.parseCommandsArg(Map.of("commands", //$NON-NLS-1$
                "[{command:'CommonCommand.Print', mainSection:'add'}]"), entries)); //$NON-NLS-1$
            CommandInterfaceSupport.EditResult edit = new CommandInterfaceSupport.EditResult();
            edit.plan = CommandInterfaceTestSections.mainSection(present).plan(entries, ref -> null).plan;
            JsonObject result = JsonParser.parseString(SectionCommandEdit.buildCommandInterfaceResult(
                "Configuration.MainSectionCommandInterface", edit, !present)).getAsJsonObject(); //$NON-NLS-1$
            assertEquals(present ? 0 : 1,
                result.getAsJsonObject("commands").get("mainSection").getAsInt()); //$NON-NLS-1$ //$NON-NLS-2$
            assertEquals(present ? "unchanged" : "modified", //$NON-NLS-1$ //$NON-NLS-2$
                result.get("action").getAsString()); //$NON-NLS-1$
        }
        CommandInterfaceSupport.EditResult edit = new CommandInterfaceSupport.EditResult();
        edit.plan = plan("[{command:'CommonCommand.Print', visible:false}]"); //$NON-NLS-1$
        JsonObject old = JsonParser.parseString(SectionCommandEdit.buildCommandInterfaceResult(SECTION, edit, true))
            .getAsJsonObject();
        assertEquals(JsonParser.parseString("{visibility:1, placement:0, order:0}"), //$NON-NLS-1$
            old.get("commands")); //$NON-NLS-1$
    }

    @Test
    public void testSchemaDeclaresCommandsAsAnOptionalPayload()
    {
        JsonObject schema = JsonParser.parseString(new ModifyMetadataTool().getInputSchema()).getAsJsonObject();
        JsonObject commands = schema.getAsJsonObject("properties").getAsJsonObject("commands"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("array", commands.get("type").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        String description = commands.get("description").getAsString(); //$NON-NLS-1$
        assertTrue(description, description.contains("{command, visible?, roles?, group?, after? | before?}")); //$NON-NLS-1$
        assertTrue(description, description.contains("'Subsystem.<Name>.CommandInterface'")); //$NON-NLS-1$
        assertTrue(description, description.contains("get_metadata_details")); //$NON-NLS-1$
        assertFalse("commands is an alternative to properties, never schema-required", //$NON-NLS-1$
            schema.getAsJsonArray("required").toString().contains("commands")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testOutputSchemaDeclaresTheCommandInterfaceResult()
    {
        JsonObject properties = JsonParser.parseString(new ModifyMetadataTool().getOutputSchema())
            .getAsJsonObject().getAsJsonObject("properties"); //$NON-NLS-1$
        assertTrue(properties.has("commands")); //$NON-NLS-1$
        assertTrue(properties.has("stored")); //$NON-NLS-1$
        assertTrue(properties.has("unchanged")); //$NON-NLS-1$
        assertTrue(properties.has("extensionState")); //$NON-NLS-1$
        assertTrue(properties.has("stateSwitched")); //$NON-NLS-1$
    }

    @Test
    public void testDescriptionAdvertisesTheCommandInterface()
    {
        assertTrue(new ModifyMetadataTool().getDescription().contains("command interface")); //$NON-NLS-1$
    }

    @Test
    public void testCommandsRefusedOnAnObjectWithoutASection()
    {
        String error = SectionCommandEdit.commandsOnlyForCommandInterfaceError("Catalog.Products.CommandInterface"); //$NON-NLS-1$
        assertTrue(error, error.contains("'Subsystem.<Name>.CommandInterface'")); //$NON-NLS-1$
        assertTrue(error, error.contains("'Configuration.MainSectionCommandInterface'")); //$NON-NLS-1$
        assertTrue(error, error.endsWith("only a subsystem and the configuration have a section command interface.")); //$NON-NLS-1$
    }

    @Test
    public void testCommandsRefusedOnAPlainObjectFqn()
    {
        String error = SectionCommandEdit.commandsOnlyForCommandInterfaceError("Справочник.Товары"); //$NON-NLS-1$
        assertTrue(error, error.contains("'Справочник.Товары' does not qualify: it is not a command interface address.")); //$NON-NLS-1$
    }

    @Test
    public void testCommandsArgIsParsedStrictly()
    {
        List<JsonObject> entries = new ArrayList<>();
        assertNull(ModificationRequest.parseCommandsArg(Collections.emptyMap(), entries));
        assertTrue(entries.isEmpty());

        assertNull(ModificationRequest.parseCommandsArg(
            Map.of("commands", "[{command:'CommonCommand.Print', visible:false}]"), entries)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(1, entries.size());

        String notArray = ModificationRequest.parseCommandsArg(Map.of("commands", "{command:'X'}"), //$NON-NLS-1$ //$NON-NLS-2$
            new ArrayList<>());
        assertTrue(notArray, notArray.contains("'commands' must be an array")); //$NON-NLS-1$

        // A non-object entry is refused rather than skipped: the batch is validated as a whole.
        String skipped = ModificationRequest.parseCommandsArg(
            Map.of("commands", "[{command:'CommonCommand.Print', visible:false}, 'CommonCommand.Other']"), //$NON-NLS-1$ //$NON-NLS-2$
            new ArrayList<>());
        assertTrue(skipped, skipped.contains("commands[1] must be an object")); //$NON-NLS-1$
    }

    @Test
    public void testResultOfAChange()
    {
        CommandInterfaceSupport.EditResult edit = new CommandInterfaceSupport.EditResult();
        edit.plan = plan("[{command:'CommonCommand.Print', visible:false}, " //$NON-NLS-1$
            + "{command:'CommonCommand.Print', group:'NavigationPanelImportant'}]"); //$NON-NLS-1$
        edit.writtenFqn = "Subsystem.Sales.CommandInterface"; //$NON-NLS-1$
        edit.stored = JsonParser.parseString("{commands:{'CommonCommand.Print':{visible:{common:false,roles:{}}," //$NON-NLS-1$
            + "group:'NavigationPanelImportant'}},order:{}}").getAsJsonObject(); //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(
            SectionCommandEdit.buildCommandInterfaceResult("Subsystem.Sales.CommandInterface", edit, true)) //$NON-NLS-1$
            .getAsJsonObject();
        assertTrue(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("modified", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Subsystem.Sales.CommandInterface", result.get("fqn").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("{\"visibility\":1,\"placement\":1,\"order\":0}", result.get("commands").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertEquals("NavigationPanelImportant", result.getAsJsonObject("stored").getAsJsonObject("commands") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            .getAsJsonObject("CommonCommand.Print").get("group").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("nothing was a no-op", result.get("unchanged")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Modified Subsystem.Sales.CommandInterface (visibility: 1, placement: 1, order: 0)", //$NON-NLS-1$
            result.get("message").getAsString()); //$NON-NLS-1$
    }

    @Test
    public void testResultOfAnAdoptedSectionCarriesTheState()
    {
        CommandInterfaceSupport.EditResult edit = new CommandInterfaceSupport.EditResult();
        edit.plan = plan("[{command:'CommonCommand.Print', visible:false}]"); //$NON-NLS-1$
        edit.writtenFqn = "Subsystem.Sales.CommandInterface"; //$NON-NLS-1$
        edit.extensionState = "Extended"; //$NON-NLS-1$
        edit.stateSwitched = true;
        edit.ownerFqn = "Subsystem.Sales"; //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(
            SectionCommandEdit.buildCommandInterfaceResult("Subsystem.Sales.CommandInterface", edit, true)) //$NON-NLS-1$
            .getAsJsonObject();
        assertEquals("Extended", result.get("extensionState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.get("stateSwitched").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.get("message").getAsString() //$NON-NLS-1$
            .endsWith("; marked the section's command interface Extended in Subsystem.Sales")); //$NON-NLS-1$
    }

    @Test
    public void testResultOfAnOrdinarySectionHasNoStateFields()
    {
        CommandInterfaceSupport.EditResult edit = new CommandInterfaceSupport.EditResult();
        edit.plan = plan("[{command:'CommonCommand.Print', visible:false}]"); //$NON-NLS-1$
        edit.writtenFqn = "Subsystem.Sales.CommandInterface"; //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(
            SectionCommandEdit.buildCommandInterfaceResult("Subsystem.Sales.CommandInterface", edit, true)) //$NON-NLS-1$
            .getAsJsonObject();
        assertNull(result.get("extensionState")); //$NON-NLS-1$
        assertNull(result.get("stateSwitched")); //$NON-NLS-1$
        assertEquals("Modified Subsystem.Sales.CommandInterface (visibility: 1, placement: 0, order: 0)", //$NON-NLS-1$
            result.get("message").getAsString()); //$NON-NLS-1$
    }

    @Test
    public void testResultOfAStateOnlyWriteIsAChangeOfTheState()
    {
        CommandInterfaceSupport.EditResult edit = new CommandInterfaceSupport.EditResult();
        edit.plan = plan("[{command:'CommonCommand.Print', visible:true}]"); //$NON-NLS-1$
        edit.extensionState = "Extended"; //$NON-NLS-1$
        edit.stateSwitched = true;
        edit.ownerFqn = "Subsystem.Sales"; //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(
            SectionCommandEdit.buildCommandInterfaceResult("Subsystem.Sales.CommandInterface", edit, true)) //$NON-NLS-1$
            .getAsJsonObject();
        assertEquals("modified", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.get("stateSwitched").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.get("message").getAsString().contains("Subsystem.Sales Extended")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testResultOfANoOpSaysUnchanged()
    {
        CommandInterfaceSupport.EditResult edit = new CommandInterfaceSupport.EditResult();
        edit.plan = plan("[{command:'CommonCommand.Print', visible:true}]"); //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(
            SectionCommandEdit.buildCommandInterfaceResult("Subsystem.Sales.CommandInterface", edit, false)) //$NON-NLS-1$
            .getAsJsonObject();
        assertTrue(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("unchanged", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("[\"CommonCommand.Print\"]", result.get("unchanged").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertNull(result.get("stored")); //$NON-NLS-1$
    }

    @Test
    public void testANoOpOfAnAdoptedSectionStillReportsItsState()
    {
        // PR #1087: the owner is Extended already and every entry asks for what the section has, so the edit
        // returns from its read, without a write and without anything applied to take the state from.
        CommandInterfaceTestEdits.Run run = CommandInterfaceTestEdits.showPrintInAnAdoptedSection(true, true);
        assertNull(run.thrown);
        assertTrue("nothing to write opens no write", run.events.isEmpty()); //$NON-NLS-1$

        JsonObject result = answer(run);
        assertTrue(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("unchanged", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(SECTION, result.get("fqn").getAsString()); //$NON-NLS-1$
        assertEquals("Extended", result.get("extensionState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("stateSwitched is reported, as false, not left out", result.has("stateSwitched")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result.get("stateSwitched").getAsBoolean()); //$NON-NLS-1$
        assertFalse(result.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertEquals("{\"visibility\":0,\"placement\":0,\"order\":0}", result.get("commands").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("[\"CommonCommand.Print\"]", result.get("unchanged").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(result.get("stored")); //$NON-NLS-1$
        assertNull(result.get("mutationCommitted")); //$NON-NLS-1$
        assertEquals("Nothing to change in Subsystem.Sales.CommandInterface: every entry requested what the " //$NON-NLS-1$
            + "section already has", result.get("message").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testANoOpFoundInsideTheWriteIsAnsweredAsTheOneFoundInTheRead()
    {
        // The read still saw the owner in None and opened the write for the state; by then it is Extended.
        CommandInterfaceTestEdits.Run inWrite = CommandInterfaceTestEdits.showPrintInAnAdoptedSection(false, true);
        assertNull(inWrite.thrown);
        assertEquals("the write was opened and applied nothing", //$NON-NLS-1$
            Collections.singletonList(CommandInterfaceTestEdits.COMMIT), inWrite.events);

        JsonObject result = answer(inWrite);
        assertEquals("unchanged", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Extended", result.get("extensionState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result.get("stateSwitched").getAsBoolean()); //$NON-NLS-1$
        assertFalse(result.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertEquals("the same answer whichever transaction found there was nothing to do", //$NON-NLS-1$
            answer(CommandInterfaceTestEdits.showPrintInAnAdoptedSection(true, true)), result);
    }

    @Test
    public void testAStateOnlyWriteThroughTheEditAnswersModifiedWithTheStateSwitched()
    {
        CommandInterfaceTestEdits.Run run = CommandInterfaceTestEdits.showPrintInAnAdoptedSection(false, false);
        assertNull(run.thrown);
        assertEquals("the owner alone is exported, and nothing is read back", //$NON-NLS-1$
            Arrays.asList(CommandInterfaceTestEdits.APPLY, CommandInterfaceTestEdits.COMMIT,
                CommandInterfaceTestEdits.export(OWNER)),
            run.events);

        JsonObject result = answer(run);
        assertTrue(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("modified", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Extended", result.get("extensionState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.get("stateSwitched").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertEquals("{\"visibility\":0,\"placement\":0,\"order\":0}", result.get("commands").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("[\"CommonCommand.Print\"]", result.get("unchanged").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(result.get("stored")); //$NON-NLS-1$
        assertTrue(result.get("message").getAsString() //$NON-NLS-1$
            .startsWith("Marked the command interface of Subsystem.Sales Extended: ")); //$NON-NLS-1$
    }

    @Test
    public void testANoOpOfAnOwnSectionHasNoStateFields()
    {
        CommandInterfaceTestEdits.Run run = CommandInterfaceTestEdits.showPrintInAnOwnSection();
        assertNull(run.thrown);
        assertTrue("nothing to write opens no write", run.events.isEmpty()); //$NON-NLS-1$

        JsonObject result = answer(run);
        assertTrue(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals("unchanged", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertEquals("[\"CommonCommand.Print\"]", result.get("unchanged").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a section of the project's own has no state", result.has("extensionState")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(result.has("stateSwitched")); //$NON-NLS-1$
    }

    @Test
    public void testResultOfAnAdoptedSectionAlreadyExtendedSaysItWasNotSwitched()
    {
        CommandInterfaceSupport.EditResult edit = new CommandInterfaceSupport.EditResult();
        edit.plan = plan("[{command:'CommonCommand.Print', visible:false}]"); //$NON-NLS-1$
        edit.writtenFqn = SECTION;
        edit.extensionState = "Extended"; //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(SectionCommandEdit.commandInterfaceAnswer(SECTION, edit))
            .getAsJsonObject();
        assertEquals("modified", result.get("action").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Extended", result.get("extensionState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.has("stateSwitched")); //$NON-NLS-1$
        assertFalse(result.get("stateSwitched").getAsBoolean()); //$NON-NLS-1$
        assertEquals("Modified Subsystem.Sales.CommandInterface (visibility: 1, placement: 0, order: 0)", //$NON-NLS-1$
            result.get("message").getAsString()); //$NON-NLS-1$
    }

    @Test
    public void testARefusalIsAPlainErrorWithoutTheMembersOfAnEdit()
    {
        CommandInterfaceSupport.EditResult edit = new CommandInterfaceSupport.EditResult();
        edit.error = "commands[0].command 'CommonCommand.Nope' is not in the command interface"; //$NON-NLS-1$
        JsonObject result = JsonParser.parseString(SectionCommandEdit.commandInterfaceAnswer(SECTION, edit))
            .getAsJsonObject();
        assertFalse(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertEquals(edit.error, result.get("error").getAsString()); //$NON-NLS-1$
        assertEquals("nothing was changed, so nothing about a change is reported", //$NON-NLS-1$
            Set.of("success", "error"), result.keySet()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testEveryAnswerThatIsNotARefusalCarriesTheSameMembersOnEveryPath()
    {
        RuntimeException disposed = new IllegalStateException("the model was disposed"); //$NON-NLS-1$
        Map<String, CommandInterfaceTestEdits.Run> adopted = new LinkedHashMap<>();
        adopted.put("nothing to write, found in the read", //$NON-NLS-1$
            CommandInterfaceTestEdits.showPrintInAnAdoptedSection(true, true));
        adopted.put("nothing to write, found inside the write", //$NON-NLS-1$
            CommandInterfaceTestEdits.showPrintInAnAdoptedSection(false, true));
        adopted.put("the state alone", CommandInterfaceTestEdits.showPrintInAnAdoptedSection(false, false)); //$NON-NLS-1$
        adopted.put("a change", CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> true, null, null)); //$NON-NLS-1$
        adopted.put("a change that could not be read back", //$NON-NLS-1$
            CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> true, null, disposed));
        for (Map.Entry<String, CommandInterfaceTestEdits.Run> path : adopted.entrySet())
        {
            JsonObject result = answer(path.getValue());
            assertMembers(path.getKey(), result, EDIT_MEMBERS, true);
            assertMembers(path.getKey(), result, STATE_MEMBERS, true);
            assertEquals(path.getKey(), "Extended", result.get("extensionState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        }

        Map<String, CommandInterfaceTestEdits.Run> own = new LinkedHashMap<>();
        own.put("nothing to write", CommandInterfaceTestEdits.showPrintInAnOwnSection()); //$NON-NLS-1$
        own.put("a change", CommandInterfaceTestEdits.hidePrint(null, fqn -> true, null, null)); //$NON-NLS-1$
        own.put("a change that could not be read back", //$NON-NLS-1$
            CommandInterfaceTestEdits.hidePrint(null, fqn -> true, null, disposed));
        for (Map.Entry<String, CommandInterfaceTestEdits.Run> path : own.entrySet())
        {
            JsonObject result = answer(path.getValue());
            assertMembers(path.getKey(), result, EDIT_MEMBERS, true);
            assertMembers(path.getKey(), result, STATE_MEMBERS, false);
        }
    }

    private static void assertMembers(String path, JsonObject answer, String[] members, boolean present)
    {
        for (String member : members)
        {
            assertEquals(path + ": " + member + " in " + answer, Boolean.valueOf(present), //$NON-NLS-1$ //$NON-NLS-2$
                Boolean.valueOf(answer.has(member)));
        }
    }

    @Test
    public void testAReadBackThatFailsAfterTheCommitIsAnsweredAsACommittedWrite()
    {
        WriteScope scope = new WriteScope();
        CommandInterfaceTestEdits.Run[] ran = new CommandInterfaceTestEdits.Run[1];
        WriteScope.runWithScope(scope, () -> ran[0] = CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> true, null,
            new IllegalStateException("the model was disposed"))); //$NON-NLS-1$
        CommandInterfaceTestEdits.Run run = ran[0];
        assertNull(run.thrown);
        assertEquals("both exports were submitted before the read-back threw", //$NON-NLS-1$
            List.of(CommandInterfaceTestEdits.APPLY, CommandInterfaceTestEdits.COMMIT,
                CommandInterfaceTestEdits.export(SECTION), CommandInterfaceTestEdits.export(OWNER),
                CommandInterfaceTestEdits.READ_BACK),
            run.events);
        assertNull("not a refusal, so the tool does not answer 'nothing was changed'", run.result.error); //$NON-NLS-1$

        String answer = SectionCommandEdit.buildCommandInterfaceReadBackFailure(SECTION, run.result);
        JsonObject result = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue("the answer says the write was committed", result.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertEquals(SECTION, result.get("fqn").getAsString()); //$NON-NLS-1$
        assertEquals("Extended", result.get("extensionState").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(result.get("stateSwitched").getAsBoolean()); //$NON-NLS-1$
        assertNull("nothing was read back", result.get("stored")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("what the committed plan changed is reported as for a success", //$NON-NLS-1$
            "{\"visibility\":1,\"placement\":0,\"order\":0}", result.get("commands").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the edit's one answer is this one", answer, //$NON-NLS-1$
            SectionCommandEdit.commandInterfaceAnswer(SECTION, run.result));
        assertEquals("The change to Subsystem.Sales.CommandInterface was committed, and the section's command " //$NON-NLS-1$
            + "interface was marked Extended in Subsystem.Sales. Its export to disk was submitted for " //$NON-NLS-1$
            + "Subsystem.Sales.CommandInterface, Subsystem.Sales. Only the read-back of what the section now " //$NON-NLS-1$
            + "stores failed: the model was disposed. Nothing was rolled back, so do not repeat the call as if it " //$NON-NLS-1$
            + "had failed: read the section with get_metadata_details first.", result.get("error").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        // The base tool's return path keeps the answer as it is: the commit is on the scope's record too.
        assertTrue(scope.hasRecordedWrite());
        assertEquals(result, JsonParser.parseString(scope.markErrorAfterRecordedWrite(answer)));
    }

    @Test
    public void testAReadBackFailureNamesTheExportEdtRefused()
    {
        CommandInterfaceTestEdits.Run run = CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> SECTION.equals(fqn),
            null, new IllegalStateException("the model was disposed")); //$NON-NLS-1$

        JsonObject result = JsonParser.parseString(
            SectionCommandEdit.buildCommandInterfaceReadBackFailure(SECTION, run.result)).getAsJsonObject();
        assertFalse(result.get("success").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertFalse("a refused export is not persisted", result.get("persisted").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        String error = result.get("error").getAsString(); //$NON-NLS-1$
        assertTrue(error, error.contains("Its export to disk was submitted for Subsystem.Sales.CommandInterface. " //$NON-NLS-1$
            + "EDT did not accept the export of Subsystem.Sales: write it out with resync_to_disk. ")); //$NON-NLS-1$
    }

    @Test
    public void testAReadBackFailureOfAnOwnSectionHasNoStateFields()
    {
        CommandInterfaceTestEdits.Run run = CommandInterfaceTestEdits.hidePrint(null, fqn -> true, null,
            new IllegalStateException("the model was disposed")); //$NON-NLS-1$

        JsonObject result = JsonParser.parseString(
            SectionCommandEdit.buildCommandInterfaceReadBackFailure(SECTION, run.result)).getAsJsonObject();
        assertTrue(result.get("mutationCommitted").getAsBoolean()); //$NON-NLS-1$
        assertTrue(result.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertNull(result.get("extensionState")); //$NON-NLS-1$
        assertNull(result.get("stateSwitched")); //$NON-NLS-1$
        assertTrue(result.get("error").getAsString().startsWith("The change to Subsystem.Sales.CommandInterface " //$NON-NLS-1$ //$NON-NLS-2$
            + "was committed. Its export to disk was submitted for Subsystem.Sales.CommandInterface. ")); //$NON-NLS-1$
    }

    /** The tool's answer to a run of the edit, whichever path it took. */
    private static JsonObject answer(CommandInterfaceTestEdits.Run run)
    {
        assertNull("the edit itself never throws on these paths", run.thrown); //$NON-NLS-1$
        return JsonParser.parseString(SectionCommandEdit.commandInterfaceAnswer(SECTION, run.result))
            .getAsJsonObject();
    }

    private static CommandInterfaceSection.Plan plan(String json)
    {
        List<JsonObject> entries = new ArrayList<>();
        JsonParser.parseString(json).getAsJsonArray().forEach(e -> entries.add(e.getAsJsonObject()));
        CommandInterfaceSection.PlanResult result =
            CommandInterfaceTestSections.salesSection().plan(entries, ref -> null);
        assertNull(result.error, result.error);
        return result.plan;
    }
}
