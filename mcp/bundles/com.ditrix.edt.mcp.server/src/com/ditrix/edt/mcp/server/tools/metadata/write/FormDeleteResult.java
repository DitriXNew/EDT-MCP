/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.DeleteProblems.putBlockingReferences;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.AttributeDelete.AttributeDeleteOutcome;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.FormDeletePreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Builds form member previews, successful results and their export checks. */
public final class FormDeleteResult
{
    private FormDeleteResult()
    {
    }

    public static String formDeletePreviewResult(String normFqn, FormElementWriter.FormMemberRef ref,
        boolean handler, FormDeletePreview data)
    {
        if (!data.found)
        {
            return FormMemberTarget.formMemberNotFound(ref, handler, data.kindAdvice);
        }

        List<Map<String, Object>> removed = new ArrayList<>();
        Map<String, Object> head = new java.util.LinkedHashMap<>();
        head.put("name", ref.name); //$NON-NLS-1$
        head.put("type", data.type); //$NON-NLS-1$
        removed.add(head);
        removed.addAll(data.descendants);
        removed.addAll(data.boundItems);
        removed.addAll(data.additionalColumns);
        removed.addAll(data.detachedObjects);

        String memberWord = handler ? DeleteMetadataService.KEY_HANDLER : DeleteMetadataService.KEY_MEMBER;
        String consequences = data.attribute
            ? data.boundItemsSentence() + data.mainAttributeNote(false)
                + " It is deleted through EDT's form-attribute service, as the form designer deletes it - " //$NON-NLS-1$
                + "the confirmed response lists what was actually removed. Call confirm=true with expectedHash " //$NON-NLS-1$
                + "set to this contentHash to apply only this scope." //$NON-NLS-1$
            : " Cross-references to it (a button's command) are NOT rewritten - " //$NON-NLS-1$
                + "re-check with get_metadata_details afterwards. Call confirm=true " //$NON-NLS-1$
                + "to apply."; //$NON-NLS-1$
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, DeleteMetadataService.VAL_PREVIEW)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(DeleteMetadataService.KEY_REFACTORING_TITLE, "Delete form " + memberWord + " " + ref.name) //$NON-NLS-1$ //$NON-NLS-2$
            .put(DeleteMetadataService.KEY_ITEMS, removed)
            .put(DeleteMetadataService.KEY_BLOCKING, false);
        if (data.scope != null)
        {
            result.put("contentHash", ContentHash.of(data.scopeSignature(normFqn))); //$NON-NLS-1$
        }
        return putBlockingReferences(result, Collections.emptyList())
            .put(McpKeys.MESSAGE, "Preview: deleting '" + ref.name + "' (" + data.type + ") from " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + MetadataTypeUtils.toCanonicalEnglishFqn(ref.formPath) + " would remove " //$NON-NLS-1$
                + (data.descendants.isEmpty()
                    ? "the " + memberWord + " itself." //$NON-NLS-1$ //$NON-NLS-2$
                    : "it and its " + data.descendants.size() + " contained member(s) (" //$NON-NLS-1$ //$NON-NLS-2$
                        + data.describeDescendants() + ")" + data.truncationNote() + ".") //$NON-NLS-1$ //$NON-NLS-2$
                + consequences)
            .toJson();
    }

    /**
     * The confirmed form-member delete's response. A detached object's file carries no
     * {@code fileRemoval} yet: {@link #refreshAfterExportAwait} observes it after the export barrier.
     */
    public static String formDeleteResult(String normFqn, FormElementWriter.FormMemberRef ref,
        boolean handler, String type, AttributeDeleteOutcome outcome, boolean persisted)
    {
        String head = "Deleted form " + (handler ? DeleteMetadataService.KEY_HANDLER : DeleteMetadataService.KEY_MEMBER) + " '" + ref.name //$NON-NLS-1$ //$NON-NLS-2$
            + "' (" + type + ") from " + MetadataTypeUtils.toCanonicalEnglishFqn(ref.formPath) //$NON-NLS-1$ //$NON-NLS-2$
            + (persisted ? DeleteExportReport.PERSISTED_CLAUSE
                : " (in-memory only; on-disk write did not complete - re-check before relying on " //$NON-NLS-1$
                    + "it)."); //$NON-NLS-1$
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, DeleteMetadataService.VAL_EXECUTED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)); //$NON-NLS-1$
        if (!persisted)
        {
            // The structured partial-result signal, not only the prose above.
            result.put(DeleteMetadataService.KEY_PERSISTED, false);
        }
        if (outcome != null)
        {
            outcome.recordDetachedFiles();
            List<Map<String, Object>> removed = new ArrayList<>();
            removed.add(FormObjectContent.formItem(ref.name, type));
            removed.addAll(outcome.entries());
            result.put(DeleteMetadataService.KEY_ITEMS, removed);
            head += outcome.describe();
            if (!outcome.detached.isEmpty())
            {
                result.put(KEY_FORM_CHECK, outcome.formCheck(ref));
            }
        }
        return result.put(McpKeys.MESSAGE, head).toJson();
    }

    // ==================== FORM attribute (EDT's designer delete) ====================

    /** How many removed members a form-attribute delete lists per kind; the counts are always exact. */
    public static final int MAX_LISTED_BOUND_ITEMS = 50;

    /** Item key: the data path an item is (or was) bound to. */
    static final String KEY_DATA_PATH = "dataPath"; //$NON-NLS-1$

    /** Item key: present and true on an item that stays but loses its data path. */
    static final String KEY_UNBOUND = "unbound"; //$NON-NLS-1$

    /** Item key: present and true on a member removed only because a removed item contains it. */
    static final String KEY_CONTAINED = "contained"; //$NON-NLS-1$

    /** Item key: the table path of the additional-column entry a removed column belonged to. */
    static final String KEY_TABLE_PATH = "tablePath"; //$NON-NLS-1$

    /** Item key: present and true on a separate BM object detached with the attribute's extInfo. */
    static final String KEY_DETACHED = "detached"; //$NON-NLS-1$

    /** Item key: the extInfo kind a detached object hung from. */
    static final String KEY_EXT_INFO = "extInfo"; //$NON-NLS-1$

    /** Item key: the project-relative file a detached object was stored in. */
    static final String KEY_FILE = "file"; //$NON-NLS-1$

    /** Item key: that file's state observed after the export - {@link DetachedFileState}. */
    static final String KEY_FILE_REMOVAL = "fileRemoval"; //$NON-NLS-1$

    /** Internal result member: the Form.form and attribute (column) the hook re-reads; always stripped there. */
    static final String KEY_FORM_CHECK = "formCheck"; //$NON-NLS-1$
    static final String FORM_CHECK_FILES = "files"; //$NON-NLS-1$
    static final String FORM_CHECK_ATTRIBUTE = "attribute"; //$NON-NLS-1$
    static final String FORM_CHECK_COLUMN = "column"; //$NON-NLS-1$
    static final String FORM_CHECK_TABLE_PATH = "tablePath"; //$NON-NLS-1$

    /** Item key: the kept field a dropped choice-parameter link belonged to. */
    static final String KEY_FIELD = "field"; //$NON-NLS-1$
}
