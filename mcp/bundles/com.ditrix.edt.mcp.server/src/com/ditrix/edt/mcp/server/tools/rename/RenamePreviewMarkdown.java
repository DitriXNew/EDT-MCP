/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.List;

import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePoint;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;

/** Formats the preview summary, change table, BSL context and confirmation instructions. */
final class RenamePreviewMarkdown
{
    private RenamePreviewMarkdown()
    {
    }

    /** Em dash placeholder rendered in markdown table cells with no value. */
    private static final String DASH = "\u2014"; //$NON-NLS-1$

    /**
     * Immutable bundle of the preview header totals: the rename identity ({@code objectFqn} /
     * {@code newName}) and the four counts rendered in the YAML frontmatter (total / enabled change
     * points, problems, debug exact matches) plus {@code shown}. Carried so {@link #appendFrontmatter}
     * reads exactly the same values in the same order while staying within the parameter limit.
     */
    static final class PreviewSummary
    {
        final String objectFqn;
        final String newName;
        final int totalChanges;
        final long enabledCount;
        final int problemCount;
        final int exactMatchCount;
        final int shown;
        final String contentHash;
        final long referenceChanges;
        final long textChanges;

        PreviewSummary(String objectFqn, String newName, int totalChanges, long enabledCount,
            int problemCount, int exactMatchCount, int shown, String contentHash,
            long referenceChanges, long textChanges)
        {
            this.objectFqn = objectFqn;
            this.newName = newName;
            this.totalChanges = totalChanges;
            this.enabledCount = enabledCount;
            this.problemCount = problemCount;
            this.exactMatchCount = exactMatchCount;
            this.shown = shown;
            this.contentHash = contentHash;
            this.referenceChanges = referenceChanges;
            this.textChanges = textChanges;
        }
    }

