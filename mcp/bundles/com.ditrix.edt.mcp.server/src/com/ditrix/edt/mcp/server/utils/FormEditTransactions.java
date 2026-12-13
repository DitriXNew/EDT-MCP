/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormEditContext;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormRead;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.FormWork;
import static com.ditrix.edt.mcp.server.utils.FormElementWriter.MdFormWork;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Re-fetches forms in BM transactions and exports edited content after commit. */
final class FormEditTransactions
{
    private FormEditTransactions()
    {
    }

    static boolean writeEditableForm(FormEditContext ctx, String taskName, FormWork work,
        boolean globalContext)
    {
        BmTransactions.BmOperation<String> operation = (tx, pm) ->
        {
            EObject formModel = editableFormInTx(ctx, tx);
            work.run(formModel, tx);
            FormIdNormalizer.normalizeFormIds(formModel);
            // The content Form is a separate top object serialized to Form.form - export ITS fqn.
            return (formModel instanceof IBmObject) ? ((IBmObject)formModel).bmGetFqn() : null;
        };
        String contentFormFqn = globalContext
            ? BmTransactions.writeInGlobalContext(ctx.bmModel, taskName, operation)
            : BmTransactions.write(ctx.bmModel, taskName, operation);
        // The write is committed at this point whether or not an export can be submitted below, and
        // the export IS skipped when the content form has no FQN to name. Stating the project here
        // is what keeps that branch a write with a known scope instead of a call that says nothing
        // (issue #408); where the submission does happen it records the same project again, which
        // is one entry either way.
        WriteScope.recordWrite(ctx.project);
        boolean exported = contentFormFqn != null && !contentFormFqn.isEmpty()
            && BmTransactions.forceExportToDisk(ctx.project, contentFormFqn);
        if (exported)
        {
            // The BM write + export does NOT refresh an already-open form editor (it keeps rendering its
            // own stale, grey/read-only representation until a clean_project). Rebuild it, best-effort.
            FormEditorRefreshUtils.refreshOpenFormEditorAsync(ctx.project, ctx.formPath);
        }
        return exported;
    }

    static <T> T readEditableForm(FormEditContext ctx, String taskName, FormRead<T> work)
    {
        return BmTransactions.read(ctx.bmModel, taskName,
            (tx, pm) -> work.run(editableFormInTx(ctx, tx), tx));
    }

    static void writeMdForm(FormEditContext ctx, String taskName, MdFormWork work)
    {
        BmTransactions.<Void>write(ctx.bmModel, taskName, (tx, pm) ->
        {
            work.run(mdFormInTx(ctx, tx), tx);
            return null;
        });
        // AFTER the transaction, not before it: a rollback leaves nothing written, and a scope that
        // had already claimed the project would make the barrier wait for an export of a change
        // that never happened. Stated at all because this writer submits no export of its own - the
        // caller exports the owning .mdo - so the choke point never sees this project (#408).
        WriteScope.recordWrite(ctx.project);
    }

    /** Re-fetches the MD-form inside the transaction, failing clearly when it has gone. */
    private static EObject mdFormInTx(FormEditContext ctx, IBmTransaction tx)
    {
        EObject txMdForm = (EObject)tx.getObjectById(ctx.mdFormBmId);
        if (txMdForm == null)
        {
            throw new IllegalStateException("Form object not found in transaction"); //$NON-NLS-1$
        }
        return txMdForm;
    }

    /** Re-fetches the MD-form and hops to its editable content form, failing on either gap. */
    private static EObject editableFormInTx(FormEditContext ctx, IBmTransaction tx)
    {
        EObject formModel = FormEditLookup.getEditableForm(mdFormInTx(ctx, tx));
        if (formModel == null)
        {
            throw new FormValidationException(noEditableContentError(ctx.formPath));
        }
        return formModel;
    }

    /** The canonical "no editable content model" error JSON (with the form path when known). */
    private static String noEditableContentError(String formPath)
    {
        String suffix = (formPath != null && !formPath.isEmpty()) ? ": " + formPath : ""; //$NON-NLS-1$ //$NON-NLS-2$
        return ToolResult.error("the form has no editable content model (it may be empty, an " //$NON-NLS-1$
            + "ordinary/legacy form, or not yet built)" + suffix).toJson(); //$NON-NLS-1$
    }
}
