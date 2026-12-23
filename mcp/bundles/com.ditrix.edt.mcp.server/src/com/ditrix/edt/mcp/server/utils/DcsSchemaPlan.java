/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;

import com._1c.g5.v8.dt.dcs.model.common.DataCompositionOrderExpression;
import com._1c.g5.v8.dt.dcs.model.common.DataCompositionPeriodType;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionAppearance;
import com._1c.g5.v8.dt.dcs.model.core.DataCompositionParameterUse;
import com._1c.g5.v8.dt.dcs.model.core.InputParameters;
import com._1c.g5.v8.dt.dcs.model.schema.AvailableValue;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchemaFieldUseRestriction;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.Value;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Detached member specifications populated by the parser and resolved before writing. */
final class DcsSchemaPlan
{
    final List<DataSourcePlan> dataSources = new ArrayList<>();
    final List<DataSetPlan> dataSets = new ArrayList<>();
    final List<DataSetLinkPlan> dataSetLinks = new ArrayList<>();
    final List<ParameterPlan> parameters = new ArrayList<>();
    final List<CalculatedFieldPlan> calculatedFields = new ArrayList<>();
    final List<TotalFieldPlan> totalFields = new ArrayList<>();

    /** A validated data source (a name + a data source type). */
    static final class DataSourcePlan
    {
        final String name;
        final String type;
        final String connectionString;

        DataSourcePlan(String name, String type, String connectionString)
        {
            this.name = name;
            this.type = type;
            this.connectionString = connectionString;
        }
    }

    /** A validated query data set (a name + query text + optional data source + fields). */
    static final class DataSetPlan
    {
        final String name;
        final String type;
        final String query;
        final String dataSource;
        final String objectName;
        final Boolean autoFill;
        final List<FieldPlan> fields;
        final List<DataSetPlan> items;

        /** Where the data set's rows come from: its query text, data source and object name. */
        record Source(String query, String dataSource, String objectName)
        {
        }

        DataSetPlan(String name, String type, Source source, Boolean autoFill, List<FieldPlan> fields,
            List<DataSetPlan> items)
        {
            this.name = name;
            this.type = type;
            this.query = source.query();
            this.dataSource = source.dataSource();
            this.objectName = source.objectName();
            this.autoFill = autoFill;
            this.fields = fields;
            this.items = items;
        }
    }

    static final class DataSetLinkPlan
    {
        final String sourceDataSet;
        final String destinationDataSet;
        final String sourceExpression;
        final String destinationExpression;
        final String parameter;
        final Boolean parameterListAllowed;
        final String linkCondition;
        final String startExpression;
        final Boolean required;

        /** The linked data sets and the expressions that join them. */
        record Ends(String sourceDataSet, String destinationDataSet, String sourceExpression,
            String destinationExpression)
        {
        }

        DataSetLinkPlan(Ends ends, String parameter, Boolean parameterListAllowed, String linkCondition,
            String startExpression, Boolean required)
        {
            this.sourceDataSet = ends.sourceDataSet();
            this.destinationDataSet = ends.destinationDataSet();
            this.sourceExpression = ends.sourceExpression();
            this.destinationExpression = ends.destinationExpression();
            this.parameter = parameter;
            this.parameterListAllowed = parameterListAllowed;
            this.linkCondition = linkCondition;
            this.startExpression = startExpression;
            this.required = required;
        }
    }

    /** A validated data set field (a data path + optional source field / title / role). */
    static final class FieldPlan
    {
        final String dataPath;
        final String field;
        final DcsPresentationParser.Plan title;
        final RolePlan role;
        final UseRestrictionPlan useRestriction;
        final JsonObject members;
        ResolvedMembers resolved;

        FieldPlan(String dataPath, String field, DcsPresentationParser.Plan title, RolePlan role,
            UseRestrictionPlan useRestriction, JsonObject members)
        {
            this.dataPath = dataPath;
            this.field = field;
            this.title = title;
            this.role = role;
            this.useRestriction = useRestriction;
            this.members = members;
        }
    }

