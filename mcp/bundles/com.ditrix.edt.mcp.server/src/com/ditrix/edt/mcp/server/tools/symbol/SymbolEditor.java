/**
 * MCP Server for EDT
 * Copyright (C) 2026 Diversus23 (https://github.com/Diversus23)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.symbol;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.source.ISourceViewer;
import org.eclipse.ui.IEditorInput;
import org.eclipse.ui.IEditorPart;
import org.eclipse.ui.IWorkbenchPage;
import org.eclipse.ui.IWorkbenchWindow;
import org.eclipse.ui.PlatformUI;
import org.eclipse.ui.ide.IDE;
import org.eclipse.xtext.ui.editor.XtextEditor;
import org.eclipse.xtext.ui.editor.model.IXtextDocument;

import com.ditrix.edt.mcp.server.tools.symbol.SymbolInfoService.Outcome;

/** Inspects the active Xtext document and releases editors opened for this lookup. */
final class SymbolEditor
{
    private final SymbolHover hover = new SymbolHover();

    /**
     * Executes symbol info retrieval on UI thread.
     */
    Outcome executeOnUiThread(IFile file, int line, int column) throws Exception // NOSONAR reflective per-kind dispatch; further decomposition deferred
    {
        if (!PlatformUI.isWorkbenchRunning()) { return Outcome.unavailable("No active workbench window"); }
        IWorkbenchWindow window = PlatformUI.getWorkbench().getActiveWorkbenchWindow();
        if (window == null)
        {
            return Outcome.unavailable("No active workbench window"); //$NON-NLS-1$
        }

        IWorkbenchPage page = window.getActivePage();
        if (page == null)
        {
            return Outcome.unavailable("No active workbench page"); //$NON-NLS-1$
        }

        // Check if the editor is already open to avoid leaving extra tabs
        IEditorInput editorInput = new org.eclipse.ui.part.FileEditorInput(file);
        boolean wasAlreadyOpen = page.findEditor(editorInput) != null;

        // Open or activate the editor
        IEditorPart editorPart = IDE.openEditor(page, file, true);
        if (editorPart == null)
        {
            return Outcome.unavailable("Could not open editor for file"); //$NON-NLS-1$
        }

        try
        {
            return inspectEditor(editorPart, line, column);
        }
        finally
        {
            // Close the editor if we opened it (avoid tab pollution)
            if (!wasAlreadyOpen)
            {
                page.closeEditor(editorPart, false);
            }
        }
    }

    private Outcome inspectEditor(IEditorPart editorPart, int line, int column) throws Exception
    {
        // Check if it's an Xtext editor
        XtextEditor xtextEditor = editorPart.getAdapter(XtextEditor.class);
        if (xtextEditor == null)
        {
            return Outcome.failure("File is not a BSL module (not an Xtext editor)"); //$NON-NLS-1$
        }

        ISourceViewer sourceViewer = xtextEditor.getInternalSourceViewer();
        if (sourceViewer == null)
        {
            return Outcome.failure("Could not get source viewer"); //$NON-NLS-1$
        }

        return inspectViewer(sourceViewer, line, column, xtextEditor::getDocument, xtextEditor::isDirty);
    }

    Outcome inspectViewer(ISourceViewer sourceViewer, int line, int column, Supplier<IXtextDocument> model,
        BooleanSupplier dirty) throws Exception
    {
        IDocument document = sourceViewer.getDocument();
        if (document == null)
        {
            return Outcome.failure("Could not get document"); //$NON-NLS-1$
        }

        return inspectPosition(model, sourceViewer, document, line, column).fromEditor(dirty.getAsBoolean());
    }

    private Outcome inspectPosition(Supplier<IXtextDocument> model, ISourceViewer sourceViewer,
        IDocument document, int line, int column) throws Exception
    {
        // Calculate offset from line and column (1-based to 0-based)
        int offset;
        try
        {
            int lineOffset = document.getLineOffset(line - 1);
            offset = lineOffset + column - 1;

            // Validate offset is within document
            if (offset < 0 || offset > document.getLength())
            {
                return Outcome.failure("Position is outside document bounds"); //$NON-NLS-1$
            }
        }
        catch (BadLocationException e)
        {
            return Outcome.failure("Invalid line number: " + line); //$NON-NLS-1$
        }

        // Pre-check: verify there is a meaningful token at the position
        // This prevents EDT hover from returning contextual info for empty positions
        // (spaces, tabs, end of line, comment markers) which confuses AI agents
        if (!hasTokenAtPosition(document, offset, line))
        {
            return Outcome.value("No symbol at this position."); //$NON-NLS-1$
        }

        // === Level 1: Try hover ===
        String hoverResult = hover.tryGetHoverInfo(sourceViewer, offset);
        if (hoverResult != null && !hoverResult.isEmpty())
        {
            return Outcome.value(hoverResult);
        }

        // === Level 2: EObject analysis ===
        String eobjectResult = SymbolModel.resolveEObjectInfoFromDocument(model.get(), offset);
        if (eobjectResult != null && !eobjectResult.isEmpty())
        {
            return Outcome.value(eobjectResult);
        }

        // Nothing found at this position
        return Outcome.value("No symbol found at this position.\n"); //$NON-NLS-1$
    }

    /**
     * Checks whether there is a meaningful token at the given document position.
     * Returns false for whitespace, end-of-line, and comment lines — positions where
     * EDT hover would return contextual info unrelated to any actual symbol.
     *
     * @param document the document
     * @param offset the character offset in the document
     * @param line the 1-based line number
     * @return true if there is a token (letter, digit, underscore, #) at the position
     */
    private boolean hasTokenAtPosition(IDocument document, int offset, int line)
    {
        try
        {
            // Check if offset is at or past end of document
            if (offset >= document.getLength())
            {
                return false;
            }

            char ch = document.getChar(offset);

            // Whitespace or control characters — no token here
            if (Character.isWhitespace(ch))
            {
                return false;
            }

            // Check if the position is inside a line comment (// ...)
            // Get the line text up to (and including) the current position
            int lineIndex = line - 1;
            int lineOffset = document.getLineOffset(lineIndex);
            int lineLength = document.getLineLength(lineIndex);
            String lineText = document.get(lineOffset, lineLength);

            // Find first // that is not inside a string literal
            int commentStart = findCommentStart(lineText);
            if (commentStart >= 0)
            {
                int columnInLine = offset - lineOffset;
                if (columnInLine >= commentStart)
                {
                    return false;
                }
            }

            // The character is a letter, digit, underscore, #, or other meaningful token
            return true;
        }
        catch (BadLocationException e)
        {
            return false;
        }
    }

    /**
     * Finds the start position of a line comment (//) in BSL code,
     * ignoring // inside string literals.
     *
     * @param lineText the full line text
     * @return index of the comment start, or -1 if no comment found
     */
    private int findCommentStart(String lineText)
    {
        boolean inString = false;
        for (int i = 0; i < lineText.length() - 1; i++)
        {
            char ch = lineText.charAt(i);
            if (ch == '"')
            {
                inString = !inString;
            }
            else if (!inString && ch == '/' && lineText.charAt(i + 1) == '/')
            {
                return i;
            }
        }
        return -1;
    }
}
