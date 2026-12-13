/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.PredefinedLookup;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.Refusals;

/** Detached outcome of a predefined item edit. The export address is the resolved owner's canonical FQN. */
record PredefinedItemWrite(String ownerFqn, String destination)
{
    static PredefinedItemWrite commit(IBmModel bmModel, long ownerBmId, Configuration config,
        PredefinedWriter.ItemProps props, Function<EObject, PredefinedWriter.WriteResult> modify)
    {
        return BmTransactions.<PredefinedItemWrite>write(bmModel, "ModifyPredefinedItem", (tx, pm) -> //$NON-NLS-1$
        {
            EObject txOwner = (EObject)tx.getObjectById(ownerBmId);
            if (txOwner == null)
            {
                throw new RuntimeException("Owner object not found in transaction"); //$NON-NLS-1$
            }
            String canonicalOwnerFqn = ((IBmObject)txOwner).bmGetFqn();
            props.config = HostKind.current() == HostKind.HEADLESS
                ? (Configuration)tx.getTopObjectByFqn("Configuration") : config; //$NON-NLS-1$
            PredefinedWriter.WriteResult result = modify.apply(txOwner);
            if (result.isError())
            {
                // A refusal: the message is OUR validation's, so mark it and keep the log quiet.
                throw Refusals.state(result.error);
            }
            return new PredefinedItemWrite(canonicalOwnerFqn,
                props.parentSet ? PredefinedLookup.locationOf(result.item) : null);
        });
    }

    static List<String> appliedProperties(PredefinedWriter.ItemProps props)
    {
        List<String> applied = new ArrayList<>();
        if (props.descriptionSet)
        {
            applied.add("description"); //$NON-NLS-1$
        }
        if (props.codeSet)
        {
            applied.add("code"); //$NON-NLS-1$
        }
        if (props.valueTypeSet)
        {
            applied.add("valueType"); //$NON-NLS-1$
        }
        if (props.isFolderSet)
        {
            applied.add("isFolder"); //$NON-NLS-1$
        }
        addAccountChanges(props, applied);
        addCalculationChanges(props, applied);
        if (props.parentSet)
        {
            applied.add("parent"); //$NON-NLS-1$
        }
        return applied;
    }

    private static void addAccountChanges(PredefinedWriter.ItemProps props, List<String> applied)
    {
        if (props.accountTypeSet)
        {
            applied.add("accountType"); //$NON-NLS-1$
        }
        if (props.offBalanceSet)
        {
            applied.add("offBalance"); //$NON-NLS-1$
        }
        if (props.orderSet)
        {
            applied.add("order"); //$NON-NLS-1$
        }
        if (props.accountingFlagsSet)
        {
            applied.add("accountingFlags"); //$NON-NLS-1$
        }
        if (props.extDimensionTypesSet)
        {
            applied.add("extDimensionTypes"); //$NON-NLS-1$
        }
    }

    private static void addCalculationChanges(PredefinedWriter.ItemProps props, List<String> applied)
    {
        if (props.actionPeriodIsBaseSet)
        {
            applied.add("actionPeriodIsBase"); //$NON-NLS-1$
        }
        if (props.baseSet)
        {
            applied.add("base"); //$NON-NLS-1$
        }
        if (props.displacedSet)
        {
            applied.add("displaced"); //$NON-NLS-1$
        }
        if (props.leadingSet)
        {
            applied.add("leading"); //$NON-NLS-1$
        }
    }
}
