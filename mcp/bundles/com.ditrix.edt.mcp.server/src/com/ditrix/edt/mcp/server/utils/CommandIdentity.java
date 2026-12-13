/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.storedCommand;

import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.cmi.model.deriveddata.CommandItem;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.mcore.StandardCommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.StandardCommand;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;

/** Compares references using model identity, proxy URI or owner and standard command name. */
final class CommandIdentity
{
    private CommandIdentity() { }

    static Item itemOutside(CommandInterfaceSection section, Group group, Command command)
    {
        if (section == null)
        {
            return null;
        }
        for (Group other : section.groups())
        {
            if (other == group)
            {
                continue;
            }
            for (Item item : other.items)
            {
                if (item.derived instanceof CommandItem && sameObject(storedCommand((CommandItem)item.derived), command))
                {
                    return item;
                }
            }
        }
        return null;
    }

    static boolean containsObject(List<? extends EObject> list, EObject object)
    {
        for (EObject candidate : list)
        {
            if (sameObject(candidate, object))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Identity of command interface references: same object, proxy URI, a standard command by owner
     * and name, else BM id.
     */
    static boolean sameObject(EObject a, EObject b)
    {
        if (a == b)
        {
            return true;
        }
        if (a == null || b == null || a.eIsProxy() != b.eIsProxy())
        {
            return false;
        }
        if (a.eIsProxy())
        {
            return EcoreUtil.getURI(a).equals(EcoreUtil.getURI(b));
        }
        return compareStandardCommands(a, b);
    }

    private static boolean compareStandardCommands(EObject a, EObject b)
    {
        if (a instanceof StandardCommand && b instanceof StandardCommand)
        {
            // Transient children of their owner; the .cmi names them by owner and name.
            String name = ((StandardCommand)a).getName();
            return name != null && name.equals(((StandardCommand)b).getName()) && a.eContainer() != null
                && sameObject(a.eContainer(), b.eContainer());
        }
        if (a instanceof IBmObject && b instanceof IBmObject)
        {
            // A detached object has no id yet (-1), so two of them are never the same by id.
            long id = ((IBmObject)a).bmGetId();
            return id != -1L && id == ((IBmObject)b).bmGetId();
        }
        return a.equals(b);
    }

    /** The platform's group identity: a standard group by name, anything else as {@link #sameObject}. */
    static boolean sameGroup(CommandGroup a, CommandGroup b)
    {
        if (a instanceof StandardCommandGroup && b instanceof StandardCommandGroup && !a.eIsProxy() && !b.eIsProxy())
        {
            String name = ((StandardCommandGroup)a).getName();
            return name != null && name.equals(((StandardCommandGroup)b).getName());
        }
        return sameObject(a, b);
    }
}
