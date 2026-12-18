/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.EventSubscriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Change;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Decision;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Environment;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Request;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Routed;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.SourcePlan;

/** Plans changes to the source types of an adopted event subscription. */
final class AdoptedSubscription
{
    static final String SOURCE = "source"; //$NON-NLS-1$
    static final String SOURCE_OF = "'source' of "; //$NON-NLS-1$

    private AdoptedSubscription()
    {
    }

    static Routed routeSource(Request request, Change change, Environment env)
    {
        MdObject target = request.target;
        String fqn = request.fqn;
        Version version = request.version;
        String base = env.baseProjectName(request.project);
        if (version == null)
        {
            return Routed.refuse(AdoptedWriteRefusals.unknownVersionRefusal(SOURCE, fqn, base));
        }
        if (!(target.getExtension() instanceof EventSubscriptionExtension))
        {
            return Routed.refuse(AdoptedWriteRefusals.noBlockRefusal(SOURCE, fqn, base));
        }
        Collection<MdPropertyType> types = env.propertyTypes(target, change.feature, version);
        if (types == null)
        {
            return Routed.refuse(AdoptedWriteRefusals.serviceRefusal(SOURCE, fqn, "IMdPropertyTypeProvider", base)); //$NON-NLS-1$
        }
        if (!types.contains(MdPropertyType.EXTENSIBLE))
        {
            return Routed.refuse(SOURCE_OF + fqn + " was not written: " + fqn + " is adopted from the base " //$NON-NLS-1$ //$NON-NLS-2$
                + "configuration" + AdoptedWriteRefusals.named(base) + ", and an extension for platform " + version + " cannot change " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "an event subscription's source (EDT offers it from platform 8.3.17, the extension project's " //$NON-NLS-1$
                + "platform version). Change it in the base configuration" + AdoptedWriteRefusals.named(base) + "." + AdoptedWriteRefusals.NOTHING_CHANGED); //$NON-NLS-1$ //$NON-NLS-2$
        }
        IMdAdoptedPropertyAccess access = env.access();
        if (access == null)
        {
            return Routed.refuse(AdoptedWriteRefusals.serviceRefusal(SOURCE, fqn, "IMdAdoptedPropertyAccess", base)); //$NON-NLS-1$
        }
        if (!(change.value instanceof TypeDescription source))
        {
            return Routed.refuse(SOURCE_OF + fqn + " was not written: the value is not a type." //$NON-NLS-1$
                + AdoptedWriteRefusals.NOTHING_CHANGED);
        }
        BaseRead baseRead = env.readBase(request.project, target, change.feature);
        String refusal = AdoptedWriteRefusals.baseRefusal(baseRead, SOURCE, fqn, base);
        if (refusal != null)
        {
            return Routed.refuse(refusal);
        }
        return new SourceRouting(request, env, change.feature, base, access).plan(source, baseRead);
    }

