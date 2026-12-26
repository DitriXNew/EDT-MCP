/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Method;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.MultiStatus;
import org.eclipse.core.runtime.Status;
import org.eclipse.debug.core.DebugException;
import org.junit.Test;

import com.e1c.g5.dt.applications.ApplicationException;
import com.jcraft.jsch.JSchException;

/**
 * Tests for {@link PlatformFailures}: an EDT failure must never reach a caller as an empty
 * sentence, the literal "null", or a generic wrapper message when the real reason is one hop
 * away in the {@link IStatus} tree.
 *
 * <p>The cases are the shapes the platform actually produces on the standalone-server update
 * path — a cancelled server operation carries {@code Status.CANCEL_STATUS}, whose message is the
 * empty string, and EDT's publish results are {@code MultiStatus} trees whose reason sits in a
 * child.
 *
 * <p>The {@code withoutObjectIdentity} cases pin the opposite obligation: the text that IS
 * chosen must not carry an EMF implementation object's identity out to the caller, and must be
 * left alone byte for byte when it carries none.
 */
public class PlatformFailuresTest
{
    private static final String PLUGIN = "com.ditrix.edt.mcp.server";

    @Test
    public void testIsObjectIdentityRequiresTheWholeString()
    {
        assertTrue(PlatformFailures.isObjectIdentity("com.example.Outer$Inner@a"));
        assertTrue(PlatformFailures.isObjectIdentity("Foo@DEADBEEF"));
        assertFalse(PlatformFailures.isObjectIdentity(null));
        assertFalse(PlatformFailures.isObjectIdentity(""));
        assertFalse(PlatformFailures.isObjectIdentity(" Foo@deadbeef "));
        assertFalse(PlatformFailures.isObjectIdentity("<p>Foo@deadbeef</p>"));
        assertFalse(PlatformFailures.isObjectIdentity("Details: Foo@deadbeef"));
        assertFalse(PlatformFailures.isObjectIdentity(
            "Connect(Repository): Clones ssh://git@db/repo into the workspace."));
    }

    @Test
    public void testDebugExceptionStatusAlreadyUsesCoreExceptionShape()
    {
        IStatus status = new Status(IStatus.ERROR, PLUGIN, "Debug request failed");
        assertSame(status, PlatformFailures.statusOf(new DebugException(status)));
    }

    @Test
    public void testDebugExceptionPrefersStatusExceptionOverWrapperMessage()
    {
        IStatus status = new Status(IStatus.ERROR, PLUGIN, "Debug request failed",
            new IllegalStateException("Variable is no longer available; call wait_for_break again."));
        assertEquals("Variable is no longer available; call wait_for_break again.",
            PlatformFailures.describe(new DebugException(status)));
    }

    @Test
    public void testDebugExceptionPrefersStatusExceptionOverChildren()
    {
        MultiStatus status = new MultiStatus(PLUGIN, 0, "Debug request failed",
            new IllegalStateException("Refresh the suspended frame before setting the value."));
        status.add(new Status(IStatus.ERROR, PLUGIN, "Aggregate child message"));
        assertEquals("Refresh the suspended frame before setting the value.",
            PlatformFailures.describe(new DebugException(status)));
    }

    @Test
    public void testDebugExceptionWithBlankCarriedMessageUsesStatusMessage()
    {
        IStatus status = new Status(IStatus.ERROR, PLUGIN, "Debug request failed",
            new IllegalStateException("  "));
        assertEquals("Debug request failed", PlatformFailures.describe(new DebugException(status)));
    }

    @Test
    public void testOrdinaryCoreExceptionKeepsWrapperPreference()
    {
        IStatus status = new Status(IStatus.ERROR, PLUGIN, "Platform request failed",
            new IllegalStateException("Carried detail"));
        assertEquals("Platform request failed", PlatformFailures.describe(new CoreException(status)));
        assertEquals("Platform request failed", PlatformFailures.describe(new ApplicationException(status)));
    }

    /** The #452 leak, exactly as the platform reported it on the stand. */
    private static final String LEAKING_MESSAGE = "Failed to persist reference value"
        + " com._1c.g5.v8.dt.rights.model.impl.RoleDescriptionImpl@3f2a1b";

    /**
     * Any object identity still left in a message: an at-sign followed by hex. Deliberately NOT
     * "four or more" - the scrubber no longer has a length floor, so a probe that had one would
     * report a leaked "@abc" as clean.
     */
    private static final Pattern ANY_IDENTITY = Pattern.compile("@[0-9a-fA-F]+");

    /** Invokes the new API reflectively so every regression test runs and fails on the baseline. */
    private static String rootCause(Throwable failure)
    {
        try
        {
            Method method = PlatformFailures.class.getMethod("rootCause", Throwable.class); //$NON-NLS-1$
            return (String)method.invoke(null, failure);
        }
        catch (ReflectiveOperationException e)
        {
            throw new AssertionError("PlatformFailures.rootCause(Throwable) is missing or unusable", e); //$NON-NLS-1$
        }
    }

    /** Throwable with a deliberately cyclical cause chain. */
    private static final class CyclicFailure extends RuntimeException
    {
        private static final long serialVersionUID = 1L;

        private Throwable next;

        CyclicFailure(String message)
        {
            super(message);
        }

        void setNext(Throwable next)
        {
            this.next = next;
        }

        @Override
        public synchronized Throwable getCause()
        {
            return next;
        }
    }

    @Test
    public void testOwnMessageWins()
    {
        assertEquals("a plain message is used as-is", "Database is locked",
            PlatformFailures.describe(new ApplicationException("Database is locked")));
    }

    @Test
    public void testBlankMessageFallsBackToTheStatusTree()
    {
        // ApplicationException(IStatus) copies status.getMessage() — the EMPTY STRING for a
        // cancelled server operation — so the exception's own message must not be trusted.
        MultiStatus status = new MultiStatus(PLUGIN, 0, "", null);
        status.add(new Status(IStatus.ERROR, PLUGIN, "Server \"S\" start attempt failed."));
        String described = PlatformFailures.describe(new ApplicationException(status));
        assertEquals("the child status carries the real reason",
            "Server \"S\" start attempt failed.", described);
    }

