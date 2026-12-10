/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.Status;
import org.junit.After;
import org.junit.Test;

import com.ditrix.edt.mcp.server.PluginLog;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.e1c.langtool.v8.dt.cli.api.TranslationCliApiException;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

/**
 * Tests {@link CliReflectionErrors#toErrorJson} — the shared error mapper used by the
 * reflection-wrapped CLI/LanguageTool tools. Verifies the three dispatch branches
 * produce actionable messages and preserve the API-mismatch contract, so the shared
 * helper cannot silently drift the wire-visible error text.
 */
public class CliReflectionErrorsTest
{
    private static String error(String json)
    {
        JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
        assertFalse("error result must not report success", obj.get("success").getAsBoolean()); //$NON-NLS-1$ //$NON-NLS-2$
        return obj.get("error").getAsString(); //$NON-NLS-1$
    }

    /** InvocationTargetException → "<actionLabel> failed: <cause description>". */
    @Test
    public void invocationTargetUnwrapsCauseUnderActionLabel()
    {
        Exception e = new InvocationTargetException(new IllegalStateException("boom")); //$NON-NLS-1$
        assertEquals("Export failed: boom", //$NON-NLS-1$
            error(CliReflectionErrors.toErrorJson(e, "Export", "CLI"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** InvocationTargetException with no cause falls back to the exception itself (no NPE). */
    @Test
    public void invocationTargetWithoutCauseDoesNotCrash()
    {
        String msg = error(CliReflectionErrors.toErrorJson(
            new InvocationTargetException(null), "Translate configuration", "LanguageTool")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Translate configuration failed: InvocationTargetException " //$NON-NLS-1$
            + "(the platform reported no message)", msg); //$NON-NLS-1$
    }

    /** A textless target failure is described instead of rendering a literal null message. */
    @Test
    public void invocationTargetWithTextlessCauseNamesTheCause()
    {
        Exception e = new InvocationTargetException(new IllegalStateException());
        String msg = error(
            CliReflectionErrors.toErrorJson(e, "Export", "CLI")); //$NON-NLS-1$ //$NON-NLS-2$

        assertFalse("the unwrapped target must not render a null message", //$NON-NLS-1$
            msg.contains("null")); //$NON-NLS-1$
        assertEquals("Export failed: IllegalStateException " //$NON-NLS-1$
            + "(the platform reported no message)", msg); //$NON-NLS-1$
    }

    /** NoSuchMethodException → "<apiLabel> API mismatch: <message>" (CLI shape differs). */
    @Test
    public void noSuchMethodIsAnApiMismatchUnderApiLabel()
    {
        assertEquals("CLI API mismatch: exportToFiles", //$NON-NLS-1$
            error(CliReflectionErrors.toErrorJson(
                new NoSuchMethodException("exportToFiles"), "Export", "CLI"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** IllegalAccessException also routes to the API-mismatch branch. */
    @Test
    public void illegalAccessIsAnApiMismatchUnderApiLabel()
    {
        assertEquals("LanguageTool API mismatch: denied", //$NON-NLS-1$
            error(CliReflectionErrors.toErrorJson(
                new IllegalAccessException("denied"), "Generate translation strings", "LanguageTool"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /** An ordinary unexpected exception keeps its nonblank message, unprefixed. */
    @Test
    public void unexpectedExceptionReturnsRawMessage()
    {
        assertEquals("weird", //$NON-NLS-1$
            error(CliReflectionErrors.toErrorJson(new RuntimeException("weird"), "Import", "CLI"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    // ========== a LanguageTool refusal is logged as a refusal, a LanguageTool failure stays loud ==========

    private static final String NOT_TRANSLATABLE = "Project \"TestConfiguration\" is not translatable."; //$NON-NLS-1$

    private static final String SYNCHRONIZE_API = "com.e1c.langtool.v8.dt.cli.api.impl.SynchronizeProjectApi"; //$NON-NLS-1$

    private static final String GENERATE_API = "com.e1c.langtool.v8.dt.cli.api.impl.GenerateTranslationStringsApi"; //$NON-NLS-1$

    @After
    public void restoreTheProductionSink()
    {
        Refusals.setSink(null);
    }

    /** As LanguageTool raises it: built in {@code className#methodName}. */
    private static <T extends Throwable> T raisedIn(String className, String methodName, T t)
    {
        t.setStackTrace(new StackTraceElement[] {
            new StackTraceElement(className, methodName, null, 114),
            new StackTraceElement(className, "synchronizeProject", null, 79) }); //$NON-NLS-1$
        return t;
    }

    /** As LanguageTool's own project check raises it (LanguageTool 1.11). */
    private static <T extends Throwable> T raisedByLanguageToolCheck(T t)
    {
        return raisedIn(SYNCHRONIZE_API, "internalSynchronizeProject", t); //$NON-NLS-1$
    }

    /**
     * Every entry the call logs: a refusal goes through the {@link Refusals} sink, a failure
     * through {@code Activator.logError} to the platform log.
     */
    private static List<IStatus> logOf(Exception e, String actionLabel)
    {
        List<IStatus> seen = new ArrayList<>();
        Refusals.setSink(seen::add);
        try (PluginLog log = PluginLog.of(s -> s.getMessage().startsWith(actionLabel + " failed"))) //$NON-NLS-1$
        {
            CliReflectionErrors.toErrorJson(e, actionLabel, "LanguageTool"); //$NON-NLS-1$
            seen.addAll(log.records());
        }
        assertEquals("one log entry per failed call: " + seen, 1, seen.size()); //$NON-NLS-1$
        return seen;
    }

    private static void assertLoggedAsError(Throwable failure, String actionLabel)
    {
        IStatus status = logOf(new InvocationTargetException(failure), actionLabel).get(0);
        assertEquals("a failure must stay loud: " + status, IStatus.ERROR, status.getSeverity()); //$NON-NLS-1$
        assertSame("...with its throwable", failure, status.getException()); //$NON-NLS-1$
    }

    /** LanguageTool's own check refusing the project: INFO without a stack, the caller's text unchanged. */
    @Test
    public void languageToolRefusalIsLoggedAsInfoWithoutAStack()
    {
        Exception e = new InvocationTargetException(raisedByLanguageToolCheck(new TranslationCliApiException(NOT_TRANSLATABLE)));

        IStatus status = logOf(e, "Translate configuration").get(0); //$NON-NLS-1$

        assertEquals("an expected LanguageTool refusal must not reach the log as an error", //$NON-NLS-1$
            IStatus.INFO, status.getSeverity());
        assertNull("...and carries no stack", status.getException()); //$NON-NLS-1$
        assertEquals("Translate configuration failed: " + NOT_TRANSLATABLE, status.getMessage()); //$NON-NLS-1$
        assertEquals("Translate configuration failed: " + NOT_TRANSLATABLE, //$NON-NLS-1$
            error(CliReflectionErrors.toErrorJson(e, "Translate configuration", "LanguageTool"))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** The generate tool's refusal is raised in its own check method and is a refusal too. */
    @Test
    public void languageToolRefusalOfGenerateIsLoggedAsInfo()
    {
        String none = "None of specified languages found in the project: TestConfiguration"; //$NON-NLS-1$
        Exception e = new InvocationTargetException(
            raisedIn(GENERATE_API, "internalGenerateTranslationStrings", new TranslationCliApiException(none))); //$NON-NLS-1$

        IStatus status = logOf(e, "Generate translation strings").get(0); //$NON-NLS-1$

        assertEquals(IStatus.INFO, status.getSeverity());
        assertEquals("Generate translation strings failed: " + none, status.getMessage()); //$NON-NLS-1$
    }

    /**
     * "Translated project should be translatable" is raised inside the loop over translated
     * projects, after earlier ones were synchronized: a failure part-way through, not a refusal.
     */
    @Test
    public void languageToolCheckInsideTheTranslationLoopStaysAnError()
    {
        assertLoggedAsError(raisedIn(SYNCHRONIZE_API, "collectChangesAndTranslate", //$NON-NLS-1$
            new TranslationCliApiException("Translated project should be translatable")), //$NON-NLS-1$
            "Translate configuration"); //$NON-NLS-1$
    }

    /**
     * LanguageTool also raises a message-only exception for genuine failures - the derived-data
     * wait failing or an interrupt in the public {@code generateTranslationStrings}: no cause, a
     * LanguageTool frame, and still a failure.
     */
    @Test
    public void languageToolFailureWithoutACauseOutsideItsChecksStaysAnError()
    {
        assertLoggedAsError(raisedIn(GENERATE_API, "generateTranslationStrings", //$NON-NLS-1$
            new TranslationCliApiException("Failed to process spreadsheet documents import task")), //$NON-NLS-1$
            "Generate translation strings"); //$NON-NLS-1$
    }

    /** Only the method that built the exception counts: a check method further down the stack does not. */
    @Test
    public void languageToolExceptionBuiltBelowACheckMethodStaysAnError()
    {
        TranslationCliApiException failure = new TranslationCliApiException("Failed to write the storage"); //$NON-NLS-1$
        failure.setStackTrace(new StackTraceElement[] {
            new StackTraceElement(SYNCHRONIZE_API, "writeStorage", null, 400), //$NON-NLS-1$
            new StackTraceElement(SYNCHRONIZE_API, "internalSynchronizeProject", null, 114) }); //$NON-NLS-1$

        assertLoggedAsError(failure, "Translate configuration"); //$NON-NLS-1$
    }

    /** Without a stack the raising method is unknown, so the exception is not recognised: ERROR. */
    @Test
    public void languageToolExceptionWithoutAStackStaysAnError()
    {
        TranslationCliApiException stackless = new TranslationCliApiException(NOT_TRANSLATABLE);
        stackless.setStackTrace(new StackTraceElement[0]);

        assertLoggedAsError(stackless, "Translate configuration"); //$NON-NLS-1$
    }

    /** The same class around a cause is a failure LanguageTool relays (it wraps CoreException so): ERROR. */
    @Test
    public void languageToolExceptionWithACauseStaysAnError()
    {
        CoreException relayed = new CoreException(new Status(IStatus.ERROR, "test", "disk full")); //$NON-NLS-1$ //$NON-NLS-2$
        assertLoggedAsError(raisedByLanguageToolCheck(new TranslationCliApiException(relayed)),
            "Generate translation strings"); //$NON-NLS-1$
    }

    /** The class name alone is not the signature: raised outside LanguageTool, it is a failure. */
    @Test
    public void languageToolExceptionRaisedElsewhereStaysAnError()
    {
        assertLoggedAsError(new TranslationCliApiException(NOT_TRANSLATABLE), "Translate configuration"); //$NON-NLS-1$
    }

    /** Another exception from a LanguageTool check method is not a refusal either. */
    @Test
    public void otherExceptionFromLanguageToolStaysAnError()
    {
        assertLoggedAsError(raisedByLanguageToolCheck(new IllegalStateException(NOT_TRANSLATABLE)),
            "Translate configuration"); //$NON-NLS-1$
    }

    /**
     * Only the LanguageTool refusal changed its log level: every other failure of the shared helper
     * (export and import included) is logged as before, an ERROR with its throwable - even the EDT
     * context-restart NPE that {@link Refusals#statusFor} would demote to WARNING.
     */
    @Test
    public void everyOtherFailureKeepsItsPreviousErrorLogging()
    {
        NullPointerException restart = new NullPointerException();
        restart.setStackTrace(new StackTraceElement[] {
            new StackTraceElement("org.eclipse.xtext.builder.clustering.CurrentDescriptions$ResourceSetAware", //$NON-NLS-1$
                "getExportedObjects", "CurrentDescriptions.java", 1) }); //$NON-NLS-1$ //$NON-NLS-2$

        assertLoggedAsError(restart, "Export"); //$NON-NLS-1$
    }

    /**
     * The outcome mark {@link CliReflectionErrors#withLanguageToolOutcome} gives the error of {@code e}: a failed
     * answer with at most one mark, set to {@code true}; "none" when both are absent.
     */
    private static String outcomeOf(Exception e, boolean entered, boolean returned)
    {
        Refusals.setSink(status -> { });
        try (PluginLog log = PluginLog.of(s -> true))
        {
            JsonObject obj = JsonParser.parseString(CliReflectionErrors.withLanguageToolOutcome(
                CliReflectionErrors.toErrorJson(e, "Translate configuration", "LanguageTool"), //$NON-NLS-1$ //$NON-NLS-2$
                e, entered, returned)).getAsJsonObject();
            assertEquals(obj.toString(), new JsonPrimitive(false), obj.get(ToolResult.KEY_SUCCESS));
            boolean unknown = obj.has(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN);
            boolean committed = obj.has(ToolResult.KEY_MUTATION_COMMITTED);
            assertFalse("both marks: " + obj, unknown && committed); //$NON-NLS-1$
            if (!unknown && !committed)
            {
                return "none"; //$NON-NLS-1$
            }
            String mark = unknown ? ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN : ToolResult.KEY_MUTATION_COMMITTED;
            assertEquals(obj.toString(), new JsonPrimitive(true), obj.get(mark));
            return unknown ? "unknown" : "committed"; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** #1147: a pre-write refusal of LanguageTool carries no mutation mark; any other failure in the call does. */
    @Test
    public void onlyALanguageToolRefusalLeavesTheEnteredCallUnmarked()
    {
        assertEquals("none", outcomeOf(new InvocationTargetException(raisedByLanguageToolCheck( //$NON-NLS-1$
            new TranslationCliApiException(NOT_TRANSLATABLE))), true, false));
        assertEquals("none", outcomeOf(new InvocationTargetException(raisedIn(GENERATE_API, //$NON-NLS-1$
            "internalGenerateTranslationStrings", new TranslationCliApiException("None of specified languages " //$NON-NLS-1$ //$NON-NLS-2$
                + "found in the project: TestConfiguration"))), true, false)); //$NON-NLS-1$

        TranslationCliApiException withCause = new TranslationCliApiException("Failed to write the storage"); //$NON-NLS-1$
        withCause.initCause(new IllegalStateException("disk")); //$NON-NLS-1$
        assertEquals("unknown", outcomeOf(new InvocationTargetException(raisedByLanguageToolCheck(withCause)), //$NON-NLS-1$
            true, false));
        assertEquals("unknown", outcomeOf(new InvocationTargetException(raisedIn(SYNCHRONIZE_API, //$NON-NLS-1$
            "collectChangesAndTranslate", new TranslationCliApiException("Translated project should be translatable"))), //$NON-NLS-1$ //$NON-NLS-2$
            true, false));
        assertEquals("unknown", outcomeOf(new InvocationTargetException(raisedIn(GENERATE_API, //$NON-NLS-1$
            "generateTranslationStrings", new TranslationCliApiException("Interrupted"))), true, false)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("unknown", outcomeOf(new IllegalStateException("after the call"), true, false)); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals("committed", outcomeOf(new IllegalStateException("derived data"), true, true)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("none", outcomeOf(new NoSuchMethodException("synchronizeProject"), false, false)); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
