/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.CodeLocation;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ExactMatchInfo;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;
import com.ditrix.edt.mcp.server.utils.BslModuleModels;
import com.ditrix.edt.mcp.server.utils.BslModuleText;

/** Reads native search matches and counts failures by accessor. */
final class RenameMatchReader
{
    private static final String RESOLVE_MATCH_OBJECT_GET_FEATURE = "resolveMatchObject/getFeature/getTextOffset"; //$NON-NLS-1$


    int droppedMatchCount;
    private final Map<String, Integer> droppedMatchSites = new LinkedHashMap<>();
    private Exception firstDroppedMatchFailure;

    private ExactMatchInfo droppedMatch(String memberName, Exception failure)
    {
        droppedMatchCount++;
        droppedMatchSites.merge(memberName, 1, Integer::sum);
        if (firstDroppedMatchFailure == null) firstDroppedMatchFailure = failure;
        return null;
    }
    Map<String, ExactMatchInfo> toExactMatchMap(Collection<?> matches)
    {
        int droppedBefore = droppedMatchCount;
        Map<String, ExactMatchInfo> result = new HashMap<>();
        for (Object match : matches)
        {
            if (RenameReflection.isInstanceOf(match, "com._1c.g5.v8.dt.search.core.text.TextSearchFileMatch")) //$NON-NLS-1$
            {
                ExactMatchInfo info = createFileExactMatchInfo(match);
                if (info != null)
                {
                    IFile file = (IFile) RenameReflection.invokeNoArg(match, MetadataRenameService.GET_FILE);
                    int fileOffset = ((Number) RenameReflection.invokeNoArg(match, "getFileOffset")).intValue(); //$NON-NLS-1$
                    int textLength = textLength(match);
                    result.put(RenameEdits.getFileMatchKey(file, fileOffset, textLength), info);
                }
            }
            else if (RenameReflection.isInstanceOf(match, "com._1c.g5.v8.dt.search.core.text.TextSearchModelMatch")) //$NON-NLS-1$
            {
                ExactMatchInfo info = createModelExactMatchInfo(match);
                if (info != null)
                {
                    long objectId = ((Number) RenameReflection.invokeNoArg(match, "getObjectId")).longValue(); //$NON-NLS-1$
                    EStructuralFeature feature = (EStructuralFeature) RenameReflection.invokeNoArg(match, "getFeature"); //$NON-NLS-1$
                    int textOffset = ((Number) RenameReflection.invokeNoArg(match, "getTextOffset")).intValue(); //$NON-NLS-1$
                    int textLength = textLength(match);
                    result.put(RenameEdits.getModelMatchKey(objectId, feature, textOffset, textLength), info);
                }
            }
        }
        if (droppedMatchCount > droppedBefore)
        {
            Log.warning("Dropped " + (droppedMatchCount - droppedBefore)
                + " unreadable rename exact match(es): " + droppedMatchSites + "; " + firstDroppedMatchFailure);
        }
        return result;
    }

    private ExactMatchInfo createFileExactMatchInfo(Object match)
    {
        try
        {
            IFile file = (IFile) RenameReflection.invokeNoArg(match, MetadataRenameService.GET_FILE);
            if (file == null)
            {
                return droppedMatch("getFile/getLineNumber/getFileOffset", null);
            }
            int lineNumber = ((Number) RenameReflection.invokeNoArg(match, "getLineNumber")).intValue(); //$NON-NLS-1$
            String fqn = RenameBslSource.getBslFqn(file);
            String project = file.getProject().getName();
            BslModuleText.OffsetText source = BslModuleText.readOffsetText(file);
            String content = source.text();
            int fileOffset = ((Number) RenameReflection.invokeNoArg(match, "getFileOffset")).intValue(); //$NON-NLS-1$
            int columnNumber = RenameBslSource.computeColumnNumber(content, source.at(fileOffset));
            String codeContext = RenameBslSource.extractContext(content, lineNumber);
            String methodName = null;
            Module module = BslModuleModels.loadModule(file);
            if (module != null)
            {
                methodName = RenameBslSource.findContainingMethodAst(module, lineNumber);
            }
            if (methodName == null)
            {
                methodName = RenameBslSource.findContainingMethodText(content, lineNumber);
            }
            return new ExactMatchInfo(file.getFullPath().toString(), fileOffset,
                new CodeLocation(fqn, project, lineNumber, columnNumber, codeContext, methodName,
                    RenameBslSource.sourceLine(content, source.at(fileOffset), textLength(match))));
        }
        catch (Exception e)
        {
            return droppedMatch("getFile/getLineNumber/getFileOffset", e);
        }
    }

    private static int textLength(Object match)
    {
        return ((Number) RenameReflection.invokeNoArg(match, "getTextLength")).intValue(); //$NON-NLS-1$
    }

    private ExactMatchInfo createModelExactMatchInfo(Object match)
    {
        try
        {
            Object optional = RenameReflection.invokeNoArg(match, "resolveMatchObject"); //$NON-NLS-1$
            boolean present = Boolean.TRUE.equals(RenameReflection.invokeNoArg(optional, "isPresent")); //$NON-NLS-1$
            if (!present)
            {
                return droppedMatch(RESOLVE_MATCH_OBJECT_GET_FEATURE, null);
            }
            Object resolved = RenameReflection.invokeNoArg(optional, "get"); //$NON-NLS-1$
            if (!(resolved instanceof EObject object))
            {
                return droppedMatch(RESOLVE_MATCH_OBJECT_GET_FEATURE, null);
            }
            EStructuralFeature feature = (EStructuralFeature) RenameReflection.invokeNoArg(match, "getFeature"); //$NON-NLS-1$
            String content = RenameEdits.getFeatureText(object, feature);
            if (content == null)
            {
                return droppedMatch(RESOLVE_MATCH_OBJECT_GET_FEATURE, null);
            }
            int textOffset = ((Number) RenameReflection.invokeNoArg(match, "getTextOffset")).intValue(); //$NON-NLS-1$
            int lineNumber = RenameBslSource.computeLineNumber(content, textOffset);
            int columnNumber = RenameBslSource.computeColumnNumber(content, textOffset);
            String project = object instanceof IBmObject bmObject ? bmObject.bmGetEngine().getId() : null;
            String fqn = object instanceof IBmObject bmObject ? BmObjectAddress.topFqnOrNull(bmObject) : null;
            return new ExactMatchInfo(null, textOffset,
                new CodeLocation(fqn, project, lineNumber, columnNumber, RenameBslSource.extractContext(content, lineNumber), null,
                    RenameBslSource.sourceLine(content, textOffset, textLength(match))));
        }
        catch (Exception e)
        {
            return droppedMatch(RESOLVE_MATCH_OBJECT_GET_FEATURE, e);
        }
    }
}
