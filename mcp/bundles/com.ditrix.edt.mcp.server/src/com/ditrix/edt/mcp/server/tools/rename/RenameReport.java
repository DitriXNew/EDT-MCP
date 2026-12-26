/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.SortedSet;

import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.DisableOutcome;

/** Lists affected items for consent and renders the executed rename report. */
final class RenameReport
{
    private RenameReport()
    {
    }

    /**
     * Totals the refactoring items across the collection for the consent preview's count (how many
     * change groups the rename will apply). Pure; tolerant of a null {@code getItems()}.
     */
    static int countRefactoringItems(Collection<IRefactoring> refactorings)
    {
        int total = 0;
        for (IRefactoring refactoring : refactorings)
        {
            Collection<IRefactoringItem> items = refactoring.getItems();
            if (items != null)
            {
                total += items.size();
            }
        }
        return total;
    }

    /**
     * Collects the refactoring titles for the consent preview's top-names list (each refactoring is one
     * rename group, e.g. the base configuration plus any extension). Pure; skips null/blank titles.
     */
    static List<String> collectRefactoringTitles(Collection<IRefactoring> refactorings)
    {
        List<String> titles = new ArrayList<>();
        for (IRefactoring refactoring : refactorings)
        {
            String title = refactoring.getTitle();
            if (title != null && !title.isEmpty())
            {
                titles.add(title);
            }
        }
        return titles;
    }

