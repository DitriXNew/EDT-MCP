/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.text.edits.TextEdit;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ExactMatchInfo;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;

/** Joins file and model text edits with exact references found by Xtext. */
final class RenameReferenceMatches
{
    private RenameReferenceMatches()
    {
    }

    static List<ExactMatchInfo> findExactMatchInfos(Change change, Map<String, ExactMatchInfo> exactMatches)
    {
        if (exactMatches == null || exactMatches.isEmpty())
        {
            return List.of();
        }
        Map<String, ExactMatchInfo> matches = new LinkedHashMap<>();
        if (change instanceof BmObjectTextContentChange<?> bmChange)
        {
            Object modifiedElement = bmChange.getModifiedElement();
            if (modifiedElement instanceof IBmObject bmObject)
            {
                collectBmChangeMatches(bmChange, bmObject, exactMatches, matches);
            }
        }
        IFile file = RenameEdits.getIFile(change);
        TextEdit edit = RenameEdits.getChangeEdit(change);
        if (file != null && edit != null)
        {
            collectFileChangeMatches(file, edit, exactMatches, matches);
        }
        return new ArrayList<>(matches.values());
    }

    /**
     * Collects the exact matches that belong to a {@link BmObjectTextContentChange}: model matches
     * keyed by (object, feature, offset, length) and, for top targets only, file-backed matches whose
     * project / FQN equal the change's and whose offset falls inside a leaf edit. Pure lookup - adds the
     * hits into {@code matches} keyed by their identity (no model mutation).
     */
    private static void collectBmChangeMatches(BmObjectTextContentChange<?> bmChange, IBmObject bmObject,
        Map<String, ExactMatchInfo> exactMatches, Map<String, ExactMatchInfo> matches)
    {
        EStructuralFeature feature = RenameEdits.getBmChangeFeature(bmChange);
        if (feature != null)
        {
            collectBmModelKeyMatches(bmChange, bmObject, feature, exactMatches, matches);
        }
        collectBmFileOffsetMatches(bmChange, bmObject, exactMatches, matches);
    }

    /**
     * Adds the file-backed exact matches whose (object, feature, offset, length) key equals a leaf edit
     * of the BM change. Pure lookup - no model mutation.
     */
    private static void collectBmModelKeyMatches(BmObjectTextContentChange<?> bmChange, IBmObject bmObject,
        EStructuralFeature feature, Map<String, ExactMatchInfo> exactMatches, Map<String, ExactMatchInfo> matches)
    {
        for (TextEdit leafEdit : RenameEdits.getLeafEdits(bmChange.getEdit()))
        {
            ExactMatchInfo info = exactMatches.get(RenameEdits.getModelMatchKey(bmObject.bmGetId(), feature,
                leafEdit.getOffset(), leafEdit.getLength()));
            if (info != null)
            {
                matches.put(getExactMatchIdentity(info), info);
            }
        }
    }

    /**
     * Adds the file-backed exact matches for a top BM target whose project / FQN equal the change's
     * and whose offset falls inside a leaf edit. Contained model text has no BSL file offsets. Pure lookup - no model mutation.
     */
    private static void collectBmFileOffsetMatches(BmObjectTextContentChange<?> bmChange, IBmObject bmObject,
        Map<String, ExactMatchInfo> exactMatches, Map<String, ExactMatchInfo> matches)
    {
        // A BSL file offset cannot locate text in a contained model object's feature.
        if (!bmObject.bmIsTop())
        {
            return;
        }
        String projectName = bmChange.getProjectName();
        String objectFqn = BmObjectAddress.topFqnOrNull(bmObject);
        for (ExactMatchInfo info : exactMatches.values()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (info == null || info.filePath == null)
            {
                continue;
            }
            if (!Objects.equals(info.project, projectName) || !Objects.equals(info.fqn, objectFqn))
            {
                continue;
            }
            for (TextEdit leafEdit : RenameEdits.getLeafEdits(bmChange.getEdit()))
            {
                if (RenameEdits.containsOffset(leafEdit, info.matchOffset))
                {
                    matches.put(getExactMatchIdentity(info), info);
                    break;
                }
            }
        }
    }

    /**
     * Collects the exact matches that belong to a plain source-file change: file-backed matches whose
     * path equals {@code file} and whose offset falls inside one of the change's leaf edits. Pure
     * lookup - adds the hits into {@code matches} keyed by their identity (no model mutation).
     */
    private static void collectFileChangeMatches(IFile file, TextEdit edit,
        Map<String, ExactMatchInfo> exactMatches, Map<String, ExactMatchInfo> matches)
    {
        for (ExactMatchInfo info : exactMatches.values())
        {
            if (info == null || info.filePath == null || !info.filePath.equals(file.getFullPath().toString()))
            {
                continue;
            }
            for (TextEdit leafEdit : RenameEdits.getLeafEdits(edit))
            {
                if (RenameEdits.containsOffset(leafEdit, info.matchOffset))
                {
                    matches.put(getExactMatchIdentity(info), info);
                    break;
                }
            }
        }
    }

    static void logPreviewMapping(Change change, String fqn, String project, int exactMatchesCount)
    {
        if (change == null)
        {
            return;
        }
        try
        {
            if (!RenameEdits.isCustomSourceFileChange(change) || exactMatchesCount != 0)
            {
                return;
            }
            int leafEditsCount = 0;
            StringBuilder offsets = new StringBuilder();
            TextEdit edit = RenameEdits.getChangeEdit(change);
            if (edit != null)
            {
                List<TextEdit> leafEdits = RenameEdits.getLeafEdits(edit);
                leafEditsCount = leafEdits.size();
                for (TextEdit leafEdit : leafEdits)
                {
                    if (offsets.length() > 0)
                    {
                        offsets.append(';');
                    }
                    offsets.append(leafEdit.getOffset()).append(',').append(leafEdit.getLength());
                }
            }
            IFile file = RenameEdits.getIFile(change);
            String filePath = file != null ? file.getFullPath().toString() : null;
            Log.info("rename_metadata_object: preview mapping custom changeType=" + change.getClass().getSimpleName() //$NON-NLS-1$
                + ", exactMatches=" + exactMatchesCount //$NON-NLS-1$
                + ", leafEdits=" + leafEditsCount //$NON-NLS-1$
                + ", offsets=" + offsets //$NON-NLS-1$
                + ", project=" + project //$NON-NLS-1$
                + ", fqn=" + fqn //$NON-NLS-1$
                + ", file=" + filePath //$NON-NLS-1$
                + ", name=" + change.getName()); //$NON-NLS-1$
        }
        catch (Exception e)
        {
            Log.error("Error logging preview mapping diagnostics", e); //$NON-NLS-1$
        }
    }

    private static String getExactMatchIdentity(ExactMatchInfo info)
    {
        return info.project + "|" + info.fqn + "|" + info.matchOffset; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
