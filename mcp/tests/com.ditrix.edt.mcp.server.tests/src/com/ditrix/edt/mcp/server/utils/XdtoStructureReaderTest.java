/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.QName;
import com._1c.g5.v8.dt.xdto.model.Enumeration;
import com._1c.g5.v8.dt.xdto.model.Import;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com._1c.g5.v8.dt.xdto.model.ValueType;
import com._1c.g5.v8.dt.xdto.model.XdtoFactory;
import com.google.gson.JsonParser;

/**
 * Tests {@link XdtoStructureReader}: the pure Markdown renderer for an XDTO {@link Package} content. The
 * xdto.model package is NOT Tycho access-restricted (all public API, unlike the DCS "default settings"
 * subtree), so every fixture here is a REAL in-memory model built with the typed {@code XdtoFactory}
 * singleton - the same pattern {@link XdtoWriterTest} uses, mirroring {@code DcsStructureReaderTest}'s
 * typed (non-reflective) sections.
 */
public class XdtoStructureReaderTest
{
    private static Package newPackage()
    {
        return XdtoFactory.eINSTANCE.createPackage();
    }

    private static QName qname(String nsUri, String name)
    {
        QName q = McoreFactory.eINSTANCE.createQName();
        q.setNsUri(nsUri);
        q.setName(name);
        return q;
    }

    @Test
    public void testNullContentRendersNote()
    {
        String md = XdtoStructureReader.render("XDTOPackage.MyPackage", null); //$NON-NLS-1$
        assertTrue(md.contains("no package content")); //$NON-NLS-1$
    }

    @Test
    public void testEmptyPackageRendersOnlyHeaderAndNamespace()
    {
        Package pkg = newPackage();
        pkg.setNsUri("http://example.org/MyPackage"); //$NON-NLS-1$
        String md = XdtoStructureReader.render("XDTOPackage.MyPackage", pkg); //$NON-NLS-1$
        assertTrue(md.contains("XDTOPackage.MyPackage")); //$NON-NLS-1$
        assertTrue(md.contains("http://example.org/MyPackage")); //$NON-NLS-1$
        assertFalse("an empty package must not render an Object types section", //$NON-NLS-1$
            md.contains("Object types")); //$NON-NLS-1$
        assertFalse("an empty package must not render a Dependencies section", //$NON-NLS-1$
            md.contains("Dependencies")); //$NON-NLS-1$
    }

