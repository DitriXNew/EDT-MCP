/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.UUID;

import org.junit.Test;

import com._1c.g5.v8.dt.mcore.CommandGroupCategory;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.StandardCommandGroup;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogCommand;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogForm;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.CommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.CommonAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.CommonAttributeContentItem;
import com._1c.g5.v8.dt.metadata.mdclass.CommonAttributeUse;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.FormType;
import com._1c.g5.v8.dt.metadata.mdclass.HTTPMethod;
import com._1c.g5.v8.dt.metadata.mdclass.HTTPService;
import com._1c.g5.v8.dt.metadata.mdclass.Indexing;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Method;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.TabularSectionAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.URLTemplate;

/**
 * Tests the PURE formatting paths of {@link UniversalMetadataFormatter} - the universal,
 * EMF-reflection-driven markdown renderer - using only IN-MEMORY, NON-proxy EMF objects built
 * with {@link MdClassFactory} / {@link McoreFactory}. No live project, injector or service is
 * touched: a {@code Catalog} graph (attributes, a tabular section, a form, a command) and a
 * {@code TypeDescription} are constructed in memory and run through the public
 * {@link UniversalMetadataFormatter#format(com._1c.g5.v8.dt.metadata.mdclass.MdObject, boolean,
 * String)} entry point, which drives the (otherwise private) collection formatters.
 * <p>
 * The construction pattern mirrors {@link AbstractMetadataFormatterTest} and
 * {@code MetadataPropertyIntrospectorTest}; assertions match markdown substrings / exact rows
 * against the formatter's literal output. {@code McoreUtil.getTypeName} returns {@code getName()}
 * for a non-proxy in-memory {@link Type}, so type rendering needs no injector.
 * <p>
 * Methods that require a live service / Guice injector / {@code IV8ProjectManager} are NOT
 * exercised here - the formatter itself is service-free, so its full surface is reachable purely.
 */
public class UniversalMetadataFormatterTest
{
    /** The singleton under test (its collection formatters are private, reached via format()). */
    private final UniversalMetadataFormatter f = UniversalMetadataFormatter.getInstance();

    private static final String EN = "en"; //$NON-NLS-1$

    // ==================== helpers: in-memory builders ====================

    /** A non-proxy in-memory {@link Type} whose name is returned verbatim by McoreUtil.getTypeName. */
    private static Type newType(String name)
    {
        Type type = McoreFactory.eINSTANCE.createType();
        type.setName(name);
        return type;
    }

    /** A {@link TypeDescription} wrapping a single named primitive type. */
    private static TypeDescription typeOf(String name)
    {
        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        td.getTypes().add(newType(name));
        return td;
    }

    /** A catalog attribute with a name, an "en" synonym and a single-type TypeDescription. */
    private static CatalogAttribute newAttribute(String name, String synonymEn, String typeName)
    {
        CatalogAttribute attr = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attr.setName(name);
        attr.getSynonym().put(EN, synonymEn);
        attr.setType(typeOf(typeName));
        return attr;
    }

    /** A tabular-section column (the element type of a tabular section's attributes list). */
    private static TabularSectionAttribute newTabularSectionAttribute(String name, String synonymEn,
        String typeName)
    {
        TabularSectionAttribute attr = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
        attr.setName(name);
        attr.getSynonym().put(EN, synonymEn);
        attr.setType(typeOf(typeName));
        return attr;
    }

    /** A detached content item suitable for exercising the pure formatter path headlessly. */
    private static CommonAttributeContentItem newCommonAttributeContentItem(MdObject metadata,
        CommonAttributeUse use)
    {
        CommonAttributeContentItem item = (CommonAttributeContentItem)MdClassFactory.eINSTANCE
            .create(MdClassPackage.Literals.COMMON_ATTRIBUTE_CONTENT_ITEM);
        item.setMetadata(metadata);
        item.setUse(use);
        return item;
    }

    // ==================== format() null / header guards ====================

