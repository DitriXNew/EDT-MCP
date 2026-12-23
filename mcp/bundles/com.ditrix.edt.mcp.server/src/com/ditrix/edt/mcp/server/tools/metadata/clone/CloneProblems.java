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

    private static final String KEY_WARNING = "warning"; //$NON-NLS-1$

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
            .put("fqn", fqn).put(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, true);
        if (warning != null && !warning.isBlank())
        {
            result.put(KEY_WARNING, warning);
        }
        return result.toJson();
    }

    /**
     * The failure of an apply whose BM transaction rolled back, after the files its copy had written were removed.
     * With nothing left behind the call changed nothing; a file that could not be removed keeps the outcome unknown.
     */
    static ToolResult rolledBack(String reason, String warning, CloneRollback.Outcome undone)
    {
        boolean clean = undone.remaining().isEmpty();
        String kept = undone.kept().isEmpty() ? ""
            : " These folders it created now hold files it did not write, so they were left as they are; do not "
                + "delete them or their content: " + String.join(", ", undone.kept()) + ".";
        ToolResult result = ToolResult.error("Clone apply failed and was rolled back: "
            + withoutTrailingPunctuation(reason) + ". The model was not changed and no object was created; the "
            + undone.removed().size() + " file(s) and folder(s) the copy had written were removed."
            + (clean ? kept + " Fix the cause, then preview again."
                : " These files of this call could not be removed or confirmed absent: "
                    + String.join(", ", undone.remaining()) + ". Delete exactly these before cloning again (a folder "
                    + "ending in '/' only when empty; for a '*.xsd' pattern only the schemas this call copied); do "
                    + "not repeat confirm." + kept))
            .put("rolledBack", true).put("removedFiles", undone.removed()).put("remainingFiles", undone.remaining())
            .put("keptFolders", undone.kept());
        // The apply warning's retry advice is for a clone that may exist; a clean rollback left none.
        if (!clean)
        {
            result.put(ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, true);
            if (warning != null && !warning.isBlank())
            {
                result.put(KEY_WARNING, warning);
            }
        }
        return result;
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
        result.put(committed ? "mutationCommitted" : ToolResult.KEY_MUTATION_OUTCOME_UNKNOWN, true);
        if (warning != null && !warning.isBlank())
        {
            result.put(KEY_WARNING, warning);
        }
        return result;
    }
}
