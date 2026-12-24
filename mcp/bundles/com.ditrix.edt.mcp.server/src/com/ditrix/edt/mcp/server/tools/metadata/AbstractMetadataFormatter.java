/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;
import java.util.List;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.StandardAttribute;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.AdoptedTypeCell;
import com.ditrix.edt.mcp.server.utils.MetadataTypeLabels.TypeList;

/**
 * Base class for metadata formatters with common utility methods.
 */
public abstract class AbstractMetadataFormatter implements IMetadataFormatter
{
    protected static final String DASH = "-"; //$NON-NLS-1$
    static final String PROPERTY = "Property"; //$NON-NLS-1$
    static final String VALUE = "Value"; //$NON-NLS-1$
    static final String SYNONYM = "Synonym"; //$NON-NLS-1$

    /**
     * Per-section row cap for the unbounded EMF-reflection dumps
     * ({@link #formatAllDynamicProperties} over every structural feature, and
     * {@link MetadataReferenceRows#formatReferenceCollection} over every referencing object). Without
     * it, the {@code full:true} details of a heavily-referenced object can produce
     * an arbitrarily large section even before the global output guard runs. When a
     * section has more rows than this it is cut here and a single notice row records
     * how many were omitted; below the cap the output is byte-for-byte identical, so
     * ordinary objects are unaffected. This bounds the dump per section, while the
     * central {@code OutputSizeGuard} caps the assembled result as a whole.
     */
    protected static final int MAX_DYNAMIC_ROWS = 200;

    /**
     * Format basic properties common to all MdObjects.
     */
    protected void formatBasicProperties(StringBuilder sb, MdObject mdObject, String language)
    {
        MetadataTable.addSectionHeader(sb, "Basic Properties"); //$NON-NLS-1$
        MetadataTable.startTable(sb, PROPERTY, VALUE);
        MetadataTable.addPropertyRow(sb, "Name", mdObject.getName()); //$NON-NLS-1$
        MetadataTable.addPropertyRow(sb, SYNONYM, MetadataScalarValues.getSynonym(mdObject.getSynonym(), language));

        String comment = mdObject.getComment();
        if (comment != null && !comment.isEmpty())
        {
            MetadataTable.addPropertyRow(sb, "Comment", comment); //$NON-NLS-1$
        }
        // The object's own type-valued properties (a constant's Type, an event subscription's Source ...):
        // for these objects it is what the object IS, so the default view carries it too (issue #955).
        EClass eClass = mdObject.eClass();
        if (eClass == null)
        {
            return;
        }
        for (EStructuralFeature feature : eClass.getEAllStructuralFeatures())
        {
            if (isTypeDescriptionFeature(feature))
            {
                MetadataTable.addPropertyRow(sb, MetadataScalarValues.formatFeatureName(feature.getName()),
                    typeFeatureCell(mdObject, feature, TypeList.BASIC));
            }
        }
        if (mdObject instanceof EventSubscription subscription)
        {
            String event = subscription.getEvent();
            String handler = subscription.getHandler();
            MetadataTable.addPropertyRow(sb, "Event", event == null || event.isBlank() ? DASH : event);
            MetadataTable.addPropertyRow(sb, "Handler", handler == null || handler.isBlank() ? DASH : handler);
        }
    }

    /**
     * Whether {@code feature} is a stored, single-valued, CONTAINED type description of its object - an
     * event subscription's {@code source}, a constant's / defined type's / session parameter's / common
     * attribute's / filter criterion's / chart of characteristic types' {@code type}, a command's
     * {@code commandParameterType}. Every containment reference is otherwise left to the collection
     * formatters, which render only MANY-valued ones, so before issue #955 none of these was shown by
     * either view.
     *
     * @param feature the feature to test
     * @return {@code true} for a type-valued property to render as a Property / Value row
     */
    protected static boolean isTypeDescriptionFeature(EStructuralFeature feature)
    {
        if (!(feature instanceof EReference))
        {
            return false;
        }
        EReference ref = (EReference)feature;
        if (!ref.isContainment() || ref.isMany() || ref.isDerived() || ref.isTransient() || ref.isVolatile())
        {
            return false;
        }
        return McorePackage.Literals.TYPE_DESCRIPTION.isSuperTypeOf(ref.getEReferenceType());
    }

    /**
     * The value cell of a type-valued property: its types the way attribute tables print them (one shared
     * rendering, {@link MetadataScalarValues#formatType}), {@link #DASH} when it holds none; for an object an extension adopted,
     * what the extension stores about it ({@link AdoptedTypeCell}).
     *
     * @param owner the object
     * @param feature a feature {@link #isTypeDescriptionFeature} accepts
     * @return the cell text, never {@code null}
     */
    protected String typeFeatureCell(EObject owner, EStructuralFeature feature)
    {
        return typeFeatureCell(owner, feature, TypeList.ALL);
    }

    protected String typeFeatureCell(EObject owner, EStructuralFeature feature, TypeList view)
    {
        return typeFeatureCell(owner, feature, view, null);
    }

    protected String typeFeatureCell(EObject owner, EStructuralFeature feature, TypeList view,
        org.eclipse.core.resources.IProject project)
    {
        Object value = owner.eGet(feature);
        String text = value instanceof TypeDescription type ? MetadataScalarValues.formatType(type, view) : DASH;
        return AdoptedTypeCell.render(owner, feature, text, project, view);
    }

