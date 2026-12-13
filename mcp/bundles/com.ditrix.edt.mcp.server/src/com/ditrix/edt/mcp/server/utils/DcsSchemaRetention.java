/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaTargets.FieldTarget;
import static com.ditrix.edt.mcp.server.utils.DcsSchemaWriter.*;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.dcs.model.schema.DataSetField;

/** Guards omitted identities when a replacement retains part of the original collection. */
final class DcsSchemaRetention
{
    private DcsSchemaRetention() {}

    static String omittedIdentityReferenceError(DataCompositionSchema schema,
        Request request, List<? extends EObject> existing)
    {
        String member = DcsSchemaIdentity.keyMember(request.type);
        String retained = DcsSchemaJson.stringMember(request.body, member);
        if (retained == null || retained.isEmpty()) return null;
        Set<String> identities = omittedIdentities(request, existing, member, retained);
        DataCompositionSchema retainedSchema = EcoreUtil.copy(schema);
        retainReplacementIdentity(retainedSchema, request, retained);
        for (String identity : identities)
        {
            List<String> segments = new ArrayList<>(request.address.segments());
            segments.add(identity);
            DcsAddress target = DcsAddress.parse(DcsAddress.render(request.address.rootFqn(),
                segments)).address();
            String error = DcsMutationGuard.referenceError(retainedSchema, target, request.type,
                identity);
            if (error != null) return error;
        }
        return null;
    }

    private static Set<String> omittedIdentities(Request request, List<? extends EObject> existing,
        String member, String retained)
    {
        Set<String> identities = new LinkedHashSet<>();
        for (EObject item : existing)
        {
            if (DcsSchemaIdentity.fieldType(request.type)
                && !DcsSchemaSelectors.fieldSubtypeMatches(request.type, (DataSetField)item))
            {
                continue;
            }
            org.eclipse.emf.ecore.EStructuralFeature feature = item.eClass()
                .getEStructuralFeature(member);
            Object value = feature == null ? null : item.eGet(feature);
            if (value instanceof String && !((String)value).isEmpty() && !retained.equals(value))
            {
                identities.add((String)value);
            }
        }
        return identities;
    }

    private static void retainReplacementIdentity(DataCompositionSchema schema, Request request,
        String retained)
    {
        if (DcsSchemaIdentity.fieldType(request.type))
        {
            FieldTarget target = DcsSchemaTargets.resolveFieldTarget(schema, request.address.segments());
            if (target.error == null)
            {
                List<DataSetField> scoped = target.descendants();
                target.dataSet.getFields().removeIf(item -> scoped.contains(item)
                    && DcsSchemaSelectors.fieldSubtypeMatches(request.type, item)
                    && !retained.equals(DcsFieldFolders.key(item)));
            }
        }
        else if (TYPE_PARAMETER.equals(request.type))
        {
            schema.getParameters().removeIf(item -> !retained.equals(item.getName()));
        }
        else if (TYPE_CALCULATED_FIELD.equals(request.type))
        {
            schema.getCalculatedFields().removeIf(item -> !retained.equals(item.getDataPath()));
        }
        else if (TYPE_TOTAL_FIELD.equals(request.type))
        {
            schema.getTotalFields().removeIf(item -> !retained.equals(item.getDataPath()));
        }
    }
}
