/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;

import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.ModifyMetadataService.WriteProject;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.Refusals;
import com.ditrix.edt.mcp.server.utils.XdtoWriteException;
import com.ditrix.edt.mcp.server.utils.TypeChangeDefaults;

public final class ModificationResult
{
    private ModificationResult() { }

    /**
     * Builds the success JSON for a completed modify (action / fqn / applied / persisted, the
     * normalization report and the confirmation message). Pure helper extracted from
     * {@link ModifyMetadataService#executeOnUiThread}; the same shape used by the form-member branch and
     * {@link XdtoModification#modifyXdtoMember} (neither of those ever cascades a namespace, so they use this overload).
     */
    static String buildModifiedResult(String normFqn, List<String> applied, boolean persisted,
        MdNameNormalizer.Report normReport)
    {
        return buildModifiedResult(normFqn, applied, persisted, normReport, List.of(), null,
            TypeChangeDefaults.Reset.NONE, List.of());
    }

    /**
     * The full variant: also says, in the confirmation MESSAGE only, what the writes of an adopted object
     * did in its extension block, or that they changed nothing (issues #709 / #710).
     */
    static String buildModifiedResult(String normFqn, List<String> applied, boolean persisted, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
        MdNameNormalizer.Report normReport, List<String> cascadedPackageNames,
        LocalizedWriteReport localizedReport, TypeChangeDefaults.Reset typeReset, List<String> adoptedNotes)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, ModifyMetadataService.VAL_MODIFIED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(normFqn)) //$NON-NLS-1$
            .put(ModifyMetadataService.KEY_APPLIED, applied)
            .put(ModifyMetadataService.KEY_PERSISTED, persisted);
        if (localizedReport != null)
        {
            localizedReport.addTo(result);
        }
        normReport.addTo(result);
        return result.put(McpKeys.MESSAGE,
            modifiedMessage(normFqn, applied, cascadedPackageNames, typeReset, adoptedNotes)).toJson();
    }

    /**
     * The confirmation MESSAGE of a completed modify: the applied properties, the namespace cascade when
     * there is one, and what a type change reset besides the type (issue #700). Package-visible for
     * tests.
     */
    public static String modifiedMessage(String normFqn, List<String> applied, List<String> cascadedPackageNames,
        TypeChangeDefaults.Reset typeReset)
    {
        return modifiedMessage(normFqn, applied, cascadedPackageNames, typeReset, List.of());
    }

    /**
     * The confirmation MESSAGE with what the writes of an adopted object did in its extension block, or
     * that they changed nothing (issues #709 / #710): a call whose every change leaves the object as it is
     * says so instead of naming applied properties. Package-visible for tests.
     */
    public static String modifiedMessage(String normFqn, List<String> applied, List<String> cascadedPackageNames,
        TypeChangeDefaults.Reset typeReset, List<String> adoptedNotes)
    {
        String message = applied.isEmpty() && !adoptedNotes.isEmpty()
            ? "Nothing was changed on " + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) //$NON-NLS-1$
            : ModifyMetadataService.MSG_MODIFIED_PREFIX + MetadataTypeUtils.toCanonicalEnglishFqn(normFqn) + " (" + String.join(", ", applied) + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        if (!cascadedPackageNames.isEmpty())
        {
            message += "; namespace propagated to " + cascadedPackageNames.size() //$NON-NLS-1$
                + " referencing package(s): " + String.join(", ", cascadedPackageNames); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (typeReset == TypeChangeDefaults.Reset.OWNER)
        {
            message += "; the type change also reset the properties that depend on the type, as EDT's " //$NON-NLS-1$
                + "designer does"; //$NON-NLS-1$
        }
        else if (typeReset == TypeChangeDefaults.Reset.REFERRERS)
        {
            message += "; the type change also reset the fill value of every editable object typed " //$NON-NLS-1$
                + "with it, as EDT's designer does"; //$NON-NLS-1$
        }
        if (!adoptedNotes.isEmpty())
        {
            message += "; " + String.join("; ", adoptedNotes); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return message;
    }

    static String propertyWriteFailure(Exception e)
    {
        String ready = XdtoWriteException.jsonOf(e);
        if (ready != null)
        {
            return ready;
        }
        Refusals.log("Error modifying metadata", e); //$NON-NLS-1$
        return ToolResult.error("Failed to modify: " + WriteProject.failureMessage(e)).toJson(); //$NON-NLS-1$
    }
}
