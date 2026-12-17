/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.ConfigurationExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionPackage;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdClassExtensionTypePackage;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Level;

/** Mirrors EDT property persistence and version-dependent type extension support. */
final class AdoptedStatePolicy
{
    private AdoptedStatePolicy()
    {
    }

    static boolean wouldDrop(EObject object, EStructuralFeature feature)
    {
        if (!(object instanceof MdObject) || feature == null)
        {
            return false;
        }
        MdObject md = (MdObject)object;
        if (md.getObjectBelonging() != ObjectBelonging.ADOPTED)
        {
            return false;
        }
        ObjectExtension extension = md.getExtension();
        if (extension == null)
        {
            return false;
        }
        EStructuralFeature state = extension.eClass().getEStructuralFeature(feature.getName());
        if (state == null || state.getEType() != MdClassExtensionTypePackage.Literals.MD_PROPERTY_STATE)
        {
            return false;
        }
        if (!isStateDependent(extension, state))
        {
            return false;
        }
        Object value = extension.eGet(state);
        return value == null || value == MdPropertyState.NONE;
    }

    static boolean isStateDependent(ObjectExtension extension, EStructuralFeature state)
    {
        return !(extension instanceof ConfigurationExtension
            && state == MdClassExtensionPackage.Literals.MD_OBJECT_EXTENSION__SYNONYM);
    }

    static MdPropertyState stateOf(EObject object, EStructuralFeature feature)
    {
        if (!(object instanceof MdObject) || feature == null)
        {
            return null;
        }
        ObjectExtension extension = ((MdObject)object).getExtension();
        if (extension == null)
        {
            return null;
        }
        EStructuralFeature state = extension.eClass().getEStructuralFeature(feature.getName());
        if (state == null || state.getEType() != MdClassExtensionTypePackage.Literals.MD_PROPERTY_STATE)
        {
            return null;
        }
        Object value = extension.eGet(state);
        return value instanceof MdPropertyState ? (MdPropertyState)value : null;
    }

    /**
     * The type-extension level of an owner class at a runtime version, by the class itself (EDT compares
     * the EClass by identity, so a subclass does not count).
     *
     * @param owner the class of the object that owns the type, may be {@code null}
     * @param version the extension project's runtime version
     * @return the level
     */
    static Level levelOf(EClass owner, Version version)
    {
        if (owner == MdClassPackage.Literals.ACCOUNTING_FLAG
            || owner == MdClassPackage.Literals.EXT_DIMENSION_ACCOUNTING_FLAG)
        {
            return Level.ONE_STATUS_ONLY;
        }
        if (requiresPlatform8324(owner))
        {
            return version.isLessThan(Version.V8_3_24) ? Level.ONE_STATUS_ONLY : Level.CAN_EXTEND;
        }
        if (owner == MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES
            || owner == MdClassPackage.Literals.DEFINED_TYPE || owner == MdClassPackage.Literals.COMMON_ATTRIBUTE)
        {
            return version.isLessThan(Version.V8_3_20) ? Level.CHECKED_ONLY : Level.CAN_EXTEND;
        }
        return Level.CAN_EXTEND;
    }

    private static boolean requiresPlatform8324(EClass owner)
    {
        return owner == MdClassPackage.Literals.FIELD || owner == MdClassPackage.Literals.DIMENSION
            || owner == MdClassPackage.Literals.RESOURCE || owner == MdClassPackage.Literals.FUNCTION;
    }

    static void requireStillWritten(EObject target, EStructuralFeature feature, EStructuralFeature binding,
        String fqn)
    {
        EStructuralFeature dropped;
        if (wouldDrop(target, feature))
        {
            dropped = feature;
        }
        else
        {
            dropped = wouldDrop(target, binding) ? binding : null;
        }
        if (dropped == null)
        {
            return;
        }
        String name = fqn != null ? fqn : ((MdObject)target).getName();
        String property = dropped.getName();
        throw Refusals.state("'" + property + "' of " + name + " was not written: " + name + " is adopted, and " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + "the extension state of '" + property + "' became None while the call waited - EDT writes a property " //$NON-NLS-1$ //$NON-NLS-2$
            + "of an adopted object to the extension's .mdo only while the extension marks it, so the value would " //$NON-NLS-1$
            + "not reach the file; retry the call, which then says how it can be changed." + AdoptedWriteRefusals.NOTHING_CHANGED); //$NON-NLS-1$
    }
}
