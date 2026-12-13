/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.md.extension.MdExtensionTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Change;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Decision;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Environment;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Request;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Routed;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Routing;

/** Routes a batch in request order, collecting decisions and base snapshots for the recheck. */
final class AdoptedBatchRouting
{
    private AdoptedBatchRouting()
    {
    }

    /** The defined type's type feature (#709). */
    private static final EStructuralFeature DEFINED_TYPE_TYPE = MdClassPackage.Literals.DEFINED_TYPE__TYPE;

    /** The event subscription's source feature (#710). */
    private static final EStructuralFeature SUBSCRIPTION_SOURCE = MdClassPackage.Literals.EVENT_SUBSCRIPTION__SOURCE;

    /**
     * Decides every change of a batch written to {@code request.target}. A target that is not adopted gets
     * {@link Decision.Kind#PLAIN} everywhere. On an adopted target: a defined type's {@code type}, a command's
     * {@code commandParameterType} and an event subscription's {@code source} are routed (only the LAST write of each counts, as when
     * a batch is applied; an earlier one is dropped); any other type is refused; any other property
     * {@link AdoptedStatePolicy#wouldDrop} answers {@code true} for - a style value's {@code type} binding included - is refused;
     * everything else is written as prepared. The first refusal wins, and nothing is written then. A routing
     * that plans a write keeps the base value each plan was built from, for {@link Routing#baseChangedRefusal};
     * the write itself checks again what the routing judged on the object ({@link AdoptedPropertyRouter#applyTypeExtension},
     * {@link AdoptedPropertyRouter#applySource}, {@link AdoptedPropertyRouter#requireStillWritten}).
     *
     * @param request the batch
     * @param env the platform calls
     * @return the routing
     */
    static Routing route(Request request, Environment env)
    {
        List<Change> changes = request.changes;
        List<Decision> decisions = new ArrayList<>(Collections.nCopies(changes.size(), Decision.PLAIN));
        List<String> notes = new ArrayList<>();
        if (!ExtensionServices.isAdopted(request.target))
        {
            return new Routing(null, decisions, notes);
        }
        Map<EStructuralFeature, Integer> lastWrite = new HashMap<>();
        for (int i = 0; i < changes.size(); i++)
        {
            lastWrite.put(changes.get(i).feature, Integer.valueOf(i));
        }
        Map<EStructuralFeature, BaseRead> bases = new LinkedHashMap<>();
        for (int i = 0; i < changes.size(); i++)
        {
            Change change = changes.get(i);
            Routed routed = routeChange(request, env, change, i, lastWrite);
            if (routed.refusal != null)
            {
                return new Routing(ToolResult.error(routed.refusal).toJson(), decisions, notes);
            }
            decisions.set(i, routed.decision);
            if (routed.note != null)
            {
                notes.add(routed.note);
            }
            if (routed.base != null)
            {
                bases.put(change.feature, routed.base);
            }
        }
        Request recheck = env == AdoptedPropertyRouter.PLATFORM
            ? new Request(null, request.fqn, request.project, null, null, request.version, List.of()) : request;
        return new Routing(null, decisions, notes, recheck, env, bases);
    }

    private static Routed routeChange(Request request, Environment env, Change change, int index,
        Map<EStructuralFeature, Integer> lastWrite)
    {
        EStructuralFeature feature = change.feature;
        boolean refresh = feature == AdoptedPropertyRouter.BASIC_FEATURE_TYPE && AdoptedPropertyRouter.FROM_BASE.equals(change.value);
        boolean typeExtension = feature == DEFINED_TYPE_TYPE || feature == AdoptedPropertyRouter.COMMAND_PARAMETER_TYPE;
        if (typeExtension || feature == SUBSCRIPTION_SOURCE || refresh)
        {
            if (lastWrite.get(feature).intValue() != index)
            {
                return Routed.plan(Decision.DROP, null);
            }
            if (refresh)
            {
                return AdoptedFeatureRefresh.routeBasicFeatureRefresh(request, env);
            }
            return typeExtension ? AdoptedDefinedTypes.routeTypeExtension(request, change, env)
                : AdoptedSubscription.routeSource(request, change, env);
        }
        return routePlainProperty(request, change, env);
    }

    private static Routed routePlainProperty(Request request, Change change, Environment env)
    {
        EStructuralFeature feature = change.feature;
        if (MdExtensionTypeUtil.isTypeDescriptionFeature(feature))
        {
            return Routed.refuse(AdoptedPropertyRules.otherTypeRefusal(request, feature, env));
        }
        if (AdoptedStatePolicy.wouldDrop(request.target, feature) || AdoptedStatePolicy.wouldDrop(request.target, change.binding))
        {
            EStructuralFeature dropped = AdoptedStatePolicy.wouldDrop(request.target, feature) ? feature : change.binding;
            return Routed.refuse(AdoptedPropertyRules.droppedRefusal(request.target, dropped, request.fqn, request.project, request.version, env));
        }
        return Routed.plan(Decision.PLAIN, null);
    }
}
