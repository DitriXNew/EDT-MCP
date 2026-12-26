/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.symbol;

import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;

import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
import com.ditrix.edt.mcp.server.utils.ModuleAddressAnswer;
import com.ditrix.edt.mcp.server.utils.SavedModuleSource;
import com.ditrix.edt.mcp.server.utils.BslModuleText;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.Refusals;

/**
 * Domain service that resolves type/hover information for a symbol at a specific
 * position in a BSL file. Holds the logic extracted verbatim from
 * {@code GetSymbolInfoTool}: the live-workbench UI-thread editor/hover path and
 * the EMF model fallback, plus the Markdown table-cell helpers.
 */
public class SymbolInfoService
{
    /**
     * Gets symbol info at the specified position.
     * Must run on UI thread to access editors.
     */
    public record Outcome(String text, String error, boolean canFallback, boolean editorText)
    {
        static Outcome value(String text) { return new Outcome(meaningfulOrNull(text), null, false, false); }
        static Outcome failure(String message) { return new Outcome(null, message == null ? McpConstants.UNKNOWN_ERROR : message, false, false); }
        static Outcome unavailable(String message) { return new Outcome(null, message, true, false); }

        Outcome fromEditor(boolean dirty)
        {
            String note = dirty ? "An open editor has unsaved changes. Positions refer to the editor buffer."
                + " Save it to align with read_module_source." : null;
            if (error != null) return dirty ? failure(error + " " + note) : this;
            String body = dirty && text != null ? text + "\n\n> **Unsaved editor changes:** " + note + "\n" : text;
            return new Outcome(body, null, canFallback, true);
        }
    }

    private final SymbolEditor editor = new SymbolEditor();

    public Outcome getSymbolInfo(String projectName, IFile file, int line, int column)
    {
        // Find the project
        ProjectContext ctx = ProjectContext.of(projectName);

        if (!ctx.exists())
        {
            return Outcome.failure(ProjectContext.notFoundMessage(projectName));
        }

        if (!ctx.isOpen())
        {
            return Outcome.failure("Project is closed: " + projectName); //$NON-NLS-1$
        }

        IProject project = ctx.project();
        ModuleAddressAnswer module = ModuleAddressAnswer.ofFile(file);
        if (!file.exists())
        {
            return Outcome.failure("Module '" + module.label() + "' has no source file in project '" + projectName //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use list_modules to find the modules that exist."); //$NON-NLS-1$
        }

        return format(projectName, module, line, column, lookup(project, file, line, column));
    }

    static Outcome format(String projectName, ModuleAddressAnswer module, int line, int column, Outcome result)
    {
        if (result == null || result.error() == null && result.text() == null)
        {
            return Outcome.failure("Could not get symbol info");
        }
        if (result.error() != null) return result;

        FrontMatter fm = FrontMatter.create()
            .put("projectName", projectName) //$NON-NLS-1$
            .putModule(module)
            .put("line", line) //$NON-NLS-1$
            .put("column", column)
            .put("source", result.editorText() ? "editor" : "savedFile"); //$NON-NLS-1$

        return Outcome.value(fm.wrapContent(result.text()));
    }

    Outcome lookup(IProject project, IFile targetFile, int targetLine, int targetColumn)
    {
        AtomicReference<Outcome> resultRef = new AtomicReference<>();

        // Execute on UI thread
        ReadToolExecution.dispatch(() -> {
            try
            {
                Outcome result = editor.executeOnUiThread(targetFile, targetLine, targetColumn);
                resultRef.set(result);
            }
            catch (Exception e)
            {
                Log.error("Error getting symbol info", e); //$NON-NLS-1$
                resultRef.set(Outcome.failure(String.valueOf(e.getMessage()).trim())); //$NON-NLS-1$
            }
        });

        Outcome result = resultRef.get();
        if (result == null || result.canFallback() || result.error() == null && result.text() == null)
        {
            Outcome emfResult = ReadToolExecution.readModel(project, "get_symbol_info",
                () -> getSymbolInfoViaEmf(project, targetFile, targetLine, targetColumn));
            if (emfResult != null && (emfResult.text() != null || emfResult.error() != null)) result = emfResult;
        }
        return result;
    }

    /**
     * Drops blank content and bare object references, including Markdown-escaped references.
     */
    static String meaningfulOrNull(String s)
    {
        if (s == null || s.trim().isEmpty())
        {
            return null;
        }
        String unescaped = s.replace("\\", "").trim(); //$NON-NLS-1$ //$NON-NLS-2$
        return PlatformFailures.isObjectIdentity(unescaped) ? null : s;
    }

    /**
     * Builds a single two-column table row {@code | **label** | value |}.
     * The dynamic value is escaped via {@link MarkdownUtils#escapeForTable(String)}
     * so a '|' or newline inside it cannot break the table. The label is a
     * static literal supplied by this class, so it is emitted verbatim.
     *
     * @param label the (static) property label
     * @param value the dynamic value (may be null; rendered as an empty cell)
     * @return the row text, newline-terminated
     */
    public static String cell(String label, String value)
    {
        return "| **" + label + "** | " + MarkdownUtils.escapeForTable(value) + " |\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Builds a single two-column table row whose value is wrapped in a code
     * span: {@code | **label** | `value` |}. The dynamic value is escaped via
     * {@link MarkdownUtils#escapeForTable(String)} — a '|' inside a code span
     * still splits a Markdown table cell, so escaping is required even here.
     *
     * @param label the (static) property label
     * @param value the dynamic value (may be null; rendered as an empty code span)
     * @return the row text, newline-terminated
     */
    public static String codeCell(String label, String value)
    {
        return "| **" + label + "** | `" + MarkdownUtils.escapeForTable(value) + "` |\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Fallback: gets symbol info via EMF model without opening editor.
     */
    Outcome getSymbolInfoViaEmf(IProject project, IFile file, int line, int column)
    {
        try
        {
            Module module = BslModuleModels.loadModule(project,
                file.getProjectRelativePath().removeFirstSegments(1).toString());
            if (module == null)
            {
                return null;
            }

            SavedModuleSource.readingSavedFile(file);
            String content = BslModuleText.readFileText(file);

            // Calculate offset using actual line terminators from the file content
            int offset = SymbolFile.computeOffset(content, line, column);

            return SymbolFile.resolve(module, offset);
        }
        catch (Exception e)
        {
            String refusal = Refusals.messageOf(e);
            if (refusal != null)
            {
                Refusals.log("EMF fallback refused", e); //$NON-NLS-1$
                return Outcome.failure(refusal.trim()); //$NON-NLS-1$
            }
            Log.warning("EMF fallback failed: " + e.getMessage()); //$NON-NLS-1$
            return null;
        }
    }
}