    @Test
    public void testSpecificChildBeatsTheGenericWrapperHeadline()
    {
        // The shape EDT actually produces: a MultiStatus whose own message is the headline the tool
        // already prints, with the reason in a child. Returning the headline would make this helper
        // hand back exactly the text it exists to replace.
        MultiStatus status = new MultiStatus(PLUGIN, 0, "Database update failed", null);
        status.add(new Status(IStatus.ERROR, PLUGIN, "port 8429 is already in use"));
        assertEquals("the child names the cause and must win", "port 8429 is already in use",
            PlatformFailures.describe(new ApplicationException(status)));
    }

    @Test
    public void testFailingChildBeatsAnEarlierInformationalOne()
    {
        // An aggregated EDT result legitimately mixes progress/OK children with the failing one;
        // reporting the first child with text could hand back "Publishing..." for a failure.
        MultiStatus status = new MultiStatus(PLUGIN, 0, "Database update failed", null);
        status.add(new Status(IStatus.INFO, PLUGIN, "Publishing configuration"));
        status.add(new Status(IStatus.ERROR, PLUGIN, "port 8429 is already in use"));
        assertEquals("the failing child must win over the informational one",
            "port 8429 is already in use",
            PlatformFailures.describe(new ApplicationException(status)));
    }

    @Test
    public void testInformationalChildIsUsedWhenNothingFailed()
    {
        MultiStatus status = new MultiStatus(PLUGIN, 0, "", null);
        status.add(new Status(IStatus.INFO, PLUGIN, "Publishing configuration"));
        assertEquals("with no failing child the informational text is all there is",
            "Publishing configuration",
            PlatformFailures.describe(new ApplicationException(status)));
    }

    @Test
    public void testWrapperHeadlineIsStillUsedWhenNoChildCarriesText()
    {
        MultiStatus status = new MultiStatus(PLUGIN, 0, "Database update failed", null);
        status.add(new Status(IStatus.ERROR, PLUGIN, ""));
        assertEquals("with nothing better available the headline is the answer",
            "Database update failed", PlatformFailures.describe(new ApplicationException(status)));
    }

    @Test
    public void testStatusExceptionMessageIsUsedWhenTheStatusItselfIsBlank()
    {
        IStatus status = new Status(IStatus.ERROR, PLUGIN, "", new IllegalStateException("no shell"));
        assertEquals("the status's own exception is consulted", "no shell",
            PlatformFailures.describe(new ApplicationException(status)));
    }

    @Test
    public void testCauseChainIsWalked()
    {
        CoreException cause = new CoreException(new Status(IStatus.ERROR, PLUGIN, "ports busy"));
        ApplicationException outer = new ApplicationException(new Status(IStatus.ERROR, PLUGIN, "", cause));
        assertEquals("the cause's status message is reached", "ports busy",
            PlatformFailures.describe(outer));
    }

    @Test
    public void testTextlessCancelIsNamedByItsSeverity()
    {
        // The exact shape of an auto-cancelled standalone-server operation: nothing anywhere in
        // the failure carries text, so the severity IS the diagnosis — and "Database update
        // failed: " with nothing after it is what this replaces.
        String described = PlatformFailures.describe(new ApplicationException(Status.CANCEL_STATUS));
        assertTrue("a textless failure must name the exception type",
            described.contains("ApplicationException"));
        assertTrue("a textless failure must report the status severity",
            described.contains("CANCEL"));
        assertFalse("nothing may render as the literal null", described.contains("null"));
    }

    @Test
    public void testNullFailureIsDescribedNotThrown()
    {
        assertFalse("a null failure must not produce the literal null",
            PlatformFailures.describe(null).contains("null"));
    }

    @Test
    public void testMessagelessExceptionWithoutAStatus()
    {
        String described = PlatformFailures.describe(new IllegalStateException());
        assertTrue("the type is the only thing known", described.contains("IllegalStateException"));
        assertFalse("no severity may be claimed without a status", described.contains("severity"));
    }

    @Test
    public void testFirstMessageMatchingSearchesEverywhereDescribeStops()
    {
        // The two are deliberately opposite: describe() returns the headline, so a recogniser
        // that used it would never see the sentence that names the actual refusal.
        IllegalStateException reason = new IllegalStateException("port 8429 is already in use");
        CoreException inner = new CoreException(new Status(IStatus.ERROR, PLUGIN, "wrapper", reason));
        ApplicationException outer =
            new ApplicationException(new Status(IStatus.ERROR, PLUGIN, "wrapper", inner));
        assertEquals("wrapper", PlatformFailures.describe(outer));
        assertEquals("port 8429 is already in use",
            PlatformFailures.firstMessageMatching(outer, m -> m.contains("8429")));
    }

    @Test
    public void testFirstMessageMatchingFindsAChildStatus()
    {
        MultiStatus status = new MultiStatus(PLUGIN, 0, "Database update failed", null);
        status.add(new Status(IStatus.INFO, PLUGIN, "Publishing configuration"));
        status.add(new Status(IStatus.ERROR, PLUGIN, "the module was rejected"));
        assertEquals("the module was rejected", PlatformFailures.firstMessageMatching(
            new ApplicationException(status), m -> m.contains("rejected")));
    }

    @Test
    public void testFirstMessageMatchingReturnsNullWhenNothingMatches()
    {
        assertEquals(null, PlatformFailures.firstMessageMatching(
            new ApplicationException("Database is locked"), m -> m.contains("port")));
        assertEquals(null, PlatformFailures.firstMessageMatching(null, m -> true));
    }

    @Test
    public void testDescriptionIsTrimmed()
    {
        assertEquals("surrounding whitespace is not part of the reason", "boom",
            PlatformFailures.describe(new ApplicationException("  boom  ")));
    }

