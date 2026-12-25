/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import org.eclipse.emf.common.util.EList;

import com._1c.g5.v8.dt.mcore.ContextDef;
import com._1c.g5.v8.dt.mcore.Ctor;
import com._1c.g5.v8.dt.mcore.Event;
import com._1c.g5.v8.dt.mcore.Method;
import com._1c.g5.v8.dt.mcore.Property;
import com._1c.g5.v8.dt.mcore.Type;

/** Applies member filters and limits to the requested sections. */
final class PlatformMemberSections
{
    private PlatformMemberSections()
    {
    }

    /** Member type constants */
    static final String MEMBER_ALL = "all"; //$NON-NLS-1$
    private static final String MEMBER_METHOD = "method"; //$NON-NLS-1$
    static final String MEMBER_PROPERTY = "property"; //$NON-NLS-1$
    private static final String MEMBER_CONSTRUCTOR = "constructor"; //$NON-NLS-1$
    private static final String MEMBER_EVENT = "event"; //$NON-NLS-1$

    /**
     * Appends the "Constructors" section, honoring the member-type filter and the
     * running item limit. Returns the updated running item count.
     */
    static int appendConstructorsSection(StringBuilder sb, Type type, String memberType,
                                          int limit, int count, boolean useRussian,
                                          PlatformHelpService help, String typeName)
    {
        if (!shouldIncludeMemberType(memberType, MEMBER_CONSTRUCTOR))
        {
            return count;
        }
        EList<Ctor> ctors = type.getCtors();
        if (ctors == null || ctors.isEmpty())
        {
            return count;
        }
        sb.append("## Constructors\n\n"); //$NON-NLS-1$
        for (int i = 0; i < ctors.size(); i++)
        {
            Ctor ctor = ctors.get(i);
            if (count >= limit)
                break;
            PlatformMemberMarkdown.appendCtorDocumentation(sb, ctor, i + 1, useRussian, help, typeName,
                MEMBER_CONSTRUCTOR.equalsIgnoreCase(memberType));
            count++;
        }
        sb.append("\n"); //$NON-NLS-1$
        return count;
    }

    /**
     * Appends the "Methods" section, honoring the member-name/type filters and the
     * running item limit. Returns the updated running item count.
     */
    static int appendMethodsSection(StringBuilder sb, ContextDef contextDef, PlatformMemberFilter filter, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                                     String memberType, int limit, int count, boolean useRussian,
                                     PlatformHelpService help, String typeName)
    {
        if (!shouldIncludeMemberType(memberType, MEMBER_METHOD))
        {
            return count;
        }
        EList<Method> methods = contextDef.allMethods();
        if (methods == null || methods.isEmpty())
        {
            return count;
        }
        int before = count;
        for (Method method : methods)
        {
            if (count >= limit)
                break;
            if (filter.matches(method.getName(), method.getNameRu()))
            {
                if (count == before)
                {
                    sb.append("## Methods\n\n"); //$NON-NLS-1$
                }
                PlatformMemberMarkdown.appendMethodDocumentation(sb, method, useRussian, help, typeName,
                    filter.names(method.getName(), method.getNameRu()));
                count++;
            }
        }
        sb.append("\n"); //$NON-NLS-1$
        return count;
    }

    /**
     * Appends the "Properties" section, honoring the member-name/type filters and the
     * running item limit. Returns the updated running item count.
     */
    static int appendPropertiesSection(StringBuilder sb, ContextDef contextDef, PlatformMemberFilter filter, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
                                        String memberType, int limit, int count, boolean useRussian,
                                        PlatformHelpService help, String typeName)
    {
        if (!shouldIncludeMemberType(memberType, MEMBER_PROPERTY))
        {
            return count;
        }
        EList<Property> properties = contextDef.allProperties();
        if (properties == null || properties.isEmpty())
        {
            return count;
        }
        int before = count;
        for (Property prop : properties)
        {
            if (count >= limit)
                break;
            if (filter.matches(prop.getName(), prop.getNameRu()))
            {
                if (count == before)
                {
                    sb.append("## Properties\n\n"); //$NON-NLS-1$
                }
                PlatformMemberMarkdown.appendPropertyDocumentation(sb, prop, useRussian, help, typeName);
                count++;
            }
        }
        sb.append("\n"); //$NON-NLS-1$
        return count;
    }

    /**
     * Appends the "Events" section, honoring the member-name/type filters and the
     * running item limit. Returns the updated running item count.
     */
    static int appendEventsSection(StringBuilder sb, Type type, PlatformMemberFilter filter,
                                    String memberType, int limit, int count, boolean useRussian,
                                    PlatformHelpService help, String typeName)
    {
        if (!shouldIncludeMemberType(memberType, MEMBER_EVENT))
        {
            return count;
        }
        EList<Event> events = type.getEvents();
        if (events == null || events.isEmpty())
        {
            return count;
        }
        int before = count;
        for (Event event : events)
        {
            if (count >= limit)
                break;
            if (filter.matches(event.getName(), event.getNameRu()))
            {
                if (count == before)
                {
                    sb.append("## Events\n\n"); //$NON-NLS-1$
                }
                PlatformMemberMarkdown.appendEventDocumentation(sb, event, useRussian, help, typeName,
                    filter.names(event.getName(), event.getNameRu()));
                count++;
            }
        }
        return count;
    }

    /**
     * Checks if member type should be included based on filter.
     */
    static boolean shouldIncludeMemberType(String memberTypeFilter, String actualType)
    {
        if (memberTypeFilter == null || memberTypeFilter.isEmpty() || MEMBER_ALL.equalsIgnoreCase(memberTypeFilter))
        {
            return true;
        }
        return memberTypeFilter.equalsIgnoreCase(actualType);
    }
}