    @Test
    public void testFormatNullReturnsTypedFailure()
    {
        assertEquals("MdObject is null", f.formatOutcome(null, false, EN).error());
        org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> f.format(null, false, EN)); //$NON-NLS-1$
    }

    @Test
    public void testFormatEmptyCatalogRendersTypedMainHeaderAndBasicProperties()
    {
        // The main header uses the EMF eClass name as the type, and basic mode emits a
        // Basic Properties section with the object's name row.
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Products"); //$NON-NLS-1$
        cat.getSynonym().put(EN, "Goods"); //$NON-NLS-1$ //$NON-NLS-2$

        String md = f.format(cat, false, EN);
        assertTrue("main header must be '## Catalog: Products', got:\n" + md, //$NON-NLS-1$
            md.contains("## Catalog: Products")); //$NON-NLS-1$
        assertTrue("must have a Basic Properties section", md.contains("### Basic Properties")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the name row must render", md.contains("| name | Products |")); //$NON-NLS-1$
        assertTrue("the synonym row must render the en value", md.contains("| synonym | Goods |")); //$NON-NLS-1$
    }

    // ==================== formatAttributesCollection - compact (full=false) ====================

    @Test
    public void testCompactAttributesTableHasThreeColumnRowsWithTypeName()
    {
        // Basic mode renders each attribute as a compact Name | Synonym | Type row. The single
        // in-memory Type's name flows through formatType -> McoreUtil.getTypeName verbatim.
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Cat"); //$NON-NLS-1$
        cat.getAttributes().add(newAttribute("Price", "Price", "Number")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        cat.getAttributes().add(newAttribute("Note", "Note", "String")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

        String md = f.format(cat, false, EN);
        // The containment collection becomes an "Attributes" section (formatFeatureName of "attributes").
        assertTrue("must have an Attributes section", md.contains("### Attributes")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("compact header is Name | Synonym | Type", //$NON-NLS-1$
            md.contains("| Name | Synonym | Type |")); //$NON-NLS-1$
        assertTrue("compact table has a 3-col separator", md.contains("|---|---|---|\n")); //$NON-NLS-1$
        assertTrue("the Price row shows its type name", md.contains("| Price | Price | Number |")); //$NON-NLS-1$
        assertTrue("the Note row shows its type name", md.contains("| Note | Note | String(unlimited) |")); //$NON-NLS-1$
        // No extended columns in compact mode.
        assertFalse("compact mode must not emit the Indexing column", md.contains("Indexing")); //$NON-NLS-1$
    }

    // ==================== formatAttributesCollection - extended (full=true) ====================

    @Test
    public void testExtendedAttributesTableHasTenColumnHeaderAndIndexing()
    {
        // Full mode renders the 10-column extended attribute table; a CatalogAttribute is a
        // DbObjectAttribute, so the Indexing / Full Text Search cells come from its real enums.
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Cat"); //$NON-NLS-1$
        CatalogAttribute attr = newAttribute("Price", "Price", "Number"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        attr.setIndexing(Indexing.INDEX);
        cat.getAttributes().add(attr);

        String md = f.format(cat, true, EN);
        assertTrue("extended header must list all 10 columns, got:\n" + md, //$NON-NLS-1$
            md.contains("| Name | Synonym | Type | Indexing | Fill Checking | Full Text Search | " //$NON-NLS-1$
                + "Password Mode | Multi Line | Quick Choice | Create On Input |")); //$NON-NLS-1$
        assertTrue("extended table has a 10-col separator", //$NON-NLS-1$
            md.contains("|---|---|---|---|---|---|---|---|---|---|\n")); //$NON-NLS-1$
        // Indexing was set to INDEX -> the EMF literal toString is "Index".
        assertTrue("the Indexing cell must reflect the set enum literal, got:\n" + md, //$NON-NLS-1$
            md.contains("| Price | Price | Number | Index |")); //$NON-NLS-1$
        // Password Mode / Multi Line are read by reflection and default to No for a flagless attribute.
        assertTrue("password / multi-line flags default to No", md.contains("| No | No |")); //$NON-NLS-1$
    }

    // ==================== formatTabularSectionsExtended ====================

    @Test
    public void testTabularSectionRendersSubHeaderPropertiesAndNestedAttributes()
    {
        // A tabular section is rendered with its own #### sub-header, a Property/Value table and a
        // nested "Attributes:" block for its columns.
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Cat"); //$NON-NLS-1$
        CatalogTabularSection ts = MdClassFactory.eINSTANCE.createCatalogTabularSection();
        ts.setName("Lines"); //$NON-NLS-1$
        ts.getSynonym().put(EN, "Rows"); //$NON-NLS-1$ //$NON-NLS-2$
        ts.setComment("a comment"); //$NON-NLS-1$
        TabularSectionAttribute col = newTabularSectionAttribute("Qty", "Quantity", "Number"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        ts.getAttributes().add(col);
        cat.getTabularSections().add(ts);

        String md = f.format(cat, false, EN);
        assertTrue("the tabular-sections collection must be a 'Tabular Sections' section", //$NON-NLS-1$
            md.contains("### Tabular Sections")); //$NON-NLS-1$
        assertTrue("the TS must have its own #### sub-header", md.contains("#### Lines")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the TS name property row", md.contains("| name | Lines |")); //$NON-NLS-1$
        assertTrue("the TS synonym property row", md.contains("| synonym | Rows |")); //$NON-NLS-1$
        assertTrue("the TS comment property row", md.contains("| comment | a comment |")); //$NON-NLS-1$
        assertTrue("the nested attributes block label", md.contains("**Attributes:**")); //$NON-NLS-1$
        assertTrue("the TS column renders as a compact attribute row", //$NON-NLS-1$
            md.contains("| Qty | Quantity | Number |")); //$NON-NLS-1$
    }

    // ==================== formatFormsCollection ====================

    @Test
    public void testFormsCollectionRendersNameSynonymFormType()
    {
        // A form collection (no adopted members -> no Origin column) renders Name | Synonym | Form Type.
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Cat"); //$NON-NLS-1$
        CatalogForm form = MdClassFactory.eINSTANCE.createCatalogForm();
        form.setName("ListForm"); //$NON-NLS-1$
        form.getSynonym().put(EN, "List"); //$NON-NLS-1$ //$NON-NLS-2$
        form.setFormType(FormType.MANAGED);
        cat.getForms().add(form);

        String md = f.format(cat, false, EN);
        assertTrue("must have a Forms section", md.contains("### Forms")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a base form collection has no Origin column", //$NON-NLS-1$
            md.contains("| Name | Synonym | Form Type |")); //$NON-NLS-1$
        assertFalse("a base (non-adopted) collection must not add an Origin column", //$NON-NLS-1$
            md.contains("Origin")); //$NON-NLS-1$
        // FormType.MANAGED toStrings to the EMF literal "Managed".
        assertTrue("the form row must show name / synonym / form type, got:\n" + md, //$NON-NLS-1$
            md.contains("| ListForm | List | Managed |")); //$NON-NLS-1$
    }

    @Test
    public void testAdoptedOwnerWithOnlyOwnMembersGetsTheOriginColumn()
    {
        // An adopted copy lists only what the extension adopted or added: with no adopted member the
        // Origin column still marks the extension's own members, so they are not taken for base ones.
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Products"); //$NON-NLS-1$
        cat.setObjectBelonging(ObjectBelonging.ADOPTED);
        cat.getAttributes().add(newAttribute("ext_Channel", "Channel", "Number")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        CatalogForm form = MdClassFactory.eINSTANCE.createCatalogForm();
        form.setName("ext_ItemForm"); //$NON-NLS-1$
        form.getSynonym().put(EN, "Item"); //$NON-NLS-1$
        form.setFormType(FormType.MANAGED);
        cat.getForms().add(form);

        String md = f.format(cat, false, EN);
        assertTrue(md, md.contains("| Name | Synonym | Type | Origin |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| ext_Channel | Channel | Number | extension |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Name | Synonym | Form Type | Origin |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| ext_ItemForm | Item | Managed | extension |")); //$NON-NLS-1$
    }

    // ==================== formatCommandsCollection ====================

    @Test
    public void testCommandsCollectionRendersNameSynonymGroupDashWhenUnset()
    {
        // A command collection renders Name | Synonym | Group; an unset group -> a dash cell
        // (formatCommandGroup(null) -> DASH), with no service lookup.
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Cat"); //$NON-NLS-1$
        CatalogCommand cmd = MdClassFactory.eINSTANCE.createCatalogCommand();
        cmd.setName("Refill"); //$NON-NLS-1$
        cmd.getSynonym().put(EN, "Refill"); //$NON-NLS-1$ //$NON-NLS-2$
        cat.getCommands().add(cmd);

        String md = f.format(cat, false, EN);
        assertTrue("must have a Commands section", md.contains("### Commands")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("commands header is Name | Synonym | Group", //$NON-NLS-1$
            md.contains("| Name | Synonym | Group |")); //$NON-NLS-1$
        assertTrue("an unset command group renders as a dash, got:\n" + md, //$NON-NLS-1$
            md.contains("| Refill | Refill | - |")); //$NON-NLS-1$
    }

    // A command's group is printed as modify_metadata takes it (issue #733), not as the group's first
    // enum attribute: that is a configuration group's objectBelonging (Native) and a standard group's
    // category, which every group of one panel shares.

    /** A catalog with one command {@code Refill} placed in {@code group}. */
    private static Catalog catalogWithCommandIn(com._1c.g5.v8.dt.mcore.CommandGroup group)
    {
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Cat"); //$NON-NLS-1$
        CatalogCommand cmd = MdClassFactory.eINSTANCE.createCatalogCommand();
        cmd.setName("Refill"); //$NON-NLS-1$
        cmd.getSynonym().put(EN, "Refill"); //$NON-NLS-1$
        cmd.setGroup(group);
        cat.getCommands().add(cmd);
        return cat;
    }

    private static StandardCommandGroup standardGroup(String name, CommandGroupCategory category)
    {
        StandardCommandGroup group = McoreFactory.eINSTANCE.createStandardCommandGroup();
        group.setName(name);
        group.setCategory(category);
        return group;
    }

    @Test
    public void testCommandsTablePrintsAConfigurationGroupByItsFqn()
    {
        CommandGroup sales = MdClassFactory.eINSTANCE.createCommandGroup();
        sales.setName("Sales"); //$NON-NLS-1$

        for (boolean full : new boolean[] { false, true })
        {
            String md = f.format(catalogWithCommandIn(sales), full, EN);
            assertTrue("a configuration group is its CommandGroup.<Name> FQN (full=" + full + "):\n" + md, //$NON-NLS-1$ //$NON-NLS-2$
                md.contains("| Refill | Refill | CommandGroup.Sales |")); //$NON-NLS-1$
            assertFalse("not the group's objectBelonging (full=" + full + "):\n" + md, //$NON-NLS-1$ //$NON-NLS-2$
                md.contains("| Refill | Refill | Native |")); //$NON-NLS-1$
        }
    }

    @Test
    public void testCommandsTablePrintsAStandardGroupByItsName()
    {
        // ActionsPanelTools and ActionsPanelCreate share the ActionsPanel category: only the name
        // tells them apart.
        String tools = f.format(catalogWithCommandIn(
            standardGroup("ActionsPanelTools", CommandGroupCategory.ACTIONS_PANEL)), false, EN); //$NON-NLS-1$
        String create = f.format(catalogWithCommandIn(
            standardGroup("ActionsPanelCreate", CommandGroupCategory.ACTIONS_PANEL)), true, EN); //$NON-NLS-1$

        assertTrue(tools, tools.contains("| Refill | Refill | ActionsPanelTools |")); //$NON-NLS-1$
        assertTrue(create, create.contains("| Refill | Refill | ActionsPanelCreate |")); //$NON-NLS-1$
    }

    @Test
    public void testCommandsTablePrintsAnUnresolvedStandardGroupByTheNameInItsUri()
    {
        // modify_metadata writes the platform's unresolved proxy; its category is the default
        // literal, so only the URI fragment (the loader's "/" + name) says which group it is.
        StandardCommandGroup proxy = McoreFactory.eINSTANCE.createStandardCommandGroup();
        ((org.eclipse.emf.ecore.InternalEObject)proxy).eSetProxyURI(org.eclipse.emf.common.util.URI
            .createURI("v8:/CommandGroup/Std/v8.3.15").appendFragment("/ActionsPanelTools")); //$NON-NLS-1$ //$NON-NLS-2$

        for (boolean full : new boolean[] { false, true })
        {
            String md = f.format(catalogWithCommandIn(proxy), full, EN);
            assertTrue("full=" + full + ":\n" + md, //$NON-NLS-1$ //$NON-NLS-2$
                md.contains("| Refill | Refill | ActionsPanelTools |")); //$NON-NLS-1$
        }
    }

    @Test
    public void testCommandsTablePrintsTheCategoryOfANamelessStandardGroup()
    {
        String md = f.format(catalogWithCommandIn(
            standardGroup(null, CommandGroupCategory.NAVIGATION_PANEL)), false, EN);

        assertTrue("a group with no name still says its category:\n" + md, //$NON-NLS-1$
            md.contains("| Refill | Refill | " + CommandGroupCategory.NAVIGATION_PANEL.getName() + " |")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testFullModePrintsACommonCommandsStandardGroupByItsName()
    {
        CommonCommand command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName("Refill"); //$NON-NLS-1$
        command.setGroup(standardGroup("ActionsPanelTools", CommandGroupCategory.ACTIONS_PANEL)); //$NON-NLS-1$

        String md = f.format(command, true, EN);
        assertTrue("the group property is the standard group's name:\n" + md, //$NON-NLS-1$
            md.contains("| group | ActionsPanelTools |")); //$NON-NLS-1$
        assertFalse("not its category:\n" + md, //$NON-NLS-1$
            md.contains("| group | " + CommandGroupCategory.ACTIONS_PANEL.getName() + " |")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== CommonAttribute content ====================

    @Test
    public void testCommonAttributeContentRendersMetadataFqnAndUse()
    {
        CommonAttribute commonAttribute = MdClassFactory.eINSTANCE.createCommonAttribute();
        commonAttribute.setName("Separator"); //$NON-NLS-1$
        Catalog owner = MdClassFactory.eINSTANCE.createCatalog();
        owner.setName("Owner|With\nBreak"); //$NON-NLS-1$
        commonAttribute.getContent().add(
            newCommonAttributeContentItem(owner, CommonAttributeUse.DONT_USE));

        String md = f.format(commonAttribute, false, EN);

        assertTrue("common-attribute content must use Metadata and Use columns",
            md.contains("| Metadata | Use |")); //$NON-NLS-1$
        assertTrue("the owner FQN and use must render in their matching, table-safe cells:\n" + md,
            md.contains("| Catalog.Owner\\|With Break | DontUse |")); //$NON-NLS-1$
        assertFalse("the generic EObject fallback must not leak the content-item EClass name",
            md.contains("CommonAttributeContentItem")); //$NON-NLS-1$
    }

    @Test
    public void testCommonAttributeContentRendersUnresolvedOwnerMarker()
    {
        CommonAttribute commonAttribute = MdClassFactory.eINSTANCE.createCommonAttribute();
        commonAttribute.setName("Separator"); //$NON-NLS-1$
        commonAttribute.getContent().add(
            newCommonAttributeContentItem(null, CommonAttributeUse.AUTO));

        String md = f.format(commonAttribute, false, EN);

        assertTrue("a dangling owner must render an explicit marker instead of a blank cell:\n" + md,
            md.contains("| [unresolved metadata] | Auto |")); //$NON-NLS-1$
    }

    // ==================== formatType direct (single + composite + empty) ====================

    @Test
    public void testFormatTypeCompositeJoinsNamesAndEmptyIsDash()
    {
        // Direct formatType coverage: a multi-type description joins names by ", "; an empty one
        // (no types) and null both render as a dash.
        TypeDescription composite = McoreFactory.eINSTANCE.createTypeDescription();
        composite.getTypes().add(newType("String")); //$NON-NLS-1$
        composite.getTypes().add(newType("Number")); //$NON-NLS-1$
        assertEquals("String(unlimited), Number", MetadataScalarValues.formatType(composite)); //$NON-NLS-1$

        assertEquals("-", MetadataScalarValues.formatType(McoreFactory.eINSTANCE.createTypeDescription())); //$NON-NLS-1$
        assertEquals("-", MetadataScalarValues.formatType(null)); //$NON-NLS-1$
    }

    // ==================== StyleItem value branches via format() ====================

    @Test
    public void testStyleItemWithNoValueRendersDashValueRow()
    {
        // A StyleItem with no Color/Font value set must still render a Value section, falling to the
        // else-branch: a "Value | -" row (no NPE on the null containment value).
        com._1c.g5.v8.dt.metadata.mdclass.StyleItem item =
            MdClassFactory.eINSTANCE.createStyleItem();
        item.setName("Empty"); //$NON-NLS-1$
        item.setType(com._1c.g5.v8.dt.metadata.mdclass.StyleElementType.COLOR);

        String md = f.format(item, false, EN);
        assertTrue("a StyleItem render must have a Value section", md.contains("### Value")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the Style Type row must show Color", md.contains("| Style Type | Color |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a value-less style item falls to the dash Value row, got:\n" + md, //$NON-NLS-1$
            md.contains("| Value | - |")); //$NON-NLS-1$
    }

    @Test
    public void testStyleItemColorValueRendersRgbThroughFormat()
    {
        // A StyleItem holding an explicit ColorValue renders the RGB triple in its Value section
        // (the single-valued containment value is only shown by the explicit StyleItem branch).
        com._1c.g5.v8.dt.metadata.mdclass.StyleItem item =
            MdClassFactory.eINSTANCE.createStyleItem();
        item.setName("Accent"); //$NON-NLS-1$
        item.setType(com._1c.g5.v8.dt.metadata.mdclass.StyleElementType.COLOR);
        com._1c.g5.v8.dt.mcore.ColorValue cv = McoreFactory.eINSTANCE.createColorValue();
        com._1c.g5.v8.dt.mcore.ColorDef def = McoreFactory.eINSTANCE.createColorDef();
        def.setRed(1);
        def.setGreen(2);
        def.setBlue(3);
        cv.setValue(def);
        item.setValue(cv);

        String md = f.format(item, false, EN);
        assertTrue("the Color row must show the RGB triple, got:\n" + md, //$NON-NLS-1$
            md.contains("| Color | RGB(1, 2, 3) |")); //$NON-NLS-1$
    }

    // ==================== issue #1053: nested subsystem in a reference list ====================

    private static com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption optionWithSubsystems()
    {
        com._1c.g5.v8.dt.metadata.mdclass.Subsystem top = MdClassFactory.eINSTANCE.createSubsystem();
        top.setName("Sales"); //$NON-NLS-1$
        com._1c.g5.v8.dt.metadata.mdclass.Subsystem child = MdClassFactory.eINSTANCE.createSubsystem();
        child.setName("Orders"); //$NON-NLS-1$
        top.getSubsystems().add(child);
        child.setParentSubsystem(top);
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption option =
            MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("UseOrders"); //$NON-NLS-1$
        option.getContent().add(child);
        option.getContent().add(top);
        return option;
    }

    @Test
    public void testNestedSubsystemInContentIsShownByItsWholeChainInFullMode()
    {
        String md = f.format(optionWithSubsystems(), true, EN);
        assertTrue("a nested subsystem must show its whole chain, got:\n" + md, //$NON-NLS-1$
            md.contains("Subsystem.Sales.Subsystem.Orders")); //$NON-NLS-1$
        assertTrue("a top-level subsystem keeps its short address, got:\n" + md, //$NON-NLS-1$
            md.contains("Subsystem.Sales")); //$NON-NLS-1$
    }

    // ==================== full-mode dynamic dump (formatAllDynamicProperties) ====================

    @Test
    public void testFullModeEmitsAllPropertiesDumpSection()
    {
        // Full mode replaces Basic Properties with the reflective All Properties dump; the name row
        // (a stored scalar) must appear there, proving the dynamic dump ran over the real eClass.
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Products"); //$NON-NLS-1$

        String md = f.format(cat, true, EN);
        assertTrue("full mode must emit the All Properties section", //$NON-NLS-1$
            md.contains("### All Properties")); //$NON-NLS-1$
        assertTrue("the reflective dump must include the name property row", //$NON-NLS-1$
            md.contains("| name | Products |")); //$NON-NLS-1$
        assertFalse("full mode replaces the Basic Properties section", //$NON-NLS-1$
            md.contains("### Basic Properties")); //$NON-NLS-1$
    }

    @Test
    public void testFullModeReadsAdoptedLanguageMappingUuid()
    {
        var language = MdClassFactory.eINSTANCE.createLanguage();
        language.setName("English"); //$NON-NLS-1$
        language.setObjectBelonging(ObjectBelonging.ADOPTED);
        UUID previousBase = UUID.fromString("38ecdf43-3c5f-49b7-b0aa-26d365a57ee6"); //$NON-NLS-1$
        UUID currentBase = UUID.fromString("fcade6ac-9a21-5f43-93ca-546559fe6f92"); //$NON-NLS-1$
        language.setExtendedConfigurationObject(previousBase);
        String previousRow = "| extendedConfigurationObject | " + previousBase + " |"; //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(f.format(language, true, EN).contains(previousRow));

        language.setExtendedConfigurationObject(currentBase);
        String md = f.format(language, true, EN);
        String currentRow = "| extendedConfigurationObject | " + currentBase + " |"; //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(md, md.contains(currentRow));
        assertFalse(md, md.contains(previousRow));
    }

    // ==================== HTTP service URL templates (issue #1054) ====================

    private static HTTPService newHttpService()
    {
        HTTPService http = MdClassFactory.eINSTANCE.createHTTPService();
        http.setName("Files"); //$NON-NLS-1$
        URLTemplate register = MdClassFactory.eINSTANCE.createURLTemplate();
        register.setName("Register"); //$NON-NLS-1$
        register.getSynonym().put(EN, "Register file"); //$NON-NLS-1$
        register.setTemplate("/files/register"); //$NON-NLS-1$
        Method post = MdClassFactory.eINSTANCE.createMethod();
        post.setName("Post"); //$NON-NLS-1$
        post.setHttpMethod(HTTPMethod.POST);
        post.setHandler("RegisterPOST"); //$NON-NLS-1$
        register.getMethods().add(post);
        URLTemplate result = MdClassFactory.eINSTANCE.createURLTemplate();
        result.setName("Result"); //$NON-NLS-1$
        result.setTemplate("/results/{FileId}"); //$NON-NLS-1$
        Method get = MdClassFactory.eINSTANCE.createMethod();
        get.setName("Get"); //$NON-NLS-1$
        get.setHttpMethod(HTTPMethod.GET);
        get.setHandler("ResultGET"); //$NON-NLS-1$
        result.getMethods().add(get);
        Method any = MdClassFactory.eINSTANCE.createMethod();
        any.setName("Fallback"); //$NON-NLS-1$
        any.setHttpMethod(HTTPMethod.ANY);
        result.getMethods().add(any);
        URLTemplate empty = MdClassFactory.eINSTANCE.createURLTemplate();
        empty.setName("Bare"); //$NON-NLS-1$
        empty.setTemplate("/bare"); //$NON-NLS-1$
        http.getUrlTemplates().add(register);
        http.getUrlTemplates().add(result);
        http.getUrlTemplates().add(empty);
        return http;
    }

    @Test
    public void testFullModeUrlTemplatesShowTemplateStringMethodsAndHandlers()
    {
        String md = f.format(newHttpService(), true, EN);

        assertTrue(md, md.contains("| Name | Synonym | Template | FQN |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Register | Register file | /files/register | HTTPService.Files.UrlTemplate.Register |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Result |  | /results/{FileId} | HTTPService.Files.UrlTemplate.Result |")); //$NON-NLS-1$
        assertFalse("the meaningless empty Type column is gone: " + md, md.contains("| Name | Synonym | Type |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(md, md.contains("| Url Template | Method | HTTP Method | Handler | FQN |")); //$NON-NLS-1$
        assertTrue(md, md.contains( //$NON-NLS-1$
            "| Register | Post | POST | RegisterPOST | HTTPService.Files.UrlTemplate.Register.Method.Post |")); //$NON-NLS-1$
        assertTrue(md, md.contains( //$NON-NLS-1$
            "| Result | Get | GET | ResultGET | HTTPService.Files.UrlTemplate.Result.Method.Get |")); //$NON-NLS-1$
        // A method without a handler and the ANY method (EDT literal "Any") are printed as stored.
        assertTrue(md, md.contains( //$NON-NLS-1$
            "| Result | Fallback | Any | - | HTTPService.Files.UrlTemplate.Result.Method.Fallback |")); //$NON-NLS-1$
    }

    @Test
    public void testUrlTemplateWithoutMethodsIsListedExplicitly()
    {
        String md = f.format(newHttpService(), true, EN);

        assertTrue(md, md.contains("| Bare | (no methods) | - | - | - |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Bare |  | /bare | HTTPService.Files.UrlTemplate.Bare |")); //$NON-NLS-1$
    }

    @Test
    public void testCompactModeUrlTemplatesKeepTemplateAndMethodsWithoutFqn()
    {
        String md = f.format(newHttpService(), false, EN);

        assertTrue(md, md.contains("| Name | Synonym | Template |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Register | Register file | /files/register |")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Register | Post | POST | RegisterPOST |")); //$NON-NLS-1$
        assertFalse("compact mode has no FQN column: " + md, md.contains("UrlTemplate.Register")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ==================== empty collections are silent ====================

    @Test
    public void testEmptyCollectionsProduceNoSectionHeaders()
    {
        // A catalog with no attributes / forms / commands must not emit those empty section
        // headers (the collection loop skips empty collections).
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Bare"); //$NON-NLS-1$

        String md = f.format(cat, false, EN);
        assertFalse("no Attributes section for an attribute-less catalog", //$NON-NLS-1$
            md.contains("### Attributes")); //$NON-NLS-1$
        assertFalse("no Forms section for a form-less catalog", md.contains("### Forms")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("no Commands section for a command-less catalog", //$NON-NLS-1$
            md.contains("### Commands")); //$NON-NLS-1$
    }

    // ==================== a stored field prints as its address (issue #740) ====================

    @Test
    public void testFullModePrintsAStoredFieldByItsAddress()
    {
        Catalog cat = MdClassFactory.eINSTANCE.createCatalog();
        cat.setName("Goods"); //$NON-NLS-1$
        com._1c.g5.v8.dt.mcore.Field code = McoreFactory.eINSTANCE.createField();
        code.setName("Code"); //$NON-NLS-1$
        code.setNameRu("\u041A\u043E\u0434"); //$NON-NLS-1$
        code.setFieldIdPrefix("StandardAttribute"); //$NON-NLS-1$
        cat.getFields().add(code);
        cat.getInputByString().add(code);

        String md = f.format(cat, true, EN);
        assertTrue(md, md.contains("Catalog.Goods.StandardAttribute.Code")); //$NON-NLS-1$
        assertFalse("the stored address, not the field's EClass name: " + md, md.contains("Field.Code")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPaletteColorStoredColorIsVisibleInBasicAndFullDetails()
    {
        var item = MdClassFactory.eINSTANCE.createPaletteColor();
        item.setName("Accent");
        var color = McoreFactory.eINSTANCE.createColorDef();
        color.setRed(12);
        color.setGreen(34);
        color.setBlue(56);
        item.setColor(color);
        assertNull("appearanceItem is derived, not the stored color", item.getAppearanceItem());
        for (boolean full : new boolean[] {false, true})
        {
            String md = f.format(item, full, EN);
            assertTrue(md, md.contains("PaletteColor: Accent"));
            assertTrue(md, md.contains("| Color | RGB(12, 34, 56) |"));
        }
    }


    @Test public void typedFlagsAndTabularSectionValuesAreRendered() throws Exception
    {
        var catalog = MdClassFactory.eINSTANCE.createCatalog(); catalog.setName("Test");
        var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute(); attribute.setName("Text");
        attribute.setPasswordMode(true); attribute.setMultiLine(true);
        catalog.getAttributes().add(attribute);
        var flags = new StringBuilder();
        var method = MetadataAttributes.class.getDeclaredMethod("formatAttributesExtended",
            StringBuilder.class, java.util.Collection.class, boolean.class, String.class);
        method.setAccessible(true);
        method.invoke(new MetadataAttributes(f), flags, catalog.getAttributes(), false, EN);
        assertTrue(flags.toString(), flags.toString().contains("| Yes | Yes |"));
        var section = MdClassFactory.eINSTANCE.createCatalogTabularSection(); section.setName("Lines");
        section.setLineNumberLength(7); catalog.getTabularSections().add(section);
        assertTrue(f.format(catalog, false, EN).contains("| lineNumberLength | 7 |"));
    }

    @Test
    public void optionMembersKeepOwnersAndUnresolvedText()
    {
        var factory = MdClassFactory.eINSTANCE;
        var option = factory.createFunctionalOption();
        option.setName("Ordering");
        var doc = factory.createDocument();
        doc.setName("Заказ");
        var section = factory.createDocumentTabularSection();
        section.setName("Items");
        doc.getTabularSections().add(section);
        var quantity = factory.createTabularSectionAttribute();
        quantity.setName("Quantity");
        section.getAttributes().add(quantity);
        option.getContent().add(quantity);
        var missing = factory.createTemplate();
        ((org.eclipse.emf.ecore.InternalEObject)missing).eSetProxyURI(
            org.eclipse.emf.common.util.URI.createURI("Document.Order.Attribute.Missing"));
        option.getContent().add(missing);
        String md = f.format(option, true, EN);
        assertTrue(md, md.contains("Document.Заказ.TabularSection.Items.Attribute.Quantity, "
            + "[unresolved metadata] Document.Order.Attribute.Missing"));
        assertFalse(md, md.contains("Template.null"));
        String assignable = com.ditrix.edt.mcp.server.tools.metadata.details.AssignableProperties.formatAssignable(
            "FunctionalOption.Ordering", option);
        assertTrue(assignable, assignable.contains("[unresolved metadata] Document.Order.Attribute.Missing"));
        assertFalse(assignable, assignable.contains("Template.null"));
    }

    @Test
    public void commandsOnAdoptedOwnerDistinguishAdditions()
    {
        var owner = MdClassFactory.eINSTANCE.createCatalog();
        owner.setName("Sales");
        owner.setObjectBelonging(com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging.ADOPTED);
        var command = MdClassFactory.eINSTANCE.createCatalogCommand();
        command.setName("Print");
        owner.getCommands().add(command);
        String md = f.format(owner, false, EN);
        assertTrue(md, md.contains("| Name | Synonym | Group | Origin |"));
        assertTrue(md, md.contains("| Print |  | - | extension |"));
    }

    @Test
    public void journalColumnNamesEachDocumentAttribute()
    {
        var factory = MdClassFactory.eINSTANCE;
        var journal = factory.createDocumentJournal();
        journal.setName("Sales");
        var column = factory.createColumn();
        column.setName("Price");
        journal.getColumns().add(column);
        for (String name : java.util.List.of("Order", "Заказ"))
        {
            var doc = factory.createDocument();
            doc.setName(name);
            var attr = factory.createDocumentAttribute();
            attr.setName("Price");
            doc.getAttributes().add(attr);
            column.getReferences().add(attr);
        }
        String md = f.format(journal, true, EN);
        assertTrue(md, md.contains("| Price |  | Document.Order.Attribute.Price, Document.Заказ.Attribute.Price |"));
    }

    @Test
    public void externalSourceAddressesIncludeEachOwner()
    {
        var factory = MdClassFactory.eINSTANCE;
        var source = factory.createExternalDataSource();
        source.setName("Склад");
        var table = factory.createTable();
        table.setName("Goods");
        table.setParentDataSource(source);
        source.getTables().add(table);
        var cube = factory.createCube();
        cube.setName("Sales");
        cube.setParentDataSource(source);
        source.getCubes().add(cube);
        var dimension = factory.createDimensionTable();
        dimension.setName("Товар");
        dimension.setParentCube(cube);
        cube.getDimensionTables().add(dimension);
        String md = f.format(source, true, EN);
        assertTrue(md, md.contains("ExternalDataSource.Склад.Table.Goods"));
        assertTrue(md, md.contains("ExternalDataSource.Склад.Cube.Sales"));
        String detail = f.format(cube, true, EN);
        assertTrue(detail, detail.contains("ExternalDataSource.Склад.Cube.Sales.DimensionTable.Товар"));
    }

    @Test
    public void sparseCardsPointToFullOnlyInBasicMode()
    {
        var factory = MdClassFactory.eINSTANCE;
        String hint = "More properties: use 'full: true'.";
        for (var object : java.util.List.<com._1c.g5.v8.dt.metadata.mdclass.MdObject>of(
            factory.createCommonCommand(), factory.createCommonTemplate(), factory.createDocumentJournal(),
            factory.createExternalDataSource(), factory.createFilterCriterion(), factory.createFunctionalOption(),
            factory.createFunctionalOptionsParameter(), factory.createSequence(), factory.createWSReference()))
        {
            object.setName("Probe");
            assertTrue(object.eClass().getName(), f.format(object, false, EN).contains(hint));
            assertFalse(f.format(object, true, EN).contains(hint));
        }
        assertFalse(f.format(factory.createCatalog(), false, EN).contains(hint));
    }

    @Test
    public void featureNamesAndServiceHandlersCanBeUsedDirectly()
    {
        var factory = MdClassFactory.eINSTANCE;
        var catalog = factory.createCatalog();
        catalog.setName("Products");
        String card = f.format(catalog, true, EN);
        assertTrue(card, card.contains("| dataLockControlMode |"));
        assertTrue(card, card.contains("| fullTextSearch |"));
        assertFalse(card, card.contains("| Data Lock Control Mode |"));
        var service = factory.createWebService();
        service.setName("Prices");
        var operation = factory.createOperation();
        operation.setName("GetPrice");
        operation.getSynonym().put(EN, "Price");
        operation.setProcedureName("GetPriceHandler");
        var type = McoreFactory.eINSTANCE.createQName();
        type.setName("decimal");
        type.setNsUri("urn:test");
        operation.setXdtoReturningValueType(type);
        service.getOperations().add(operation);
        var unset = factory.createOperation();
        unset.setName("Unset");
        service.getOperations().add(unset);
        for (boolean full : new boolean[] { true, false })
        {
            String md = f.format(service, full, EN);
            assertTrue(md, md.contains("| GetPrice | Price | GetPriceHandler | decimal [urn:test] |"));
            assertTrue(md, md.contains("| Unset |  | (not set) | - |"));
        }
    }
}
