/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Arrays;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.ReferenceValue;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceLabels;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/** Renders a stable label for a metadata reference or a simple value wrapper. */
final class EObjectReferenceText
{
    private EObjectReferenceText()
    {
    }

    /**
     * Format an EObject reference as a string.
     * For MdObject: returns "TypeName.ObjectName"
     * For BmObject with name: returns "TypeName.ObjectName"
     * For ReferenceValue: unwraps and formats the contained value
     * For simple wrappers: returns the primary value
     * For complex objects: returns the class name
     *
     * @param eObj the EObject to format
     * @return formatted string representation
     */
    public static String formatReference(EObject eObj)
    {
        if (eObj == null)
        {
            return ""; //$NON-NLS-1$
        }

        if (eObj instanceof MdObject proxy && proxy.eIsProxy())
        {
            return MetadataReferenceLabels.referenceAddress(proxy);
        }

        if (eObj instanceof ReferenceValue)
        {
            ReferenceValue refValue = (ReferenceValue) eObj;
            EObject containedValue = refValue.getValue();
            if (containedValue != null)
            {
                // Recursively format the contained object
                return formatReference(containedValue);
            }
            return ""; //$NON-NLS-1$
        }

        // A nested subsystem is shown by its whole chain: Subsystem.<Name> alone names a top-level one
        // (issue #1053). A walk cut short, or a parent that does not list
        // the level below it, has no confirmed chain and falls back to Type.Name.
        if (eObj instanceof Subsystem)
        {
            String chain = SubsystemUtils.confirmedChainFqn((Subsystem) eObj);
            if (chain != null)
            {
                return chain;
            }
        }

        // MdObject: show as Type.Name
        if (eObj instanceof MdObject)
        {
            MdObject mdObj = (MdObject) eObj;
            String address = MetadataReferenceLabels.memberAddress(mdObj);
            return address != null ? address : mdObj.eClass().getName() + "." + mdObj.getName(); //$NON-NLS-1$
        }

        // Simple wrapper: show primary value
        if (EObjectInspector.isSimpleValueHolder(eObj))
        {
            return EObjectPrimaryValue.getPrimaryValueAsString(eObj);
        }

        return formatNamedReference(eObj);
    }

    private static String formatNamedReference(EObject eObj)
    {
        // For BmObject with name property (PredefinedItem, etc.) - show as Type.Name format
        EStructuralFeature nameFeature = eObj.eClass().getEStructuralFeature("name"); //$NON-NLS-1$
        if (nameFeature != null)
        {
            Object name = eObj.eGet(nameFeature);
            if (name != null && !name.toString().isEmpty())
            {
                // If it's a BmObject with a name, use Type.Name format (like MdObject)
                String typeName = getCleanClassName(eObj);
                return typeName + "." + name; //$NON-NLS-1$
            }
        }

        return formatByAlternativeNameFeature(eObj);
    }

    /**
     * Try alternative name features (some objects use different naming) and otherwise
     * fall back to the clean class name.
     *
     * @param eObj the EObject to format
     * @return "Type.Value" for the first matching alternative feature, or the clean class name
     */
    private static String formatByAlternativeNameFeature(EObject eObj)
    {
        // Try alternative name features (some objects use different naming)
        for (String altName : Arrays.asList("id", "identifier", "code")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            EStructuralFeature altFeature = eObj.eClass().getEStructuralFeature(altName);
            if (altFeature != null)
            {
                Object value = eObj.eGet(altFeature);
                if (value != null && !value.toString().isEmpty())
                {
                    return getCleanClassName(eObj) + "." + value; //$NON-NLS-1$
                }
            }
        }

        // Fallback: clean class name without Impl suffix
        return getCleanClassName(eObj);
    }

    /**
     * Get a simple class name without "Impl" suffix.
     *
     * @param eObj the EObject
     * @return clean class name
     */
    public static String getCleanClassName(EObject eObj)
    {
        if (eObj == null)
        {
            return ""; //$NON-NLS-1$
        }
        String name = eObj.eClass().getName();
        if (name.endsWith("Impl")) //$NON-NLS-1$
        {
            name = name.substring(0, name.length() - 4);
        }
        return name;
    }
}
