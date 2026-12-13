/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import static com.ditrix.edt.mcp.server.tools.rename.RenameChangeIdentity.identityPart;
import static com.ditrix.edt.mcp.server.tools.rename.RenameChangeIdentity.stableAffectedObjectsIdentity;
import static com.ditrix.edt.mcp.server.tools.rename.RenameChangeIdentity.stableTargetIdentity;
import static com.ditrix.edt.mcp.server.tools.rename.RenameChangeIdentity.stableTextEditIdentity;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.text.edits.TextEdit;

import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;
import com.ditrix.edt.mcp.server.tools.rename.MetadataRenameService.ChangePointIdentity;

/** Inspects native change targets and extracts their leaf edits and stable identities. */
final class RenameEdits
{
    private RenameEdits()
    {
    }

    static boolean isCustomSourceFileChange(Change change)
    {
        return RenameReflection.isInstanceOf(change, "com._1c.g5.v8.dt.lcore.refactoring.CustomSourceFileChange") //$NON-NLS-1$
            && !RenameBslSource.isFullTextSearchSourceFileChange(change);
    }

    static boolean containsOffset(TextEdit edit, int offset)
    {
        if (edit == null || edit.getOffset() < 0)
        {
            return false;
        }
        int start = edit.getOffset();
        int end = edit.getLength() > 0 ? start + edit.getLength() : start + 1;
        return offset >= start && offset < end;
    }

    static String getFileMatchKey(IFile file, int offset, int length)
    {
        return file.getFullPath().toString() + "[" + offset + "," + length + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    static String getModelMatchKey(long objectId, EStructuralFeature feature, int offset, int length)
    {
        return "(" + objectId + "," + feature.getFeatureID() + ")[" + offset + "," + length + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    static List<TextEdit> getLeafEdits(TextEdit edit)
    {
        List<TextEdit> result = new ArrayList<>();
        collectLeafEdits(edit, result);
        return result;
    }

    private static void collectLeafEdits(TextEdit edit, List<TextEdit> result)
    {
        if (edit == null)
        {
            return;
        }
        TextEdit[] children = edit.getChildren();
        if (children == null || children.length == 0)
        {
            if (edit.getOffset() >= 0 && edit.getLength() >= 0)
            {
                result.add(edit);
            }
            return;
        }
        for (TextEdit child : children)
        {
            collectLeafEdits(child, result);
        }
    }

    static EStructuralFeature getBmChangeFeature(BmObjectTextContentChange<?> change)
    {
        Object feature = RenameReflection.getFieldValue(change, "feature"); //$NON-NLS-1$
        return feature instanceof EStructuralFeature structuralFeature ? structuralFeature : null;
    }

    static String getFeatureText(EObject object, EStructuralFeature feature)
    {
        Object value = object.eGet(feature);
        return value instanceof String text ? text : null;
    }

    /**
     * Builds the signature-only identity for one native leaf. The concrete change class says which
     * operation implementation will run; the stable target says what it will edit. Text-edit shape
     * and the BM feature refine that target when one object owns several independent edits. No Java
     * object identity, {@code hashCode()} or arbitrary {@code toString()} value is accepted because a
     * confirm rebuild allocates a fresh change tree.
     */
    static ChangePointIdentity changePointIdentity(Change change)
    {
        String changeClass = change.getClass().getName();
        String targetIdentity = stableTargetIdentity(RenameReflection.invokeNoArg(change, "getModifiedElement")); //$NON-NLS-1$
        if (targetIdentity == null)
        {
            targetIdentity = stableAffectedObjectsIdentity(RenameReflection.invokeNoArg(change, "getAffectedObjects")); //$NON-NLS-1$
        }
        if (targetIdentity == null)
        {
            return new ChangePointIdentity(null);
        }

        StringBuilder stableValue = new StringBuilder();
        stableValue.append(identityPart("changeClass", changeClass)) //$NON-NLS-1$
            .append(identityPart("target", targetIdentity)); //$NON-NLS-1$
        if (change instanceof BmObjectTextContentChange<?> bmChange)
        {
            EStructuralFeature feature = getBmChangeFeature(bmChange);
            if (feature != null)
            {
                String featureOwner = feature.getEContainingClass() != null
                    ? feature.getEContainingClass().getName() : ""; //$NON-NLS-1$
                stableValue.append(identityPart("feature", featureOwner + "." + feature.getName())); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        TextEdit edit = getChangeEdit(change);
        if (edit != null)
        {
            stableValue.append(identityPart("edit", stableTextEditIdentity(edit))); //$NON-NLS-1$
        }
        return new ChangePointIdentity(stableValue.toString());
    }

    static IFile getIFile(Change change)
    {
        Object modifiedElement = RenameReflection.invokeNoArg(change, "getModifiedElement"); //$NON-NLS-1$
        IFile file = getIFileFromModifiedElement(modifiedElement);
        if (file != null)
        {
            return file;
        }
        Object affected = RenameReflection.invokeNoArg(change, "getAffectedObjects"); //$NON-NLS-1$
        Object[] affectedObjects = affected instanceof Object[] ? (Object[]) affected : null;
        if (affectedObjects != null && affectedObjects.length == 1 && affectedObjects[0] instanceof IFile affectedFile)
        {
            return affectedFile;
        }
        return null;
    }

    private static IFile getIFileFromModifiedElement(Object modifiedElement)
    {
        if (modifiedElement == null)
        {
            return null;
        }
        Object fileObject = RenameReflection.invokeNoArg(modifiedElement, MetadataRenameService.GET_FILE);
        return fileObject instanceof IFile file ? file : null;
    }

    static TextEdit getChangeEdit(Change change)
    {
        Object edit = RenameReflection.invokeNoArg(change, "getEdit"); //$NON-NLS-1$
        return edit instanceof TextEdit textEdit ? textEdit : null;
    }
}
