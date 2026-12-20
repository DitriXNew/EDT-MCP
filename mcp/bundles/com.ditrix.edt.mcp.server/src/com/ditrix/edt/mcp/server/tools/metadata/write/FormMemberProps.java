/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.List;
import java.util.Locale;

import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValueTypePolicy;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.google.gson.JsonObject;

/**
 * The parsed creation-time properties of a form member: the title (+ language), the parent to
 * nest under, and the binding target (a Field's dataPath/attribute, a Button's command, or a
 * Group's kind).
 */
final class FormMemberProps
{
    private static final String TITLE = "title"; //$NON-NLS-1$

    String titleVal;
    String titleLang;
    String parentName;
    String bindTarget;

    /**
     * Parses the form-member {@code properties} array into this request, applying the 'ё'->'е'
     * report to the title. Side-effect-free apart from filling this request: returns a JSON error
     * string when a property is malformed, unsupported, or (for {@code type}) used on a non-Group,
     * or {@code null} on success.
     */
    String parse(List<JsonObject> properties, FormElementWriter.Kind kind,
        MdNameNormalizer.Report normReport)
    {
        for (JsonObject prop : properties)
        {
            String pName = CreateMetadataService.asString(prop.get("name")); //$NON-NLS-1$
            if (pName == null || pName.isEmpty())
            {
                return ToolResult.error(CreateMetadataService.ERR_PROPERTY_NEEDS_NAME).toJson();
            }
            String refusal = formCreationRefusal(prop, pName, kind);
            if (refusal != null) return refusal;
            String error = applyFormProperty(prop, pName, kind, normReport);
            if (error != null) return error;
        }
        return null;
    }

    private static String formCreationRefusal(JsonObject prop, String pName, FormElementWriter.Kind kind)
    {
        if ((kind == FormElementWriter.Kind.PARAMETER || kind == FormElementWriter.Kind.ATTRIBUTE)
            && ("valueType".equalsIgnoreCase(pName) || "type".equalsIgnoreCase(pName))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return ToolResult.error(FormValueTypePolicy.creationRefusal(prop.get(CreateMetadataService.KEY_VALUE),
                kind == FormElementWriter.Kind.PARAMETER)).toJson();
        }
        // A COLUMN accepts only a title. Its owner comes from the FQN, it is not a visual item so
        // it nests under nothing, and it binds to nothing - every other property would be parsed,
        // stored and then never applied by createColumn, reporting success for a discarded
        // request. Refused HERE so there is one place to keep right (issue #295 review).
        if (kind == FormElementWriter.Kind.COLUMN && !TITLE.equalsIgnoreCase(pName))
        {
            return ToolResult.error(CreateMetadataService.ERR_PROPERTY_PREFIX + pName + "' does not apply to an " //$NON-NLS-1$
                + "attribute column. A column takes only 'title': its owner is the attribute " //$NON-NLS-1$
                + "named in the FQN, and its data type is set afterwards with modify_metadata.") //$NON-NLS-1$
                .toJson();
        }
        // A PARAMETER takes NOTHING at creation, for the same reason a column takes only a
        // title: the platform type has exactly name / valueType / keyParameter / comment, it
        // nests under nothing and binds to nothing, so every property here would be parsed,
        // stored and then never applied - a success reported for a discarded request.
        if (kind == FormElementWriter.Kind.PARAMETER)
        {
            return ToolResult.error(CreateMetadataService.ERR_PROPERTY_PREFIX + pName + "' does not apply to a form " //$NON-NLS-1$
                + "parameter at creation. Create it bare, then set 'valueType' (the same " //$NON-NLS-1$
                + "{types:[...]} vocabulary an attribute takes), 'keyParameter' or 'comment' " //$NON-NLS-1$
                + "with modify_metadata. A parameter has no title and no parent.").toJson(); //$NON-NLS-1$
        }
        return null;
    }

    private String applyFormProperty(JsonObject prop, String pName, FormElementWriter.Kind kind,
        MdNameNormalizer.Report normReport)
    {
        switch (pName.toLowerCase(Locale.ROOT))
        {
            case TITLE:
                if (titleVal != null)
                {
                    // Only one title reaches the form writers; a second one was silently dropped (issue #1401).
                    return ToolResult.error("A form element takes one 'title' at creation. Create it with one, " //$NON-NLS-1$
                        + "then add the other languages with modify_metadata on the new element. Nothing was " //$NON-NLS-1$
                        + "created.").toJson(); //$NON-NLS-1$
                }
                this.titleVal = normReport.apply(TITLE, CreateMetadataService.asString(prop.get(CreateMetadataService.KEY_VALUE)));
                this.titleLang = CreateMetadataService.asString(prop.get(CreateMetadataService.KEY_LANGUAGE));
                break;
            case "parent": //$NON-NLS-1$
                this.parentName = CreateMetadataService.asString(prop.get(CreateMetadataService.KEY_VALUE));
                break;
            case "type": //$NON-NLS-1$
                if (kind != FormElementWriter.Kind.GROUP)
                {
                    return ToolResult.error("Property 'type' is supported at creation only for " //$NON-NLS-1$
                        + "a form Group (the group kind, e.g. Popup or Pages). Set other " //$NON-NLS-1$
                        + "elements' types via modify_metadata.").toJson(); //$NON-NLS-1$
                }
                this.bindTarget = CreateMetadataService.asString(prop.get(CreateMetadataService.KEY_VALUE));
                break;
            case "datapath": //$NON-NLS-1$
            case "attribute": //$NON-NLS-1$
            case "command": //$NON-NLS-1$
                this.bindTarget = CreateMetadataService.asString(prop.get(CreateMetadataService.KEY_VALUE));
                break;
            default:
                return ToolResult.error(CreateMetadataService.ERR_PROPERTY_PREFIX + pName + "' is not supported for a form " //$NON-NLS-1$
                    + "element. This version applies: title (with optional language), parent " //$NON-NLS-1$
                    + "(nest a visual item), dataPath/attribute (a Field's bound attribute), " //$NON-NLS-1$
                    + "command (a Button's bound command), type (a Group's kind). Set other " //$NON-NLS-1$
                    + "properties via modify_metadata.").toJson(); //$NON-NLS-1$
        }
        return null;
    }
}
