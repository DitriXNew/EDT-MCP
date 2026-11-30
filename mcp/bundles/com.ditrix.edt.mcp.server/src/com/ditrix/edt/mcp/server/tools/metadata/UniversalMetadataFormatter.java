/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import java.util.Collection;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.metadata.mdclass.AutoRegistrationChanges;
import com._1c.g5.v8.dt.metadata.mdclass.BasicCommand;
import com._1c.g5.v8.dt.metadata.mdclass.BasicFeature;
import com._1c.g5.v8.dt.metadata.mdclass.DbObjectTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.HierarchicalDbObjectTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.CharacteristicsDescription;
import com._1c.g5.v8.dt.metadata.mdclass.CommonAttributeContentItem;
import com._1c.g5.v8.dt.metadata.mdclass.DbObjectAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.ExchangePlanContentItem;
import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.FontValue;
import com._1c.g5.v8.dt.mcore.Value;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Method;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.PaletteColor;
import com._1c.g5.v8.dt.metadata.mdclass.StandardAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.StyleItem;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.metadata.mdclass.URLTemplate;
import com._1c.g5.v8.dt.metadata.mdtype.AbstractMdType;
import com._1c.g5.v8.dt.metadata.mdclass.util.MdClassUtil;
import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.ExtensionOriginUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector;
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
    protected String typeFeatureCell(EObject owner, EStructuralFeature feature)
    {
        return typeFeatureCell(owner, feature, project);
    }

    /** Table column / property label for a value cell. */
    private static final String VALUE_TOKEN = "Value"; //$NON-NLS-1$

    /** Table column / property label for a synonym cell. */
    private static final String SYNONYM_TOKEN = "Synonym"; //$NON-NLS-1$

    /** Table column label for an origin cell. */
    private static final String ORIGIN_TOKEN = "Origin"; //$NON-NLS-1$

    /** Explicit marker for a common-attribute content item whose owner no longer resolves. */
    private static final String UNRESOLVED_METADATA = "[unresolved metadata]"; //$NON-NLS-1$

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
        
        addMainHeader(sb, typeName, mdObject.getName());
        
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
            addSectionHeader(sb, VALUE_TOKEN);
            startTable(sb, "Property", VALUE_TOKEN); //$NON-NLS-1$
            addPropertyRow(sb, "Color", StyleValueBuilder.renderColor(((PaletteColor)mdObject).getColor())); //$NON-NLS-1$
        }

        // Format containment collections (attributes, tabular sections, forms, commands, etc.)
        formatContainmentCollections(sb, mdObject, full, language);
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
            addSectionHeader(sb, "Produced Types");
            startTable(sb, "Object", "Type", "typeId", "valueTypeId");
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
                addTableRow(rows, MetadataNodeResolver.addressOf(owner), child.eContainingFeature().getName(),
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
        addSectionHeader(sb, VALUE_TOKEN);
        startTable(sb, "Property", VALUE_TOKEN); //$NON-NLS-1$
        addPropertyRow(sb, "Style Type", formatEnum(styleItem.getType())); //$NON-NLS-1$

        Value value = styleItem.getValue();
        if (value instanceof ColorValue)
        {
            addPropertyRow(sb, "Color", StyleValueBuilder.renderColor(((ColorValue) value).getValue())); //$NON-NLS-1$
        }
        else if (value instanceof FontValue)
        {
            addPropertyRow(sb, "Font", StyleValueBuilder.renderFont(((FontValue) value).getValue())); //$NON-NLS-1$
        }
        else
        {
            addPropertyRow(sb, VALUE_TOKEN, DASH);
        }
    }

    /**
     * Format all containment collections (attributes, tabular sections, forms, commands, etc.)
     */
    private void formatContainmentCollections(StringBuilder sb, MdObject mdObject, boolean full, String language)
    {
        for (EStructuralFeature feature : mdObject.eClass().getEAllStructuralFeatures())
        {
            Collection<?> collection = eligibleContainmentCollection(feature, mdObject);
            if (collection == null || collection.isEmpty())
            {
                continue;
            }

            String collectionName = formatFeatureName(((EReference) feature).getName());

            // Special handling for known collection types
            Object firstItem = collection.iterator().next();

            dispatchContainmentCollection(sb, collectionName, collection, firstItem, full, language);
        }
    }

    /**
     * Returns the containment-collection value of {@code feature} on {@code mdObject} when the
     * feature is a non-derived, non-transient, non-volatile, set, many-valued containment
     * {@link EReference} whose value is a {@link Collection}; otherwise returns {@code null}.
     * Mirrors the original skip guards (each {@code null} return matches a {@code continue}).
     */
    private static Collection<?> eligibleContainmentCollection(EStructuralFeature feature, MdObject mdObject)
    {
        if (!(feature instanceof EReference))
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        EReference ref = (EReference) feature;

        // Only process containment many-valued references
        if (!ref.isContainment() || !ref.isMany())
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        // Skip derived, transient, volatile
        if (ref.isDerived() || ref.isTransient() || ref.isVolatile())
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        if (!mdObject.eIsSet(ref))
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        Object value = mdObject.eGet(ref);
        if (!(value instanceof Collection))
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        return (Collection<?>) value;
    }

    /**
     * Dispatches a non-empty containment collection to the matching type-specific formatter, based on
     * the runtime type of its first element ({@code firstItem}). Preserves the original if/else-if order.
     */
    private void dispatchContainmentCollection(StringBuilder sb, String collectionName, Collection<?> collection,
        Object firstItem, boolean full, String language)
    {
        if (firstItem instanceof BasicForm)
        {
            formatFormsCollection(sb, collectionName, collection, language);
        }
        else if (firstItem instanceof BasicCommand)
        {
            formatCommandsCollection(sb, collectionName, collection, language);
        }
        else if (firstItem instanceof StandardAttribute)
        {
            // StandardAttributes are now formatted via formatStandardAttributes() method
            // Skip them here to avoid duplication
        }
        else if (firstItem instanceof CharacteristicsDescription)
        {
            formatCharacteristicsCollection(sb, collectionName, collection);
        }
        else if (firstItem instanceof BasicTabularSection)
        {
            // Tabular Sections - format with extended details
            formatTabularSectionsExtended(sb, collectionName, collection, full, language);
        }
        else if (firstItem instanceof BasicFeature)
        {
            // Attributes - format with extended properties
            formatAttributesCollection(sb, collectionName, collection, full, language);
        }
        else if (firstItem instanceof java.util.Map.Entry)
        {
            // Handle EMap collections like Synonym, ObjectPresentation
            formatMapEntryCollection(sb, collectionName, collection);
        }
        else if (firstItem instanceof CommonAttributeContentItem)
        {
            formatCommonAttributeContentCollection(sb, collectionName, collection);
        }
        else if (firstItem instanceof ExchangePlanContentItem)
        {
            formatExchangePlanContentCollection(sb, collectionName, collection);
        }
        else if (full && firstItem instanceof BasicTemplate)
        {
            formatTemplatesCollection(sb, collectionName, collection, language);
        }
        else if (firstItem instanceof URLTemplate)
        {
            formatUrlTemplatesCollection(sb, collectionName, collection, full, language);
        }
        else if (firstItem instanceof Method)
        {
            formatUrlTemplateMethodsCollection(sb, collectionName, collection, full);
        }
        else if (firstItem instanceof MdObject)
        {
            formatMdObjectCollection(sb, collectionName, collection, full, language);
        }
        else if (firstItem instanceof EObject)
        {
            formatEObjectCollection(sb, collectionName, collection);
        }
    }

    /**
     * Formats the owners and per-owner use values of a common attribute. Owner FQNs use the same
     * {@code Type.Name} representation accepted by {@code modify_metadata}'s {@code content}
     * payload. A missing owner is rendered explicitly because an empty cell would make a dangling
     * content entry look valid.
     */
    private void formatCommonAttributeContentCollection(StringBuilder sb, String name, Collection<?> items)
    {
        addSectionHeader(sb, name);
        startTable(sb, "Metadata", "Use"); //$NON-NLS-1$ //$NON-NLS-2$

        for (Object item : items)
        {
            if (item instanceof CommonAttributeContentItem)
            {
                CommonAttributeContentItem contentItem = (CommonAttributeContentItem)item;
                MdObject metadata = contentItem.getMetadata();
                String metadataFqn = metadata == null ? UNRESOLVED_METADATA : formatEObjectReference(metadata);
                addTableRow(sb, metadataFqn, formatEnum(contentItem.getUse()));
            }
        }
    }

    /**
     * Formats an exchange plan's content: one row per member with its address and its
     * {@code autoRecord} flag ({@code Allow} / {@code Deny}) - the pair {@code modify_metadata}'s
     * {@code content[]} payload writes ({@code metadata} / {@code autoRecord}), so a written content
     * list can be read back. The member is printed by {@link MetadataNodeResolver#addressOf} (the
     * {@code Type.Name} address, {@code CalculationRegister.R.Recalculation.X} for a recalculation).
     * A real plan can list thousands of members, so at most {@link #MAX_DYNAMIC_ROWS} rows are
     * printed in content order; the notice row then counts the omitted members by flag, so the
     * Allow / Deny totals stay complete.
     */
    private void formatExchangePlanContentCollection(StringBuilder sb, String name, Collection<?> items)
    {
        addSectionHeader(sb, name);
        startTable(sb, "Object", "AutoRecord"); //$NON-NLS-1$ //$NON-NLS-2$

        int rendered = 0;
        int omittedAllow = 0;
        int omittedDeny = 0;
        for (Object item : items)
        {
            if (!(item instanceof ExchangePlanContentItem))
            {
                continue;
            }
            ExchangePlanContentItem contentItem = (ExchangePlanContentItem)item;
            AutoRegistrationChanges autoRecord = contentItem.getAutoRecord();
            if (rendered >= MAX_DYNAMIC_ROWS)
            {
                if (autoRecord == AutoRegistrationChanges.ALLOW)
                {
                    omittedAllow++;
                }
                else
                {
                    omittedDeny++;
                }
                continue;
            }
            addTableRow(sb, exchangePlanContentObject(contentItem.getMdObject()), formatEnum(autoRecord));
            rendered++;
        }
        int omitted = omittedAllow + omittedDeny;
        if (omitted > 0)
        {
            addTableRow(sb, "[truncated]", omitted + " more content items omitted (section capped at " //$NON-NLS-1$ //$NON-NLS-2$
                + MAX_DYNAMIC_ROWS + "): " + omittedAllow + " Allow, " + omittedDeny + " Deny"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
    }

    /**
     * The Object cell of an exchange-plan content row. A member that no longer resolves is not
     * dropped and not printed as a plain address: it is marked {@link #UNRESOLVED_METADATA}, followed
     * by the address its stored reference still carries (the top-object FQN of a BM proxy URI, else
     * the raw URI), so a dangling entry cannot pass for a valid one.
     */
    private static String exchangePlanContentObject(MdObject member)
    {
        if (member == null)
        {
            return UNRESOLVED_METADATA;
        }
        if (member.eIsProxy())
        {
            URI uri = member instanceof InternalEObject ? ((InternalEObject)member).eProxyURI() : null;
            String carried = proxyAddress(uri);
            return carried == null ? UNRESOLVED_METADATA : UNRESOLVED_METADATA + " " + carried; //$NON-NLS-1$
        }
        return MetadataNodeResolver.addressOf(member);
    }

    /** The address a proxy URI carries: a BM URI's top-object FQN, otherwise the URI itself. */
    private static String proxyAddress(URI uri)
    {
        if (uri == null)
        {
            return null;
        }
        try
        {
            if (BmUriUtil.isBmUri(uri))
            {
                String fqn = BmUriUtil.extractTopObjectFqn(uri);
                if (fqn != null && !fqn.isEmpty())
                {
                    return fqn;
                }
            }
        }
        catch (RuntimeException e)
        {
            // Not a well-formed BM URI: fall back to the URI text below.
        }
        return uri.toString();
    }

    /**
     * Format a collection of forms.
     */
    private void formatFormsCollection(StringBuilder sb, String name, Collection<?> forms, String language)
    {
        addSectionHeader(sb, name);
        // An Origin column is added only when at least one form is ADOPTED, i.e. this is an
        // extension's adopted object whose form(s) override the base. It marks which form is
        // overridden (core (adopted)) vs the extension's own (extension). A base configuration
        // never holds adopted forms, so its output is unchanged.
        boolean showOrigin = anyAdopted(forms);
        if (showOrigin)
        {
            startTable(sb, "Name", SYNONYM_TOKEN, "Form Type", ORIGIN_TOKEN); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            startTable(sb, "Name", SYNONYM_TOKEN, "Form Type"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        for (Object item : forms)
        {
            if (item instanceof BasicForm)
            {
                BasicForm form = (BasicForm) item;
                if (showOrigin)
                {
                    addTableRow(sb,
                        form.getName(),
                        getSynonym(form.getSynonym(), language),
                        formatEnum(form.getFormType()),
                        originCell(form));
                }
                else
                {
                    addTableRow(sb,
                        form.getName(),
                        getSynonym(form.getSynonym(), language),
                        formatEnum(form.getFormType()));
                }
            }
        }
    }

    /**
     * True when the collection holds at least one ADOPTED metadata object — i.e. an extension's
     * adopted object whose members override the base. Used to add an Origin column only where it
     * is meaningful, leaving a base configuration's output unchanged.
     */
    private static boolean anyAdopted(Collection<?> items)
    {
        for (Object item : items)
        {
            if (item instanceof MdObject && ((MdObject) item).getObjectBelonging() == ObjectBelonging.ADOPTED)
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The origin label for a member of an extension's adopted object: an ADOPTED member overrides
     * the base (core (adopted)); a NATIVE member is the extension's own (extension). Only called
     * for collections where {@link #anyAdopted(Collection)} is true.
     */
    private static String originCell(MdObject item)
    {
        return ExtensionOriginUtils.originLabel(item.getObjectBelonging(), true);
    }
    
    /**
     * Format a collection of commands.
     */
    private void formatCommandsCollection(StringBuilder sb, String name, Collection<?> commands, String language)
    {
        addSectionHeader(sb, name);
        startTable(sb, "Name", SYNONYM_TOKEN, "Group"); //$NON-NLS-1$ //$NON-NLS-2$
        
        for (Object item : commands)
        {
            if (item instanceof BasicCommand)
            {
                BasicCommand cmd = (BasicCommand) item;
                String group = formatCommandGroup(cmd.getGroup());
                addTableRow(sb,
                    cmd.getName(),
                    getSynonym(cmd.getSynonym(), language),
                    group);
            }
        }
    }
    
    /**
     * Format a collection of attributes (BasicFeature objects like CatalogAttribute, DocumentAttribute, etc.)
     * If full=true: shows extended properties (10 columns)
     * If full=false: shows compact format (Name, Synonym, Type)
     */
    private void formatAttributesCollection(StringBuilder sb, String name, Collection<?> items, boolean full, String language)
    {
        // Only add section header if name is not empty
        if (name != null && !name.isEmpty())
        {
            addSectionHeader(sb, name);
        }

        // An Origin column is added only when at least one attribute is ADOPTED (an extension's
        // adopted object whose attribute(s) override the base) - marking which attribute is
        // overridden (core (adopted)) vs the extension's own (extension). A base configuration
        // never holds adopted attributes, so its output keeps the original columns.
        boolean showOrigin = anyAdopted(items);
        if (full)
        {
            formatAttributesExtended(sb, items, showOrigin, language);
        }
        else
        {
            formatAttributesCompact(sb, items, showOrigin, language);
        }
    }

    /**
     * Renders the extended (full=true) attribute table: a 10-column layout (plus an Origin column
     * when {@code showOrigin}). Header and per-row rendering match the original inline code exactly.
     */
    private void formatAttributesExtended(StringBuilder sb, Collection<?> items, boolean showOrigin, String language)
    {
        // Extended format with 10 columns (+ Origin when adopted attributes are present)
        java.util.List<String> headers = new java.util.ArrayList<>(java.util.Arrays.asList(
            "Name", SYNONYM_TOKEN, "Type", "Indexing", "Fill Checking", "Full Text Search", "Password Mode", "Multi Line", "Quick Choice", "Create On Input")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        if (showOrigin)
        {
            headers.add(ORIGIN_TOKEN);
        }
        startTable(sb, headers.toArray(new String[0]));

        for (Object item : items)
        {
            if (item instanceof BasicFeature)
            {
                BasicFeature attr = (BasicFeature) item;

                // Get indexing if it's DbObjectAttribute
                String indexing = DASH;
                if (attr instanceof DbObjectAttribute)
                {
                    indexing = formatEnum(((DbObjectAttribute) attr).getIndexing());
                }

                String passwordMode = formatBoolean(attr.isPasswordMode()); //$NON-NLS-1$
                String multiLine = formatBoolean(attr.isMultiLine()); //$NON-NLS-1$

                // Get fullTextSearch if it's DbObjectAttribute
                String fullTextSearch = DASH;
                if (attr instanceof DbObjectAttribute)
                {
                    fullTextSearch = formatEnum(((DbObjectAttribute) attr).getFullTextSearch());
                }

                java.util.List<String> cells = new java.util.ArrayList<>(java.util.Arrays.asList(
                    attr.getName(),
                    getSynonym(attr.getSynonym(), language),
                    typeFeatureCell(attr, MdClassPackage.Literals.BASIC_FEATURE__TYPE),
                    indexing,
                    formatEnum(attr.getFillChecking()),
                    fullTextSearch,
                    passwordMode,
                    multiLine,
                    formatEnum(attr.getQuickChoice()),
                    formatEnum(attr.getCreateOnInput())));
                if (showOrigin)
                {
                    cells.add(originCell(attr));
                }
                addTableRow(sb, cells.toArray(new String[0]));
            }
        }
    }

/**
     * Renders the compact (full=false) attribute table: Name, Synonym, Type (plus an Origin column
     * when {@code showOrigin}). Output matches the original inline code exactly.
     */
    private void formatAttributesCompact(StringBuilder sb, Collection<?> items, boolean showOrigin, String language)
    {
        // Compact format - Name, Synonym, Type (+ Origin when adopted attributes are present)
        if (showOrigin)
        {
            startTable(sb, "Name", SYNONYM_TOKEN, "Type", ORIGIN_TOKEN); //$NON-NLS-1$ //$NON-NLS-2$
        }
        else
        {
            startTable(sb, "Name", SYNONYM_TOKEN, "Type"); //$NON-NLS-1$ //$NON-NLS-2$
        }

        for (Object item : items)
        {
            if (item instanceof BasicFeature)
            {
                BasicFeature attr = (BasicFeature) item;
                if (showOrigin)
                {
                    addTableRow(sb,
                        attr.getName(),
                        getSynonym(attr.getSynonym(), language),
                        typeFeatureCell(attr, MdClassPackage.Literals.BASIC_FEATURE__TYPE),
                        originCell(attr));
                }
                else
                {
                    addTableRow(sb,
                        attr.getName(),
                        getSynonym(attr.getSynonym(), language),
                        typeFeatureCell(attr, MdClassPackage.Literals.BASIC_FEATURE__TYPE));
                }
            }
        }
    }
    
    /**
     * Format tabular sections with extended details.
     * For each tabular section:
     * 1. Section header with TS name
     * 2. Properties of the TS itself (Name, Synonym, Use, Fill Checking, etc.)
     * 3. Table of TS attributes
     */
    private void formatTabularSectionsExtended(StringBuilder sb, String name, Collection<?> items, boolean full, String language)
    {
        addSectionHeader(sb, name);

        for (Object item : items)
        {
            if (item instanceof BasicTabularSection)
            {
                formatTabularSection(sb, (BasicTabularSection) item, full, language);
            }
        }
    }

    /**
     * Renders a single tabular section: its sub-header, the properties table (Name, Synonym, Comment,
     * Tool Tip, Fill Checking, and the reflective Use / Line Number Length rows) and its attributes.
     */
    private void formatTabularSection(StringBuilder sb, BasicTabularSection ts, boolean full, String language)
    {
        // Sub-header for this tabular section
        sb.append("\n#### ").append(ts.getName()).append("\n\n");

        // Properties table for the TS itself
        startTable(sb, "Property", VALUE_TOKEN);
        addPropertyRow(sb, "Name", ts.getName());
        addPropertyRow(sb, SYNONYM_TOKEN, getSynonym(ts.getSynonym(), language));

        String comment = ts.getComment();
        if (comment != null && !comment.isEmpty())
        {
            addPropertyRow(sb, "Comment", comment);
        }

        // Tool Tip
        String toolTip = getSynonym(ts.getToolTip(), language);
        if (toolTip != null && !toolTip.isEmpty())
        {
            addPropertyRow(sb, "Tool Tip", toolTip);
        }

        // Fill Checking
        addPropertyRow(sb, "Fill Checking", formatEnum(ts.getFillChecking()));

        formatTabularSectionUse(sb, ts);
        formatTabularSectionLineNumberLength(sb, ts);
        formatTabularSectionAttributes(sb, ts, full, language);
    }

    /** Renders the hierarchical tabular section use policy. */
    private void formatTabularSectionUse(StringBuilder sb, BasicTabularSection ts)
    {
        if (ts instanceof HierarchicalDbObjectTabularSection section && section.getUse() != null)
        {
            addPropertyRow(sb, "Use", formatEnum(section.getUse()));
        }
    }

    /** Renders the database tabular section line number length. */
    private void formatTabularSectionLineNumberLength(StringBuilder sb, BasicTabularSection ts)
    {
        if (ts instanceof DbObjectTabularSection section)
        {
            addPropertyRow(sb, "Line Number Length", Integer.toString(section.getLineNumberLength()));
        }
    }

    /**
     * Renders the attributes of a tabular section, obtained via EMF reflection on the
     * {@code attributes} feature. No-op when the feature is absent or its collection is empty.
     */
    private void formatTabularSectionAttributes(StringBuilder sb, BasicTabularSection ts, boolean full, String language)
    {
        // Get attributes collection via EMF reflection
        try
        {
            EObject eObj = (EObject) ts;
            EStructuralFeature attrFeature = eObj.eClass().getEStructuralFeature("attributes");
            if (attrFeature != null)
            {
                Object attrValue = eObj.eGet(attrFeature);
                if (attrValue instanceof Collection && !((Collection<?>) attrValue).isEmpty())
                {
                    Collection<?> attributes = (Collection<?>) attrValue;

                    // Format attributes of this tabular section
                    sb.append("\n**Attributes:**\n\n");
                    formatAttributesCollection(sb, "", attributes, full, language);
                }
            }
        }
        catch (Exception e)
        {
            // Error getting attributes - skip
            Activator.logError("Error formatting tabular section attributes", e); //$NON-NLS-1$
        }
    }
    
    /**
     * Format a collection of characteristics descriptions as a single table.
     * Shows all properties of each CharacteristicsDescription using EMF reflection.
     */
    private void formatCharacteristicsCollection(StringBuilder sb, String name, Collection<?> items)
    {
        addSectionHeader(sb, name);
        startTable(sb, "Index", "Characteristic Types", "Key Field", "Types Filter Field", "Types Filter Value", "Characteristic Values", "Object Field", "Type Field", "Value Field"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$

        int index = 0;
        for (Object item : items)
        {
            if (item instanceof CharacteristicsDescription)
            {
                appendCharacteristicRow(sb, (CharacteristicsDescription) item, index++);
            }
        }
    }

    /**
     * Appends one table row for a single {@link CharacteristicsDescription}. Each reference cell is
     * rendered via {@link #refOrDash(EObject)} (a {@code null} reference becomes {@link #DASH}); the
     * column order matches the header in {@link #formatCharacteristicsCollection}. Behaviour-identical
     * to the former inline body.
     *
     * @param sb       output buffer
     * @param charDesc the characteristics description to render
     * @param index    the 0-based row index shown in the first column
     */
    private void appendCharacteristicRow(StringBuilder sb, CharacteristicsDescription charDesc, int index)
    {
        addTableRow(sb,
            String.valueOf(index),
            refOrDash(charDesc.getCharacteristicTypes()),
            refOrDash(charDesc.getKeyField()),
            refOrDash(charDesc.getTypesFilterField()),
            refOrDash(charDesc.getTypesFilterValue()),
            refOrDash(charDesc.getCharacteristicValues()),
            refOrDash(charDesc.getObjectField()),
            refOrDash(charDesc.getTypeField()),
            refOrDash(charDesc.getValueField())
        );
    }

    /**
     * Renders an {@link EObject} reference cell: {@link #formatEObjectReference(EObject)} when present,
     * otherwise {@link #DASH}. Mirrors the original per-field {@code x != null ? format(x) : DASH}
     * guard so empty references keep showing a dash.
     */
    private String refOrDash(EObject ref)
    {
        return ref != null ? formatEObjectReference(ref) : DASH;
    }
    
    /**
     * Format a collection of Map.Entry items (EMap entries like Synonym, ObjectPresentation).
     * Displays as Language/Value table.
     */
    @SuppressWarnings("rawtypes")
    private void formatMapEntryCollection(StringBuilder sb, String name, Collection<?> items)
    {
        addSectionHeader(sb, name);
        startTable(sb, "Language", VALUE_TOKEN); //$NON-NLS-1$
        
        for (Object item : items)
        {
            if (item instanceof java.util.Map.Entry)
            {
                java.util.Map.Entry entry = (java.util.Map.Entry) item;
                String key = entry.getKey() != null ? entry.getKey().toString() : DASH;
                String value = entry.getValue() != null ? entry.getValue().toString() : DASH;
                addTableRow(sb, key, value);
            }
        }
    }
    
    /**
     * Format command group to a readable string: {@code CommandGroup.<Name>} for a configuration
     * group, the name of a standard group (see {@link MetadataPropertyIntrospector#commandGroupLabel}).
     */
    private String formatCommandGroup(Object groupObj)
    {
        if (groupObj == null)
        {
            return DASH;
        }

        if (groupObj instanceof EObject)
        {
            String label = MetadataPropertyIntrospector.commandGroupLabel((EObject) groupObj);
            // A group the platform names nothing (e.g. command-interface derived data) keeps the
            // generic primary-value rendering.
            return label != null ? label : EObjectInspector.getPrimaryValueAsString((EObject) groupObj);
        }

        return groupObj.toString();
    }
    
    /**
     * List the owner's template metadata without opening or materializing the template document.
     * In full mode callers get the canonical member address, not a name they must reconstruct.
     */
    private void formatTemplatesCollection(StringBuilder sb, String name, Collection<?> items, String language)
    {
        addSectionHeader(sb, name);
        startTable(sb, "Name", SYNONYM_TOKEN, "Type", "FQN"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        for (Object item : items)
        {
            if (item instanceof BasicTemplate template)
            {
                addTableRow(sb, template.getName(), getSynonym(template.getSynonym(), language),
                    getTypeFromMdObject(template), MetadataNodeResolver.addressOf(template));
            }
        }
    }

    /**
     * Lists the URL templates of an HTTP service with their template strings, followed by one flat
     * table of every template's methods (HTTP method and handler procedure), so a caller can check that
     * each method is bound to an existing handler. A template without methods is listed explicitly.
     * In full mode the canonical member addresses are added.
     */
    private void formatUrlTemplatesCollection(StringBuilder sb, String name, Collection<?> items, boolean full,
        String language)
    {
        addSectionHeader(sb, name);
        if (full)
        {
            startTable(sb, "Name", SYNONYM_TOKEN, "Template", "FQN"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        }
        else
        {
            startTable(sb, "Name", SYNONYM_TOKEN, "Template"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        for (Object item : items)
        {
            if (item instanceof URLTemplate urlTemplate)
            {
                String synonym = getSynonym(urlTemplate.getSynonym(), language);
                String template = urlTemplate.getTemplate();
                if (full)
                {
                    addTableRow(sb, urlTemplate.getName(), synonym, template,
                        MetadataNodeResolver.addressOf(urlTemplate));
                }
                else
                {
                    addTableRow(sb, urlTemplate.getName(), synonym, template);
                }
            }
        }

        addSectionHeader(sb, "Url Template Methods"); //$NON-NLS-1$
        startMethodsTable(sb, true, full);
        for (Object item : items)
        {
            if (item instanceof URLTemplate urlTemplate)
            {
                formatUrlTemplateMethods(sb, urlTemplate, full);
            }
        }
    }

    /**
     * Lists the methods of one URL template (a template addressed directly): method Name, HTTP method
     * and handler procedure; in full mode the canonical member addresses are added.
     */
    private void formatUrlTemplateMethodsCollection(StringBuilder sb, String name, Collection<?> items,
        boolean full)
    {
        addSectionHeader(sb, name);
        startMethodsTable(sb, false, full);
        for (Object item : items)
        {
            if (item instanceof Method method)
            {
                addMethodRow(sb, null, method, full);
            }
        }
    }

    /** Header of a methods table; the leading "Url Template" column is only present in the flat per-service table. */
    private void startMethodsTable(StringBuilder sb, boolean withTemplate, boolean full)
    {
        java.util.List<String> headers = new java.util.ArrayList<>();
        if (withTemplate)
        {
            headers.add("Url Template"); //$NON-NLS-1$
        }
        headers.add("Method"); //$NON-NLS-1$
        headers.add("HTTP Method"); //$NON-NLS-1$
        headers.add("Handler"); //$NON-NLS-1$
        if (full)
        {
            headers.add("FQN"); //$NON-NLS-1$
        }
        startTable(sb, headers.toArray(new String[0]));
    }

    /** One row per method of the template; a single "no methods" row when it has none. */
    private void formatUrlTemplateMethods(StringBuilder sb, URLTemplate urlTemplate, boolean full)
    {
        if (urlTemplate.getMethods().isEmpty())
        {
            if (full)
            {
                addTableRow(sb, urlTemplate.getName(), "(no methods)", DASH, DASH, DASH); //$NON-NLS-1$
            }
            else
            {
                addTableRow(sb, urlTemplate.getName(), "(no methods)", DASH, DASH); //$NON-NLS-1$
            }
            return;
        }
        for (Method method : urlTemplate.getMethods())
        {
            addMethodRow(sb, urlTemplate.getName(), method, full);
        }
    }

    /** A method row; {@code templateName} is {@code null} when the table has no "Url Template" column. */
    private void addMethodRow(StringBuilder sb, String templateName, Method method, boolean full)
    {
        String handler = method.getHandler();
        if (handler == null || handler.isEmpty())
        {
            handler = DASH;
        }
        java.util.List<String> cells = new java.util.ArrayList<>();
        if (templateName != null)
        {
            cells.add(templateName);
        }
        cells.add(method.getName());
        cells.add(formatEnum(method.getHttpMethod()));
        cells.add(handler);
        if (full)
        {
            cells.add(MetadataNodeResolver.addressOf(method));
        }
        addTableRow(sb, cells.toArray(new String[0]));
    }

    /**
     * Format a collection of MdObjects (attributes, tabular sections, dimensions, etc.)
     */
    private void formatMdObjectCollection(StringBuilder sb, String name, Collection<?> items, 
            boolean full, String language)
    {
        addSectionHeader(sb, name);
        
        boolean first = true;
        for (Object item : items)
        {
            if (item instanceof MdObject)
            {
                MdObject mdObj = (MdObject) item;
                
                if (first)
                {
                    // Build table headers based on first item
                    if (full)
                    {
                        startTable(sb, "Name", SYNONYM_TOKEN, "Type"); //$NON-NLS-1$ //$NON-NLS-2$
                    }
                    else
                    {
                        startTable(sb, "Name", SYNONYM_TOKEN); //$NON-NLS-1$
                    }
                    first = false;
                }
                
                String typeName = getTypeFromMdObject(mdObj);
                if (full)
                {
                    addTableRow(sb, mdObj.getName(), getSynonym(mdObj.getSynonym(), language), typeName);
                }
                else
                {
                    addTableRow(sb, mdObj.getName(), getSynonym(mdObj.getSynonym(), language));
                }
            }
        }
    }
    
    /**
     * Format a collection of EObjects that are not MdObjects.
     */
    private void formatEObjectCollection(StringBuilder sb, String name, Collection<?> items)
    {
        addSectionHeader(sb, name);

        boolean first = true;
        for (Object item : items)
        {
            if (item instanceof EObject)
            {
                EObject eObj = (EObject) item;
                
                if (first)
                {
                    // Get available feature names for headers
                    startTable(sb, "Name", VALUE_TOKEN); //$NON-NLS-1$
                    first = false;
                }
                
                String itemName = formatEObjectReference(eObj);
                addTableRow(sb, itemName, eObj.eClass().getName());
            }
        }
    }
    
    /**
     * Try to get type information from an MdObject (e.g., for attributes).
     */
    private String getTypeFromMdObject(MdObject mdObj)
    {
        // A template has no value type; its Type is the content type (issue #919: a DCS template read as '-').
        if (mdObj instanceof BasicTemplate)
        {
            TemplateType templateType = ((BasicTemplate) mdObj).getTemplateType();
            return templateType == null ? DASH : templateType.getLiteral();
        }
        // Try to find a "type" feature
        EStructuralFeature typeFeature = mdObj.eClass().getEStructuralFeature("type"); //$NON-NLS-1$
        if (typeFeature != null)
        {
            Object typeValue = mdObj.eGet(typeFeature);
            if (typeValue instanceof com._1c.g5.v8.dt.mcore.TypeDescription)
            {
                return typeFeatureCell(mdObj, typeFeature);
            }
        }
        return DASH;
    }
}
