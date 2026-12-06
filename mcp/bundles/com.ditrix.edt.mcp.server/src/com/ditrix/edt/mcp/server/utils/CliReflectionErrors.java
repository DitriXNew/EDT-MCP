/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.lang.reflect.InvocationTargetException;
import java.util.Set;

import com.ditrix.edt.mcp.server.Activator;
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
     * The LanguageTool methods ({@code class#method}) whose message-only
     * {@code TranslationCliApiException} is a refusal by LanguageTool's own check of the project
     * and languages (LanguageTool 1.11: "is not translatable", "None of specified languages
     * found", "No projects to process found"), each raised before the method changes anything.
     * Pinned per method, not per package: the public
     * {@code GenerateTranslationStringsApi#generateTranslationStrings} raises the same
     * message-only exception for two genuine failures (the derived-data wait failing, an
     * interrupt), and {@code SynchronizeProjectApi#collectChangesAndTranslate} raises "should be
     * translatable" inside the loop over translated projects, after earlier ones were already
     * synchronized; so a refusal is recognised only by the method that built it.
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
     *       LanguageTool refusal (see {@link #isLanguageToolRefusal}) is logged as the
     *       refusal it is - INFO without a stack, through {@link Refusals}; any other
     *       cause is logged at ERROR with its throwable, as before.</li>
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
                Activator.logError(actionLabel + " failed", cause); //$NON-NLS-1$
            }
            return ToolResult.error(actionLabel + " failed: " + description).toJson(); //$NON-NLS-1$
        }
        if (e instanceof NoSuchMethodException || e instanceof IllegalAccessException)
        {
            Activator.logError(apiLabel + " API mismatch", e); //$NON-NLS-1$
            return ToolResult.error(apiLabel + " API mismatch: " + e.getMessage()).toJson(); //$NON-NLS-1$
        }
        Activator.logError("Unexpected error: " + actionLabel, e); //$NON-NLS-1$
        return ToolResult.error(PlatformFailures.describe(e)).toJson();
    }

    /**
     * Whether {@code t} is LanguageTool refusing the request by its own check ("Project ... is not
     * translatable", "None of specified languages found in the project"), as opposed to a failure.
     * LanguageTool raises both as {@code TranslationCliApiException}, so the class alone does not
     * tell them apart. The recognised signature, in the manner of
     * {@link PlatformFailures#isContextRestartArtifact}: the class by name (the server has no
     * build-time dependency on LanguageTool), no cause (a relayed {@code CoreException} travels as
     * the cause), and a top frame - the method that built the exception - among
     * {@link #LANGUAGE_TOOL_REFUSAL_SITES}. Anything else stays a failure; if a LanguageTool
     * release moves its checks, its refusals go back to ERROR - noisy, and visible in the log
     * ratchet of an e2e run with LanguageTool installed. The opposite drift, a message-only failure raised inside one of these methods, would
     * be logged at INFO; its text still reaches the caller and the {@code Failed tools/call} WARNING.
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
