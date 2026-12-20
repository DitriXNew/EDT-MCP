// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import org.eclipse.core.commands.*;
import org.eclipse.jface.text.BadLocationException;
import org.eclipse.jface.text.IDocument;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.ui.handlers.HandlerUtil;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location;

public final class FindSimilarHandler extends AbstractHandler {
    @Override public Object execute(ExecutionEvent event) {
        if (!org.eclipse.ui.PlatformUI.isWorkbenchRunning()) { return null; }
        var active = HandlerUtil.getActiveEditor(event);
        var editor = SemanticUi.bslEditor(active);
        var file = SemanticUi.file(active);
        var selection = SemanticUi.bslSelection(active, HandlerUtil.getCurrentSelection(event));
        if (file == null || editor == null || selection == null) { return null; }
        String comment = SimilarQuery.comment(selection.getText());
        if (selection.getLength() > 0) {
            var document = editor.getDocumentProvider().getDocument(editor.getEditorInput());
            comment = selectedComment(document, selection, comment);
        }
        if (comment == null && (editor.isDirty() || active.isDirty())) {
            org.eclipse.jface.dialogs.MessageDialog.openInformation(editor.getSite().getShell(),
                UiMessages.text("similar"), UiMessages.text("saveBeforeSimilar"));
            return null;
        }
        var view = SemanticUi.show(HandlerUtil.getActiveWorkbenchWindow(event));
        if (view != null) {
            String project = file.getProject().getName();
            String path = file.getProjectRelativePath().removeFirstSegments(1).toPortableString();
            // A code selection uses the enclosing saved method, never the selected code.
            view.similar(comment, new Location(project, path, selection.getStartLine() + 1, selection.getEndLine() + 1));
        }
        return null;
    }

    /** The selected comment lines as the query, null for a code selection; {@code fallback} when a line can't be read. */
    private static String selectedComment(IDocument document, ITextSelection selection, String fallback) {
        try {
            int first = selection.getStartLine();
            int last = document.getLineOfOffset(selection.getOffset() + selection.getLength() - 1);
            String comment = commentLines(document, first, last)
                ? selection.getText().strip().replaceAll("(?m)^\\s*//\\s*", "").strip() : null;
            if (comment != null && comment.isBlank()) { comment = null; }
            return comment;
        } catch (BadLocationException ignored) { return fallback; /* Fall back to saved method. */ }
    }

    /** True when every non-blank line from first to last is a line comment. */
    private static boolean commentLines(IDocument document, int first, int last) throws BadLocationException {
        for (int line = first; line <= last; line++) {
            var range = document.getLineInformation(line);
            String value = document.get(range.getOffset(), range.getLength()).stripLeading();
            if (!value.isBlank() && !value.startsWith("//")) { return false; }
        }
        return true;
    }
}
