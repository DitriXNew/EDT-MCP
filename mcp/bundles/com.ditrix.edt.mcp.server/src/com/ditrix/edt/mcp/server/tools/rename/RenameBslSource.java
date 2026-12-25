/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.IPath;
import org.eclipse.ltk.core.refactoring.Change;

import com._1c.g5.v8.dt.bsl.model.Method;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;
import com.ditrix.edt.mcp.server.protocol.Utf16Boundaries;
import com.ditrix.edt.mcp.server.utils.BslMethodDescription;
import com.ditrix.edt.mcp.server.utils.BslMethodRecovery;
import com.ditrix.edt.mcp.server.utils.BslModuleUtils;
import com.ditrix.edt.mcp.server.utils.BslSourceLocations;

/** Resolves source locations, BSL module addresses and containing methods. */
final class RenameBslSource
{
    private RenameBslSource()
    {
    }

    /**
     * Resolves the containing method name for a line, preferring the BSL AST (when a module is
     * available) and falling back to the regex-based text search, matching the original order.
     */
    static String resolveContainingMethod(Module module, String content, int lineNumber)
    {
        String methodName = null;
        if (module != null)
        {
            methodName = findContainingMethodAst(module, lineNumber);
        }
        if (methodName == null)
        {
            methodName = findContainingMethodText(content, lineNumber);
        }
        return methodName;
    }

    static String getBslFqn(IFile file)
    {
        return fallbackBslFqn(file);
    }

    static boolean isBslReferenceChange(Change change, String currentFqn)
    {
        if (currentFqn != null && !currentFqn.isBlank())
        {
            return true;
        }
        if (change instanceof BmObjectTextContentChange<?>)
        {
            return true;
        }
        IFile file = RenameEdits.getIFile(change);
        return file != null && getBslFqn(file) != null;
    }

    static boolean isFullTextSearchSourceFileChange(Change change)
    {
        return RenameReflection.isInstanceOf(change, "com._1c.g5.v8.dt.lcore.refactoring.FullTextSearchSourceFileChange"); //$NON-NLS-1$
    }

