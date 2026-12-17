/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_CELLS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_EXPRESSION;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_FIELD;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_FIELD_EXPRESSION;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_KIND;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_MAIN_ACTION;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_NAME;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_PARAMETERS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_ROWS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KEY_UNSUPPORTED;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateBody.KIND_DETAILS;
import static com.ditrix.edt.mcp.server.utils.DcsTemplateCellRestatement.restateCell;

import java.util.List;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.dcs.model.areaTemplate.AreaTemplateItem;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.AreaTemplateParameter;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplate;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateTableCell;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionAreaTemplateTableRow;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionDetailsAreaParameter;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionDetailsAreaParameterFieldExpression;
import com._1c.g5.v8.dt.dcs.model.areaTemplate.DataCompositionExpressionAreaParameter;
import com._1c.g5.v8.dt.dcs.model.details.DataCompositionDetailsProcessingAction;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaTemplateDescription;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Restates stored templates, expressions and grouping bindings as authoring JSON. */
final class DcsTemplateRestatement
{
    private DcsTemplateRestatement() { }

    static void restateTemplate(DataCompositionSchemaTemplateDescription template, JsonObject body,
        List<String> unsupported)
    {
        if (template.getName() != null) body.addProperty(KEY_NAME, template.getName());
        DataCompositionAreaTemplate area = template.getTemplate();
        if (area != null)
        {
            restateRows(body, unsupported, area);
        }
        if (!template.getParameters().isEmpty())
        {
            JsonArray parameters = new JsonArray();
            for (AreaTemplateParameter parameter : template.getParameters())
            {
                parameters.add(restateParameter(parameter, unsupported));
            }
            body.add(KEY_PARAMETERS, parameters);
        }
    }

    private static void restateRows(JsonObject body, List<String> unsupported,
        DataCompositionAreaTemplate area)
    {
        JsonArray rows = new JsonArray();
        for (AreaTemplateItem item : area.getItems())
        {
            if (!(item instanceof DataCompositionAreaTemplateTableRow))
            {
                rows.add(placeholder(item, "an area item other than a table row has no body form", //$NON-NLS-1$
                    unsupported));
                continue;
            }
            DataCompositionAreaTemplateTableRow row = (DataCompositionAreaTemplateTableRow)item;
            if (row.getTableID() != null)
            {
                rows.add(placeholder(row, "tableID '" + row.getTableID() //$NON-NLS-1$
                    + "' is a runtime value Template.dcs does not store", unsupported)); //$NON-NLS-1$
            }
            else
            {
                JsonObject rowBody = new JsonObject();
                JsonArray cells = new JsonArray();
                for (DataCompositionAreaTemplateTableCell cell : row.getCells())
                {
                    cells.add(restateCell(cell, unsupported));
                }
                rowBody.add(KEY_CELLS, cells);
                rows.add(rowBody);
            }
        }
        body.add(KEY_ROWS, rows);
    }

    private static JsonElement restateParameter(AreaTemplateParameter parameter, List<String> unsupported)
    {
        JsonObject body = new JsonObject();
        if (parameter.getName() != null) body.addProperty(KEY_NAME, parameter.getName());
        if (parameter instanceof DataCompositionExpressionAreaParameter)
        {
            String expression = ((DataCompositionExpressionAreaParameter)parameter).getExpression();
            if (expression != null) body.addProperty(KEY_EXPRESSION, expression);
            return body;
        }
        if (!(parameter instanceof DataCompositionDetailsAreaParameter))
        {
            return placeholder(parameter, "this template parameter kind has no body form", unsupported); //$NON-NLS-1$
        }
        DataCompositionDetailsAreaParameter details = (DataCompositionDetailsAreaParameter)parameter;
        if (details.getGroupID() != null)
        {
            return placeholder(parameter, "groupID is a runtime value with no body form", unsupported); //$NON-NLS-1$
        }
        body.addProperty(KEY_KIND, KIND_DETAILS);
        restateExpressions(body, details);
        if (details.getMainAction() != null
            && details.getMainAction() != DataCompositionDetailsProcessingAction.NONE)
        {
            body.addProperty(KEY_MAIN_ACTION, details.getMainAction().getLiteral());
        }
        return body;
    }

    private static void restateExpressions(JsonObject body, DataCompositionDetailsAreaParameter details)
    {
        if (!details.getFieldExpression().isEmpty())
        {
            JsonArray expressions = new JsonArray();
            for (DataCompositionDetailsAreaParameterFieldExpression item : details.getFieldExpression())
            {
                JsonObject expression = new JsonObject();
                if (item.getField() != null) expression.addProperty(KEY_FIELD, item.getField());
                if (item.getExpression() != null) expression.addProperty(KEY_EXPRESSION, item.getExpression());
                expressions.add(expression);
            }
            body.add(KEY_FIELD_EXPRESSION, expressions);
        }
    }

    static JsonObject placeholder(EObject object, String reason, List<String> unsupported)
    {
        String text = (object == null ? "null" : object.eClass().getName()) + ": " + reason; //$NON-NLS-1$ //$NON-NLS-2$
        unsupported.add(text);
        JsonObject body = new JsonObject();
        body.addProperty(KEY_UNSUPPORTED, text);
        return body;
    }
}
