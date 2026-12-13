/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.InvocationTargetException;
import java.util.Set;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.MutationMarkers;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * Maps a failure from a reflection-wrapped EDT/LanguageTool CLI-API call to an
 * actionable {@code ToolResult} error JSON, shared by the tools that invoke a CLI
 * API by reflection ({@code export_configuration_to_xml},
 * {@code import_configuration_from_xml}, {@code translate_configuration},
 * {@code get_translation_project_info}, {@code generate_translation_strings}).
 *
 * <p>The three failure shapes those tools all distinguish are collapsed here so
 * each tool keeps a single {@code catch (Exception e)} around its reflective call.
 */
public final class CliReflectionErrors
{
    /** The exception LanguageTool's CLI API raises, both for its own refusals and for failures. */
    private static final String LANGUAGE_TOOL_EXCEPTION = "com.e1c.langtool.v8.dt.cli.api.TranslationCliApiException"; //$NON-NLS-1$

    /**
     * LanguageTool methods whose cause-free {@code TranslationCliApiException} is a pre-write refusal
     * (verified against 1.11 bytecode); anything else stays ERROR.
     */
    private static final Set<String> LANGUAGE_TOOL_REFUSAL_SITES = Set.of(
        "com.e1c.langtool.v8.dt.cli.api.impl.SynchronizeProjectApi#internalSynchronizeProject", //$NON-NLS-1$
        "com.e1c.langtool.v8.dt.cli.api.impl.GenerateTranslationStringsApi#internalGenerateTranslationStrings"); //$NON-NLS-1$

    private CliReflectionErrors()
    {
    }

    /**
     * Logs the failure and returns the matching error JSON, preserving the three-way
     * routing the tools used to do inline:
     * <ul>
     *   <li>{@link InvocationTargetException} — the API itself threw; unwrap the real
     *       cause and report {@code "<actionLabel> failed: <cause description>"}. A
     *       LanguageTool refusal ({@link #isLanguageToolRefusal}) is logged at INFO without
     *       a stack; any other cause at ERROR with its throwable.</li>
     *   <li>{@link NoSuchMethodException} / {@link IllegalAccessException} — the CLI API
     *       shape differs from what the reflection expects; report
     *       {@code "<apiLabel> API mismatch: <message>"}.</li>
     *   <li>anything else — unexpected; report the most informative platform-failure
     *       description available.</li>
     * </ul>
     *
     * @param e the exception caught around the reflective CLI-API call
     * @param actionLabel human action name used in the "failed" message, e.g.
     *        {@code "Export"} / {@code "Translate configuration"}
     * @param apiLabel the CLI API family used in the "API mismatch" message, e.g.
     *        {@code "CLI"} / {@code "LanguageTool"}
     * @return the error JSON the tool should return from {@code execute}
     */
    public static String toErrorJson(Exception e, String actionLabel, String apiLabel)
    {
        return ToolResult.error(toErrorMessage(e, actionLabel, apiLabel)).toJson();
    }

    /**
     * Logs the failure like {@link #toErrorJson} and returns its message alone, for a caller that
     * publishes the failure by another route (a background job's marked failure).
     *
     * @param e the exception caught around the reflective CLI-API call
     * @param actionLabel human action name used in the "failed" message
     * @param apiLabel the CLI API family used in the "API mismatch" message
     * @return the error message
     */
    public static String toErrorMessage(Exception e, String actionLabel, String apiLabel)
    {
        if (e instanceof InvocationTargetException)
        {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            String description = PlatformFailures.describe(cause);
            if (isLanguageToolRefusal(cause))
            {
                Refusals.log(actionLabel + " failed", Refusals.state(description)); //$NON-NLS-1$
            }
            else
            {
                Log.error(actionLabel + " failed", cause); //$NON-NLS-1$
            }
            return actionLabel + " failed: " + description; //$NON-NLS-1$
        }
        if (e instanceof NoSuchMethodException || e instanceof IllegalAccessException)
        {
            Log.error(apiLabel + " API mismatch", e); //$NON-NLS-1$
            return apiLabel + " API mismatch: " + e.getMessage(); //$NON-NLS-1$
        }
        Log.error("Unexpected error: " + actionLabel, e); //$NON-NLS-1$
        return PlatformFailures.describe(e);
    }

    /**
     * The error of a reflective LanguageTool call, marked with its mutation outcome: after mutation once the call
     * returned; unknown once it was entered, except for a LanguageTool refusal, which is raised before any write.
     * That exemption rests on the refusal sites verified against LanguageTool 1.11 bytecode
     * ({@link #LANGUAGE_TOOL_REFUSAL_SITES}); another version needs the same check.
     *
     * @param error the error JSON from {@link #toErrorJson}
     * @param e the exception caught around the call
     * @param entered whether the call was entered
     * @param returned whether the call returned
     * @return the error JSON with its outcome mark
     */
    public static String withLanguageToolOutcome(String error, Exception e, boolean entered, boolean returned)
    {
        if (returned)
        {
            return MutationMarkers.markErrorAfterMutation(error);
        }
        if (!entered || (e instanceof InvocationTargetException && isLanguageToolRefusal(e.getCause())))
        {
            return error;
        }
        return MutationMarkers.markErrorWithUnknownMutationOutcome(error);
    }

    /**
     * Whether {@code t} is a LanguageTool refusal: a {@code TranslationCliApiException} (by name) with
     * no cause, built in one of {@link #LANGUAGE_TOOL_REFUSAL_SITES}.
     *
     * @param t the unwrapped target of the reflective call, may be {@code null}
     * @return whether it is a LanguageTool refusal
     */
    static boolean isLanguageToolRefusal(Throwable t)
    {
        if (t == null || t.getCause() != null || !LANGUAGE_TOOL_EXCEPTION.equals(t.getClass().getName()))
        {
            return false;
        }
        StackTraceElement[] trace = t.getStackTrace();
        return trace != null && trace.length > 0
            && LANGUAGE_TOOL_REFUSAL_SITES.contains(trace[0].getClassName() + '#' + trace[0].getMethodName());
    }
}
