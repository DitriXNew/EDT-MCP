/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.CommandFragmentsView.storedVisible;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.tasks.SetCommandPlacementTask;
import com._1c.g5.v8.dt.cmi.tasks.SetCommandVisibilityTask;
import com._1c.g5.v8.dt.mcore.Command;
import com._1c.g5.v8.dt.mcore.CommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;

/** Applies membership, placement and ordering inside the BM write. */
final class CommandCustomization
{
    private CommandCustomization() { }

    /** Membership must precede setters; order must follow placement, which edits order fragments itself. */
    static void applyCustomizations(IBmTransaction tx, IProgressMonitor pm, Configuration config,
        CommandInterface commandInterface, Plan plan)
    {
        // Native setters select the first match; leave only EDT's last effective fragment for each key.
        CommandInterfaceFragments.normalize(commandInterface);
        for (Item item : plan.removed)
        {
            CommandInterfaceMainSectionAddition.remove(commandInterface, (Command)item.handle());
        }
        for (Map.Entry<Item, Boolean> entry : plan.mainSection().entrySet())
        {
            if (entry.getValue())
            {
                CommandInterfaceMainSectionAddition.add(commandInterface, (Command)entry.getKey().handle());
            }
        }
        for (Map.Entry<Item, Visibility> e : plan.visibility().entrySet())
        {
            SetCommandVisibilityTask.create(commandInterface, (Command)e.getKey().handle(),
                toAdjustableBoolean(config, e.getValue(),
                    storedVisible(commandInterface, (Command)e.getKey().handle()))).execute(tx, pm);
        }
        for (Map.Entry<Item, Group> e : plan.placement().entrySet())
        {
            Command command = customizationObject(tx, (Command)e.getKey().handle());
            CommandGroup group = customizationObject(tx, (CommandGroup)e.getValue().handle());
            // The native task only clears the first placement/order, so normalize every old occurrence first.
            CommandInterfaceMainSectionAddition.clearPlacement(commandInterface, command);
            SetCommandPlacementTask.create(commandInterface, command, group).execute(tx, pm);
            CommandInterfaceMainSectionAddition.appendOrder(commandInterface, command, group);
        }
        for (Map.Entry<Group, List<Item>> e : plan.order().entrySet())
        {
            List<Command> commands = new ArrayList<>();
            for (Item item : e.getValue())
            {
                commands.add(customizationObject(tx, (Command)item.handle()));
            }
            CommandInterfaceMainSectionAddition.setOrder(commandInterface,
                customizationObject(tx, (CommandGroup)e.getKey().handle()), commands);
        }
    }

    private static <T extends EObject> T customizationObject(IBmTransaction tx, T object)
    {
        // Match BasicCICustomizationTask: standard groups and transient commands may have no BM namespace.
        return object instanceof IBmObject && ((IBmObject)object).bmGetEngine() != null
            ? tx.toTransactionObject(object) : object;
    }

    /**
     * The value to store: the planned common value and resolved role overrides, plus every stored
     * override whose role does not resolve, which the plan cannot name and the editor carries over.
     * Package-visible for tests.
     */
    static AdjustableBoolean toAdjustableBoolean(Configuration config, Visibility visibility,
        AdjustableBoolean stored)
    {
        return AdjustableBooleanSupport.build(config, visibility.common(), visibility.roles(), stored);
    }
}
