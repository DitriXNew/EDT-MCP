/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsChartReferences.ROLE_MEASURE;
import static com.ditrix.edt.mcp.server.utils.DcsChartReferences.ROLE_POINTS;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.dt.dcs.util.DcsTerms;
import com.ditrix.edt.mcp.server.utils.DcsChartReferences.Problem;
import com.ditrix.edt.mcp.server.utils.DcsChartReferences.Resolver;

/** Formats chart write refusals and bounded suggestions from the first affected settings tree. */
final class DcsChartRefusal
{
    private DcsChartRefusal()
    {
        // Utility class
    }

    private static final int MAX_CHOICES = 20;
    private static final int MAX_PROBLEMS = 10;

    static String render(List<Problem> problems, int added)
    {
        Resolver resolver = problems.get(0).resolver;
        StringBuilder message = introduction(problems);
        boolean groupProblem = false;
        boolean measureProblem = false;
        for (int i = 0; i < problems.size() && i < MAX_PROBLEMS; i++)
        {
            Problem problem = problems.get(i);
            appendProblem(message, problem, i);
            groupProblem |= !ROLE_MEASURE.equals(problem.reference.role);
            measureProblem |= ROLE_MEASURE.equals(problem.reference.role);
        }
        if (problems.size() > MAX_PROBLEMS)
        {
            message.append(" (").append(problems.size() - MAX_PROBLEMS) //$NON-NLS-1$
                .append(" more)"); //$NON-NLS-1$
        }
        if (added < problems.size())
        {
            message.append(" The write adds ").append(added).append(" of these ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(problems.size()).append("; the others were already there."); //$NON-NLS-1$
        }
        if (measureProblem)
        {
            message.append(" A measure must be a resource: ").append(choices(resolver.measures())) //$NON-NLS-1$
                .append(", a totalFields resource's percent field such as '<resource>.") //$NON-NLS-1$
                .append(DcsTerms.kDCSSystemFieldsOverallPercent[0])
                .append("', or kind='auto'. Declare a missing resource in totalFields first."); //$NON-NLS-1$
        }
        if (groupProblem)
        {
            message.append(" A point or series groups by a schema field, calculated field or ") //$NON-NLS-1$
                .append("user field, or by an attribute of a schema or calculated field ") //$NON-NLS-1$
                .append("('<field>.<attribute>'): ").append(choices(resolver.groups())).append('.'); //$NON-NLS-1$
        }
        return message.append(" Fix or remove the reference, or keep the schema data it needs.") //$NON-NLS-1$
            .append(" Nothing was written.").toString(); //$NON-NLS-1$
    }

    private static StringBuilder introduction(List<Problem> problems)
    {
        Set<String> charts = new LinkedHashSet<>();
        for (int i = 0; i < problems.size() && i < MAX_PROBLEMS; i++)
        {
            charts.add(problems.get(i).chartAddress);
        }
        return new StringBuilder(charts.size() == 1 ? "Chart at '" : "Charts at '") //$NON-NLS-1$ //$NON-NLS-2$
            .append(String.join("', '", charts)) //$NON-NLS-1$
            .append(charts.size() == 1 ? "' refers" : "' refer") //$NON-NLS-1$ //$NON-NLS-2$
            .append(" to data this schema does not have, so it would render empty. "); //$NON-NLS-1$
    }

    private static void appendProblem(StringBuilder message, Problem problem, int i)
    {
        String role;
        if (ROLE_MEASURE.equals(problem.reference.role))
        {
            role = "measure"; //$NON-NLS-1$
        }
        else if (ROLE_POINTS.equals(problem.reference.role))
        {
            role = "point"; //$NON-NLS-1$
        }
        else
        {
            role = "series"; //$NON-NLS-1$
        }
        message.append(i == 0 ? "" : " ").append(role); //$NON-NLS-1$ //$NON-NLS-2$
        if (problem.reference.field != null)
        {
            message.append(" '").append(problem.reference.field).append('\''); //$NON-NLS-1$
        }
        message.append(" at '").append(problem.reference.address).append("': ") //$NON-NLS-1$ //$NON-NLS-2$
            .append(problem.reason).append('.');
    }

    private static String choices(List<String> values)
    {
        if (values.isEmpty()) return "(none in this schema)"; //$NON-NLS-1$
        List<String> shown = values.size() > MAX_CHOICES ? values.subList(0, MAX_CHOICES) : values;
        String result = String.join(", ", shown); //$NON-NLS-1$
        return values.size() > MAX_CHOICES
            ? result + " and " + (values.size() - MAX_CHOICES) + " more (dcs action='get' lists them)" //$NON-NLS-1$ //$NON-NLS-2$
            : result;
    }
}
