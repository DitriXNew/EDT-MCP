/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EcorePackage;

import com.ditrix.edt.mcp.server.utils.DcsRootReader.Result;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com.ditrix.edt.mcp.server.utils.DcsTargetResolver.Target;

/** Resolves the lazy schema and validates that its type and attachment match the target. */
final class DcsSchemaReader
{
    private DcsSchemaReader() { }

    static Result content(BasicTemplate template, Target target)
    {
        EObject content = template.getTemplate();
        // A template DECLARED as a DCS whose content resource has not been materialized yet answers
        // with an unresolved placeholder (eClass degrades to the bare EObject), not null. That is an
        // EMPTY schema - render it as such rather than refusing to read it.
        if (content != null && !(content instanceof DataCompositionSchema)
            && template.getTemplateType() == TemplateType.DATA_COMPOSITION_SCHEMA
            && (content.eIsProxy() || content.eClass() == EcorePackage.Literals.EOBJECT))
        {
            content = null;
        }
        return validate(template, target, content);
    }

    private static Result validate(BasicTemplate template, Target target, EObject content)
    {
        if (content != null && !(content instanceof DataCompositionSchema))
        {
            return Result.failure("DCS root '" + target.normalizedRootFqn() + "' now contains '" //$NON-NLS-1$ //$NON-NLS-2$
                + content.eClass().getName() + "', not DataCompositionSchema. Address a DCS template " //$NON-NLS-1$
                + "or re-save the template with type DATA_COMPOSITION_SCHEMA."); //$NON-NLS-1$
        }
        // The resolver's own tests decide what the write changes, so the hash is taken of that very object: a
        // detached schema holding content is refused by both, an empty detached one is replaced by a fresh
        // schema and so hashes as no schema (DcsSchemaContent.isWrittenSchema / unattachedContentRefusal).
        String unattached = DcsSchemaAttachment.unattachedContentRefusal(content, target.normalizedRootFqn());
        if (unattached != null)
        {
            return Result.failure(unattached);
        }
        if (content != null && !DcsSchemaContent.isWrittenSchema(content))
        {
            content = null;
        }
        if (content == null && template.getTemplateType() != TemplateType.DATA_COMPOSITION_SCHEMA)
        {
            // The live template, read now, may not be the one the resolver checked (a report pointed at
            // another main template): an empty template not declared as a DCS is not an empty schema.
            return Result.failure("DCS root '" + target.normalizedRootFqn() + "' now addresses a template " //$NON-NLS-1$ //$NON-NLS-2$
                + "declared as " + (template.getTemplateType() == null ? "unset" : template.getTemplateType().getName()) //$NON-NLS-1$ //$NON-NLS-2$
                + ", not a data composition schema. Re-run dcs action='get'."); //$NON-NLS-1$
        }
        return Result.success(content);
    }
}