    @Test
    public void testObjectTypeWithPropertiesAndFlags()
    {
        Package pkg = newPackage();
        pkg.setNsUri("http://example.org/MyPackage"); //$NON-NLS-1$
        ObjectType type = XdtoFactory.eINSTANCE.createObjectType();
        type.setName("Address"); //$NON-NLS-1$
        type.setOpen(true);
        // 'abstract' is deliberately left UNTOUCHED (never eSet) so the render's isSet-only
        // summarization can be asserted below - calling setAbstract(false) would itself mark it SET.
        pkg.getObjects().add(type);

        Property street = XdtoFactory.eINSTANCE.createProperty();
        street.setName("Street"); //$NON-NLS-1$
        street.setType(qname("http://www.w3.org/2001/XMLSchema", "string")); //$NON-NLS-1$ //$NON-NLS-2$
        street.setLowerBound(1);
        street.setUpperBound(1);
        street.setNillable(false);
        type.getProperties().add(street);

        String md = XdtoStructureReader.render("XDTOPackage.MyPackage", pkg); //$NON-NLS-1$
        assertTrue(md.contains("Object types")); //$NON-NLS-1$
        assertTrue(md.contains("Address")); //$NON-NLS-1$
        assertTrue("SET flags must be summarized (open=true)", md.contains("open=true")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("an UNSET flag (abstract was never set) must not appear", //$NON-NLS-1$
            md.contains("abstract=")); //$NON-NLS-1$
        assertTrue(md.contains("**Properties:** 1")); //$NON-NLS-1$
        md = member(pkg, "ObjectType.Address", 100, 0); //$NON-NLS-1$
        assertTrue(md.contains("Street")); //$NON-NLS-1$
        assertTrue("the QName must render its localName", md.contains("string")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("SET bounds must render as [lower..upper]", md.contains("[1..1]")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testUnboundedUpperRendersStar()
    {
        Package pkg = newPackage();
        ObjectType type = XdtoFactory.eINSTANCE.createObjectType();
        type.setName("Address"); //$NON-NLS-1$
        pkg.getObjects().add(type);
        Property items = XdtoFactory.eINSTANCE.createProperty();
        items.setName("Items"); //$NON-NLS-1$
        items.setLowerBound(0);
        items.setUpperBound(-1);
        type.getProperties().add(items);

        String md = member(pkg, "ObjectType.Address", 100, 0); //$NON-NLS-1$
        assertTrue(md.contains("[0..*]")); //$NON-NLS-1$
    }

    // ==================== fixed / default read-back (issue #183 P2 #2) ====================
    //
    // fixed/default are WRITABLE (XdtoWriter#applyPropertyProperties) but the structure render used to
    // drop them entirely from the property row - a caller reading the structure back after a write could
    // never see what it had just set.

    @Test
    public void testPropertyFixedAndDefaultRenderWhenSet()
    {
        Package pkg = newPackage();
        ObjectType type = XdtoFactory.eINSTANCE.createObjectType();
        type.setName("Address"); //$NON-NLS-1$
        pkg.getObjects().add(type);
        Property country = XdtoFactory.eINSTANCE.createProperty();
        country.setName("Country"); //$NON-NLS-1$
        country.setFixed(true);
        country.setDefault("N/A"); //$NON-NLS-1$
        type.getProperties().add(country);

        String md = member(pkg, "ObjectType.Address", 100, 0); //$NON-NLS-1$
        assertTrue("the property table header must advertise the Fixed column", md.contains("Fixed")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the property table header must advertise the Default column", md.contains("Default")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a SET fixed=true must render", md.contains("true")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("a SET default must render its value", md.contains("N/A")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testPropertyFixedAndDefaultOmittedWhenUnset()
    {
        Package pkg = newPackage();
        ObjectType type = XdtoFactory.eINSTANCE.createObjectType();
        type.setName("Address"); //$NON-NLS-1$
        pkg.getObjects().add(type);
        Property street = XdtoFactory.eINSTANCE.createProperty();
        street.setName("Street"); //$NON-NLS-1$
        // 'fixed' and 'default' are deliberately left UNTOUCHED - neither setFixed(...) nor setDefault(...)
        // is called, mirroring how testObjectTypeWithPropertiesAndFlags asserts an unset flag is absent.
        type.getProperties().add(street);

        String md = member(pkg, "ObjectType.Address", 100, 0); //$NON-NLS-1$
        assertFalse("an UNSET fixed must not render a boolean value", md.contains("| true |") //$NON-NLS-1$ //$NON-NLS-2$
            || md.contains("| false |")); //$NON-NLS-1$
    }

    @Test
    public void testPackageGlobalPropertiesSection()
    {
        Package pkg = newPackage();
        Property global = XdtoFactory.eINSTANCE.createProperty();
        global.setName("Version"); //$NON-NLS-1$
        global.setType(qname("http://www.w3.org/2001/XMLSchema", "string")); //$NON-NLS-1$ //$NON-NLS-2$
        pkg.getProperties().add(global);

        String md = XdtoStructureReader.render("XDTOPackage.MyPackage", pkg); //$NON-NLS-1$
        assertTrue(md.contains("Package-global properties")); //$NON-NLS-1$
        assertTrue(md.contains("Version")); //$NON-NLS-1$
    }

    @Test
    public void testValueTypeWithEnumerations()
    {
        Package pkg = newPackage();
        ValueType valueType = XdtoFactory.eINSTANCE.createValueType();
        valueType.setName("Status"); //$NON-NLS-1$
        Enumeration active = XdtoFactory.eINSTANCE.createEnumeration();
        active.setContent("Active"); //$NON-NLS-1$
        Enumeration inactive = XdtoFactory.eINSTANCE.createEnumeration();
        inactive.setContent("Inactive"); //$NON-NLS-1$
        valueType.getEnumerations().add(active);
        valueType.getEnumerations().add(inactive);
        pkg.getTypes().add(valueType);

        String md = XdtoStructureReader.render("XDTOPackage.MyPackage", pkg); //$NON-NLS-1$
        assertTrue(md.contains("Value types")); //$NON-NLS-1$
        assertTrue(md.contains("Status")); //$NON-NLS-1$
        assertTrue(md.contains("**Enumerations:** 2")); //$NON-NLS-1$
        assertFalse(md.contains("Active")); //$NON-NLS-1$
        md = member(pkg, "ValueType.Status", 100, 0); //$NON-NLS-1$
        assertTrue(md.contains("Active")); //$NON-NLS-1$
        assertTrue(md.contains("Inactive")); //$NON-NLS-1$
    }

    @Test
    public void testDependenciesSection()
    {
        Package pkg = newPackage();
        Import dependency = XdtoFactory.eINSTANCE.createImport();
        dependency.setNamespace("http://example.org/other"); //$NON-NLS-1$
        dependency.setLocation("other.xsd"); //$NON-NLS-1$
        pkg.getDependencies().add(dependency);

        String md = XdtoStructureReader.render("XDTOPackage.MyPackage", pkg); //$NON-NLS-1$
        assertTrue(md.contains("Dependencies")); //$NON-NLS-1$
        assertTrue(md.contains("http://example.org/other")); //$NON-NLS-1$
        assertTrue(md.contains("other.xsd")); //$NON-NLS-1$
    }

    @Test
    public void testExplicitEmptyDefaultRendersDistinctFromAbsent()
    {
        // An EXPLICIT empty-string default (legitimate under fixed=true) must not render as the same
        // blank cell an ABSENT default uses - the read-back would be lossy (codex finding).
        Package pkg = newPackage();
        Property withEmpty = XdtoFactory.eINSTANCE.createProperty();
        withEmpty.setName("WithEmpty"); //$NON-NLS-1$
        withEmpty.setDefault(""); //$NON-NLS-1$
        pkg.getProperties().add(withEmpty);
        Property absent = XdtoFactory.eINSTANCE.createProperty();
        absent.setName("Absent"); //$NON-NLS-1$
        pkg.getProperties().add(absent);
        String md = XdtoStructureReader.render("XDTOPackage.P", pkg); //$NON-NLS-1$
        String emptyRow = md.lines().filter(l -> l.contains("WithEmpty")).findFirst().orElse(""); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the explicit empty default must render a distinct marker: " + emptyRow, //$NON-NLS-1$
            emptyRow.contains("\"\"")); //$NON-NLS-1$
        String absentRow = md.lines().filter(l -> l.contains("Absent")).findFirst().orElse(""); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("an absent default must stay blank", !absentRow.contains("\"\"")); //$NON-NLS-1$ //$NON-NLS-2$
    }
    @Test
    public void testMemberReadsDottedTypeWithExactCaseAndNoSiblings()
    {
        Package pkg = memberFixture();
        String md = member(pkg, "ObjectType.Catalog.Organizations", 100, 0); //$NON-NLS-1$
        assertTrue(md, md.contains("#### Catalog.Organizations (open=true)")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Tax.Id | string [urn:test] | [0..*] | true | true | 42 |")); //$NON-NLS-1$
        assertTrue(md, md.contains("**Base type:** Base [urn:test]")); //$NON-NLS-1$
        assertFalse(md, md.contains("#### Other")); //$NON-NLS-1$
        assertFalse(md, md.contains("**Status.Code**")); //$NON-NLS-1$
        assertFalse(md, md.contains("| Version.Number |")); //$NON-NLS-1$
    }

    @Test
    public void testMemberReadsGlobalAndNestedDottedProperties()
    {
        Package pkg = memberFixture();
        String nested = member(pkg, "ObjectType.Catalog.Organizations.Property.Tax.Id", 1, 999); //$NON-NLS-1$
        assertTrue(nested, nested.contains("| Tax.Id | string [urn:test] |")); //$NON-NLS-1$
        assertFalse(nested, nested.contains("#### Catalog.Organizations")); //$NON-NLS-1$
        String global = member(pkg, "Property.Version.Number", 100, 0); //$NON-NLS-1$
        assertTrue(global, global.contains("| Version.Number |")); //$NON-NLS-1$
        assertFalse(global, global.contains("| Tax.Id |")); //$NON-NLS-1$
    }

    @Test
    public void testMemberReadsValueTypeAndPagesItsEnumerations()
    {
        Package pkg = memberFixture();
        String md = member(pkg, "ValueType.Status.Code", 1, 1); //$NON-NLS-1$
        assertTrue(md, md.contains("**Status.Code** (base: string [urn:test])")); //$NON-NLS-1$
        assertTrue(md, md.contains("Enumerations: Inactive")); //$NON-NLS-1$
        assertFalse(md, md.contains("Enumerations: Active")); //$NON-NLS-1$
        assertTrue(md, md.contains("showing 2-2 of 2")); //$NON-NLS-1$
        assertFalse(md, md.contains("#### Catalog.Organizations")); //$NON-NLS-1$
    }

    @Test
    public void testMemberMissesAreActionableNotPackageDocuments()
    {
        Package pkg = memberFixture();
        for (String address : List.of("ObjectType.catalog.Organizations", //$NON-NLS-1$
            "ObjectType.NoSuch", "ValueType.NoSuch", "Property.NoSuch", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "ObjectType.Catalog.Organizations.Property.NoSuch", //$NON-NLS-1$
            "ObjectType.", "Bogus.Name", "ObjectType")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String fqn = "XDTOPackage.P." + address; //$NON-NLS-1$
            var result = XdtoStructureReader.renderMember(fqn, pkg, 100, 0);
            assertNull(result.text());
            assertTrue(result.error(), result.error().contains(fqn));
            assertTrue(result.error(), result.error().contains("limit/offset")); //$NON-NLS-1$
            assertTrue(result.error(), result.error().contains("case-sensitive")); //$NON-NLS-1$
        }
    }

    @Test
    public void testUnavailableContentNamesTargetAndAsksForRetry()
    {
        var result = XdtoStructureReader.renderMember("XDTOPackage.P.ObjectType.T", null, 100, 0); //$NON-NLS-1$
        assertNull(result.text());
        assertTrue(result.error(), result.error().contains("XDTOPackage.P.ObjectType.T")); //$NON-NLS-1$
        assertTrue(result.error(), result.error().contains("retry")); //$NON-NLS-1$
    }

    @Test
    public void testExactFullTypeNamePrecedesNestedPropertyInterpretation()
    {
        Package pkg = memberFixture();
        ObjectType type = XdtoFactory.eINSTANCE.createObjectType();
        type.setName("Catalog.Organizations.Property.Tax.Id"); //$NON-NLS-1$
        pkg.getObjects().add(type);
        String md = member(pkg, "ObjectType.Catalog.Organizations.Property.Tax.Id", 100, 0); //$NON-NLS-1$
        assertTrue(md, md.contains("#### Catalog.Organizations.Property.Tax.Id")); //$NON-NLS-1$
        assertFalse(md, md.contains("| Tax.Id |")); //$NON-NLS-1$
    }

    @Test
    public void testQuotedNamesDisambiguateTypeAndNestedPropertyAddresses()
    {
        Package pkg = memberFixture();
        ObjectType collision = XdtoFactory.eINSTANCE.createObjectType();
        collision.setName("Catalog.Organizations.Property.Tax.Id"); //$NON-NLS-1$
        pkg.getObjects().add(collision);
        String nested = member(pkg, "ObjectType.\"Catalog.Organizations\".Property.\"Tax.Id\"", 100, 0); //$NON-NLS-1$
        assertTrue(nested, nested.contains("| Tax.Id |")); //$NON-NLS-1$
        assertFalse(nested, nested.contains("#### Catalog.Organizations.Property.Tax.Id")); //$NON-NLS-1$
        String type = member(pkg, "ObjectType.\"Catalog.Organizations.Property.Tax.Id\"", 100, 0); //$NON-NLS-1$
        assertTrue(type, type.contains("#### Catalog.Organizations.Property.Tax.Id")); //$NON-NLS-1$
        String global = member(pkg, "Property.\"Version.Number\"", 100, 0); //$NON-NLS-1$
        assertTrue(global, global.contains("| Version.Number |")); //$NON-NLS-1$
        String value = member(pkg, "ValueType.\"Status.Code\"", 100, 0); //$NON-NLS-1$
        assertTrue(value, value.contains("**Status.Code**")); //$NON-NLS-1$
    }

    @Test
    public void testMalformedQuotedNamesDoNotFallBackToAnOwner()
    {
        Package pkg = memberFixture();
        for (String tail : List.of("ObjectType.\"Catalog.Organizations", //$NON-NLS-1$
            "ObjectType.\"Catalog.Organizations\".Property.\"Tax.Id", //$NON-NLS-1$
            "ObjectType.\"Catalog.Organizations\".Extra", //$NON-NLS-1$
            "ValueType.\"Status.Code", "Property.\"Version.Number")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            var result = XdtoStructureReader.renderMember("XDTOPackage.P." + tail, pkg, 100, 0); //$NON-NLS-1$
            assertNull(result.text());
            assertTrue(result.error(), result.error().contains("XDTO member not found")); //$NON-NLS-1$
        }
    }

    @Test
    public void testLongestExistingOwnerPrefixPrecedesShorterOwner()
    {
        Package pkg = memberFixture();
        ObjectType longer = XdtoFactory.eINSTANCE.createObjectType();
        longer.setName("Catalog.Organizations.Property.Tax"); //$NON-NLS-1$
        Property property = XdtoFactory.eINSTANCE.createProperty();
        property.setName("Code"); //$NON-NLS-1$
        longer.getProperties().add(property);
        pkg.getObjects().add(longer);
        Property shorterProperty = XdtoFactory.eINSTANCE.createProperty();
        shorterProperty.setName("Tax.Property.Code"); //$NON-NLS-1$
        pkg.getObjects().get(0).getProperties().add(shorterProperty);
        String md = member(pkg, "ObjectType.Catalog.Organizations.Property.Tax.Property.Code", 100, 0); //$NON-NLS-1$
        assertTrue(md, md.contains("| Code |")); //$NON-NLS-1$
        assertFalse(md, md.contains("| Tax.Property.Code |")); //$NON-NLS-1$
    }

    @Test
    public void testPackagePagesAcrossAllThreeMemberKindsAndRetainsImports()
    {
        Package pkg = memberFixture();
        Import dependency = XdtoFactory.eINSTANCE.createImport();
        dependency.setNamespace("urn:dependency"); //$NON-NLS-1$
        pkg.getDependencies().add(dependency);
        String first = XdtoStructureReader.render("XDTOPackage.P", pkg, 1, 0); //$NON-NLS-1$
        assertTrue(first, first.contains("next page: offset=1")); //$NON-NLS-1$
        assertTrue(first, first.contains("#### Catalog.Organizations")); //$NON-NLS-1$
        assertFalse(first, first.contains("#### Other")); //$NON-NLS-1$
        assertFalse(first, first.contains("| Version.Number |")); //$NON-NLS-1$
        String global = XdtoStructureReader.render("XDTOPackage.P", pkg, 1, 2); //$NON-NLS-1$
        assertTrue(global, global.contains("showing 3-3 of 4; next page: offset=3")); //$NON-NLS-1$
        assertTrue(global, global.contains("| Version.Number |")); //$NON-NLS-1$
        assertFalse(global, global.contains("#### Catalog.Organizations")); //$NON-NLS-1$
        String value = XdtoStructureReader.render("XDTOPackage.P", pkg, 1, 3); //$NON-NLS-1$
        assertTrue(value, value.contains("**Status.Code**")); //$NON-NLS-1$
        assertFalse(value, value.contains("next page:")); //$NON-NLS-1$
        assertTrue(value, value.contains("urn:dependency")); //$NON-NLS-1$
    }

    @Test
    public void testPageBoundsClampAndIntegerMaxDoesNotOverflow()
    {
        Package pkg = memberFixture();
        String first = XdtoStructureReader.render("XDTOPackage.P", pkg, 0, -7); //$NON-NLS-1$
        assertTrue(first, first.contains("showing 1-1 of 4")); //$NON-NLS-1$
        for (int offset : new int[] {4, Integer.MAX_VALUE})
        {
            String empty = XdtoStructureReader.render("XDTOPackage.P", pkg, Integer.MAX_VALUE, offset); //$NON-NLS-1$
            assertTrue(empty, empty.contains("no rows at offset " + offset)); //$NON-NLS-1$
            assertFalse(empty, empty.contains("#### Catalog.Organizations")); //$NON-NLS-1$
            assertFalse(empty, empty.contains("next page:")); //$NON-NLS-1$
        }
        String all = XdtoStructureReader.render("XDTOPackage.P", pkg, Integer.MAX_VALUE, 0); //$NON-NLS-1$
        assertTrue(all, all.contains("**Status.Code**")); //$NON-NLS-1$
    }

    @Test
    public void testObjectPropertiesPageWithoutLosingFlagsOrBaseType()
    {
        Package pkg = memberFixture();
        Property second = XdtoFactory.eINSTANCE.createProperty();
        second.setName("Second"); //$NON-NLS-1$
        pkg.getObjects().get(0).getProperties().add(second);
        String md = member(pkg, "ObjectType.Catalog.Organizations", 1, 1); //$NON-NLS-1$
        assertTrue(md, md.contains("#### Catalog.Organizations (open=true)")); //$NON-NLS-1$
        assertTrue(md, md.contains("**Base type:** Base [urn:test]")); //$NON-NLS-1$
        assertTrue(md, md.contains("| Second |")); //$NON-NLS-1$
        assertFalse(md, md.contains("| Tax.Id |")); //$NON-NLS-1$
    }

    @Test
    public void testTypeBeyondOldOutputCapCanBeReadDirectlyAndOnLastPage()
    {
        Package pkg = newPackage();
        for (int i = 0; i < 1200; i++)
        {
            ObjectType type = XdtoFactory.eINSTANCE.createObjectType();
            type.setName("Type" + i); //$NON-NLS-1$
            Property property = XdtoFactory.eINSTANCE.createProperty();
            property.setName("LongProperty" + "x".repeat(100)); //$NON-NLS-1$ //$NON-NLS-2$
            type.getProperties().add(property);
            pkg.getObjects().add(type);
        }
        String defaultPage = XdtoStructureReader.render("XDTOPackage.P", pkg); //$NON-NLS-1$
        assertTrue(defaultPage, defaultPage.contains("showing 1-100 of 1200")); //$NON-NLS-1$
        String direct = member(pkg, "ObjectType.Type1199", 100, 0); //$NON-NLS-1$
        assertTrue(direct, direct.contains("#### Type1199")); //$NON-NLS-1$
        assertFalse(direct, direct.contains("#### Type0")); //$NON-NLS-1$
        String last = XdtoStructureReader.render("XDTOPackage.P", pkg, 1, 1199); //$NON-NLS-1$
        assertTrue(last, last.contains("#### Type1199")); //$NON-NLS-1$
        String capped = XdtoStructureReader.render("XDTOPackage.P", pkg, Integer.MAX_VALUE, 0); //$NON-NLS-1$
        assertTrue(capped, capped.contains("showing 1-1000 of 1200")); //$NON-NLS-1$
        assertFalse(capped, capped.contains("#### Type1000")); //$NON-NLS-1$
    }

    @Test
    public void testSelectedPropertyEscapesMarkdownCells()
    {
        Package pkg = memberFixture();
        pkg.getObjects().get(0).getProperties().get(0).setDefault("a|b\nc"); //$NON-NLS-1$
        String md = member(pkg, "ObjectType.Catalog.Organizations.Property.Tax.Id", 100, 0); //$NON-NLS-1$
        assertTrue(md, md.contains("a\\|b c")); //$NON-NLS-1$
    }

    @Test
    public void testPackageSummarizesHugeObjectAndDirectReadsReachEveryPropertyPage()
    {
        Package pkg = memberFixture();
        ObjectType type = pkg.getObjects().get(0);
        type.getProperties().clear();
        for (int i = 0; i < 1500; i++)
        {
            Property property = XdtoFactory.eINSTANCE.createProperty();
            property.setName("Field" + i + "x".repeat(100)); //$NON-NLS-1$ //$NON-NLS-2$
            type.getProperties().add(property);
        }
        String summary = XdtoStructureReader.render("XDTOPackage.P", pkg, 1, 0); //$NON-NLS-1$
        assertTrue(summary.length() < 2000);
        assertTrue(summary, summary.contains("**Properties:** 1500")); //$NON-NLS-1$
        assertTrue(summary, summary.contains("open=true")); //$NON-NLS-1$
        assertTrue(summary, summary.contains("**Base type:** Base [urn:test]")); //$NON-NLS-1$
        assertFalse(summary, summary.contains("Field0")); //$NON-NLS-1$
        assertFalse(summary, summary.contains("#### Other")); //$NON-NLS-1$
        String address = followUpAddress(summary);
        assertEquals("XDTOPackage.P.ObjectType.\"Catalog.Organizations\"", address); //$NON-NLS-1$
        String largePage = XdtoStructureReader.renderMember(address, pkg, 1000, 0).text();
        assertTrue(largePage.length() > OutputSizeGuard.MAX_CONTENT_CHARS);
        for (int offset : new int[] {0, 500, 1499})
        {
            String page = XdtoStructureReader.renderMember(address, pkg, 1, offset).text();
            String expectedName = "Field" + offset + "x".repeat(100); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(page, page.contains("| " + expectedName + " |")); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(page, page.contains("**Total:** 1500")); //$NON-NLS-1$
            assertTrue(page.length() < 2000);
            String nextName = "Field" + (offset + 1) + "x".repeat(100); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(page, page.contains("| " + nextName + " |")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testPackageSummarizesHugeValueTypeAndDirectEnumerationPagesRemainAccessible()
    {
        Package pkg = memberFixture();
        ValueType type = pkg.getTypes().get(0);
        type.getEnumerations().clear();
        for (int i = 0; i < 1600; i++)
        {
            Enumeration value = XdtoFactory.eINSTANCE.createEnumeration();
            value.setContent("Value" + i + "x".repeat(100)); //$NON-NLS-1$ //$NON-NLS-2$
            type.getEnumerations().add(value);
        }
        String summary = XdtoStructureReader.render("XDTOPackage.P", pkg, 1, 3); //$NON-NLS-1$
        assertTrue(summary.length() < 2000);
        assertTrue(summary, summary.contains("**Enumerations:** 1600")); //$NON-NLS-1$
        assertTrue(summary, summary.contains("base: string [urn:test]")); //$NON-NLS-1$
        assertFalse(summary, summary.contains("Value0")); //$NON-NLS-1$
        String address = followUpAddress(summary);
        assertEquals("XDTOPackage.P.ValueType.\"Status.Code\"", address); //$NON-NLS-1$
        for (int offset : new int[] {0, 800, 1599})
        {
            String page = XdtoStructureReader.renderMember(address, pkg, 1, offset).text();
            String expectedValue = "Value" + offset + "x".repeat(100); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(page, page.contains("Enumerations: " + expectedValue)); //$NON-NLS-1$
            assertFalse(page, page.contains("Value" + (offset + 1) + "x".repeat(100))); //$NON-NLS-1$ //$NON-NLS-2$
            assertTrue(page, page.contains("**Total:** 1600")); //$NON-NLS-1$
            assertTrue(page.length() < 2000);
        }
    }

    @Test
    public void testSummaryFollowUpQuotesCollidingNamesAndDoesNotExpandReferencedTypes()
    {
        Package pkg = memberFixture();
        ObjectType type = pkg.getObjects().get(0);
        type.setName("A.Property.B"); //$NON-NLS-1$
        type.getProperties().get(0).setType(qname("urn:test", "Other")); //$NON-NLS-1$ //$NON-NLS-2$
        String summary = XdtoStructureReader.render("XDTOPackage.P", pkg, 1, 0); //$NON-NLS-1$
        String address = followUpAddress(summary);
        assertEquals("XDTOPackage.P.ObjectType.\"A.Property.B\"", address); //$NON-NLS-1$
        String direct = XdtoStructureReader.renderMember(address, pkg, 1, 0).text();
        assertTrue(direct, direct.contains("| Tax.Id | Other [urn:test] |")); //$NON-NLS-1$
        assertFalse(direct, direct.contains("#### Other")); //$NON-NLS-1$
        assertFalse(summary, summary.contains("Tax.Id")); //$NON-NLS-1$
    }

    @Test
    public void testFirstMemberHintMatchesClampedOffsetAcrossKinds()
    {
        Package pkg = memberFixture();
        assertEquals("XDTOPackage.P.ObjectType.\"Catalog.Organizations\"", //$NON-NLS-1$
            XdtoStructureReader.firstMemberAddress("XDTOPackage.P", pkg, -1)); //$NON-NLS-1$
        assertEquals("XDTOPackage.P.Property.\"Version.Number\"", //$NON-NLS-1$
            XdtoStructureReader.firstMemberAddress("XDTOPackage.P", pkg, 2)); //$NON-NLS-1$
        assertEquals("XDTOPackage.P.ValueType.\"Status.Code\"", //$NON-NLS-1$
            XdtoStructureReader.firstMemberAddress("XDTOPackage.P", pkg, 3)); //$NON-NLS-1$
        assertNull(XdtoStructureReader.firstMemberAddress("XDTOPackage.P", pkg, Integer.MAX_VALUE)); //$NON-NLS-1$
        assertNull(XdtoStructureReader.firstMemberAddress("XDTOPackage.P", null, 0)); //$NON-NLS-1$
    }

    @Test
    public void testInlineTypeDefinitionsDoNotExpandInsideOnePropertyOrValueRow()
    {
        Package pkg = memberFixture();
        ObjectType inlineObject = XdtoFactory.eINSTANCE.createObjectType();
        ValueType inlineValue = XdtoFactory.eINSTANCE.createValueType();
        for (int i = 0; i < 1500; i++)
        {
            Property nested = XdtoFactory.eINSTANCE.createProperty();
            nested.setName("Nested" + i + "x".repeat(100)); //$NON-NLS-1$ //$NON-NLS-2$
            inlineObject.getProperties().add(nested);
            Enumeration value = XdtoFactory.eINSTANCE.createEnumeration();
            value.setContent("NestedValue" + i + "x".repeat(100)); //$NON-NLS-1$ //$NON-NLS-2$
            inlineValue.getEnumerations().add(value);
        }
        pkg.getProperties().get(0).setTypeDefs(inlineObject);
        pkg.getTypes().get(0).getTypeDefs().add(inlineValue);
        List<String> views = List.of(XdtoStructureReader.render("XDTOPackage.P", pkg, 100, 0), //$NON-NLS-1$
            member(pkg, "Property.Version.Number", 1, 0), //$NON-NLS-1$
            member(pkg, "ValueType.Status.Code", 1, 0)); //$NON-NLS-1$
        for (String rendered : views)
        {
            assertFalse(rendered, rendered.contains("Nested")); //$NON-NLS-1$
            assertTrue(rendered.length() < 4000);
        }
    }

    private static String followUpAddress(String summary)
    {
        int start = summary.indexOf("{\"objectFqns\""); //$NON-NLS-1$
        int end = summary.indexOf('}', start);
        var arguments = JsonParser.parseString(summary.substring(start, end + 1)).getAsJsonObject();
        assertEquals(100, arguments.get("limit").getAsInt()); //$NON-NLS-1$
        assertEquals(0, arguments.get("offset").getAsInt()); //$NON-NLS-1$
        return arguments.getAsJsonArray("objectFqns").get(0).getAsString(); //$NON-NLS-1$
    }

    private static String member(Package pkg, String tail, int limit, int offset)
    {
        var result = XdtoStructureReader.renderMember("XDTOPackage.P." + tail, pkg, limit, offset); //$NON-NLS-1$
        assertNull(result.error(), result.error());
        return result.text();
    }

    private static Package memberFixture()
    {
        Package pkg = newPackage();
        pkg.setNsUri("urn:test"); //$NON-NLS-1$
        ObjectType type = XdtoFactory.eINSTANCE.createObjectType();
        type.setName("Catalog.Organizations"); //$NON-NLS-1$
        type.setOpen(true);
        type.setBaseType(qname("urn:test", "Base")); //$NON-NLS-1$ //$NON-NLS-2$
        Property property = XdtoFactory.eINSTANCE.createProperty();
        property.setName("Tax.Id"); //$NON-NLS-1$
        property.setType(qname("urn:test", "string")); //$NON-NLS-1$ //$NON-NLS-2$
        property.setLowerBound(0);
        property.setUpperBound(-1);
        property.setNillable(true);
        property.setFixed(true);
        property.setDefault("42"); //$NON-NLS-1$
        type.getProperties().add(property);
        pkg.getObjects().add(type);
        ObjectType sibling = XdtoFactory.eINSTANCE.createObjectType();
        sibling.setName("Other"); //$NON-NLS-1$
        pkg.getObjects().add(sibling);
        Property global = XdtoFactory.eINSTANCE.createProperty();
        global.setName("Version.Number"); //$NON-NLS-1$
        pkg.getProperties().add(global);
        ValueType value = XdtoFactory.eINSTANCE.createValueType();
        value.setName("Status.Code"); //$NON-NLS-1$
        value.setBaseType(qname("urn:test", "string")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String name : List.of("Active", "Inactive")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Enumeration enumeration = XdtoFactory.eINSTANCE.createEnumeration();
            enumeration.setContent(name);
            value.getEnumerations().add(enumeration);
        }
        pkg.getTypes().add(value);
        return pkg;
    }

}
