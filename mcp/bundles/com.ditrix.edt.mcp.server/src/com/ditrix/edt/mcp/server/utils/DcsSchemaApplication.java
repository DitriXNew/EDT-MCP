/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsWriter.*;

import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.google.gson.JsonObject;

/** Validates and resolves a complete schema plan before applying the first change. */
final class DcsSchemaApplication
{
    private DcsSchemaApplication() {}

    static Result apply(DataCompositionSchema schema, JsonObject spec, TypeResolver typeResolver,
        DcsPresentationParser.LanguageContext languages, Version version,
        StyleValueBuilder.NamedColorResolver namedColors, DataSetValidationContext dataSetValidation)
    {
        if (schema == null)
        {
            return Result.failed(ToolResult.error(
                "The report has no Data Composition Schema content to write to.").toJson()); //$NON-NLS-1$
        }
        ParseResult parsed = DcsSchemaParser.parseBody(spec, languages, dataSetValidation);
        if (parsed.error != null)
        {
            return Result.failed(ToolResult.error(parsed.error).toJson());
        }
        DcsSchemaPlan plan = parsed.plan;

        String modelError = DcsSchemaDuplicates.validateNaturalKeys(schema, plan);
        if (modelError != null)
        {
            return Result.failed(ToolResult.error(modelError).toJson());
        }

        String memberError = DcsMemberResolver.resolveMembers(schema, plan, typeResolver, languages, version,
            namedColors);
        if (memberError != null)
            return Result.failed(ToolResult.error(memberError).toJson());

        int sources = DcsDataSetWriter.applyDataSets(schema, plan);
        int fields = DcsDataSetFields.applyFields(schema, plan);
        DcsSchemaModel.applyDataSetLinks(schema, plan);
        int calculatedFields = DcsSchemaExpressions.applyCalculatedFields(schema, plan);
        int totalFields = DcsSchemaExpressions.applyTotalFields(schema, plan);
        for (int i = 0; i < plan.parameters.size(); i++)
        {
            DcsSchemaParameters.applyParameter(schema, plan.parameters.get(i));
        }

        return Result.ok(sources, plan.dataSets.size(), fields, plan.parameters.size(), calculatedFields,
            totalFields);
    }
}
