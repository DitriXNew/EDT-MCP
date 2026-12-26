/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.FontValue;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.PaletteColor;
import com._1c.g5.v8.dt.metadata.mdclass.StyleItem;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com._1c.g5.v8.dt.metadata.mdtype.AbstractMdType;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeLabels.TypeList;
import com.ditrix.edt.mcp.server.utils.PersistedContents;
import com.ditrix.edt.mcp.server.utils.StyleValueBuilder;

/**
 * Universal metadata formatter that can format any MdObject type
 * using dynamic EMF reflection.
 *
 * This replaces all individual type-specific formatters (CatalogFormatter,
 * DocumentFormatter, etc.) with a single universal implementation.
 */
public class UniversalMetadataFormatter extends AbstractMetadataFormatter
{
    private static final UniversalMetadataFormatter INSTANCE = new UniversalMetadataFormatter();
    private final IProject project;

    public UniversalMetadataFormatter()
    {
        this(null);
    }

    UniversalMetadataFormatter(IProject project)
    {
        this.project = project;
    }

    @Override
    protected String typeFeatureCell(EObject owner, EStructuralFeature feature, TypeList view)
    {
        return typeFeatureCell(owner, feature, view, project);
    }

    /** Table column / property label for a value cell. */
    static final String VALUE_TOKEN = "Value"; //$NON-NLS-1$

    /** Table column / property label for a synonym cell. */
    static final String SYNONYM_TOKEN = "Synonym"; //$NON-NLS-1$

    /** Table column label for an origin cell. */
    static final String ORIGIN_TOKEN = "Origin"; //$NON-NLS-1$

    /**
     * Gets the singleton instance.
     */
    public static UniversalMetadataFormatter getInstance()
    {
        return INSTANCE;
    }

    @Override
    public String getMetadataType()
    {
        // Universal formatter can handle any type
        return "*"; //$NON-NLS-1$
    }

    @Override
    public boolean canFormat(MdObject mdObject)
    {
        // Can format any MdObject
        return mdObject != null;
    }

    public record Outcome(String text, String error) { }

    public Outcome formatOutcome(MdObject mdObject, boolean full, String language)
    {
        return mdObject == null ? new Outcome(null, "MdObject is null")
            : new Outcome(formatValue(mdObject, full, language), null);
    }

    @Override
    public String format(MdObject mdObject, boolean full, String language)
    {
        Outcome result = formatOutcome(mdObject, full, language);
        if (result.error() != null) throw new IllegalArgumentException(result.error());
        return result.text();
    }

    private String formatValue(MdObject mdObject, boolean full, String language)
    {

        StringBuilder sb = new StringBuilder();

        // Get type name dynamically from EMF class
        String typeName = mdObject.eClass().getName();

        MetadataTable.addMainHeader(sb, typeName, mdObject.getName());

        if (full)
        {
            // Full mode: use dynamic EMF reflection to show ALL properties
            formatAllDynamicProperties(sb, mdObject, language, "All Properties"); //$NON-NLS-1$

            // Format StandardAttributes if present (BasicDbObject, BasicTabularSection, Register types)
            formatStandardAttributes(sb, mdObject, language);
        }
        else
        {
            // Basic mode: show basic properties
            formatBasicProperties(sb, mdObject, language);
            switch (typeName)
            {
                case "CommonCommand", "CommonTemplate", "DocumentJournal", "ExternalDataSource",
                    "FilterCriterion", "FunctionalOption", "FunctionalOptionsParameter", "Sequence", "WSReference" ->
                    sb.append("\nMore properties: use 'full: true'.\n");
                default -> { }
            }

            // Format StandardAttributes if present (BasicDbObject, BasicTabularSection, Register types)
            formatStandardAttributes(sb, mdObject, language);
        }

        // Render the single-valued StyleItem value (Color / Font). It is a containment reference but
        // not a collection, so neither formatContainmentCollections (isMany only) nor
        // formatAllDynamicProperties (skips containment refs) shows it; without this branch the value
        // set by modify_metadata is invisible in get_metadata_details.
        if (mdObject instanceof StyleItem)
        {
            formatStyleItemValue(sb, (StyleItem) mdObject);
        }
        else if (mdObject instanceof PaletteColor)
        {
            MetadataTable.addSectionHeader(sb, VALUE_TOKEN);
            MetadataTable.startTable(sb, "Property", VALUE_TOKEN); //$NON-NLS-1$
            MetadataTable.addPropertyRow(sb, "Color", StyleValueBuilder.renderColor(((PaletteColor)mdObject).getColor())); //$NON-NLS-1$
        }

        // Format containment collections (attributes, tabular sections, forms, commands, etc.)
        new MetadataContainment(this).formatContainmentCollections(sb, mdObject, full, language);
        if (full)
        {
            formatProducedTypes(sb, mdObject);
        }

        return sb.toString();
    }

    private void formatProducedTypes(StringBuilder sb, MdObject root)
    {
        StringBuilder rows = new StringBuilder();
        appendProducedTypes(rows, root);
        for (EObject child : PersistedContents.descendants(root))
        {
            if (child instanceof MdObject member)
            {
                appendProducedTypes(rows, member);
            }
        }
        if (rows.length() > 0)
        {
            MetadataTable.addSectionHeader(sb, "Produced Types");
            MetadataTable.startTable(sb, "Object", "Type", "typeId", "valueTypeId");
            sb.append(rows);
        }
    }

    private void appendProducedTypes(StringBuilder rows, MdObject owner)
    {
        EObject types = MdClassUtil.getProducedTypes(owner);
        if (types == null)
        {
            return;
        }
        for (EObject child : PersistedContents.of(types))
        {
            if (child instanceof AbstractMdType type)
            {
                MetadataTable.addTableRow(rows, MetadataNodeResolver.addressOf(owner), child.eContainingFeature().getName(),
                    type.getTypeId() == null ? DASH : type.getTypeId().toString(),
                    type.getValueTypeId() == null ? DASH : type.getValueTypeId().toString());
            }
        }
    }

    /**
     * Renders a {@link StyleItem}'s value (a {@link ColorValue} or {@link FontValue}) as a small
     * Property/Value table, so the color / font assigned by {@code modify_metadata} is visible in
     * get_metadata_details. The Color / Font rendering (incl. the AutoColor-first ordering) is shared
     * with the assignable view via {@link StyleValueBuilder}.
     */
    private void formatStyleItemValue(StringBuilder sb, StyleItem styleItem)
    {
        MetadataTable.addSectionHeader(sb, VALUE_TOKEN);
        MetadataTable.startTable(sb, "Property", VALUE_TOKEN); //$NON-NLS-1$
        MetadataTable.addPropertyRow(sb, "Style Type", MetadataScalarValues.formatEnum(styleItem.getType())); //$NON-NLS-1$

        Value value = styleItem.getValue();
        if (value instanceof ColorValue)
        {
            MetadataTable.addPropertyRow(sb, "Color", StyleValueBuilder.renderColor(((ColorValue) value).getValue())); //$NON-NLS-1$
        }
        else if (value instanceof FontValue)
        {
            MetadataTable.addPropertyRow(sb, "Font", StyleValueBuilder.renderFont(((FontValue) value).getValue())); //$NON-NLS-1$
        }
        else
        {
            MetadataTable.addPropertyRow(sb, VALUE_TOKEN, DASH);
        }
    }
}