    /** Appends the YAML frontmatter, title, totals and (when truncated) the "showing N of M" note. */
    static void appendFrontmatter(StringBuilder sb, PreviewSummary summary)
    {
        sb.append("---\n"); //$NON-NLS-1$
        sb.append("action: preview\n"); //$NON-NLS-1$
        sb.append("objectFqn: ").append(summary.objectFqn).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("newName: ").append(summary.newName).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("totalChanges: ").append(summary.totalChanges).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("enabledChanges: ").append(summary.enabledCount).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("referenceChanges: ").append(summary.referenceChanges).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("textChanges: ").append(summary.textChanges).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("problems: ").append(summary.problemCount).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("debugExactMatches: ").append(summary.exactMatchCount).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        // Always present: opaque rows carry a distinct no-identity signature marker and are marked
        // non-skippable, while the token keeps stable rows safe to address across preview and confirm.
        sb.append("contentHash: ").append(summary.contentHash).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("---\n\n"); //$NON-NLS-1$

        sb.append("# Refactoring Preview: Rename `").append(summary.objectFqn) //$NON-NLS-1$
          .append("` \u2192 `").append(summary.newName).append("`\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        sb.append("**Total change points:** ").append(summary.totalChanges) //$NON-NLS-1$
          .append(" | **Enabled by default:** ").append(summary.enabledCount).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        if (summary.totalChanges > summary.shown)
        {
            sb.append("_Showing ").append(summary.shown).append(" of ").append(summary.totalChanges) //$NON-NLS-1$ //$NON-NLS-2$
              .append(" changes. Pass `maxResults=").append(summary.totalChanges) //$NON-NLS-1$
              .append("` to see all._\n\n"); //$NON-NLS-1$
        }
    }

    /** Appends the change-points markdown table (header, the first {@code shown} rows, and the overflow row). */
    static void appendChangePointsTable(StringBuilder sb, List<ChangePoint> allChanges, int shown)
    {
        sb.append("## Change Points\n\n"); //$NON-NLS-1$
        sb.append("| # | Type | Description | Line | Col | Default | Skippable | Project | FQN | Kind |\n"); //$NON-NLS-1$
        sb.append("|---|------|-------------|------|-----|---------|-----------|---------|-----|------|\n"); //$NON-NLS-1$
        for (int i = 0; i < shown; i++)
        {
            appendChangePointRow(sb, allChanges.get(i));
        }
        if (allChanges.size() > shown)
        {
                        sb.append("| ... | | | | | | | | _").append(allChanges.size() - shown) //$NON-NLS-1$
              .append(" more_ | |\n"); //$NON-NLS-1$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    /** Appends one markdown table row for a single change point, rendering empty cells as an em dash. */
    private static void appendChangePointRow(StringBuilder sb, ChangePoint cp)
    {
        String enabledMark = cp.enabled ? "\u2705" : "\u274c"; //$NON-NLS-1$ //$NON-NLS-2$
        String optionalMark = cp.optional && RenameSignature.hasStableIdentity(cp) ? "yes" : "no"; //$NON-NLS-1$ //$NON-NLS-2$
        String fqnCell = cp.fqn != null ? escapeMarkdownCell(BmObjectAddress.metadataAddressOf(cp.fqn)) : DASH;
        String projectCell = cp.project != null ? escapeMarkdownCell(cp.project) : DASH;
        String line = cp.lineNumber > 0 ? String.valueOf(cp.lineNumber) : DASH;
                    String column = cp.columnNumber > 0 ? String.valueOf(cp.columnNumber) : DASH;
        String description = cp.description != null ? escapeMarkdownCell(cp.description) : DASH;
        sb.append("| ").append(cp.index) //$NON-NLS-1$
          .append(" | ").append(cp.type) //$NON-NLS-1$
          .append(" | ").append(description) //$NON-NLS-1$
          .append(" | ").append(line) //$NON-NLS-1$
                        .append(" | ").append(column) //$NON-NLS-1$
          .append(" | ").append(enabledMark) //$NON-NLS-1$
          .append(" | ").append(optionalMark) //$NON-NLS-1$
          .append(" | ").append(projectCell) //$NON-NLS-1$
          .append(" | ").append(fqnCell) //$NON-NLS-1$
          .append(" | ").append(escapeMarkdownCell(cp.kind)) //$NON-NLS-1$
          .append(" |\n"); //$NON-NLS-1$
    }

    /**
     * Appends the code-context section (one block per shown change point that carries a snippet),
     * but only when at least one of the shown change points actually has a code context.
     */
    static void appendCodeContext(StringBuilder sb, List<ChangePoint> allChanges, int shown)
    {
        boolean hasContext = false;
        for (int i = 0; i < shown; i++)
        {
            if (allChanges.get(i).codeContext != null)
            {
                hasContext = true;
                break;
            }
        }
        if (!hasContext)
        {
            return;
        }
        sb.append("## Code Context\n\n"); //$NON-NLS-1$
        for (int i = 0; i < shown; i++)
        {
            ChangePoint cp = allChanges.get(i);
            if (cp.codeContext == null)
                continue;
            sb.append("### #").append(cp.index); //$NON-NLS-1$
            if (cp.methodName != null)
                sb.append(" \u2014 `").append(escapeMarkdownCell(cp.methodName)).append("`"); //$NON-NLS-1$ //$NON-NLS-2$
            if (cp.fqn != null && cp.lineNumber > 0)
                sb.append(" \u00b7 ").append(escapeMarkdownCell(BmObjectAddress.metadataAddressOf(cp.fqn))) //$NON-NLS-1$
                  .append(":").append(cp.lineNumber); //$NON-NLS-1$
            sb.append("\n\nKind: ").append(escapeMarkdownCell(cp.kind)).append("\n\n```bsl\n").append(cp.codeContext).append("```\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /** Appends the problems section (one bullet per problem) when any problems were collected. */
    static void appendProblemsSection(StringBuilder sb, List<String> allProblems)
    {
        if (allProblems.isEmpty())
        {
            return;
        }
        sb.append("## Problems\n\n"); //$NON-NLS-1$
        for (String p : allProblems)
        {
            sb.append("- ").append(p).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    /** Appends the trailing usage hint and, when needed, explains unverifiable table rows. */
    static void appendFooter(StringBuilder sb, boolean hasUnverifiableRows)
    {
        sb.append("> To execute, call with `confirm=true`.\n"); //$NON-NLS-1$
        sb.append("> Use `disableIndices='1,2,3'` to skip change points by their `#` index " //$NON-NLS-1$
            + "and pass this preview's `contentHash` as `expectedHash` " //$NON-NLS-1$
            + "(optional only; one index may span several context rows - skipping it skips them all).\n"); //$NON-NLS-1$
        if (hasUnverifiableRows)
        {
            sb.append("> Rows whose change point cannot be proven to be the same one at confirm " //$NON-NLS-1$
                + "time show `Skippable: no`; do not include their `#` indices in `disableIndices`.\n"); //$NON-NLS-1$
        }
    }

    /** Escapes pipe characters in markdown table cells. */
    private static String escapeMarkdownCell(String s)
    {
        return MarkdownUtils.escapeForTable(s); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
