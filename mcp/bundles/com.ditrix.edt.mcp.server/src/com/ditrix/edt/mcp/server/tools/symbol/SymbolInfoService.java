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
import com.ditrix.edt.mcp.server.utils.BslModuleFiles;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.FrontMatter;
import com.ditrix.edt.mcp.server.utils.MarkdownUtils;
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
    public record Outcome(String text, String error, boolean canFallback)
    {
        static Outcome value(String text) { return new Outcome(meaningfulOrNull(text), null, false); }
        static Outcome failure(String message) { return new Outcome(null, message == null ? McpConstants.UNKNOWN_ERROR : message, false); }
        static Outcome unavailable(String message) { return new Outcome(null, message, true); }
    }

    private final SymbolEditor editor = new SymbolEditor();

    public Outcome getSymbolInfo(String projectName, String filePath, int line, int column)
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

        // Build the full path: project/src/filePath
        IFile file;
        try
        {
            file = BslModuleFiles.resolveModuleFile(project, filePath);
        }
        catch (RuntimeException e)
        {
            Refusals.log("Failed to resolve module", e); //$NON-NLS-1$
            return Outcome.failure(e.getMessage());
        }

        if (file == null)
        {
            return Outcome.failure(BslModuleFiles.missingModule(filePath));
        }
        if (!file.exists())
        {
            return Outcome.failure("File not found: " + file.getProjectRelativePath().toString() + //$NON-NLS-1$
                   " in project " + projectName); //$NON-NLS-1$
        }

        Outcome result = lookup(project, filePath, file, line, column);
        if (result == null || result.error() == null && result.text() == null)
        {
            return Outcome.failure("Could not get symbol info");
        }
        if (result.error() != null) return result;

        FrontMatter fm = FrontMatter.create()
            .put("projectName", projectName) //$NON-NLS-1$
            .put("module", filePath) //$NON-NLS-1$
            .put("line", line) //$NON-NLS-1$
            .put("column", column); //$NON-NLS-1$

        return Outcome.value(fm.wrapContent(result.text()));
    }

    Outcome lookup(IProject project, String filePath, IFile targetFile, int targetLine, int targetColumn)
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
                () -> getSymbolInfoViaEmf(project, filePath, targetLine, targetColumn));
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
    Outcome getSymbolInfoViaEmf(IProject project, String filePath, int line, int column)
    {
        try
        {
            Module module = BslModuleModels.loadModule(project, filePath);
            if (module == null)
            {
                return null;
            }

            // Read original file content to calculate correct offset
            // (readFileLines strips line terminators, so we read raw content instead)
            IFile file = BslModuleFiles.resolveModuleFile(project, filePath);
            if (file == null)
            {
                return null;
            }
            String content = null;
            try (java.io.InputStream is = file.getContents())
            {
                content = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            }
            // Strip UTF-8 BOM if present
            if (content != null && !content.isEmpty() && content.charAt(0) == '\uFEFF')
            {
                content = content.substring(1);
            }

            if (content == null)
            {
                return null;
            }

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
