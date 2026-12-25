// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.Set;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.EcoreUtil2;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.core.platform.IExtensionProject;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.TypeSet;
import com._1c.g5.v8.dt.metadata.dbview.DbViewFieldFieldDef;
import com._1c.g5.v8.dt.metadata.mdclass.ChartOfCharacteristicTypes;
import com._1c.g5.v8.dt.metadata.mdclass.DefinedType;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.ChartOfCharacteristicTypesExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.DefinedTypeExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.TypeDescriptionExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.MdRefType;

/** Resolves adopted query type sets inside the validation read transaction. */
record AdoptedQueryTypes(IExtensionProject project, AdoptedQueryTypes.Lookup lookup, Runnable checkCanceled)
{
    interface Lookup
    {
        MdObject counterpart(IExtensionProject project, MdObject source, boolean toBase);
    }

    static MdObject counterpart(IExtensionProject project, MdObject source, boolean toBase)
    {
        var manager = EdtAccess.projects().getBmModelManager();
        var local = manager.getBmNamespace(project.getDtProject());
        var parent = manager.getBmNamespace(project.getParent().getDtProject());
        var object = (IBmObject)source;
        if (local == null || parent == null || local == parent || object.bmGetNamespace() != (toBase ? local : parent))
            throw new IllegalStateException("Unexpected query type namespace"); //$NON-NLS-1$
        var other = object.bmGetPlatformTransaction().getTopObjectByFqn(toBase ? parent : local, object.bmGetFqn());
        return (MdObject)other;
    }

    /** The adopted DefinedType or characteristic chart that types {@code field}, whoever owns the field; else null. */
    static MdObject declaration(DbViewFieldFieldDef field, EObject context)
    {
        if (field.eIsProxy() || field.getType() == null || field.getType().getTypes().size() != 1) return null;
        var item = EcoreUtil.resolve(field.getType().getTypes().get(0), context);
        if (!(item instanceof TypeSet set) || set.eIsProxy()) return null;
        var owner = EcoreUtil2.getContainerOfType(set, MdObject.class);
        return (owner instanceof DefinedType || owner instanceof ChartOfCharacteristicTypes)
            && ExtensionServices.isAdopted(owner) ? owner : null;
    }

    boolean collectReferences(MdObject local, Set<Type> result)
    {
        var base = lookup.counterpart(project, local, true);
        if (!linked(local, base)) return false;
        TypeDescription inherited;
        TypeDescriptionExtension additions;
        if (base instanceof DefinedType defined && local.getExtension() instanceof DefinedTypeExtension block)
        {
            inherited = defined.getType();
            additions = block.getTypeExtension();
        }
        else if (base instanceof ChartOfCharacteristicTypes chart
            && local.getExtension() instanceof ChartOfCharacteristicTypesExtension block)
        {
            inherited = chart.getType();
            additions = block.getTypeExtension();
        }
        else return false;
        if (inherited == null || additions == null) return false;

        for (var item : inherited.getTypes())
        {
            checkCanceled.run();
            if (!addReference(item, base, result)) return false;
        }
        for (var entry : additions.getTypes())
        {
            checkCanceled.run();
            if (entry.getState() == MdPropertyState.EXTENDED
                && !addReference(entry.getType(), local, result)) return false;
        }
        return true;
    }

    private boolean addReference(TypeItem item, MdObject context, Set<Type> result)
    {
        if (item == null) return false;
        var resolved = EcoreUtil.resolve(item, context);
        if (resolved.eIsProxy()) return false;
        if (!(resolved instanceof Type type) || !(type.eContainer() instanceof MdRefType)) return true;
        var owner = EcoreUtil2.getContainerOfType(type, MdObject.class);
        if (owner == null) return false;
        if (ExtensionServices.isAdopted(context))
        {
            if (ExtensionServices.isAdopted(owner) && !linked(owner, lookup.counterpart(project, owner, true)))
                return false;
        }
        else
        {
            type = localType(type, owner);
            if (type == null) return false;
        }
        result.add(type);
        return true;
    }

    /**
     * The Ref type the extension's own code sees for {@code type} of {@code owner}: its adopted copy's when the
     * extension has one, else {@code type} itself; {@code null} when that copy cannot be used.
     */
    private Type localType(Type type, MdObject owner)
    {
        // The local Ref sees both extension members and native parent enrichment.
        var overlay = lookup.counterpart(project, owner, false);
        if (overlay == null) return type;
        if (!linked(overlay, owner)) return null;
        var ref = MetadataTypeReference.featureValue(MdClassUtil.getProducedTypes(overlay),
            "refType", MdRefType.class); //$NON-NLS-1$
        return ref == null || ref.getType() == null || ref.getType().eIsProxy() ? null : ref.getType();
    }

    private static boolean linked(MdObject local, MdObject base)
    {
        return base != null && !base.eIsProxy() && !local.eIsProxy() && local.eClass() == base.eClass()
            && ExtensionServices.isAdopted(local) && !ExtensionServices.isAdopted(base)
            && base.getUuid() != null && base.getUuid().equals(local.getExtendedConfigurationObject());
    }
}
