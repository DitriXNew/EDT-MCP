// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import org.eclipse.core.commands.*;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.ui.handlers.HandlerUtil;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService.Location;

public final class FindSimilarHandler extends AbstractHandler {
    @Override public Object execute(ExecutionEvent event) {
        if (!org.eclipse.ui.PlatformUI.isWorkbenchRunning()) { return null; }
        var editor = HandlerUtil.getActiveEditor(event);
        var file = SemanticUi.file(editor);
        if (file == null || !(HandlerUtil.getCurrentSelection(event) instanceof ITextSelection selection)) { return null; }
        String comment = SimilarQuery.comment(selection.getText());
        if (selection.getLength() > 0 && editor instanceof org.eclipse.ui.texteditor.ITextEditor textEditor) {
            var document = textEditor.getDocumentProvider().getDocument(editor.getEditorInput());
            try {
                int first = selection.getStartLine();
                int last = document.getLineOfOffset(selection.getOffset() + selection.getLength() - 1);
                boolean commentLines = true;
                for (int line = first; line <= last; line++) {
                    var range = document.getLineInformation(line);
                    String value = document.get(range.getOffset(), range.getLength()).stripLeading();
                    if (!value.isBlank() && !value.startsWith("//")) { commentLines = false; break; }
                }
                comment = commentLines ? selection.getText().strip().replaceAll("(?m)^\\s*//\\s*", "").strip() : null;
                if (comment != null && comment.isBlank()) { comment = null; }
            } catch (org.eclipse.jface.text.BadLocationException ignored) { /* Fall back to saved method. */ }
        }
        if (comment == null && editor.isDirty()) {
            org.eclipse.jface.dialogs.MessageDialog.openInformation(editor.getSite().getShell(),
                UiMessages.text("similar"), UiMessages.text("saveBeforeSimilar"));
            return null;
        }
        var view = SemanticUi.show(HandlerUtil.getActiveWorkbenchWindow(event));
        if (view != null) {
            String project = file.getProject().getName();
            String path = file.getProjectRelativePath().removeFirstSegments(1).toPortableString();
            // A code selection uses the enclosing saved method, never the selected code.
            view.similar(project, comment, new Location(project, path, selection.getStartLine() + 1, selection.getEndLine() + 1));
        }
        return null;
    }
}