    @Test
    public void testRootCauseReturnsTheDeepestDistinctMessageInAThreeDeepChain()
    {
        Throwable terminal = new IllegalStateException(
            "SSH key authentication was rejected by the remote designer agent"); //$NON-NLS-1$
        Throwable middle = new RuntimeException("Infobase authentication error", terminal); //$NON-NLS-1$
        Throwable failure = new ApplicationException(
            "Infobase connection runtime session open error", middle); //$NON-NLS-1$

        assertEquals("the deepest distinct diagnosis must reach the caller", //$NON-NLS-1$
            "SSH key authentication was rejected by the remote designer agent", //$NON-NLS-1$
            rootCause(failure));
    }

    @Test
    public void testRootCauseKeepsTheIssue545JSchExceptionDiagnosis()
    {
        Throwable failure = new ApplicationException(
            "Infobase connection runtime session open error", //$NON-NLS-1$
            new RuntimeException("Infobase authentication error", //$NON-NLS-1$
                new JSchException("Auth fail"))); //$NON-NLS-1$

        assertEquals("the issue's terminal SSH diagnosis must keep its honest provenance", //$NON-NLS-1$
            "com.jcraft.jsch.JSchException: Auth fail", rootCause(failure)); //$NON-NLS-1$
    }

    @Test
    public void testRootCauseKeepsMiddleDiagnosisWhenTerminalRepeatsHeadline()
    {
        String headline = "Database update failed"; //$NON-NLS-1$
        String detail = "port 8429 is already in use"; //$NON-NLS-1$
        Throwable failure = new RuntimeException(headline,
            new RuntimeException(detail, new IllegalStateException(headline)));

        assertEquals("a repeated terminal headline must not erase the distinct middle diagnosis", //$NON-NLS-1$
            detail, rootCause(failure));
    }

    @Test
    public void testRootCauseCycleEndingOnHeadlineKeepsDistinctDiagnosis()
    {
        String headline = "Database update failed"; //$NON-NLS-1$
        String detail = "port 8429 is already in use"; //$NON-NLS-1$
        CyclicFailure first = new CyclicFailure(headline);
        CyclicFailure middle = new CyclicFailure(detail);
        CyclicFailure last = new CyclicFailure(headline);
        first.setNext(middle);
        middle.setNext(last);
        last.setNext(first);

        assertEquals("the final bounded hop must not erase the cycle's distinct diagnosis", //$NON-NLS-1$
            detail, rootCause(first));
    }