    /** Plans an adopted subscription's sources in base order, then first-requested order. */
    private record SourceRouting(Request request, Environment env, EStructuralFeature feature, String base,
        IMdAdoptedPropertyAccess access)
    {
        Routed plan(TypeDescription source, BaseRead baseRead)
        {
            Set<String> baseNames = new LinkedHashSet<>(baseRead.typeNames);
            Map<String, TypeItem> additions = new LinkedHashMap<>();
            List<TypeItem> items = source.getTypes();
            for (int i = 0; i < items.size(); i++)
            {
                TypeItem item = items.get(i);
                String name = AdoptedTypes.typeName(item);
                if (name == null)
                {
                    return Routed.refuse(SOURCE_OF + request.fqn + " was not written: the name of source.types[" + i //$NON-NLS-1$
                        + "] cannot be read." + AdoptedWriteRefusals.NOTHING_CHANGED); //$NON-NLS-1$
                }
                if (!baseNames.contains(name))
                {
                    additions.putIfAbsent(name, item);
                }
            }

            Map<String, TypeItem> copy = AdoptedExtensionValues.itemsByName(request.target.eGet(feature));
            Map<String, TypeItem> built = new LinkedHashMap<>();
            List<String> missing = missingSources(baseNames, copy, built);
            if (!missing.isEmpty())
            {
                return Routed.refuse(notCarriedRefusal(request.fqn, missing, base));
            }
            MdPropertyState state = AdoptedStatePolicy.stateOf(request.target, feature);
            String note = unchangedNote(state, baseNames, additions.keySet(), copy.keySet());
            if (note != null)
            {
                return Routed.unchanged(note);
            }
            String unreadable = AdoptedExtensionValues.unreadableSourceRefusal(request.target.eGet(feature), request.fqn, base);
            if (unreadable != null)
            {
                return Routed.refuse(unreadable);
            }
            SourcePlan plan = new SourcePlan(request.fqn, feature, new ArrayList<>(baseNames), built,
                new ArrayList<>(additions.values()), new ArrayList<>(additions.keySet()), access, copy.keySet(), state);
            return Routed.plan(new Decision(Decision.Kind.EXTENDED_SOURCE, plan), baseRead);
        }

        // Adoption leaves the native source empty. An earlier write may already carry a base source
        // that the extension cannot build by name. Keep both alternatives for the write-time recheck.
        private List<String> missingSources(Set<String> baseNames, Map<String, TypeItem> copy, Map<String, TypeItem> built)
        {
            List<String> missing = new ArrayList<>();
            for (String name : baseNames)
            {
                TypeItem item = env.buildSourceItem(request, name);
                if (item != null)
                {
                    built.put(name, item);
                }
                else if (!copy.containsKey(name))
                {
                    missing.add(name);
                }
            }
            return missing;
        }

        private String unchangedNote(MdPropertyState state, Set<String> baseNames, Set<String> additions,
            Set<String> current)
        {
            if (additions.isEmpty() && AdoptedExtensionValues.effective(state) == MdPropertyState.NONE)
            {
                return SOURCE_OF + request.fqn + " unchanged: the call adds no source beyond the base " //$NON-NLS-1$
                    + "configuration's, and the source already follows the base (state None)"; //$NON-NLS-1$
            }
            // EDT's type editor sorts every type description into platform runtime order.
            Set<String> wanted = new LinkedHashSet<>(baseNames);
            wanted.addAll(additions);
            if (!additions.isEmpty() && state == MdPropertyState.EXTENDED && current.equals(wanted))
            {
                return SOURCE_OF + request.fqn + " unchanged: it is already Extended with the base " //$NON-NLS-1$
                    + "sources plus " + String.join(", ", additions); //$NON-NLS-1$ //$NON-NLS-2$
            }
            return null;
        }

        private static String notCarriedRefusal(String fqn, List<String> missing, String base)
        {
            List<String> objects = new ArrayList<>();
            for (String name : missing)
            {
                objects.add(sourceObject(name));
            }
            return SOURCE_OF + fqn + " was not written: the base source " + AdoptedTypeNotes.quoted(missing) + " of the base " //$NON-NLS-1$ //$NON-NLS-2$
                + "configuration" + AdoptedWriteRefusals.named(base) + " names " + String.join(", ", objects) + ", which the extension has " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + "not adopted, and no earlier extended write left it in the subscription's own source in the extension; " //$NON-NLS-1$
                + "written without it, the extended source would drop that base source. Adopt " //$NON-NLS-1$
                + String.join(", ", objects) + " with adopt_metadata_object, then retry." + AdoptedWriteRefusals.NOTHING_CHANGED; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** The metadata object a source type names: {@code DocumentObject.Invoice} names {@code Document.Invoice}. */
        private static String sourceObject(String typeName)
        {
            int dot = typeName.indexOf('.');
            if (dot <= 0)
            {
                return typeName;
            }
            MetadataTypeBuilder.ProducedTypeKind kind = MetadataTypeSplit.splitProducedTypeKind(typeName.substring(0, dot));
            return kind != null && kind.englishMetadataType != null
                ? kind.englishMetadataType + typeName.substring(dot) : typeName;
        }
    }
}
