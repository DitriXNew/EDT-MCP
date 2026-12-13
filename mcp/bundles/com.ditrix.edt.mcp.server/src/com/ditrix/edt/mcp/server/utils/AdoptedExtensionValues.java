/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeDescriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;

/** Reads stored types and source states without losing unknown entries. */
final class AdoptedExtensionValues
{
    private AdoptedExtensionValues()
    {
    }

    /**
     * The refusal of a write that would replace an adopted object's type extension while it holds a
     * type - in any state but None - whose name cannot be read (an unresolved reference): the write could not
     * tell whether that type is a base type to keep or an earlier addition to replace, and replacing the whole
     * type extension without it would lose it. {@code null} when every such name can be read.
     */
    static String unreadableTypeRefusal(TypeDescriptionExtension current, String fqn, String base,
        String property)
    {
        if (current == null)
        {
            return null;
        }
        List<TypeExtension> types = current.getTypes();
        for (int i = 0; i < types.size(); i++)
        {
            TypeExtension type = types.get(i);
            MdPropertyState state = type.getState();
            if (state != null && state != MdPropertyState.NONE && AdoptedTypes.typeName(type.getType()) == null)
            {
                return "'" + property + "' of " + fqn + " was not written: the type extension of " + AdoptedWriteRefusals.adopted(fqn, base) //$NON-NLS-1$ //$NON-NLS-2$
                    + " holds a type (" + property + "Extension[" + i + "], " + state.getName() + ") whose name cannot be read - " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "an unresolved reference - and the write replaces the whole type extension, so it would lose " //$NON-NLS-1$
                    + "that type; EDT's type-extension editor does not list such a type either. Restore the object " //$NON-NLS-1$
                    + "it refers to, or remove the item from the extension's .mdo, then retry; get_project_errors on " //$NON-NLS-1$
                    + "the extension may show it." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
            }
        }
        return null;
    }

    /**
     * The refusal of a write that would replace an adopted event subscription's own source while it holds a
     * source whose name cannot be read (an unresolved reference): replacing the whole list without it would
     * lose it. {@code null} when every name can be read.
     */
    static String unreadableSourceRefusal(Object current, String fqn, String base)
    {
        if (!(current instanceof TypeDescription))
        {
            return null;
        }
        List<TypeItem> items = ((TypeDescription)current).getTypes();
        for (int i = 0; i < items.size(); i++)
        {
            if (AdoptedTypes.typeName(items.get(i)) == null)
            {
                return "'source' of " + fqn + " was not written: the own source of " + AdoptedWriteRefusals.adopted(fqn, base) //$NON-NLS-1$ //$NON-NLS-2$
                    + " in the extension holds a source (source[" + i + "]) whose name cannot be read - an " //$NON-NLS-1$ //$NON-NLS-2$
                    + "unresolved reference - and the write replaces the whole source, so it would lose that " //$NON-NLS-1$
                    + "source. Restore the object it refers to, or remove the source from the extension's .mdo, then " //$NON-NLS-1$
                    + "retry; get_project_errors on the extension may show it." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$
            }
        }
        return null;
    }

    static void requireReadableSource(Object current, String fqn)
    {
        String unreadable = unreadableSourceRefusal(current, fqn, null);
        if (unreadable != null)
        {
            throw Refusals.state(unreadable);
        }
    }

    /** A source state as the routing reads it: an unset state is None. */
    static MdPropertyState effective(MdPropertyState state)
    {
        return state == null ? MdPropertyState.NONE : state;
    }

    static Map<String, MdPropertyState> statesByName(TypeDescriptionExtension extension)
    {
        Map<String, MdPropertyState> states = new LinkedHashMap<>();
        if (extension != null)
        {
            for (TypeExtension type : extension.getTypes())
            {
                String name = AdoptedTypes.typeName(type.getType());
                MdPropertyState state = type.getState();
                if (name != null && state != null && state != MdPropertyState.NONE)
                {
                    states.putIfAbsent(name, state);
                }
            }
        }
        return states;
    }

    static Map<String, TypeItem> itemsByName(Object value)
    {
        Map<String, TypeItem> items = new LinkedHashMap<>();
        if (value instanceof TypeDescription)
        {
            for (TypeItem item : ((TypeDescription)value).getTypes())
            {
                String name = AdoptedTypes.typeName(item);
                if (name != null)
                {
                    items.putIfAbsent(name, item);
                }
            }
        }
        return items;
    }
}