    /**
     * Renders the markdown report for a performed rename: the YAML front matter (counts), the
     * outcome header, the performed-titles and error lists, and the skipped-change-points
     * note. Pure string building with no side effects; extracted verbatim from {@link RenameExecution#performRename}.
     */
    static String renderExecutedReport(String objectFqn, String newName,
        DisableOutcome disableOutcome, List<String> performed, List<String> errors)
    {
        SortedSet<Integer> notSkippable = disableOutcome.notSkippableIndices();
        SortedSet<Integer> unknown = disableOutcome.unknownIndices();
        SortedSet<Integer> unsupported = disableOutcome.unsupportedIndices();
        StringBuilder sb = new StringBuilder();
        sb.append("---\n"); //$NON-NLS-1$
        sb.append("action: executed\n"); //$NON-NLS-1$
        sb.append("objectFqn: ").append(objectFqn).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("newName: ").append(newName).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("disabledCount: ").append(disableOutcome.disabledCount()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (disableOutcome.textOccurrencesSkipped >= 0)
        {
            sb.append("textOccurrencesSkipped: ").append(disableOutcome.textOccurrencesSkipped).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        RenameTextCounts texts = disableOutcome.texts;
        if (texts != null)
        {
            // After a failure nothing proves which of the selected matches were written.
            sb.append(errors.isEmpty() ? "textReplaced: " : "textSelected: ").append(texts.changed()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            sb.append("textLeftAlone: ").append(texts.left()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!notSkippable.isEmpty())
        {
            sb.append("notSkippableIndices: ").append(formatIndexList(notSkippable)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!unknown.isEmpty())
        {
            sb.append("unknownIndices: ").append(formatIndexList(unknown)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!unsupported.isEmpty())
        {
            sb.append("unsupportedIndices: ").append(formatIndexList(unsupported)).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("performedCount: ").append(performed.size()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("errors: ").append(errors.size()).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        sb.append("---\n\n"); //$NON-NLS-1$

        String heading = performed.isEmpty() ? "# Rename Failed: "
            : errors.isEmpty() ? RenameLeftovers.COMPLETED_HEADING : "# Rename Partially Applied: ";
        sb.append(heading).append('`').append(objectFqn)
          .append("` → `").append(newName).append("`\n\n"); //$NON-NLS-1$ //$NON-NLS-2$

        appendReportList(sb, "Performed", performed); //$NON-NLS-1$
        appendReportList(sb, "Errors", errors); //$NON-NLS-1$

        appendTextMatches(sb, texts, errors.isEmpty());

        if (disableOutcome.disabledCount() > 0)
        {
            sb.append("_").append(disableOutcome.disabledCount()) //$NON-NLS-1$
              .append(" change point(s) were skipped as requested._\n"); //$NON-NLS-1$
        }
        if (!notSkippable.isEmpty())
        {
            // Deliberately NOT "were applied": this is written from what the disable pass decided,
            // which happens before perform() runs, so a refactoring that then fails would make an
            // "applied" claim false while `errors` said otherwise in the same report. "Left in the
            // rename" is true either way, and `performedCount`/`errors` remain the word on outcome.
            sb.append("_Change point(s) ").append(formatIndexList(notSkippable)) //$NON-NLS-1$
              .append(" could NOT be skipped and were left in the rename:") //$NON-NLS-1$
              .append(" the refactoring deems them mandatory._\n"); //$NON-NLS-1$
        }
        if (!unsupported.isEmpty())
        {
            sb.append("_Change point(s) ").append(formatIndexList(unsupported)) //$NON-NLS-1$
              .append(" were left in the rename because THIS TOOL cannot switch them off,") //$NON-NLS-1$
              .append(" not because the refactoring requires them") //$NON-NLS-1$
              .append(" - only native change points can be skipped._\n"); //$NON-NLS-1$
        }
        if (!unknown.isEmpty())
        {
            sb.append("_Index(es) ").append(formatIndexList(unknown)) //$NON-NLS-1$
              .append(" matched no change point and were ignored") //$NON-NLS-1$
              .append(" - re-run the preview to get the current indices._\n"); //$NON-NLS-1$
        }
        // No "unparsed entries" note here, by construction: an entry that is not a change-point index
        // is refused by the tool before the cascade starts (#401), so this report cannot be reached
        // with one. A branch for it would describe a state that can no longer happen.

        return sb.toString();
    }

    /** Says what happened to the text matches; silent when the plan had none. */
    private static void appendTextMatches(StringBuilder sb, RenameTextCounts texts, boolean applied)
    {
        if (texts == null || texts.changed() + texts.left() == 0)
        {
            return;
        }
        sb.append("**Text matches of the old name:** ") //$NON-NLS-1$
          .append(applied ? "replaced " : "selected for replacement (see Errors for what failed) ") //$NON-NLS-1$ //$NON-NLS-2$
          .append(texts.describeChanged())
          .append("; left alone ").append(texts.describeLeft()).append(".\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (texts.leftOf(RenameTextOccurrences.KIND_WORD) > 0)
        {
            sb.append("_A `text-word` match is the old name as an ordinary word of a comment or an NStr text. " //$NON-NLS-1$
                + "`search_in_code` for the old name lists what is left; `textOccurrences=include` would have " //$NON-NLS-1$
                + "replaced these too._\n\n"); //$NON-NLS-1$
        }
    }

    private static void appendReportList(StringBuilder sb, String heading, List<String> values)
    {
        if (values.isEmpty()) return;
        sb.append("## ").append(heading).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        for (String value : values)
        {
            sb.append("- ").append(value).append("\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sb.append("\n"); //$NON-NLS-1$
    }

    /** Renders a set of change-point indices as a YAML flow sequence, e.g. {@code [1, 99]}. */
    static String formatIndexList(SortedSet<Integer> indices)
    {
        return "[" + join(indices, String::valueOf) + "]"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The one joiner behind every "you asked for this and it produced no skip" list, so the index
     * buckets cannot drift into two shapes.
     */
    static String join(Collection<?> values, java.util.function.Function<Object, String> render)
    {
        StringBuilder sb = new StringBuilder();
        boolean first = true;
        for (Object value : values)
        {
            if (!first)
            {
                sb.append(", "); //$NON-NLS-1$
            }
            sb.append(render.apply(value));
            first = false;
        }
        return sb.toString();
    }
}
