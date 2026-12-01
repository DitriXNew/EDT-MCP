/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandInterfaceTestEdits.APPLY;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceTestEdits.COMMIT;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceTestEdits.OWNER;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceTestEdits.READ_BACK;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceTestEdits.SECTION_FQN;
import static com.ditrix.edt.mcp.server.utils.CommandInterfaceTestEdits.export;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.verifyZeroInteractions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.base.WriteScope;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSupport.EditResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceTestEdits.Run;

/**
 * Tests for what a 'commands' write does once its transaction has committed (issue #1049): the export of
 * every top object it changed - the section's own file, the owner whose state it switched - is submitted
 * first, each on its own, and only then is the section read back. A read-back or a submission that fails
 * neither skips an export nor turns the committed write into a plain failure.
 */
public class CommandInterfacePostCommitTest
{
    @Test
    public void testBothExportsAreSubmittedAfterTheCommitAndBeforeTheReadBack()
    {
        Run run = CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> true, null, null);

        assertNull(run.thrown);
        assertEquals(Arrays.asList(APPLY, COMMIT, export(SECTION_FQN), export(OWNER), READ_BACK), run.events);
        EditResult result = run.result;
        assertNull(result.error, result.error);
        assertTrue(result.persisted);
        assertEquals("{" + SECTION_FQN + "=true, " + OWNER + "=true}", result.exports.toString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(SECTION_FQN, result.stored.get("readBackOf").getAsString()); //$NON-NLS-1$
        assertNull(result.readBackError);
    }

    @Test
    public void testAnOwnSectionExportsItsOwnFileAloneBeforeTheReadBack()
    {
        Run run = CommandInterfaceTestEdits.hidePrint(null, fqn -> true, null, null);

        assertEquals(Arrays.asList(APPLY, COMMIT, export(SECTION_FQN), READ_BACK), run.events);
        assertTrue(run.result.persisted);
        assertNull(run.result.ownerFqn);
        assertNull(run.result.extensionState);
    }

    @Test
    public void testAReadBackThatThrowsLeavesBothExportsSubmittedAndTheCommitReported()
    {
        WriteScope scope = new WriteScope();
        Run[] ran = new Run[1];
        WriteScope.runWithScope(scope, () -> ran[0] = CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> true, null,
            new IllegalStateException("the model was disposed"))); //$NON-NLS-1$
        Run run = ran[0];

