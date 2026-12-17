/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import com._1c.g5.v8.dt.dcs.util.DcsTerms;

/** Normalizes bilingual chart paths and recognizes aggregate calls in resource expressions. */
final class DcsChartPaths
{
    private DcsChartPaths()
    {
        // Utility class
    }

    /** The platform's aggregate functions, each as its English and Russian spelling. */
    private static final Set<String> AGGREGATES = lowerSet(
        "Sum", "\u0421\u0443\u043c\u043c\u0430", //$NON-NLS-1$ //$NON-NLS-2$
        "Count", "\u041a\u043e\u043b\u0438\u0447\u0435\u0441\u0442\u0432\u043e", //$NON-NLS-1$ //$NON-NLS-2$
        "Max", "\u041c\u0430\u043a\u0441\u0438\u043c\u0443\u043c", //$NON-NLS-1$ //$NON-NLS-2$
        "Min", "\u041c\u0438\u043d\u0438\u043c\u0443\u043c", //$NON-NLS-1$ //$NON-NLS-2$
        "Avg", "\u0421\u0440\u0435\u0434\u043d\u0435\u0435", //$NON-NLS-1$ //$NON-NLS-2$
        "Array", "\u041c\u0430\u0441\u0441\u0438\u0432", //$NON-NLS-1$ //$NON-NLS-2$
        "JoinStrings", "\u0421\u043e\u0435\u0434\u0438\u043d\u0438\u0442\u044c\u0421\u0442\u0440\u043e\u043a\u0438", //$NON-NLS-1$ //$NON-NLS-2$
        "Every", "\u041a\u0430\u0436\u0434\u044b\u0439", //$NON-NLS-1$ //$NON-NLS-2$
        "Any", "\u041b\u044e\u0431\u043e\u0439", //$NON-NLS-1$ //$NON-NLS-2$
        "Var_Samp", "\u0414\u0438\u0441\u043f\u0435\u0440\u0441\u0438\u044f\u0412\u044b\u0431\u043e\u0440\u043a\u0438", //$NON-NLS-1$ //$NON-NLS-2$
        "Var_Pop", "\u0414\u0438\u0441\u043f\u0435\u0440\u0441\u0438\u044f\u0413\u0435\u043d\u0435\u0440\u0430\u043b\u044c\u043d\u043e\u0439\u0421\u043e\u0432\u043e\u043a\u0443\u043f\u043d\u043e\u0441\u0442\u0438", //$NON-NLS-1$ //$NON-NLS-2$
        "Covar_Pop", "\u041a\u043e\u0432\u0430\u0440\u0438\u0430\u0446\u0438\u044f\u0413\u0435\u043d\u0435\u0440\u0430\u043b\u044c\u043d\u043e\u0439\u0421\u043e\u0432\u043e\u043a\u0443\u043f\u043d\u043e\u0441\u0442\u0438", //$NON-NLS-1$ //$NON-NLS-2$
        "Covar_Samp", "\u041a\u043e\u0432\u0430\u0440\u0438\u0430\u0446\u0438\u044f\u0412\u044b\u0431\u043e\u0440\u043a\u0438", //$NON-NLS-1$ //$NON-NLS-2$
        "Corr", "\u041a\u043e\u0440\u0440\u0435\u043b\u044f\u0446\u0438\u044f", //$NON-NLS-1$ //$NON-NLS-2$
        "Regr_Slope", "\u0420\u0435\u0433\u0440\u0435\u0441\u0441\u0438\u044f\u041d\u0430\u043a\u043b\u043e\u043d", //$NON-NLS-1$ //$NON-NLS-2$
        "Regr_Intercept", "\u0420\u0435\u0433\u0440\u0435\u0441\u0441\u0438\u044f\u041e\u0442\u0440\u0435\u0437\u043e\u043a", //$NON-NLS-1$ //$NON-NLS-2$
        "Regr_Count", "\u0420\u0435\u0433\u0440\u0435\u0441\u0441\u0438\u044f\u041a\u043e\u043b\u0438\u0447\u0435\u0441\u0442\u0432\u043e", //$NON-NLS-1$ //$NON-NLS-2$
        "Regr_R2", "\u0420\u0435\u0433\u0440\u0435\u0441\u0441\u0438\u044fR2", //$NON-NLS-1$ //$NON-NLS-2$
        "Regr_AvgX", "\u0420\u0435\u0433\u0440\u0435\u0441\u0441\u0438\u044f\u0421\u0440\u0435\u0434\u043d\u0435\u0435X", //$NON-NLS-1$ //$NON-NLS-2$
        "Regr_AvgY", "\u0420\u0435\u0433\u0440\u0435\u0441\u0441\u0438\u044f\u0421\u0440\u0435\u0434\u043d\u0435\u0435Y", //$NON-NLS-1$ //$NON-NLS-2$
        "Regr_SXX", "\u0420\u0435\u0433\u0440\u0435\u0441\u0441\u0438\u044fSXX", //$NON-NLS-1$ //$NON-NLS-2$
        "Regr_SYY", "\u0420\u0435\u0433\u0440\u0435\u0441\u0441\u0438\u044fSYY", //$NON-NLS-1$ //$NON-NLS-2$
        "Regr_SXY", "\u0420\u0435\u0433\u0440\u0435\u0441\u0441\u0438\u044fSXY"); //$NON-NLS-1$ //$NON-NLS-2$

