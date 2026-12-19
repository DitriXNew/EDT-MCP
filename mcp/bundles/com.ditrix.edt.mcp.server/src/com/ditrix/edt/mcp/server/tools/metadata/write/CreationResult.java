/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EClass;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;

/** Builds the canonical success response, including locale and template details. */
public final class CreationResult
{
    private CreationResult() {}

    static String success(SuccessInfo info, String templateFilePath)
    {
        ToolResult result = ToolResult.success()
            .put(McpKeys.ACTION, VAL_CREATED)
            .put("fqn", MetadataTypeUtils.toCanonicalEnglishFqn(info.fqn)) //$NON-NLS-1$
            .put("kind", info.kind != null ? info.kind.getName() : null) //$NON-NLS-1$
            .put("name", info.name) //$NON-NLS-1$
            .put(KEY_PERSISTED, info.persisted);
        addSynonymDetails(result, info);
        if (info.typeSpecific != null)
        {
            if (info.typeSpecific.commonModuleFlags != null)
            {
                result.put(KEY_COMMON_MODULE_KIND, info.typeSpecific.commonModuleFlags.kind.token());
            }
            if (info.typeSpecific.xdtoNamespace != null)
            {
                result.put(KEY_TARGET_NAMESPACE, info.typeSpecific.xdtoNamespace);
            }
        }
        info.normReport.addTo(result);
        String created = MetadataTypeUtils.toCanonicalEnglishFqn(info.fqn);
        String message = "Created " + created + templateNote(info.kind, info.props, created) //$NON-NLS-1$
            + writerNote(info.props) + moduleNote(info.kind, info.name);
        if (templateFilePath != null)
        {
            result.put("templateFilePath", templateFilePath); //$NON-NLS-1$
            message += info.persisted
                ? ". Create missing parent folders, copy the file to templateFilePath without overwriting, then refresh the project in EDT." //$NON-NLS-1$
                : ". Disk export is unconfirmed. Wait for successful export before copying to templateFilePath, then refresh EDT."; //$NON-NLS-1$
        }
        if (info.props.setAsDefault && info.kind != null && MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(info.kind))
        {
            result.put(KEY_SET_AS_DEFAULT, true);
        }
        return result
            .put(McpKeys.MESSAGE, message)
            .toJson();
    }

    private static void addSynonymDetails(ToolResult result, SuccessInfo info)
    {
        if (info.props.synonym != null && !info.props.synonym.isEmpty() && info.synonymLanguage != null)
        {
            result.put(KEY_SYNONYM, info.props.synonym).put(KEY_LANGUAGE, info.synonymLanguage);
            if (info.localesMissing != null)
            {
                result.put(KEY_LOCALES_MISSING, info.localesMissing);
            }
            if (info.localeUnused)
            {
                result.put(KEY_LOCALE_UNUSED, true);
            }
        }
    }

    /** A new common module has no Module.bsl yet; empty for any other kind. */
    static String moduleNote(EClass kind, String name)
    {
        return kind == MdClassPackage.Literals.COMMON_MODULE
            ? ". Its module has no source file yet: create CommonModules/" + name //$NON-NLS-1$
                + "/Module.bsl with write_module_source mode=replace" : ""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** Names the properties a subsystem create set by modify_metadata's rules (issue #930); empty when none. */
    static String writerNote(Props props)
    {
        List<String> names = new ArrayList<>();
        for (MetadataPropertyApplier.PreparedChange change : props.writerChanges)
        {
            String name = change.feature().getName();
            if (!names.contains(name))
            {
                names.add(name);
            }
        }
        return names.isEmpty() ? "" : "; set " + String.join(", ", names); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    /**
     * Names the content type a new template got - the type is not echoed elsewhere, and an omitted
     * templateType silently means SpreadsheetDocument - and the main-schema assignment (issue #919).
     */
    public static String templateNote(EClass kind, Props props, String createdFqn)
    {
        if (kind == null || !MdClassPackage.Literals.BASIC_TEMPLATE.isSuperTypeOf(kind))
        {
            return ""; //$NON-NLS-1$
        }
        TemplateType type = props.templateType == null ? TemplateType.SPREADSHEET_DOCUMENT : props.templateType;
        String note = " (templateType " + type.getLiteral() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        if (props.setAsDefault)
        {
            String owner = createdFqn.substring(0, createdFqn.lastIndexOf('.', createdFqn.lastIndexOf('.') - 1));
            note += ", set as the main data composition schema of " + owner; //$NON-NLS-1$
        }
        return note;
    }
}
