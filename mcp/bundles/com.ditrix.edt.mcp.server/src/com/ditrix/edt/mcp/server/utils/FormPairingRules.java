/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.ExtInfoRequirement;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.Objects;

import org.eclipse.emf.ecore.EObject;

/** Determines which extension object a member requires and whether that can be established. */
public final class FormPairingRules
{
    private FormPairingRules()
    {
    }

    /**
     * The ext-info {@code element} requires, resolving its content form from containment and keeping
     * readable-none distinct from unreadable.
     *
     * @param element the form root or item to inspect
     * @return its three-valued ext-info requirement
     */
    public static ExtInfoRequirement extInfoRequirement(EObject element)
    {
        EObject formModel = element == null ? null : FormAttributeUsage.contentFormOf(element);
        return extInfoRequirement(formModel, element);
    }

    /**
     * The ext-info {@code element} requires when its content-form root is already known.
     *
     * <p>A Table's dotted path ends at a metadata leaf this model does not resolve, and the platform
     * decides from that leaf, so its requirement cannot be read here.</p>
     *
     * <p>For a single-segment Table path, a multi-typed attribute requires no node: the platform
     * likewise answers null unless the value type holds exactly one type.</p>
     *
     * @param formModel the content form owning {@code element}, or {@code null} when unavailable
     * @param element the form root or item to inspect
     * @return its three-valued ext-info requirement
     */
    public static ExtInfoRequirement extInfoRequirement(EObject formModel, EObject element)
    {
        if (element == null)
        {
            return ExtInfoRequirement.UNREADABLE;
        }
        if (element.eClass().getEStructuralFeature(FEATURE_ATTRIBUTES) != null)
        {
            return rootRequirement(element);
        }
        if (ECLASS_TABLE.equals(element.eClass().getName()))
        {
            return tableRequirement(formModel, element);
        }
        if (element.eClass().getEStructuralFeature(FEATURE_EXT_INFO) == null)
        {
            return ExtInfoRequirement.NONE;
        }
        return FormItemExtInfo.kindDecidesExtInfo(element)
            ? ExtInfoRequirement.of(FormItemExtInfo.extInfoClassifierNameFor(element))
            : ExtInfoRequirement.UNREADABLE;
    }

    private static ExtInfoRequirement rootRequirement(EObject element)
    {
        if (!FormRootExtInfo.hasMainAttribute(element))
        {
            return ExtInfoRequirement.NONE;
        }
        String category = FormRootExtInfo.mainAttributeCategory(element);
        if (category == null
            || FormRootExtInfo.FORM_EXT_INFO_CATEGORIES_WITH_POSSIBLE_WRITER_NODE.contains(category))
        {
            return ExtInfoRequirement.UNREADABLE;
        }
        return ExtInfoRequirement.of(FormRootExtInfo.FORM_EXT_INFO_BY_TYPE_CATEGORY.get(category));
    }

    private static ExtInfoRequirement tableRequirement(EObject formModel, EObject element)
    {
        String dataPath = String.join(".", FormAttributePaths.dataPathSegments(element)); //$NON-NLS-1$
        if (dataPath.isEmpty())
        {
            return ExtInfoRequirement.UNREADABLE;
        }
        if (dataPath.indexOf('.') >= 0)
        {
            return ExtInfoRequirement.UNREADABLE;
        }
        if (formModel == null)
        {
            return ExtInfoRequirement.UNREADABLE;
        }
        EObject attribute = FormMemberLookup.findFormAttribute(formModel, dataPath);
        if (attribute == null)
        {
            return ExtInfoRequirement.UNREADABLE;
        }
        String category = FormAttributeExtInfo.singleValueTypeCategory(attribute);
        return "DynamicList".equals(category) //$NON-NLS-1$
            ? ExtInfoRequirement.of("DynamicListTableExtInfo") //$NON-NLS-1$
            : ExtInfoRequirement.NONE;
    }

    /**
     * Whether the event union {@link FormEventCatalog#availableEvents} builds for {@code element} is the WHOLE set
     * the platform publishes: its ext-info pairing must be readable and exactly the node it carries.
     *
     * <p>Map membership is deliberately not a condition. {@link FormPlatformTypes#PLATFORM_TYPE_BY_ECLASS} is the
     * platform's own map, and its lookup is keyed by exact EClass, so a miss on either side is the
     * platform answering "no type, no events", not a gap in our knowledge.</p>
     *
     * <p>This cannot create a false accusation: a whole union with no mapped type produces an empty
     * name list, and {@link FormEventCatalog#availableEventNames} also rejects an incompletely resolved union. The
     * caller never accuses from any empty list.</p>
     */
    static boolean publishesKnownEventSet(EObject element)
    {
        ExtInfoRequirement required = extInfoRequirement(element);
        if (!required.readable())
        {
            return false;
        }
        EObject ext = FormModelAccess.singleReference(element, FEATURE_EXT_INFO);
        return Objects.equals(required.classifier(), ext == null ? null : ext.eClass().getName());
    }
}