    private static final String[][] PERCENT_TERMS = {
        DcsTerms.kDCSSystemFieldsGroupPercent, DcsTerms.kDCSSystemFieldsOverallPercent,
        DcsTerms.kDCSSystemFieldsHierarchicalPercent, DcsTerms.kDCSSystemFieldsRowOrSeriesPercent,
        DcsTerms.kDCSSystemFieldsColumnOrPointPercent, DcsTerms.kDCSSystemFieldsRowOrSeriesGroupPercent,
        DcsTerms.kDCSSystemFieldsColumnOrPointGroupPercent,
        DcsTerms.kDCSSystemFieldsPercentInRowOrSeriesHierarchy,
        DcsTerms.kDCSSystemFieldsPercentInColumnOrPointHierarchy};

    /** Whether a user-field expression aggregates, outside its string literals. */
    static boolean aggregates(String expression)
    {
        if (expression == null) return false;
        int current = 0;
        while (current < expression.length())
        {
            char c = expression.charAt(current);
            if (c == '"')
            {
                current = DcsExpressionReferences.afterStringLiteral(expression, current);
            }
            else if (!Character.isLetterOrDigit(c) && c != '_')
            {
                current++;
            }
            else
            {
                int start = current;
                current = afterIdentifier(expression, current);
                if (isCall(expression, current) && AGGREGATES.contains(lower(expression.substring(start, current))))
                {
                    return true;
                }
            }
        }
        return false;
    }

    private static int afterIdentifier(String expression, int current)
    {
        while (current < expression.length() && (Character.isLetterOrDigit(expression.charAt(current))
            || expression.charAt(current) == '_' || expression.charAt(current) == '.'))
        {
            current++;
        }
        return current;
    }

    private static boolean isCall(String expression, int next)
    {
        while (next < expression.length() && Character.isWhitespace(expression.charAt(next)))
        {
            next++;
        }
        return next < expression.length() && expression.charAt(next) == '(';
    }

    static String lower(String value)
    {
        return value.toLowerCase(Locale.ROOT);
    }

    private static Set<String> lowerSet(String... values)
    {
        Set<String> result = new HashSet<>();
        for (String value : values)
        {
            result.add(lower(value));
        }
        return result;
    }

    /** A field path as resolution compares it: case-insensitive, either user-field folder spelling. */
    static String canonical(String path)
    {
        String userKey = userFieldKey(path);
        return userKey != null ? "\u0001" + lower(englishPercentTerm(userKey)) : lower(englishPercentTerm(path));
    }

    /** A percent field keyed by its English term, so a respelling in Russian is the same field. */
    private static String englishPercentTerm(String path)
    {
        int dot = path.lastIndexOf('.');
        if (dot <= 0) return path;
        String suffix = path.substring(dot + 1);
        for (String[] term : PERCENT_TERMS)
        {
            for (String spelling : term)
            {
                if (spelling.equalsIgnoreCase(suffix)) return path.substring(0, dot + 1) + term[0];
            }
        }
        return path;
    }

    /** User-field paths compare by the part after the folder term, which is spelled in either language. */
    static String userFieldKey(String path)
    {
        String low = lower(path);
        for (String term : DcsTerms.kDCSSUserFieldsTerm)
        {
            String prefix = lower(term) + "."; //$NON-NLS-1$
            if (low.startsWith(prefix))
            {
                return low.substring(prefix.length());
            }
        }
        return null;
    }

    static boolean isPercentTerm(String value)
    {
        for (String[] term : PERCENT_TERMS)
        {
            for (String spelling : term)
            {
                if (spelling.equalsIgnoreCase(value)) return true;
            }
        }
        return false;
    }
}
