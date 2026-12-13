/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils.compare;

import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Distinguishes a missing session from an unreadable comparison tree. */
public final class ComparisonReadFailures
{
    private ComparisonReadFailures()
    {
    }

    /**
     * A comparison was registered here but EDT no longer holds it — it was cancelled elsewhere, or
     * EDT restarted its session.
     *
     * @param comparisonId the id the caller quoted
     * @return the refusal
     */
    public static ToolResult sessionGone(String comparisonId)
    {
        return ToolResult.error("Comparison '" + comparisonId //$NON-NLS-1$
            + "' is no longer held by EDT - it was ended outside this server, so its comparison " //$NON-NLS-1$
            + "tree can no longer be read. Start a new comparison with compare_configurations."); //$NON-NLS-1$
    }

    /**
     * The comparison is still registered here, but EDT's comparison service could not be asked for
     * its tree right now.
     * <p>
     * A DIFFERENT situation from {@link #sessionGone(String)} and the difference is the whole
     * reason this exists. "EDT no longer knows this handle" is an answer EDT gave, and it entitles
     * a caller to say the comparison was ended outside this server; "the service could not be
     * asked" is a fact about this server's reach at one instant, and saying the first when the
     * second happened tells the caller their comparison is destroyed when it is merely unreadable
     * for a moment. The two used to be folded together by an {@code orElse(null)} on the view.
     * <p>
     * So the remedy differs too: this one is RETRYABLE and the comparison keeps its slot, its
     * session and its node ids.
     *
     * @param comparisonId the id the caller quoted
     * @return the refusal
     */
    public static ToolResult readUnavailable(String comparisonId)
    {
        return ToolResult.error("EDT's configuration-comparison service could not be asked for " //$NON-NLS-1$
            + "comparison '" + comparisonId + "' just now, so its tree was not read. The " //$NON-NLS-1$ //$NON-NLS-2$
            + "comparison is still registered and still holds EDT's single comparison slot - " //$NON-NLS-1$
            + "nothing was ended and its nodeIds still resolve. Wait until EDT has finished " //$NON-NLS-1$
            + "starting and read it again with get_comparison_node; release it with " //$NON-NLS-1$
            + "compare_configurations releaseComparisonId='" + comparisonId //$NON-NLS-1$
            + "' when you no longer want it."); //$NON-NLS-1$
    }

    /**
     * Which refusal a comparison-tree read has earned, or {@code null} when the platform's answer
     * carries a readable tree.
     *
     * <h2>Three answers, not two, decided ONCE</h2>
     * "could not ask", "asked and got nothing" and "asked and got something" send the caller to
     * three different places, and only the third is a tree. Both tools that read a tree faced the
     * same fork and one of them still collapsed it with {@code orElse(null)} - so the decision
     * lives here, with the sentences it selects between, rather than being made twice.
     * <p>
     * Generic in what the platform answered with, because the payload is not what it decides on.
     *
     * @param <T> what the platform answers with
     * @param answer what the facade said when asked for the view
     * @param comparisonId the comparison the caller quoted
     * @return the refusal, or {@code null} when {@code answer} carries a usable value
     */
    public static <T> ToolResult unreadableTree(PlatformAnswer<T> answer, String comparisonId)
    {
        if (answer == null || answer.isUnavailable())
        {
            // Retryable, and the comparison is untouched: nothing about it was established.
            return readUnavailable(comparisonId);
        }
        if (answer.orElse(null) == null)
        {
            // EDT ANSWERED, and its answer was that it no longer knows the handle.
            return sessionGone(comparisonId);
        }
        return null;
    }
}