    /** A validated schema parameter (a name + a raw value-type spec + optional title / use). */
    static final class ParameterPlan
    {
        final String name;
        final JsonElement valueTypeSpec;
        final DcsPresentationParser.Plan title;
        final DataCompositionParameterUse use;
        final JsonObject members;
        ResolvedMembers resolved;

        ParameterPlan(String name, JsonElement valueTypeSpec, DcsPresentationParser.Plan title,
            DataCompositionParameterUse use, JsonObject members)
        {
            this.name = name;
            this.valueTypeSpec = valueTypeSpec;
            this.title = title;
            this.use = use;
            this.members = members;
        }
    }

    /** A validated calculated field (a data path + expression + optional title). */
    static final class CalculatedFieldPlan
    {
        final String dataPath;
        final String expression;
        final DcsPresentationParser.Plan title;
        final JsonObject members;
        ResolvedMembers resolved;

        CalculatedFieldPlan(String dataPath, String expression, DcsPresentationParser.Plan title)
        {
            this(dataPath, expression, title, new JsonObject());
        }

        CalculatedFieldPlan(String dataPath, String expression, DcsPresentationParser.Plan title,
            JsonObject members)
        {
            this.dataPath = dataPath;
            this.expression = expression;
            this.title = title;
            this.members = members;
        }
    }

    /** Detached, fully validated member values built before the first schema mutation. */
    static final class ResolvedMembers
    {
        TypeDescription valueType;
        DataCompositionAppearance appearance;
        DataCompositionSchemaFieldUseRestriction attributeUseRestriction;
        String presentationExpression;
        List<DataCompositionOrderExpression> orderExpressions;
        String inHierarchyDataSet;
        String inHierarchyDataSetParameter;
        List<AvailableValue> availableValues;
        InputParameters inputParameters;
        List<Value> values;
        String expression;
        Boolean useRestriction;
        Boolean valueListAllowed;
        Boolean availableAsField;
        Boolean denyIncompleteValues;
        String functionalOptionsParameter;
    }

    /** A validated total field. */
    static final class TotalFieldPlan
    {
        final String dataPath;
        final String expression;
        final List<String> groups;
        final JsonObject members;

        TotalFieldPlan(String dataPath, String expression, List<String> groups, JsonObject members)
        {
            this.dataPath = dataPath;
            this.expression = expression;
            this.groups = groups;
            this.members = members;
        }
    }

    /** A validated field role: each flag is a tri-state {@link Boolean} (null = leave the model default). */
    static final class RolePlan
    {
        Boolean dimension;
        Boolean main;
        Boolean required;
        Boolean ignoreNullValues;
        Boolean dimensionAttribute;
        Boolean account;
        Boolean balance;
        DataCompositionPeriodType periodType;
        Integer periodNumber;

        boolean isEmpty()
        {
            return dimension == null && main == null && required == null && ignoreNullValues == null
                && dimensionAttribute == null && account == null && balance == null && periodType == null
                && periodNumber == null;
        }
    }

    /** A validated field use restriction. */
    static final class UseRestrictionPlan
    {
        Boolean field;
        Boolean condition;
        Boolean group;
        Boolean order;

        boolean isEmpty()
        {
            return field == null && condition == null && group == null && order == null;
        }
    }

    /** The outcome of parsing a field use restriction. */
    static final class UseRestrictionResult
    {
        final UseRestrictionPlan plan;
        final String error;

        private UseRestrictionResult(UseRestrictionPlan plan, String error)
        {
            this.plan = plan;
            this.error = error;
        }

        static UseRestrictionResult ok(UseRestrictionPlan plan)
        {
            return new UseRestrictionResult(plan, null);
        }

        static UseRestrictionResult failed(String error)
        {
            return new UseRestrictionResult(null, error);
        }
    }
}
