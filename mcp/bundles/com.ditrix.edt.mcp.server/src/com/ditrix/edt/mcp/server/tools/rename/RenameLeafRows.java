/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.text.edits.TextEdit;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePoint;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.CodeLocation;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ExactMatchInfo;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.LeafScan;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ScanContext;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.BslModuleText;

/** Maps a native leaf to the source rows shown in its preview. */
final class RenameLeafRows
{
    private RenameLeafRows()
    {
    }

    /** Emits one change point per resolved exact-match, defaulting fqn/project to the leaf context. */
    static void addExactMatchChangePoints(Change change, int leafIndex, LeafScan scan,
        List<ExactMatchInfo> exactMatchInfos, ScanContext ctx)
    {
        for (ExactMatchInfo exactMatch : exactMatchInfos)
        {
            String exactFqn = exactMatch.fqn != null ? exactMatch.fqn : scan.fqn;
            String exactProject = exactMatch.project != null ? exactMatch.project : scan.project;
            ctx.result().add(new ChangePoint(
                leafIndex, MetadataRenameService.BSL_REF, RenameTextOccurrences.changeKind(change),
                change.getName(), ctx.optional(), change.isEnabled(),
                Boolean.valueOf(ctx.nativeItemChecked()),
                new CodeLocation(exactFqn, exactProject, exactMatch.lineNumber, exactMatch.columnNumber,
                    exactMatch.codeContext, exactMatch.methodName), scan.signatureIdentity));
        }
    }

    /**
     * Extracts line/column/context for a BM model text-content change, refining scan.fqn/project and
     * adding one change point per leaf edit. Swallows extraction errors exactly as before (logs only).
     */
    static void scanBmTextContentChange(Change change, BmObjectTextContentChange<?> bmChange, int leafIndex,
        LeafScan scan, ScanContext ctx)
    {
        try
        {
            scan.project = bmChange.getProjectName();
            Object modifiedElement = bmChange.getModifiedElement();
            EObject bmObj = modifiedElement instanceof EObject ? (EObject) modifiedElement : null;
            if (modifiedElement instanceof IBmObject ibm)
            {
                // The owning top's BM FQN, as before #790: it enters the canonical signature, so the
                // metadata address is applied only where the row is rendered.
                scan.fqn = BmObjectAddress.topFqnOrNull(ibm);
            }
            String content = bmChange.getCurrentContent(new NullProgressMonitor());
            TextEdit edit = bmChange.getEdit();
            if (content != null && !content.isEmpty() && edit != null)
            {
                List<TextEdit> leafEdits = RenameEdits.getLeafEdits(edit);
                if (!leafEdits.isEmpty())
                {
                    Module module = bmObj instanceof Module bslModule ? bslModule : null;
                    addLeafEditChangePoints(change, leafIndex, scan, leafEdits, content, module, ctx);
                    scan.addedFallbackChange = true;
                }
            }
        }
        catch (Exception e)
        {
            Log.error("Error extracting BSL change location", e); //$NON-NLS-1$
        }
    }

    /**
     * Extracts line/column/context for a source-file change, refining scan.fqn/project and adding one
     * change point per leaf edit. Swallows extraction errors exactly as before (logs only).
     */
    static void scanSourceFileChange(Change change, int leafIndex, LeafScan scan, ScanContext ctx)
    {
        try
        {
            IFile file = RenameEdits.getIFile(change);
            if (file != null)
            {
                scan.project = file.getProject().getName();
                String resolvedFqn = RenameBslSource.getBslFqn(file);
                if (resolvedFqn != null && !resolvedFqn.isEmpty())
                {
                    scan.fqn = resolvedFqn;
                }
                String content = BslModuleText.readFileText(file);
                TextEdit edit = RenameEdits.getChangeEdit(change);
                if (content != null && !content.isEmpty() && edit != null)
                {
                    List<TextEdit> leafEdits = RenameEdits.getLeafEdits(edit);
                    if (!leafEdits.isEmpty())
                    {
                        Module module = BslModuleModels.loadModule(file);
                        addLeafEditChangePoints(change, leafIndex, scan, leafEdits, content, module, ctx);
                        scan.addedFallbackChange = true;
                    }
                }
            }
        }
        catch (Exception e)
        {
            Log.error("Error extracting source file change location", e); //$NON-NLS-1$
        }
    }

    /**
     * Shared leaf-edit loop: for each edit computes line/column/context and the containing method, then
     * appends a change point carrying the leaf's shared global index and the refined fqn/project.
     */
    private static void addLeafEditChangePoints(Change change, int leafIndex, LeafScan scan, List<TextEdit> leafEdits,
        String content, Module module, ScanContext ctx)
    {
        for (TextEdit leafEdit : leafEdits)
        {
            int matchedLineNumber = RenameBslSource.computeLineNumber(content, leafEdit.getOffset());
            int matchedColumnNumber = RenameBslSource.computeColumnNumber(content, leafEdit.getOffset());
            String matchedCodeContext = RenameBslSource.extractContext(content, matchedLineNumber);
            String matchedMethodName = RenameBslSource.resolveContainingMethod(module, content, matchedLineNumber);
            ctx.result().add(new ChangePoint(
                leafIndex, MetadataRenameService.BSL_REF, RenameTextOccurrences.changeKind(change),
                change.getName(), ctx.optional(), change.isEnabled(),
                Boolean.valueOf(ctx.nativeItemChecked()),
                new CodeLocation(scan.fqn, scan.project, matchedLineNumber, matchedColumnNumber,
                    matchedCodeContext, matchedMethodName), scan.signatureIdentity));
        }
    }
}
