/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.collectRemovedMembers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;

import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;

/** Summarizes the owned form content consistently for preview and consent. */
public final class FormObjectContent
{
    private FormObjectContent()
    {
    }

    /**
     * Reads what the form's content model holds, inside a READ transaction, so the consent prompt can
     * name the real blast radius instead of a constant. Best-effort: a form whose editable content
     * cannot be read (no content model at all) answers an EMPTY summary, so the delete still proceeds
     * with a prompt that names the form alone - degrading the wording, never the operation.
     *
     * @param project the owning EDT project
     * @param mdForm the resolved MD form
     * @return what the content holds; empty when it could not be read
     */
    static FormContentSummary readFormObjectContent(FormElementWriter.FormEditContext fctx)
    {
        // Resolving the BM services is NOT best-effort: when they are unavailable the delete cannot
        // happen either, so that is a DETERMINISTIC refusal and it must reach the caller before the
        // consent gate. Swallowing it here asked the user to authorize a delete that would then fail
        // below the authorization point with the very error the prompt had hidden (issue #295 review).
        try
        {
            return FormElementWriter.readEditableForm(fctx, "DeleteFormContentPreview", //$NON-NLS-1$
                (formModel, tx) -> summarizeFormContent(formModel));
        }
        catch (Exception e) // NOSONAR only the CONTENT read degrades - see above
        {
            // A form with no editable content model still deletes; only the prompt's wording degrades.
            Log.warning("Could not read the form content for the delete prompt: " //$NON-NLS-1$
                + DeleteMetadataService.failureMessage(e));
            return new FormContentSummary();
        }
    }

    /**
     * Test seam for {@link #summarizeFormContent}: the same summary feeds BOTH the consent prompt's
     * counts and the {@code confirm=false} preview's item list, so what it collects is asserted
     * directly.
     *
     * @param formModel the form content model
     * @return the summary
     */
    public static FormContentSummary summarizeFormContentForTest(EObject formModel)
    {
        return summarizeFormContent(formModel);
    }

    /**
     * Everything a whole-form delete removes, read with {@link #collectRemovedMembers} - the SAME
     * containment walk the member delete uses, for the same reason: the radius of
     * {@code EcoreUtil.remove} is the containment closure, and any list of features to visit is a
     * list that will fall behind it.
     *
     * @param formModel the tx-bound form model
     * @return the summary
     */
    static FormContentSummary summarizeFormContent(EObject formModel)
    {
        // THE SAME containment walk the member delete uses. Counting by feature name here - the items
        // tree, `attributes`, their `columns`, `formCommands` - understated a whole-form delete in
        // exactly the way it understated a member delete: EcoreUtil.remove also takes the named
        // non-FormItem containments (the form's own `handlers`, every element's `handlers`, a
        // command's `action`), and none of them was counted. Adding those three features would have
        // left the next one to be found the same way (issue #295 review).
        FormContentSummary summary = new FormContentSummary();
        summary.truncated = collectRemovedMembers(formModel, summary.elements);
        return summary;
    }

    /** A {name, type} preview entry for the form object being removed. */
    static Map<String, Object> formItem(String name, String type)
    {
        Map<String, Object> entry = new java.util.LinkedHashMap<>();
        entry.put("name", name); //$NON-NLS-1$
        entry.put("type", type); //$NON-NLS-1$
        return entry;
    }

    /**
     * Groups {@code entries} by their {@code type}, e.g. {@code "2 FormField, 1 EventHandler"}. ONE
     * renderer for both delete previews, so the member prompt and the whole-form prompt cannot start
     * describing the same walk differently.
     *
     * @param entries the {name, type} entries a removal walk produced
     * @return the breakdown in first-seen order, or {@code ""} when there are none
     */
    static String describeByType(List<Map<String, Object>> entries)
    {
        Map<String, Integer> byType = new java.util.LinkedHashMap<>();
        for (Map<String, Object> entry : entries)
        {
            String type = String.valueOf(entry.get("type")); //$NON-NLS-1$
            byType.merge(type, Integer.valueOf(1), (a, b) -> Integer.valueOf(a.intValue() + 1));
        }
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : byType.entrySet())
        {
            parts.add(entry.getValue() + " " + entry.getKey()); //$NON-NLS-1$
        }
        return String.join(", ", parts); //$NON-NLS-1$
    }

    /** The shared "the walk was cut" note, so both previews word the same fact the same way. */
    static String truncationNoteFor(boolean truncated)
    {
        return truncated
            ? " (first " + FormStructureReader.MAX_NODES + " nodes only - the form is larger)" //$NON-NLS-1$ //$NON-NLS-2$
            : ""; //$NON-NLS-1$
    }

    /**
     * What a form's content model holds, counted for the delete prompt so it cannot understate the
     * blast radius (issue #331). A plain counter carrier - no tx-bound EObject escapes the read.
     */
    public static final class FormContentSummary
    {
        /**
         * Every named member the containment walk found under the form - the ONE source of both the
         * consent prompt's count and the {@code confirm=false} preview's list, so the dialog cannot
         * promise a number the preview does not itemize.
         *
         * <p>Deliberately no per-category counters any more: they were filled by walking a named list
         * of features ({@code items} / {@code attributes} / {@code columns} / {@code formCommands}),
         * which is exactly what left the form's own {@code handlers}, every element's
         * {@code handlers} and a command's {@code action} uncounted - all removed with the form
         * (issue #295 review). The breakdown is derived from the entries instead.</p>
         */
        public final List<Map<String, Object>> elements = new ArrayList<>();

        /**
         * Whether the walk hit its node bound and stopped: the count and the list then describe a
         * PREFIX of what the delete removes, and both phases must say so rather than present a cut
         * list as complete.
         */
        public boolean truncated;

        /** The "and there is more" note for the message, or {@code ""} when the walk finished. */
        public String truncationNote()
        {
            return truncationNoteFor(truncated);
        }

        /** @return every member the content form carries */
        public int total()
        {
            return elements.size();
        }

        /** @return whether the form's content holds nothing (or could not be read) */
        public boolean isEmpty()
        {
            return elements.isEmpty();
        }

        /** @return the breakdown by model type, e.g. {@code "4 FormField, 2 FormAttribute"} */
        public String describe()
        {
            return describeByType(elements);
        }
    }
}