        assertNull("a failed read-back is reported, never thrown", run.thrown); //$NON-NLS-1$
        assertEquals("both exports were submitted before the read-back was tried", //$NON-NLS-1$
            Arrays.asList(APPLY, COMMIT, export(SECTION_FQN), export(OWNER), READ_BACK), run.events);
        EditResult result = run.result;
        assertNull("the write is not a refusal: it committed", result.error); //$NON-NLS-1$
        assertEquals("the model was disposed", result.readBackError); //$NON-NLS-1$
        assertNull(result.stored);
        assertTrue(result.persisted);
        assertEquals(SECTION_FQN, result.writtenFqn);
        assertEquals(OWNER, result.ownerFqn);
        assertTrue(result.stateSwitched);
        assertEquals("Extended", result.extensionState); //$NON-NLS-1$
        assertFalse(result.plan.isEmpty());
        assertTrue("the commit is on record for the answer's mutationCommitted", scope.hasRecordedWrite()); //$NON-NLS-1$
    }

    @Test
    public void testAReadBackFailureWithoutAMessageIsNamedByItsClass()
    {
        Run run = CommandInterfaceTestEdits.hidePrint(null, fqn -> true, null, new NullPointerException());

        assertNull(run.thrown);
        assertEquals("NullPointerException", run.result.readBackError); //$NON-NLS-1$
        assertTrue(run.result.persisted);
    }

    @Test
    public void testARefusedSectionExportStillSubmitsTheSwitchedOwnerAndReadsBack()
    {
        Run run = CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> !SECTION_FQN.equals(fqn), null, null);

        assertEquals(Arrays.asList(APPLY, COMMIT, export(SECTION_FQN), export(OWNER), READ_BACK), run.events);
        assertFalse("one refused export is not persisted", run.result.persisted); //$NON-NLS-1$
        assertEquals("{" + SECTION_FQN + "=false, " + OWNER + "=true}", run.result.exports.toString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull(run.result.error);
    }

    @Test
    public void testARefusedOwnerExportIsNotPersisted()
    {
        Run run = CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> SECTION_FQN.equals(fqn), null, null);

        assertEquals(Arrays.asList(APPLY, COMMIT, export(SECTION_FQN), export(OWNER), READ_BACK), run.events);
        assertFalse(run.result.persisted);
        assertEquals("{" + SECTION_FQN + "=true, " + OWNER + "=false}", run.result.exports.toString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testAnExportSubmissionThatThrowsSkipsNeitherTheOtherExportNorTheReadBack()
    {
        Run run = CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> {
            if (SECTION_FQN.equals(fqn))
            {
                throw new IllegalStateException("the export service is gone"); //$NON-NLS-1$
            }
            return true;
        }, null, null);

        assertNull("a submission that throws counts as refused", run.thrown); //$NON-NLS-1$
        assertEquals(Arrays.asList(APPLY, COMMIT, export(SECTION_FQN), export(OWNER), READ_BACK), run.events);
        assertFalse(run.result.persisted);
        assertEquals("{" + SECTION_FQN + "=false, " + OWNER + "=true}", run.result.exports.toString()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertNull(run.result.error);
        assertNull(run.result.readBackError);
    }

    @Test
    public void testAWriteThatFailsInsideItsTransactionSubmitsNothingAndIsNotACommit()
    {
        WriteScope scope = new WriteScope();
        Run[] ran = new Run[1];
        IllegalStateException failure = new IllegalStateException("Subsystem.Sales disappeared before the write"); //$NON-NLS-1$
        WriteScope.runWithScope(scope,
            () -> ran[0] = CommandInterfaceTestEdits.hidePrint(OWNER, fqn -> true, failure, null));

        assertSame("the failure of the transaction reaches the tool as it is", failure, ran[0].thrown); //$NON-NLS-1$
        assertEquals("no commit, so no export and no read-back", Collections.singletonList(APPLY), ran[0].events); //$NON-NLS-1$
        assertFalse(scope.hasRecordedWrite());
    }

    @Test
    public void testAnEditWithoutAnExporterIsRefusedBeforeItTouchesTheModel()
    {
        Run run = CommandInterfaceTestEdits.hidePrint(OWNER, null, null, null);

        assertTrue(String.valueOf(run.thrown), run.thrown instanceof NullPointerException);
        assertTrue(run.events.isEmpty());
        verifyZeroInteractions(run.model);
    }

    @Test
    public void testSubmitExportsCoversExactlyWhatTheWriteChanged()
    {
        List<String> asked = new ArrayList<>();
        EditResult stateOnly = new EditResult();
        stateOnly.ownerFqn = OWNER;
        CommandInterfaceSupport.submitExports(stateOnly, asked::add);
        assertEquals("a state-only write exports only the owner", Collections.singletonList(OWNER), asked); //$NON-NLS-1$
        assertTrue(stateOnly.persisted);

        asked.clear();
        EditResult sectionOnly = new EditResult();
        sectionOnly.writtenFqn = SECTION_FQN;
        CommandInterfaceSupport.submitExports(sectionOnly, asked::add);
        assertEquals(Collections.singletonList(SECTION_FQN), asked);
        assertTrue(sectionOnly.persisted);

        asked.clear();
        EditResult nothing = new EditResult();
        CommandInterfaceSupport.submitExports(nothing, asked::add);
        assertTrue("nothing written, nothing submitted", asked.isEmpty()); //$NON-NLS-1$
        assertFalse("nothing written, nothing persisted", nothing.persisted); //$NON-NLS-1$
        assertTrue(nothing.exports.isEmpty());
    }

    @Test
    public void testAChangeWhoseTopObjectHasNoFqnIsRefusedInsideTheWrite()
    {
        assertEquals(OWNER, CommandInterfaceSupport.exportFqn(OWNER, "its owner", SECTION_FQN)); //$NON-NLS-1$
        for (String missing : new String[] { null, "" }) //$NON-NLS-1$
        {
            try
            {
                CommandInterfaceSupport.exportFqn(missing, "its owner", SECTION_FQN); //$NON-NLS-1$
                fail("a change that cannot be exported must roll the write back"); //$NON-NLS-1$
            }
            catch (IllegalStateException e)
            {
                assertEquals(SECTION_FQN + ": its owner has no top-object FQN in the model, so the change could " //$NON-NLS-1$
                    + "not be exported to disk. Nothing was changed.", e.getMessage()); //$NON-NLS-1$
            }
        }
    }
}
