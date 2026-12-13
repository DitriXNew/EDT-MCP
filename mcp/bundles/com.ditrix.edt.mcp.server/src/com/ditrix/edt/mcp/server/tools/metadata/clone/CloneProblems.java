/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

public final class CloneProblems
{
    private CloneProblems() { }

    /**
     * The closing run of sentence punctuation. The lookbehind lets a match start only where a run
     * begins, so a long run that does not end the text is not retried from each of its characters.
     */
    private static final java.util.regex.Pattern TRAILING_PUNCTUATION =
        java.util.regex.Pattern.compile("(?<![.!?])[.!?]+$"); //$NON-NLS-1$

    /** The text without its closing run of {@code .}, {@code !} and {@code ?}, so a sentence can follow it. */
    public static String withoutTrailingPunctuation(String text)
    {
        return TRAILING_PUNCTUATION.matcher(text).replaceFirst(""); //$NON-NLS-1$
    }

    public static String partial(String fqn, String reason)
    {
        return partial(fqn, reason, null);
    }

    /** The apply warning (with its kind warnings) stays on a partial result: the clone may already exist. */
    public static String partial(String fqn, String reason, String warning)
    {
        ToolResult result = ToolResult.error("Clone apply did not complete verification: "
            + withoutTrailingPunctuation(reason) + ". "
            + (fqn == null ? "No created FQN was established; inspect get_metadata_objects and project files. "
                : "Inspect clone '" + fqn + "' with get_metadata_details and its project files. ")
            + "External files may have been written even if BM rolled back. Nothing was cleaned up automatically. "
            + "Do not repeat confirm; use resync_to_disk or delete_metadata on the verified clone FQN to recover.")
            .put("fqn", fqn).put("mutationOutcomeUnknown", true);
        if (warning != null && !warning.isBlank())
        {
            result.put("warning", warning);
        }
        return result.toJson();
    }

    /**
     * The failure of an apply that created several objects: the result names every FQN, so a recovery can inspect
     * or delete each of them.
     *
     * @param committed {@code true} when the BM transaction committed (the objects exist, only export or the
     *     verification failed); {@code false} when the outcome is unknown (BM rolled back, files may remain)
     */
    public static ToolResult partialSet(List<String> fqns, String reason, String warning, boolean committed)
    {
        ToolResult result = ToolResult.error("Clone set apply did not complete verification: "
            + withoutTrailingPunctuation(reason) + ". "
            + (fqns.isEmpty() ? "No created FQN was established; inspect get_metadata_objects and project files. "
                : "Inspect the objects " + String.join(", ", fqns)
                    + " with get_metadata_details and the project files. ")
            + (committed
                ? "The model change is committed; use resync_to_disk to re-export, or delete_metadata on each FQN to "
                    + "remove the set. "
                : "External files may have been written even if BM rolled back. ")
            + "Nothing was cleaned up automatically. Do not repeat confirm.")
            .put("fqns", fqns);
        result.put(committed ? "mutationCommitted" : "mutationOutcomeUnknown", true);
        if (warning != null && !warning.isBlank())
        {
            result.put("warning", warning);
        }
        return result;
    }
}
