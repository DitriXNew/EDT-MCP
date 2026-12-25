/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePoint;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.Pagination;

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
     * {@code newName}), the counts rendered in the YAML frontmatter and the page, rows {@code from}
     * (inclusive) to {@code to} (exclusive). Carried so {@link #appendFrontmatter}
     * reads exactly the same values in the same order while staying within the parameter limit.
     */
    record PreviewSummary(String objectFqn, String newName, int totalChanges, long enabledCount, int problemCount,
        int exactMatchCount, int from, int to, String contentHash, long referenceChanges, RenameTextCounts texts,
        RenameTextPolicy textPolicy)
    {
    }

    /** Appends the YAML frontmatter, title, totals and, when rows are left out, how to read the next page. */
    static void appendFrontmatter(StringBuilder sb, PreviewSummary summary)
    {
        sb.append("---\n"); //$NON-NLS-1$
        sb.append("action: preview\n"); //$NON-NLS-1$
        sb.append("objectFqn: ").append(summary.objectFqn()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("newName: ").append(summary.newName()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("totalChanges: ").append(summary.totalChanges()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("enabledChanges: ").append(summary.enabledCount()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("referenceChanges: ").append(summary.referenceChanges()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        RenameTextCounts texts = summary.texts();
        sb.append("textChanges: ").append(texts.changed() + texts.left()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("textQualified: ").append(texts.of(RenameTextOccurrences.KIND_QUALIFIED)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("textCode: ").append(texts.of(RenameTextOccurrences.KIND_CODE)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("textWord: ").append(texts.of(RenameTextOccurrences.KIND_WORD)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("textOccurrences: ").append(summary.textPolicy().id()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("textLeftAlone: ").append(texts.left()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (summary.to() < summary.totalChanges())
        {
            sb.append("nextOffset: ").append(summary.to()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("problems: ").append(summary.problemCount()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("debugExactMatches: ").append(summary.exactMatchCount()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        // Always present: opaque rows carry a distinct no-identity signature marker and are marked
        // non-skippable, while the token keeps stable rows safe to address across preview and confirm.
        sb.append("contentHash: ").append(summary.contentHash()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("---\n\n"); //$NON-NLS-1$

        sb.append("# Refactoring Preview: Rename `").append(summary.objectFqn()) //$NON-NLS-1$
          .append("` \u2192 `").append(summary.newName()).append("`\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        sb.append("**Total change points:** ").append(summary.totalChanges()) //$NON-NLS-1$
          .append(Pagination.pageNotice(summary.from(), summary.to() - summary.from(), summary.totalChanges()))
          .append(" | **Enabled by default:** ").append(summary.enabledCount()).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        if (summary.to() < summary.totalChanges())
        {
            sb.append("_For the next page repeat this call with `offset=").append(summary.to()) //$NON-NLS-1$
              .append("`; `maxResults=0` puts as many rows on a page as fit in one answer. The pages are one plan " //$NON-NLS-1$
                  + "while `contentHash` stays the same; if it changes, start again without `offset`._\n\n"); //$NON-NLS-1$
        }
    }

    /** The room one page's rows and context blocks take, below the size where every answer is cut. */
    private static final int PAGE_CHARS = OutputSizeGuard.MAX_CONTENT_CHARS - 20_000;

    /** How many indices the text footer lists before it counts the rest. */
    private static final int FOOTER_INDICES = 500;

    /**
     * The end of the page: what the caller asked for, or earlier when the answer would be cut. Always takes a row,
     * so paging ends.
     *
     * @param reserved the characters another section of the answer takes
     */
    static int pageEnd(List<ChangePoint> allChanges, RenamePreviewPage page, int reserved)
    {
        int end = page.end(allChanges.size());
        StringBuilder rows = new StringBuilder();
        for (int i = page.start(allChanges.size()); i < end; i++)
        {
            boolean first = rows.length() == 0;
            appendChangePointRow(rows, allChanges.get(i));
            appendContextBlock(rows, allChanges.get(i));
            if (!first && rows.length() > PAGE_CHARS - reserved)
            {
                return i;
            }
        }
        return end;
    }

    /** Appends the change-points markdown table: header, the page's rows, and the overflow row. */
    static void appendChangePointsTable(StringBuilder sb, List<ChangePoint> rows, int more)
    {
        sb.append("## Change Points\n\n"); //$NON-NLS-1$
        sb.append("| # | Type | Description | Line | Col | Default | Skippable | Project | FQN | Kind | Source |\n"); //$NON-NLS-1$
        sb.append("|---|------|-------------|------|-----|---------|-----------|---------|-----|------|--------|\n"); //$NON-NLS-1$
        for (ChangePoint row : rows)
        {
            appendChangePointRow(sb, row);
        }
        if (more > 0)
        {
            sb.append("| ... | | | | | | | | _").append(more) //$NON-NLS-1$
              .append(" more_ | | |\n"); //$NON-NLS-1$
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
          .append(" | ").append(cp.sourceLine != null //$NON-NLS-1$
              ? escapeMarkdownCell(MarkdownUtils.inlineCode(cp.sourceLine)) : DASH)
          .append(" |\n"); //$NON-NLS-1$
    }

    /**
     * Appends the code-context section (one block per change point of the page that carries a snippet),
     * but only when at least one of them actually has a code context.
     */
    static void appendCodeContext(StringBuilder sb, List<ChangePoint> rows)
    {
        if (rows.stream().allMatch(row -> row.codeContext == null))
        {
            return;
        }
        sb.append("## Code Context\n\n"); //$NON-NLS-1$
        for (ChangePoint row : rows)
        {
            appendContextBlock(sb, row);
        }
    }

    private static void appendContextBlock(StringBuilder sb, ChangePoint cp)
    {
        if (cp.codeContext == null)
        {
            return;
        }
        sb.append("### #").append(cp.index); //$NON-NLS-1$
        if (cp.methodName != null)
            sb.append(" \u2014 `").append(escapeMarkdownCell(cp.methodName)).append("`"); //$NON-NLS-1$ //$NON-NLS-2$
        if (cp.fqn != null && cp.lineNumber > 0)
            sb.append(" \u00b7 ").append(escapeMarkdownCell(BmObjectAddress.metadataAddressOf(cp.fqn))) //$NON-NLS-1$
              .append(":").append(cp.lineNumber); //$NON-NLS-1$
        sb.append("\n\nKind: ").append(escapeMarkdownCell(cp.kind)).append("\n\n```bsl\n").append(cp.codeContext).append("```\n\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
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

    /** Names the text matches of the whole plan, not of the page, and how to change which of them are replaced. */
    static void appendTextFooter(StringBuilder sb, RenameTextPolicy policy, List<ChangePoint> allChanges)
    {
        Set<Integer> matches = new TreeSet<>();
        Set<Integer> left = new TreeSet<>();
        for (ChangePoint row : allChanges)
        {
            if (RenameTextOccurrences.isText(row.kind))
            {
                (policy == RenameTextPolicy.QUALIFIED && policy.skips(row.kind) ? left : matches).add(row.index);
            }
        }
        if (!matches.isEmpty())
        {
            sb.append("> Text occurrences (whole-word matches of the old name that EDT's text search kept, " //$NON-NLS-1$
                + "such as query text and comments) are change points ") //$NON-NLS-1$
                .append(indices(matches))
                .append(policy == RenameTextPolicy.EXCLUDE
                    ? "; textOccurrences=exclude has already switched them off, and a confirm with " //$NON-NLS-1$
                        + "the same textOccurrences leaves them untouched.\n" //$NON-NLS-1$
                    : "; pass them in disableIndices with this preview's contentHash to leave them untouched.\n"); //$NON-NLS-1$
        }
        if (!left.isEmpty())
        {
            sb.append("> Left alone: ").append(left.size()) //$NON-NLS-1$
                .append(" text match(es) where the old name is an ordinary word of a comment or an NStr text, " //$NON-NLS-1$
                    + "change points ") //$NON-NLS-1$
                .append(indices(left))
                .append("; textOccurrences=include on both calls replaces them too.\n"); //$NON-NLS-1$
        }
    }

    private static String indices(Set<Integer> indices)
    {
        return Pagination.boundedListing(indices.stream().map(index -> "#" + index).toList(), FOOTER_INDICES); //$NON-NLS-1$
    }

    /** Escapes pipe characters in markdown table cells. */
    private static String escapeMarkdownCell(String s)
    {
        return MarkdownUtils.escapeForTable(s); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
