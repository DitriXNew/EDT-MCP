/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.RootClassification;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.TargetKind;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.Failure;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.FailureCode;

/** Recognizes form roots and metadata member kinds and explains unsupported target shapes. */
final class DcsTargetRootKinds
{
    private DcsTargetRootKinds() { }

    static RootClassification classifyForm(String normalized)
    {
        if (FormAddress.isNestedForm(normalized))
        {
            return RootClassification.failed(new Failure(FailureCode.UNSUPPORTED_ROOT, normalized, null,
                FormAddress.notSupportedYet("the data composition schema tools")));
        }
        String formPath = FormMemberAddress.parseFormPath(normalized);
        if (formPath != null)
        {
            return RootClassification.success(TargetKind.FORM, normalized, null);
        }

        FormElementWriter.FormMemberRef ref = FormMemberAddress.parse(normalized);
        if (ref != null && !ref.isAttributeColumn() && !ref.isItemLevel()
            && FormKindTokens.kindForToken(ref.kindToken) == FormElementWriter.Kind.ATTRIBUTE)
        {
            return RootClassification.success(TargetKind.DYNAMIC_LIST, normalized, ref);
        }
        return RootClassification.failed(new Failure(FailureCode.UNSUPPORTED_ROOT, normalized, null,
            unsupportedRootMessage(normalized)));
    }
    static boolean isNestedKind(String token, String english)
    {
        MetadataTypeUtils.NestedKindInfo info = MetadataTypeUtils.resolveNestedKind(token);
        return info != null && english.equals(info.getEnglish());
    }

    static String unsupportedRootMessage(String fqn)
    {
        if (fqn != null)
        {
            String[] parts = fqn.split("\\.", -1); //$NON-NLS-1$
            String englishType = parts.length == 0 ? null
                : MetadataTypeUtils.toEnglishSingular(parts[0]);
            if (parts.length == 2 && "ExternalDataProcessor".equals(englishType)) //$NON-NLS-1$
            {
                return "FQN '" + fqn + "' is not a supported main-DCS root: an " //$NON-NLS-1$ //$NON-NLS-2$
                    + "ExternalDataProcessor has owned DCS templates but no main DCS. Use " //$NON-NLS-1$
                    + "ExternalDataProcessor.<Name>.Template.<Name> instead."; //$NON-NLS-1$
            }
        }
        return "FQN '" + fqn + "' is not a supported DCS root. Use Report.<Name>, " //$NON-NLS-1$ //$NON-NLS-2$
            + "ExternalReport.<Name>, CommonTemplate.<Name>, " //$NON-NLS-1$
            + "<Type>.<Owner>.Template.<Name>, or " //$NON-NLS-1$
            + "<Type>.<Owner>.Form.<Name> (for conditional appearance), or " //$NON-NLS-1$
            + "<Type>.<Owner>.Form.<Name>.Attribute.<Name> (for a dynamic list)."; //$NON-NLS-1$
    }
}