    @Test
    public void testRootCauseNeverReportsMultiStatusParentAsCauseOfSelectedChild()
    {
        String parent = "Database update failed"; //$NON-NLS-1$
        String child = "Auth fail"; //$NON-NLS-1$
        MultiStatus status = new MultiStatus(PLUGIN, 0, parent, null);
        status.add(new Status(IStatus.ERROR, PLUGIN, child));
        ApplicationException failure = new ApplicationException(status);

        assertEquals("describe must continue to promote the failing child", child, //$NON-NLS-1$
            PlatformFailures.describe(failure));
        String diagnosis = rootCause(failure);
        assertEquals("an ancestor status is not a cause of its selected child", "", diagnosis); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the parent text must never be emitted as the child's cause", //$NON-NLS-1$
            diagnosis.contains(parent));
    }

    @Test
    public void testRootCauseDoesNotFollowAChildExceptionBackIntoItsMultiStatusParent()
    {
        String parentMessage = "Database update failed"; //$NON-NLS-1$
        String childMessage = "Auth fail"; //$NON-NLS-1$
        MultiStatus parent = new MultiStatus(PLUGIN, 0, parentMessage, null);
        CoreException backEdge = new CoreException(parent);
        parent.add(new Status(IStatus.ERROR, PLUGIN, childMessage, backEdge));
        parent.add(new Status(IStatus.ERROR, PLUGIN, "unrelated sibling")); //$NON-NLS-1$
        ApplicationException failure = new ApplicationException(parent);

        assertEquals("the child remains the headline despite its exception back-edge", //$NON-NLS-1$
            childMessage, PlatformFailures.describe(failure));
        assertEquals("the back-edge cannot turn the aggregate parent or sibling into a cause", //$NON-NLS-1$
            "", rootCause(failure)); //$NON-NLS-1$
    }

    @Test
    public void testRootCauseDoesNotEstablishProvenanceFromAnAliasedStatusPath()
    {
        MultiStatus parent = new MultiStatus(PLUGIN, 0, "Database update failed", null); //$NON-NLS-1$
        MultiStatus alias = new MultiStatus(PLUGIN, 0, "", null); //$NON-NLS-1$
        alias.add(new Status(IStatus.ERROR, PLUGIN, "Auth fail")); //$NON-NLS-1$

        MultiStatus deep = new MultiStatus(PLUGIN, 0, "", null); //$NON-NLS-1$
        MultiStatus current = deep;
        for (int depth = 1; depth < 3; depth++)
        {
            MultiStatus child = new MultiStatus(PLUGIN, 0, "", null); //$NON-NLS-1$
            current.add(child);
            current = child;
        }
        current.add(alias);
        parent.add(deep);
        parent.add(alias);

        CoreException backEdge = new CoreException(parent);
        parent.add(new Status(IStatus.ERROR, PLUGIN, "Auth fail", backEdge)); //$NON-NLS-1$
        parent.add(new Status(IStatus.ERROR, PLUGIN, "unrelated sibling")); //$NON-NLS-1$
        ApplicationException failure = new ApplicationException(parent);

        assertEquals("describe revisits the alias through its shallower in-cap path", //$NON-NLS-1$
            "Auth fail", PlatformFailures.describe(failure)); //$NON-NLS-1$
        assertEquals("a later text match cannot stand in for the selected status identity", //$NON-NLS-1$
            "", rootCause(failure)); //$NON-NLS-1$
    }

    @Test
    public void testRootCauseDoesNotTurnASelectedStatusAncestorIntoACause()
    {
        String headline = "Database update failed"; //$NON-NLS-1$
        String detail = "publishing was refused because the infobase is locked"; //$NON-NLS-1$
        MultiStatus status = new MultiStatus(PLUGIN, 0, headline, null);
        MultiStatus detailStatus = new MultiStatus(PLUGIN, 0, detail, null);
        detailStatus.add(new Status(IStatus.ERROR, PLUGIN, headline));
        status.add(detailStatus);
        ApplicationException failure = new ApplicationException(status);

        assertEquals("the fixture must select the deeper repeated headline", headline, //$NON-NLS-1$
            PlatformFailures.describe(failure));
        assertEquals("a status ancestor cannot be reported as its selected descendant's cause", //$NON-NLS-1$
            "", rootCause(failure)); //$NON-NLS-1$
    }

    @Test
    public void testRootCauseAddsNothingWhenTheDeepestMessageEqualsDescribe()
    {
        Throwable failure = new RuntimeException("same diagnosis", //$NON-NLS-1$
            new IllegalStateException("same diagnosis")); //$NON-NLS-1$

        assertEquals("equal selected and terminal messages must not be repeated", "", //$NON-NLS-1$ //$NON-NLS-2$
            rootCause(failure));
    }

    @Test
    public void testDescribeStatusAppendsItsDeepestDistinctCause()
    {
        String cause = "another process still owns the standalone server ports"; //$NON-NLS-1$
        IStatus status = new Status(IStatus.ERROR, PLUGIN, "server start failed", //$NON-NLS-1$
            new RuntimeException("start operation failed", new IllegalStateException(cause))); //$NON-NLS-1$

        assertEquals("server start failed Caused by: " + cause, //$NON-NLS-1$
            PlatformFailures.describeStatus(status));
    }

    @Test
    public void testDescribeStatusDoesNotRepeatItsHeadlineAsTheCause()
    {
        String headline = "server start failed"; //$NON-NLS-1$
        IStatus status = new Status(IStatus.ERROR, PLUGIN, headline,
            new IllegalStateException(headline));

        assertEquals(headline, PlatformFailures.describeStatus(status));
    }

    @Test
    public void testDescribeStatusWithoutAnExceptionReturnsItsMessage()
    {
        IStatus status = new Status(IStatus.ERROR, PLUGIN, "server start failed"); //$NON-NLS-1$

        assertEquals("server start failed", PlatformFailures.describeStatus(status)); //$NON-NLS-1$
    }

    @Test
    public void testRootCauseHonoursTheCauseChainCap()
    {
        Throwable failure = new RuntimeException("level-11"); //$NON-NLS-1$
        for (int level = 10; level >= 0; level--)
        {
            failure = new RuntimeException("level-" + level, failure); //$NON-NLS-1$
        }

        assertEquals("only the first ten throwable hops may be inspected", "level-9", //$NON-NLS-1$ //$NON-NLS-2$
            rootCause(failure));
    }

    @Test(timeout = 1000)
    public void testRootCauseDoesNotResetCauseChainCapAcrossCoreExceptionStatus()
    {
        Throwable failure = new IllegalStateException("beyond-cap diagnosis"); //$NON-NLS-1$
        for (int level = 10; level >= 0; level--)
        {
            failure = new CoreException(
                new Status(IStatus.ERROR, PLUGIN, "level-" + level, failure)); //$NON-NLS-1$
        }

        assertEquals("a CoreException's duplicate status edge must not reset the ten-hop cap", //$NON-NLS-1$
            "level-9", rootCause(failure)); //$NON-NLS-1$
    }

    @Test(timeout = 1000)
    public void testRootCauseVisitsAnAliasedStatusGraphOnlyOncePerIdentity()
    {
        IStatus shared = new Status(IStatus.ERROR, PLUGIN, ""); //$NON-NLS-1$
        for (int depth = 0; depth < 4; depth++)
        {
            MultiStatus aliases = new MultiStatus(PLUGIN, 0, "", null); //$NON-NLS-1$
            for (int reference = 0; reference < 100; reference++)
            {
                aliases.add(shared);
            }
            shared = aliases;
        }
        MultiStatus carried = new MultiStatus(PLUGIN, 0, "wrapper detail", null); //$NON-NLS-1$
        carried.add(shared);
        Throwable failure = new RuntimeException("headline", new CoreException(carried)); //$NON-NLS-1$

        assertEquals("400 stored aliases must not expand into roughly 100 million visits", //$NON-NLS-1$
            "wrapper detail", //$NON-NLS-1$
            rootCause(failure));
    }

    @Test
    public void testRootCauseCycleGuardStopsACyclicalCauseChain()
    {
        CyclicFailure first = new CyclicFailure("cycle-a"); //$NON-NLS-1$
        CyclicFailure second = new CyclicFailure("cycle-b"); //$NON-NLS-1$
        first.setNext(second);
        second.setNext(first);

        assertEquals("the bounded walk must stop instead of looping forever", "cycle-b", //$NON-NLS-1$ //$NON-NLS-2$
            rootCause(first));
    }

    @Test
    public void testRootCausePrefixesTheTerminalTypeForAShortGenericMessage()
    {
        Throwable failure = new RuntimeException("runtime session open error", //$NON-NLS-1$
            new IllegalStateException("Auth fail")); //$NON-NLS-1$

        assertEquals("a short generic terminal message needs its exception type", //$NON-NLS-1$
            "java.lang.IllegalStateException: Auth fail", rootCause(failure)); //$NON-NLS-1$
    }

    @Test
    public void testRootCauseAddsNothingWhenFormattingRecreatesTheHeadline()
    {
        Throwable failure = new RuntimeException(new IllegalStateException("Auth fail")); //$NON-NLS-1$

        assertEquals("the formatted diagnosis must not repeat the selected headline", //$NON-NLS-1$
            "", rootCause(failure)); //$NON-NLS-1$
    }

    @Test
    public void testRootCauseKeepsTheDistinctMiddleWhenTheTerminalFormatsIntoTheHeadline()
    {
        Throwable terminal = new IllegalStateException("Auth fail"); //$NON-NLS-1$
        Throwable middle = new RuntimeException("useful detail", terminal); //$NON-NLS-1$
        Throwable failure = new RuntimeException(
            new IllegalStateException("Auth fail", middle)); //$NON-NLS-1$

        assertEquals("the fixture headline must come from the cause-only constructor", //$NON-NLS-1$
            "java.lang.IllegalStateException: Auth fail", PlatformFailures.describe(failure)); //$NON-NLS-1$
        String diagnosis = rootCause(failure);
        assertEquals("the formatted terminal repeat must not erase the distinct middle", //$NON-NLS-1$
            "useful detail", diagnosis); //$NON-NLS-1$
        assertFalse("the repeated terminal diagnosis must be absent: " + diagnosis, //$NON-NLS-1$
            diagnosis.contains("Auth fail")); //$NON-NLS-1$
    }

    @Test
    public void testRootCauseDoesNotAttributeCopiedStatusTextToApplicationException()
    {
        IStatus status = new Status(IStatus.ERROR, PLUGIN, "Auth fail", null); //$NON-NLS-1$
        Throwable failure = new RuntimeException("Database update failed", //$NON-NLS-1$
            new ApplicationException(status));

        String diagnosis = rootCause(failure);
        assertEquals("the status owns the text, so the generic wrapper must add no provenance", //$NON-NLS-1$
            "Auth fail", diagnosis); //$NON-NLS-1$
        assertFalse("the wrapper type must be absent from the diagnosis: " + diagnosis, //$NON-NLS-1$
            diagnosis.contains(ApplicationException.class.getName()));
    }

    @Test
    public void testRootCauseUsesTheFailingChildRuleAtEachCausalHop()
    {
        MultiStatus status = new MultiStatus(PLUGIN, 0, "Infobase authentication error", null); //$NON-NLS-1$
        status.add(new Status(IStatus.ERROR, PLUGIN, "Auth fail")); //$NON-NLS-1$
        MultiStatus progress = new MultiStatus(PLUGIN, 0, "", null); //$NON-NLS-1$
        MultiStatus nestedProgress = new MultiStatus(PLUGIN, 0, "", null); //$NON-NLS-1$
        nestedProgress.add(new Status(IStatus.INFO, PLUGIN, "Cleanup completed")); //$NON-NLS-1$
        progress.add(nestedProgress);
        status.add(progress);
        Throwable failure = new ApplicationException(
            "Infobase connection runtime session open error", new CoreException(status)); //$NON-NLS-1$

        assertEquals("the cause hop must describe its failure, not its deepest progress child", //$NON-NLS-1$
            "Auth fail", rootCause(failure)); //$NON-NLS-1$
    }

    @Test
    public void testObjectIdentityIsReducedToTheSimpleTypeName()
    {
        String scrubbed = PlatformFailures.withoutObjectIdentity(LEAKING_MESSAGE);
        assertEquals("WHICH object could not be persisted is the diagnosis and must survive",
            "Failed to persist reference value RoleDescriptionImpl", scrubbed);
        assertFalse("no identity hash may reach the caller",
            ANY_IDENTITY.matcher(scrubbed).find());
    }

    @Test
    public void testIdentityInTheMiddleOfASentenceIsScrubbed()
    {
        // SymbolInfoService.meaningfulOrNull answers a different question with a WHOLE-STRING
        // match and would see nothing here; this one has to find the identity wherever it sits.
        assertEquals("Failed to persist reference value RoleDescriptionImpl for feature rights",
            PlatformFailures.withoutObjectIdentity(
                "Failed to persist reference value com.example.impl.RoleDescriptionImpl@3f2a1b"
                    + " for feature rights"));
    }

    @Test
    public void testEveryIdentityInTheMessageIsScrubbed()
    {
        // One replacement is not the contract: a platform message naming both ends of a broken
        // reference carries two identities, and leaving the second one is still a leak.
        assertEquals("RoleDescriptionImpl cannot reference ObjectRightImpl",
            PlatformFailures.withoutObjectIdentity(
                "com.example.RoleDescriptionImpl@3f2a1b cannot reference"
                    + " com.example.ObjectRightImpl@7c0de4"));
    }

    @Test
    public void testInnerClassIdentityIsScrubbedAndDoesNotBreakTheReplacement()
    {
        // An inner class name carries '$', which a replacement string reads as a group
        // reference: unquoted it throws instead of scrubbing. The name is a real one - EDT's
        // quick-fix hover renders exactly this shape.
        assertEquals("BslAnnotationWithQuickFixesHover$BslAnnotationInfo carries no text",
            PlatformFailures.withoutObjectIdentity(
                "com.e1c.BslAnnotationWithQuickFixesHover$BslAnnotationInfo@1f0a2b carries no text"));
    }

    @Test
    public void testNullInNullOutAndEmptyStaysEmpty()
    {
        assertNull("null in, null out - the caller decides what a missing message means",
            PlatformFailures.withoutObjectIdentity(null));
        assertEquals("", PlatformFailures.withoutObjectIdentity(""));
    }

    @Test
    public void testMessagesWithoutAnIdentityComeBackByteIdentical()
    {
        // Real platform texts. The scrubber sits on a path that runs for EVERY failure, so a
        // message carrying no identity has to come back unchanged by construction.
        String[] intact = { "Server \"S\" start attempt failed.", "port 8429 is already in use",
            "Object not found: Catalog.Products.Attribute.Price" };
        for (String message : intact)
        {
            assertSame("a message with no identity must come back as the very same string",
                message, PlatformFailures.withoutObjectIdentity(message));
        }
    }

    @Test
    public void testAtSignsThatAreNotObjectIdentitiesAreLeftAlone()
    {
        // What keeps the pattern off ordinary prose is the right-hand boundary, so the cases that
        // matter are the ones where a hex-looking run CONTINUES into a name: "example.com" starts
        // with the hex digit 'e', and a mention has no type name in front of the at-sign at all.
        String[] intact = { "write to user@example.com", "@codex review" };
        for (String message : intact)
        {
            assertSame("an at-sign that is not an object identity must not be touched", message,
                PlatformFailures.withoutObjectIdentity(message));
        }
    }

    @Test
    public void testAnAddressWhoseDomainLabelIsEntirelyHexIsLeftAlone()
    {
        // Its own test, and the one a length floor gets WRONG: every letter of "face" is a hex
        // digit, so a floor-only pattern matches "john@face", replaces it with the "simple type
        // name" of "john", and hands the caller back the corrupted address "john.book". The run
        // is not terminal - ".book" continues it - so it is not an identity.
        String message = "notify john@face.book about it";
        assertSame("a valid address must survive byte for byte, not be rewritten", message,
            PlatformFailures.withoutObjectIdentity(message));
    }

    @Test
    public void testAnIdentityHashShorterThanFourDigitsIsScrubbed()
    {
        // The other direction the floor got wrong. The hash is Integer.toHexString(hashCode()),
        // which is one to eight digits, so a real identity is routinely shorter than four - and a
        // floor of four let exactly the #452 leak through whenever the run came up short.
        assertEquals("a short hash is still a hash",
            "Failed to persist reference value RoleDescriptionImpl",
            PlatformFailures.withoutObjectIdentity(
                "Failed to persist reference value RoleDescriptionImpl@abc"));
    }

    @Test
    public void testAnIdentityThatEndsTheSentenceIsScrubbed()
    {
        // A full stop is a separator, not a name continuation, so it must not defeat the
        // boundary: the platform ends sentences, and a scrubber that only fired at end-of-string
        // would leak every identity that happens to be punctuated.
        assertEquals("Failed to persist reference value RoleDescriptionImpl.",
            PlatformFailures.withoutObjectIdentity(
                "Failed to persist reference value com.example.impl.RoleDescriptionImpl@3f2a1b."));
    }

    @Test
    public void testScrubbingComposesWithDescribeAndCannotBeReplacedByIt()
    {
        // describe() picks the message, withoutObjectIdentity() cleans it. describe alone cannot
        // help here, because the most informative message IS the leaking one.
        RuntimeException failure = new RuntimeException(LEAKING_MESSAGE);
        assertEquals("describe selects the leaking message, as it must", LEAKING_MESSAGE,
            PlatformFailures.describe(failure));
        String scrubbed =
            PlatformFailures.withoutObjectIdentity(PlatformFailures.describe(failure));
        assertFalse("the composition must leave no identity hash",
            ANY_IDENTITY.matcher(scrubbed).find());
        assertTrue("and must keep the type name that carries the diagnosis",
            scrubbed.contains("RoleDescriptionImpl"));
    }

    /** SWTException's data shape without loading native SWT.error machinery. */
    private static org.eclipse.swt.SWTException stacklessSwtWrapper(String message, Throwable cause)
    {
        var wrapper = new org.eclipse.swt.SWTException(46, message);
        wrapper.throwable = cause;
        return wrapper;
    }

    private static NullPointerException stacklessNpe()
    {
        NullPointerException failure = new NullPointerException();
        failure.setStackTrace(new StackTraceElement[0]);
        return failure;
    }

    @Test
    public void testStacklessNpeUsesEveryTransparentWrapper()
    {
        NullPointerException npe = stacklessNpe();
        Throwable[] failures = { npe, new RuntimeException(npe),
            new RuntimeException((String)null, npe), new RuntimeException(new IllegalStateException(npe)),
            new java.lang.reflect.InvocationTargetException(npe, "reflection"), //$NON-NLS-1$
            new java.util.concurrent.ExecutionException("execution", npe), //$NON-NLS-1$
            new org.eclipse.emf.common.util.WrappedException("EMF", npe), //$NON-NLS-1$
            stacklessSwtWrapper("Failed to execute runnable", npe) }; //$NON-NLS-1$
        for (Throwable failure : failures)
        {
            assertTrue(failure.toString(), PlatformFailures.isStacklessNpe(failure));
            assertFalse(PlatformFailures.isContextRestartArtifact(failure));
        }
    }

    @Test
    public void testStacklessNpeRejectsMessageFramesAndMeaningfulWrapper()
    {
        NullPointerException message = new NullPointerException("meaningful"); //$NON-NLS-1$
        message.setStackTrace(new StackTraceElement[0]);
        assertFalse(PlatformFailures.isStacklessNpe(message));
        NullPointerException emptyMessage = new NullPointerException(""); //$NON-NLS-1$
        emptyMessage.setStackTrace(new StackTraceElement[0]);
        assertFalse(PlatformFailures.isStacklessNpe(emptyMessage));
        assertFalse(PlatformFailures.isStacklessNpe(xtextDelegateNpe()));
        assertFalse(PlatformFailures.isStacklessNpe(new NullPointerException()));
        assertFalse(PlatformFailures.isStacklessNpe(new RuntimeException("own", stacklessNpe()))); //$NON-NLS-1$
        assertFalse(PlatformFailures.isStacklessNpe(
            stacklessSwtWrapper("Widget is disposed", stacklessNpe()))); //$NON-NLS-1$
        assertFalse(PlatformFailures.isStacklessNpe(null));
        assertFalse(PlatformFailures.isStacklessNpe(new IllegalStateException()));
    }

    @Test
    public void testStacklessNpeAcceptsDefensiveNullTrace()
    {
        NullPointerException failure = new NullPointerException()
        {
            private static final long serialVersionUID = 1L;
            @Override public StackTraceElement[] getStackTrace() { return null; }
        };
        assertTrue(PlatformFailures.isStacklessNpe(failure));
    }

    @Test
    public void testEvidenceCannotTurnOrdinaryFailuresIntoRestarts()
    {
        assertNull(PlatformFailures.restartReason(new NullPointerException(), "Base", //$NON-NLS-1$
            name -> { throw new AssertionError("must not probe"); })); //$NON-NLS-1$
        assertNotNull(PlatformFailures.restartReason(xtextDelegateNpe(), "Base", //$NON-NLS-1$
            name -> { throw new AssertionError("signature needs no evidence"); })); //$NON-NLS-1$
        assertNull(PlatformFailures.restartReason(stacklessNpe(), "Base", name -> null)); //$NON-NLS-1$
        assertEquals("event", PlatformFailures.restartReason(stacklessNpe(), "Base", //$NON-NLS-1$ //$NON-NLS-2$
            name -> "event")); //$NON-NLS-1$
    }

    // ========== isContextRestartArtifact: the narrow context-restart signature ==========

    private static final String XTEXT_FRAME_CLASS =
        "org.eclipse.xtext.builder.clustering.CurrentDescriptions$ResourceSetAware";

    private static <T extends Throwable> T withTopFrame(T failure, String className,
        String method)
    {
        failure.setStackTrace(new StackTraceElement[] {
            new StackTraceElement(className, method, "Frame.java", 1),
            new StackTraceElement("com.ditrix.edt.mcp.server.Caller", "run", "Caller.java", 2) });
        return failure;
    }

    private static final String BM_GARBAGE_DELEGATE =
        "com._1c.g5.v8.bm.core.internal.transaction.GarbageObjectDelegate"; //$NON-NLS-1$

    @Test
    public void testRolledBackObjectAccessRecognisesTheGarbageDelegateThroughWrappers()
    {
        IllegalStateException access = withTopFrame(new IllegalStateException("rolled back"), //$NON-NLS-1$
            BM_GARBAGE_DELEGATE, "createGarbageObjectAccessException"); //$NON-NLS-1$
        Throwable[] failures = { access, new java.lang.reflect.InvocationTargetException(access),
            new RuntimeException(access), new org.eclipse.emf.common.util.WrappedException("EMF", access) }; //$NON-NLS-1$
        for (Throwable failure : failures)
        {
            assertTrue(failure.toString(), PlatformFailures.isRolledBackObjectAccess(failure));
        }
    }

    @Test
    public void testRolledBackObjectAccessRejectsOtherFramesTypesAndMeaningfulWrappers()
    {
        assertFalse(PlatformFailures.isRolledBackObjectAccess(null));
        assertFalse(PlatformFailures.isRolledBackObjectAccess(new IllegalStateException()));
        assertFalse(PlatformFailures.isRolledBackObjectAccess(
            withTopFrame(new IllegalStateException(), "com.example.Other", "get"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(PlatformFailures.isRolledBackObjectAccess(
            withTopFrame(new IllegalArgumentException(), BM_GARBAGE_DELEGATE, "get"))); //$NON-NLS-1$
        assertFalse(PlatformFailures.isRolledBackObjectAccess(new RuntimeException("own", //$NON-NLS-1$
            withTopFrame(new IllegalStateException(), BM_GARBAGE_DELEGATE, "get")))); //$NON-NLS-1$
    }

    private static NullPointerException xtextDelegateNpe()
    {
        return withTopFrame(new NullPointerException(), XTEXT_FRAME_CLASS, "getExportedObjects");
    }

    @Test
    public void testContextRestartArtifactRecognisesXtextDelegateNpe()
    {
        assertTrue(PlatformFailures.isContextRestartArtifact(xtextDelegateNpe()));
    }

    @Test
    public void testContextRestartArtifactFoundThroughCauseChain()
    {
        NullPointerException npe = xtextDelegateNpe();
        assertTrue(PlatformFailures.isContextRestartArtifact(new RuntimeException(npe)));
        assertTrue(PlatformFailures.isContextRestartArtifact(new RuntimeException(new IllegalStateException(npe))));
        assertTrue(PlatformFailures.isContextRestartArtifact(new RuntimeException((String)null, npe)));
        assertTrue(PlatformFailures.isContextRestartArtifact(
            new java.lang.reflect.InvocationTargetException(npe, "reflective call failed")));
        assertTrue(PlatformFailures.isContextRestartArtifact(
            new java.util.concurrent.ExecutionException("task failed", npe)));
        assertTrue(PlatformFailures.isContextRestartArtifact(
            new org.eclipse.emf.common.util.WrappedException("wrapped by EMF", npe)));
    }

    @Test
    public void testContextRestartArtifactFoundInTheCopyForkJoinRethrows()
    {
        // EDT resolves a module's static features in a ForkJoinPool: the caller gets a new NPE without
        // the Xtext frame, whose cause is the worker's own.
        NullPointerException original = xtextDelegateNpe();
        NullPointerException copy = rethrownByForkJoin(original);
        assertNotSame(original, copy);
        assertSame(original, copy.getCause());
        assertTrue(PlatformFailures.isContextRestartArtifact(copy));
        assertTrue(PlatformFailures.isStacklessNpe(rethrownByForkJoin(stacklessNpe())));

        NullPointerException ours = rethrownByForkJoin(withTopFrame(new NullPointerException(),
            "com.ditrix.edt.mcp.server.tools.impl.SomeTool", "execute")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(PlatformFailures.isContextRestartArtifact(ours));
        assertFalse(PlatformFailures.isStacklessNpe(ours));
        NullPointerException meaningful = new NullPointerException("own message"); //$NON-NLS-1$
        meaningful.initCause(xtextDelegateNpe());
        assertFalse(PlatformFailures.isContextRestartArtifact(meaningful));
    }

    /** What the submitting thread catches when a fork-join worker throws {@code failure}. */
    private static NullPointerException rethrownByForkJoin(NullPointerException failure)
    {
        var pool = new java.util.concurrent.ForkJoinPool(1);
        try
        {
            pool.invoke(new java.util.concurrent.RecursiveAction()
            {
                private static final long serialVersionUID = 1L;

                @Override
                protected void compute()
                {
                    throw failure;
                }
            });
        }
        catch (NullPointerException e)
        {
            return e;
        }
        finally
        {
            pool.shutdown();
        }
        throw new AssertionError("the worker's failure must reach the caller"); //$NON-NLS-1$
    }

    @Test
    public void testWrapperWithOwnMessageStopsRecognition()
    {
        NullPointerException npe = xtextDelegateNpe();
        assertFalse(PlatformFailures.isContextRestartArtifact(new RuntimeException("wrapper", npe)));
        assertFalse(PlatformFailures.isContextRestartArtifact(
            new RuntimeException("outer", new RuntimeException(npe))));
        assertFalse(PlatformFailures.isContextRestartArtifact(
            new IllegalStateException("meaningful", new RuntimeException(npe))));
    }

    @Test
    public void testSwtSyncExecWrapperIsTransparent()
    {
        NullPointerException npe = xtextDelegateNpe();
        // Display.syncExec rethrows the runnable's failure exactly this way in a windowed host.
        assertTrue(PlatformFailures.isContextRestartArtifact(
            swtError(org.eclipse.swt.SWT.ERROR_FAILED_EXEC, npe)));
        // Any other SWT error code carries its own meaning and stops recognition.
        assertFalse(PlatformFailures.isContextRestartArtifact(
            swtError(org.eclipse.swt.SWT.ERROR_WIDGET_DISPOSED, npe)));
    }

    /** The exception SWT itself builds for an error code and a cause ({@code SWT.error}). */
    private static org.eclipse.swt.SWTException swtError(int code, Throwable cause)
    {
        try
        {
            org.eclipse.swt.SWT.error(code, cause);
        }
        catch (org.eclipse.swt.SWTException e)
        {
            return e;
        }
        throw new AssertionError("SWT.error must throw SWTException"); //$NON-NLS-1$
    }

    @Test
    public void testOtherMethodOfTheSameClassIsNot()
    {
        assertFalse(PlatformFailures.isContextRestartArtifact(
            withTopFrame(new NullPointerException(), XTEXT_FRAME_CLASS, "getExportedObjectsByType")));
        assertFalse(PlatformFailures.isContextRestartArtifact(
            withTopFrame(new NullPointerException(), XTEXT_FRAME_CLASS, "getResourceDescription")));
    }

    @Test
    public void testOuterCurrentDescriptionsClassIsNot()
    {
        assertFalse(PlatformFailures.isContextRestartArtifact(withTopFrame(new NullPointerException(),
            "org.eclipse.xtext.builder.clustering.CurrentDescriptions", "getExportedObjects")));
    }

    @Test
    public void testPlainNpeIsNotContextRestartArtifact()
    {
        NullPointerException ours = withTopFrame(new NullPointerException(),
            "com.ditrix.edt.mcp.server.tools.impl.SomeTool", "execute");
        assertFalse(PlatformFailures.isContextRestartArtifact(ours));
    }

    @Test
    public void testXtextFrameBelowTopIsNotContextRestartArtifact()
    {
        NullPointerException npe = new NullPointerException();
        npe.setStackTrace(new StackTraceElement[] {
            new StackTraceElement("com.ditrix.edt.mcp.server.tools.impl.SomeTool", "execute",
                "SomeTool.java", 1),
            new StackTraceElement(XTEXT_FRAME_CLASS, "getExportedObjects", "Frame.java", 2) });
        assertFalse(PlatformFailures.isContextRestartArtifact(npe));
    }

    @Test
    public void testNonNpeWithXtextTopFrameIsNot()
    {
        IllegalStateException other = withTopFrame(new IllegalStateException("boom"),
            XTEXT_FRAME_CLASS, "getExportedObjects");
        assertFalse(PlatformFailures.isContextRestartArtifact(other));
    }

    @Test
    public void testWrongPackageCurrentDescriptionsFrameIsNot()
    {
        // The class name is "org.eclipse.xtext.builder.clustering.CurrentDescriptions" in EDT
        // 2026.2.2 (org.eclipse.xtext.builder_2.41.0 jar). The package this once got wrong must
        // stay unrecognised, so a wrong name cannot pass silently. Literals on purpose: a test
        // that reads the production constant would be tautological.
        NullPointerException wrongPackage = withTopFrame(new NullPointerException(),
            "org.eclipse.xtext.resource.CurrentDescriptions$ResourceSetAware", "getExportedObjects");
        assertFalse(PlatformFailures.isContextRestartArtifact(wrongPackage));
    }

    @Test
    public void testNullIsNot()
    {
        assertFalse(PlatformFailures.isContextRestartArtifact(null));
    }

    @Test
    public void testNpeWithEmptyStackIsNot()
    {
        NullPointerException npe = new NullPointerException();
        npe.setStackTrace(new StackTraceElement[0]);
        assertFalse(PlatformFailures.isContextRestartArtifact(npe));
    }

    @Test(timeout = 10000)
    public void testCyclicCauseChainTerminates()
    {
        // initCause refuses a self-cycle, so build one by overriding getCause().
        RuntimeException cyclic = new RuntimeException()
        {
            private static final long serialVersionUID = 1L;

            @Override
            public synchronized Throwable getCause()
            {
                return this;
            }
        };
        assertFalse(PlatformFailures.isContextRestartArtifact(cyclic));
    }

    @Test
    public void lockWaitTimeoutIsFoundByTypeDirectlyOrAsACause()
    {
        com._1c.g5.v8.bm.core.BmLockWaitTimeoutException timeout =
            new com._1c.g5.v8.bm.core.BmLockWaitTimeoutException("locked");
        assertSame(timeout, PlatformFailures.lockWaitTimeout(timeout));
        assertSame(timeout, PlatformFailures.lockWaitTimeout(new IllegalStateException("wrapper with text", timeout)));
        assertNull(PlatformFailures.lockWaitTimeout(new IllegalStateException("failed to lock resource")));
        assertNull(PlatformFailures.lockWaitTimeout(null));
    }

    @Test
    public void aCancellationIsRecognisedByTypeThroughAnyWrapperAndNothingElseIs()
    {
        for (Throwable stop : new Throwable[] { new org.eclipse.core.runtime.OperationCanceledException(),
            new InterruptedException(), new java.nio.channels.ClosedByInterruptException(),
            new com._1c.g5.v8.bm.core.BmLockWaitInterruptedException("Received interruption signal") })
        {
            assertTrue(PlatformFailures.isCancellation(stop));
            assertTrue(PlatformFailures.isCancellation(new IllegalStateException("wrapper with text", stop)));
        }
        assertFalse(PlatformFailures.isCancellation(new NullPointerException("cancelled")));
        assertFalse(PlatformFailures.isCancellation(new java.net.SocketTimeoutException("interrupted")));
        assertFalse(PlatformFailures.isCancellation(new com._1c.g5.v8.bm.core.BmLockWaitTimeoutException("locked")));
        assertFalse(PlatformFailures.isCancellation(null));
    }
}