    /**
     * Format StandardAttributes section if the object has them.
     * StandardAttributes are only present in certain metadata types like BasicDbObject, BasicTabularSection, etc.
     *
     * @param sb StringBuilder to append to
     * @param eObject The metadata object (will check if it has getStandardAttributes() method)
     * @param language Language for synonyms
     */
    protected void formatStandardAttributes(StringBuilder sb, EObject eObject, String language)
    {
        // Use reflection to check if this object has getStandardAttributes() method
        // This method exists in: BasicDbObject, BasicTabularSection, and Register types
        try
        {
            java.lang.reflect.Method method = eObject.getClass().getMethod("getStandardAttributes"); //$NON-NLS-1$
            @SuppressWarnings("unchecked")
            EList<StandardAttribute> standardAttributes = (EList<StandardAttribute>) method.invoke(eObject);

            if (standardAttributes != null && !standardAttributes.isEmpty())
            {
                MetadataTable.addSectionHeader(sb, "StandardAttributes"); //$NON-NLS-1$
                MetadataTable.startTable(sb, "Name", SYNONYM, "Fill Checking", "Full Text Search", "Password Mode", "Multi Line", "Quick Choice", "Create On Input", "Data History"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$

                for (StandardAttribute attr : standardAttributes)
                {
                    String name = attr.getName();
                    String synonym = MetadataScalarValues.getSynonym(attr.getSynonym(), language);

                    MetadataTable.addTableRow(sb,
                        name != null ? name : DASH,
                        synonym != null && !synonym.isEmpty() ? synonym : DASH,
                        MetadataScalarValues.formatEnum(attr.getFillChecking()),
                        MetadataScalarValues.formatEnum(attr.getFullTextSearch()),
                        MetadataScalarValues.formatBoolean(attr.isPasswordMode()),
                        MetadataScalarValues.formatBoolean(attr.isMultiLine()),
                        MetadataScalarValues.formatEnum(attr.getQuickChoice()),
                        MetadataScalarValues.formatEnum(attr.getCreateOnInput()),
                        MetadataScalarValues.formatEnum(attr.getDataHistory())
                    );
                }
            }
        }
        catch (NoSuchMethodException e)
        {
            // This object doesn't have StandardAttributes - perfectly normal
            // Do nothing
        }
        catch (Exception e)
        {
            // Log error but don't fail the entire formatting
            Log.error("Error formatting StandardAttributes", e); //$NON-NLS-1$
        }
    }

    // ========== Dynamic EMF Reflection Methods ==========

    /**
     * Dynamically format ALL properties of an EObject using EMF reflection.
     * This method iterates over all structural features and formats them.
     *
     * @param sb StringBuilder to append to
     * @param eObject The object to format
     * @param language Language for synonyms
     * @param sectionTitle Title for this section (e.g., "All Properties")
     */
    protected void formatAllDynamicProperties(StringBuilder sb, EObject eObject, String language, String sectionTitle)
    {
        MetadataTable.addSectionHeader(sb, sectionTitle);
        MetadataTable.startTable(sb, PROPERTY, VALUE);

        List<EStructuralFeature> features = eObject.eClass().getEAllStructuralFeatures();

        // Bound the dump: a row is emitted only for a rendered property, and at most
        // MAX_DYNAMIC_ROWS rows are emitted, after which a single notice row records
        // how many properties were omitted. Below the cap this is a pure no-op.
        int rendered = 0;
        int omitted = 0;
        for (EStructuralFeature feature : features) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if (isSkippableFeature(feature))
            {
                continue;
            }

            String valueStr = dynamicProperty(eObject, feature, language);
            if (valueStr == null)
            {
                continue;
            }

            if (rendered >= MAX_DYNAMIC_ROWS)
            {
                omitted++;
                continue;
            }
            MetadataTable.addPropertyRow(sb, MetadataScalarValues.formatFeatureName(feature.getName()), valueStr);
            rendered++;
        }
        if (omitted > 0)
        {
            MetadataTable.appendTruncatedRow(sb, omitted, "properties"); //$NON-NLS-1$
        }
    }

    private String dynamicProperty(EObject eObject, EStructuralFeature feature, String language)
    {
        // A type-valued property is shown even when it holds no type: an empty source or type is
        // an answer too, and the adopted-object cell explains a value the extension does not store.
        boolean typeFeature = isTypeDescriptionFeature(feature);
        Object value = eObject.eGet(feature);
        String valueStr = typeFeature ? typeFeatureCell(eObject, feature)
            : MetadataDynamicValues.formatDynamicValue(value, language, true);

        if (!typeFeature && (valueStr == null || valueStr.equals(DASH)))
        {
            if (value instanceof Collection<?> values && values.isEmpty())
            {
                return ""; //$NON-NLS-1$
            }
            if (value == null)
            {
                return null;
            }
        }
        return valueStr == null ? DASH : valueStr;
    }

    /**
     * Decides whether a structural feature is excluded from the dynamic property
     * dump: derived/transient/volatile features (computed, not stored) and
     * containment references (handled separately as collections) are skipped - except a
     * single contained type description ({@link #isTypeDescriptionFeature}), which no
     * collection formatter renders (issue #955).
     *
     * @param feature the structural feature to test
     * @return {@code true} if the feature should be skipped
     */
    private static boolean isSkippableFeature(EStructuralFeature feature)
    {
        // Skip derived, transient, and volatile features (they're computed, not stored)
        if (feature.isDerived() || feature.isTransient() || feature.isVolatile())
        {
            return true;
        }

        // Skip containment references (handled separately as collections)
        return feature instanceof EReference && ((EReference) feature).isContainment()
            && !isTypeDescriptionFeature(feature);
    }
}