    private static final Map<String, String> BSL_FOLDER_TYPES = Map.ofEntries(
        Map.entry("CommonModules", "CommonModule"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("Catalogs", "Catalog"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("Documents", "Document"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("Enums", "Enum"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("Reports", "Report"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("DataProcessors", "DataProcessor"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("CommonForms", "CommonForm"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("CommonCommands", "CommonCommand"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("HTTPServices", "HTTPService"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("WebServices", "WebService"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("WSReferences", "WSReference"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("InformationRegisters", "InformationRegister"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("AccumulationRegisters", "AccumulationRegister"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("AccountingRegisters", "AccountingRegister"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("CalculationRegisters", "CalculationRegister"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("BusinessProcesses", "BusinessProcess"), //$NON-NLS-1$ //$NON-NLS-2$
        Map.entry("Tasks", "Task")); //$NON-NLS-1$ //$NON-NLS-2$

    private static String fallbackBslFqn(IFile file)
    {
        IPath path = file.getProjectRelativePath();
        if (path == null || path.segmentCount() < 4 || !"src".equals(path.segment(0))) //$NON-NLS-1$
        {
            return null;
        }
        String topLevelFolder = path.segment(1);
        String objectName = path.segment(2);
        String topLevelType = BSL_FOLDER_TYPES.get(topLevelFolder);
        return topLevelType != null ? topLevelType + "." + objectName : null; //$NON-NLS-1$
    }

    static int computeLineNumber(String content, int offset)
    {
        int line = 1;
        for (int i = 0; i < offset && i < content.length(); i++)
        {
            if (content.charAt(i) == '\n')
                line++;
        }
        return line;
    }

    static int computeColumnNumber(String content, int offset)
    {
        int normalizedOffset = Math.max(0, Math.min(offset, content.length()));
        int lastLineBreak = Math.max(content.lastIndexOf('\n', normalizedOffset - 1),
            content.lastIndexOf('\r', normalizedOffset - 1));
        return normalizedOffset - lastLineBreak;
    }

    /** The most characters of a source line one table cell shows. */
    static final int SOURCE_LINE_CHARS = 120;

    private static final String CUT = "\u2026"; //$NON-NLS-1$

    /**
     * The line that holds a match, trimmed and cut to {@link #SOURCE_LINE_CHARS} with the match kept inside;
     * an ellipsis marks each cut end.
     */
    static String sourceLine(String content, int offset, int length)
    {
        if (offset < 0 || offset > content.length())
        {
            return null;
        }
        int start = content.lastIndexOf('\n', offset - 1) + 1;
        int lineEnd = content.indexOf('\n', offset);
        int end = lineEnd < 0 ? content.length() : lineEnd;
        while (start < offset && Character.isWhitespace(content.charAt(start)))
        {
            start++;
        }
        while (end > offset && Character.isWhitespace(content.charAt(end - 1)))
        {
            end--;
        }
        int from = start;
        int to = end;
        if (end - start > SOURCE_LINE_CHARS)
        {
            int before = Math.max(0, (SOURCE_LINE_CHARS - length) / 2);
            from = Math.max(start, Math.min(offset - before, end - SOURCE_LINE_CHARS));
            from = Utf16Boundaries.safeEndAtOrBefore(content, start, from);
            to = Utf16Boundaries.safeEndAtOrBefore(content, from, from + SOURCE_LINE_CHARS);
        }
        return (from > start ? CUT : "") + content.substring(from, to).replace('\t', ' ') + (to < end ? CUT : ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    static String extractContext(String content, int lineNumber)
    {
        String[] lines = content.split("\n", -1); //$NON-NLS-1$
        if (lineNumber < 1 || lineNumber > lines.length)
            return null;
        int lineIdx = lineNumber - 1;
        int startIdx = Math.max(0, lineIdx - 3);
        int endIdx = Math.min(lines.length - 1, lineIdx + 3);
        StringBuilder sb = new StringBuilder();
        for (int i = startIdx; i <= endIdx; i++)
        {
            String prefix = (i == lineIdx) ? ">>>" : "   "; //$NON-NLS-1$ //$NON-NLS-2$
            sb.append(String.format("%4d: %s %s", i + 1, prefix, //$NON-NLS-1$
                lines[i].replace("\r", ""))).append('\n'); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.toString();
    }

    /** Uses BSL AST (via BslModuleUtils + Xtext NodeModel) to find the method containing the given line. */
    static String findContainingMethodAst(Module module, int lineNumber)
    {
        // A syntax error inside a body can end EDT's method node before its terminator.
        BslMethodRecovery.TextScan text = BslMethodRecovery.scanParsedText(module);
        for (Method method : module.allMethods())
        {
            int startLine = BslSourceLocations.getStartLine(method);
            int endLine = BslMethodRecovery.endLine(method, text);
            if (startLine > 0 && lineNumber >= startLine && lineNumber <= endLine)
            {
                return BslMethodDescription.buildSignature(method);
            }
        }
        return null;
    }

    /** Fallback: regex-based method search using BslModuleUtils patterns. */
    static String findContainingMethodText(String content, int lineNumber)
    {
        String[] lines = content.split("\n", -1); //$NON-NLS-1$
        if (lineNumber < 1 || lineNumber > lines.length)
            return null;
        int lineIdx = lineNumber - 1;
        for (int i = lineIdx - 1; i >= 0; i--)
        {
            String trimmed = lines[i].trim().replace("\r", ""); //$NON-NLS-1$ //$NON-NLS-2$
            if (BslModuleUtils.METHOD_START_PATTERN.matcher(trimmed).find())
            {
                StringBuilder method = new StringBuilder();
                int k = i - 1;
                while (k >= 0 && lines[k].trim().startsWith("&")) //$NON-NLS-1$
                {
                    method.insert(0, lines[k].trim() + " "); //$NON-NLS-1$
                    k--;
                }
                method.append(trimmed);
                return method.toString();
            }
            if (BslModuleUtils.METHOD_END_PATTERN.matcher(trimmed).find())
                break;
        }
        return null;
    }
}
