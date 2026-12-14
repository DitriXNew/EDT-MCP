/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.dt.validation.marker.IMarkerManager;
import com._1c.g5.v8.dt.validation.marker.Marker;
import com._1c.g5.v8.dt.validation.marker.MarkerFilter;
import com._1c.g5.v8.dt.validation.marker.MarkerIndex;

/**
 * A marker manager whose {@code markers(MarkerFilter...)} narrows like EDT's marker index: a filter keeps
 * the markers whose project, severity and object id are among its {@link MarkerIndex#PROJECT},
 * {@link MarkerIndex#SEVERITY} and {@link MarkerIndex#OBJECT_ID} values (an object id compared as text, as
 * EDT indexes it), several filters are ANDed, and no filter gives every marker. The markers keep the given
 * order, and the filters of every call are recorded.
 */
public final class MarkerIndexFixture
{
    private final List<List<MarkerFilter>> calls = new ArrayList<>();
    private final IMarkerManager manager;

    /**
     * @param markers every marker the manager holds, in its order
     */
    public MarkerIndexFixture(Marker... markers)
    {
        List<Marker> all = Arrays.asList(markers);
        manager = mock(IMarkerManager.class, invocation -> {
            if (!"markers".equals(invocation.getMethod().getName())) //$NON-NLS-1$
            {
                return null;
            }
            List<MarkerFilter> filters = filtersOf(invocation.getArguments());
            calls.add(filters);
            return all.stream().filter(marker -> passes(marker, filters));
        });
    }

    /** @return the manager */
    public IMarkerManager manager()
    {
        return manager;
    }

    /** @return the filters of each {@code markers(...)} call, in call order; an empty list is an unfiltered call */
    public List<List<MarkerFilter>> calls()
    {
        return calls;
    }

    /**
     * @param call the 0-based call
     * @return the indexes of each filter of that call, in filter order
     */
    public List<Set<MarkerIndex>> indexesOf(int call)
    {
        List<Set<MarkerIndex>> indexes = new ArrayList<>();
        for (MarkerFilter filter : calls.get(call))
        {
            indexes.add(new LinkedHashSet<>(filter.getIndexes()));
        }
        return indexes;
    }

    private static boolean passes(Marker marker, List<MarkerFilter> filters)
    {
        for (MarkerFilter filter : filters)
        {
            Set<Object> projects = filter.getValues(MarkerIndex.PROJECT);
            Set<Object> severities = filter.getValues(MarkerIndex.SEVERITY);
            Set<Object> objectIds = filter.getValues(MarkerIndex.OBJECT_ID);
            if ((projects != null && !projects.isEmpty() && !projects.contains(marker.getProject()))
                || (severities != null && !severities.isEmpty() && !severities.contains(marker.getSeverity()))
                || (objectIds != null && !objectIds.isEmpty() && objectIds.stream().map(String::valueOf)
                    .noneMatch(String.valueOf(marker.getMarkerObjectId())::equals)))
            {
                return false;
            }
        }
        return true;
    }

    /** Mockito hands varargs either spread or as one array; the filters either way. */
    private static List<MarkerFilter> filtersOf(Object[] arguments)
    {
        List<MarkerFilter> filters = new ArrayList<>();
        for (Object argument : arguments)
        {
            if (argument instanceof Object[] array)
            {
                for (Object element : array)
                {
                    filters.add((MarkerFilter)element);
                }
            }
            else if (argument != null)
            {
                filters.add((MarkerFilter)argument);
            }
        }
        return filters;
    }
}
