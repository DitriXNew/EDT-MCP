/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.dcs;

import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteLanguage.localeUnusedNote;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.recheckAddress;
import static com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.schemaWriteExports;

import java.util.List;

import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteServices.WriteOperation;
import com.ditrix.edt.mcp.server.tools.dcs.DcsWriteValidation.ValidationScope;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.QueryWriteValidation;
import com.ditrix.edt.mcp.server.utils.DcsReadProjection;
import com.ditrix.edt.mcp.server.utils.DcsTemplateWriter;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.DcsWriter;

/** Exports the written content and reports schema counts and validation targets. */
final class DcsSchemaExport
{
    private DcsSchemaExport() { }

    static String exportSchema(WriteOperation request, WriteOutcome outcome, QueryWriteValidation.Batch queryValidation)
    {
        List<String> exports = schemaWriteExports(request.target().exportTargets(), outcome.contentFqn);
        WriteScope.recordWrite(request.context().project());
        boolean persisted = !exports.isEmpty()
            && BmTransactions.forceExportToDisk(request.context().project(), exports);
        if (!persisted)
        {
            return ToolResult.errorAfterMutation("DCS action='" + request.action()
                + "' committed in EDT memory for '" //$NON-NLS-1$ //$NON-NLS-2$
                + request.address() + "', but force-export could not be scheduled for " + exports //$NON-NLS-1$
                + ". Save or resync the project before refreshing it, then verify with dcs " //$NON-NLS-1$
                + "action='get'.").toJson(); //$NON-NLS-1$
        }
        request.validation().set(new ValidationScope(request.context().project().getName(), List.of(outcome.contentFqn),
            List.of(recheckAddress(request.target().normalizedRootFqn(), null)), null));
        return schemaResponse(request, outcome, queryValidation);
    }

    private static String schemaResponse(WriteOperation request, WriteOutcome outcome, QueryWriteValidation.Batch queryValidation)
    {
        DcsWriter.Result counts = outcome.applied;
        String countsText;
        if (outcome.storedCounts != null)
        {
            countsText = (counts == null ? "xml=wholesale, " : "autoFill=completed, ") + outcome.storedCounts; //$NON-NLS-1$ //$NON-NLS-2$
        }
        else if (counts == null)
        {
            countsText = "none"; //$NON-NLS-1$
        }
        else
        {
            countsText = "dataSources=" + counts.dataSources + ", dataSets=" + counts.dataSets //$NON-NLS-1$ //$NON-NLS-2$
                + ", fields=" + counts.fields + ", parameters=" + counts.parameters //$NON-NLS-1$ //$NON-NLS-2$
                + ", calculatedFields=" + counts.calculatedFields + ", totalFields=" //$NON-NLS-1$ //$NON-NLS-2$
                + counts.totalFields;
        }
        return "**Action:** `" + request.action() + "`\n\n**Target:** `" + request.address() //$NON-NLS-1$ //$NON-NLS-2$
            + "`\n\n**Hash:** `" + outcome.hash + "`\n\n**Export scheduled:** `true`" //$NON-NLS-1$ //$NON-NLS-2$
            + "\n\n**Settings applied:** `" + outcome.settingsApplied + "`" //$NON-NLS-1$ //$NON-NLS-2$
            + "\n\n**Schema applied:** " + countsText //$NON-NLS-1$
            + templateNote(outcome.templates)
            + queryValidation.note() + localeUnusedNote(request.context(), request.languages());
    }

    /** The template counts and integrity warnings of a write that touched templates or bindings. */
    static String templateNote(DcsTemplateWriter.Summary templates)
    {
        if (templates == null) return ""; //$NON-NLS-1$
        StringBuilder note = new StringBuilder("\n\n**Templates applied:** ").append(templates.counts()); //$NON-NLS-1$
        if (!templates.warnings().isEmpty())
        {
            note.append("\n\n**Template warnings:**"); //$NON-NLS-1$
            for (String warning : templates.warnings())
            {
                note.append("\n- ").append(MarkdownUtils.escapeMarkdown(warning)); //$NON-NLS-1$
            }
        }
        return note.toString();
    }

    static final class WriteOutcome
    {
        final String hash;
        final String contentFqn;
        final DcsWriter.Result applied;
        final boolean settingsApplied;
        final DcsReadProjection.SchemaCounts storedCounts;

        final DcsTemplateWriter.Summary templates;

        WriteOutcome(String hash, String contentFqn, DcsWriter.Result applied,
            boolean settingsApplied, DcsReadProjection.SchemaCounts storedCounts)
        {
            this(hash, contentFqn, applied, settingsApplied, storedCounts, null);
        }

        WriteOutcome(String hash, String contentFqn, DcsWriter.Result applied,
            boolean settingsApplied, DcsReadProjection.SchemaCounts storedCounts,
            DcsTemplateWriter.Summary templates)
        {
            this.hash = hash;
            this.contentFqn = contentFqn;
            this.applied = applied;
            this.settingsApplied = settingsApplied;
            this.storedCounts = storedCounts;
            this.templates = templates;
        }
    }
}
