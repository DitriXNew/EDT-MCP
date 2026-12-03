/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.Type;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogTabularSection;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdtype.MdObjectType;
import com._1c.g5.v8.dt.metadata.mdtype.MdRefType;
import com._1c.g5.v8.dt.metadata.mdtype.MdRowType;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeFactory;
import com._1c.g5.v8.dt.metadata.mdtype.TabularSectionTypes;
import com.ditrix.edt.mcp.server.utils.MetadataSetReferences.Member;

/** #1057 part 2: references between the clones of a set point to the clones, not to the source names. */
public class MetadataSetReferencesTest
{
    private static final String SRC = "Src";
    private static final String DST = "Dst";
    private static final String TYPE_PATH = "/producedTypes/refType/type";
    private static final PrefixRename RENAME = new PrefixRename("set_", "tests_");

    /** The two objects of a set that refer to each other, as EDT leaves their clones after copying. */
    private static final class Fixture
    {
        final Catalog sourceA = catalog("set_A", "set_Link");
        final Catalog sourceB = catalog("set_B", "set_Link");
        final Catalog cloneA = catalog("tests_A", "tests_Link");
        final Catalog cloneB = catalog("tests_B", "tests_Link");
        final EObject producedType = EcoreUtil.create(McorePackage.Literals.TYPE);
        final EObject sourceProducedType = refType(sourceB);
        final Map<String, EObject> known = new HashMap<>();

        Fixture()
        {
            // The native copy keeps the address of the target in the destination namespace under its OLD name.
            cloneA.getOwners().add(proxy(top(DST, "Catalog.set_B")));
            cloneA.getOwners().add(proxy(top(DST, "Catalog.Other")));
            cloneA.getAttributes().get(0).getType().getTypes()
                .add(proxy(McorePackage.Literals.TYPE, member(DST, "Catalog.set_B", TYPE_PATH)));
            cloneB.getOwners().add(proxy(top(SRC, "Catalog.set_A")));
            sourceA.getOwners().add(proxy(top(SRC, "Catalog.set_B")));
            sourceA.getOwners().add(proxy(top(SRC, "Catalog.Other")));
            sourceA.getAttributes().get(0).getType().getTypes()
                .add(proxy(McorePackage.Literals.TYPE, member(SRC, "Catalog.set_B", TYPE_PATH)));
            sourceB.getOwners().add(proxy(top(SRC, "Catalog.set_A")));
            known.put(top(SRC, "Catalog.set_A").toString(), sourceA);
            known.put(top(SRC, "Catalog.set_B").toString(), sourceB);
            known.put(member(SRC, "Catalog.set_B", TYPE_PATH).toString(), sourceProducedType);
            known.put(member(DST, "Catalog.tests_B", TYPE_PATH).toString(), producedType);
        }

        List<Member> members()
        {
            return List.of(new Member(sourceA, cloneA), new Member(sourceB, cloneB));
        }

        Function<URI, EObject> resolve()
        {
            return uri -> known.get(uri.toString());
        }

        int retarget()
        {
            return MetadataSetReferences.retarget(members(), SRC, DST, RENAME, resolve());
        }

        void validate()
        {
            MetadataSetReferences.validateSet(members(), SRC, DST, RENAME, resolve());
        }
    }

    @Test
    public void aReferenceToAMemberOfTheSetPointsToItsClone()
    {
        Fixture fixture = new Fixture();
        assertEquals(3, fixture.retarget());
        assertSame("An address in the destination namespace under the old name", fixture.cloneB,
            fixture.cloneA.getOwners().get(0));
        assertSame("An address in the source namespace", fixture.cloneA, fixture.cloneB.getOwners().get(0));
    }

    @Test
    public void aTypeProducedByAMemberGetsTheAddressWithTheNewName()
    {
        Fixture fixture = new Fixture();
        fixture.retarget();
        assertSame(fixture.producedType, fixture.cloneA.getAttributes().get(0).getType().getTypes().get(0));
    }

    @Test
    public void theAddressOfASeparateModelOfAMemberFollowsTheRenameSegmentByName()
    {
        Fixture fixture = new Fixture();
        Catalog form = MdClassFactory.eINSTANCE.createCatalog();
        fixture.sourceA.getOwners().add(proxy(top(SRC, "Catalog.set_B.Form.set_F.Form")));
        fixture.known.put(top(SRC, "Catalog.set_B.Form.set_F.Form").toString(), MdClassFactory.eINSTANCE.createCatalog());
        fixture.cloneA.getOwners().add(proxy(top(DST, "Catalog.set_B.Form.set_F.Form")));
        fixture.known.put(top(DST, "Catalog.tests_B.Form.tests_F.Form").toString(), form);
        assertEquals(4, fixture.retarget());
        assertSame(form, fixture.cloneA.getOwners().get(2));
    }

    @Test
    public void aReferenceOutsideTheSetIsNotTouched()
    {
        Fixture fixture = new Fixture();
        EObject outside = fixture.cloneA.getOwners().get(1);
        fixture.retarget();
        assertSame(outside, fixture.cloneA.getOwners().get(1));
        assertEquals(top(DST, "Catalog.Other"), ((InternalEObject)outside).eProxyURI());
        assertEquals("A second run finds nothing left to move", 0,
            fixture.retarget());
    }

    /** b66: the clone's produced type is not readable by address inside the transaction; its address is enough. */
    @Test
    public void aProducedTypeThatCannotBeReadYetGetsItsAddressUnderTheNewName()
    {
        Fixture fixture = new Fixture();
        fixture.known.remove(member(DST, "Catalog.tests_B", TYPE_PATH).toString());
        assertEquals(3, fixture.retarget());
        fixture.validate();
        EObject type = fixture.cloneA.getAttributes().get(0).getType().getTypes().get(0);
        assertEquals(member(DST, "Catalog.tests_B", TYPE_PATH), ((InternalEObject)type).eProxyURI());
        assertEquals("A second run finds nothing left to move", 0, fixture.retarget());
    }

    @Test
    public void aSeparateModelOfAMemberWithoutACloneStopsBeforeCommit()
    {
        Fixture fixture = new Fixture();
        fixture.sourceA.getOwners().add(proxy(top(SRC, "Catalog.set_B.Form.set_F.Form")));
        fixture.cloneA.getOwners().add(proxy(top(DST, "Catalog.set_B.Form.set_F.Form")));
        IllegalStateException failure = assertThrows(IllegalStateException.class, fixture::retarget);
        assertTrue(failure.getMessage(), failure.getMessage().contains("Catalog.set_B.Form.set_F.Form"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("do not repeat confirm"));
    }

    @Test
    public void aCounterpartOfAnotherTypeIsRefused()
    {
        Fixture fixture = new Fixture();
        fixture.known.put(member(DST, "Catalog.tests_B", TYPE_PATH).toString(), MdClassFactory.eINSTANCE.createCatalog());
        assertThrows(IllegalStateException.class, fixture::retarget);
    }

    @Test
    public void anIncompleteCopyIsRefused()
    {
        Fixture fixture = new Fixture();
        fixture.cloneA.getAttributes().clear();
        IllegalStateException failure = assertThrows(IllegalStateException.class, fixture::retarget);
        assertTrue(failure.getMessage(), failure.getMessage().contains("Incomplete native copy"));
    }

    @Test
    public void validateSetPassesAfterRetargetAndCatchesWhatWasLeftBefore()
    {
        Fixture fixture = new Fixture();
        IllegalStateException before = assertThrows(IllegalStateException.class,
            fixture::validate);
        assertTrue(before.getMessage(), before.getMessage().contains("still targets"));
        fixture.retarget();
        fixture.validate();
    }

    @Test
    public void validateSetCatchesAReferenceThatStaysInTheSourceNamespace()
    {
        Fixture fixture = new Fixture();
        fixture.retarget();
        fixture.sourceB.getOwners().add(proxy(top(SRC, "Catalog.Elsewhere")));
        fixture.cloneB.getOwners().add(proxy(top(SRC, "Catalog.Elsewhere")));
        assertThrows(IllegalStateException.class,
            fixture::validate);
    }

    @Test
    public void validateSetCatchesAReferenceToAnOriginalNode()
    {
        Fixture fixture = new Fixture();
        fixture.retarget();
        fixture.cloneB.getOwners().set(0, fixture.sourceA);
        assertThrows(IllegalStateException.class,
            fixture::validate);
    }

    @Test
    public void anObjectThatKeepsItsNameMayBeReferencedByTheSameAddress()
    {
        Fixture fixture = new Fixture();
        fixture.sourceB.setName("Plain");
        fixture.cloneB.setName("Plain");
        fixture.sourceA.getOwners().set(0, proxy(top(SRC, "Catalog.Plain")));
        fixture.known.put(top(SRC, "Catalog.Plain").toString(), fixture.sourceB);
        fixture.cloneA.getOwners().set(0, proxy(top(DST, "Catalog.Plain")));
        fixture.sourceA.getAttributes().get(0).getType().getTypes().clear();
        fixture.cloneA.getAttributes().get(0).getType().getTypes().clear();
        fixture.sourceB.getOwners().clear();
        fixture.cloneB.getOwners().clear();
        fixture.retarget();
        fixture.validate();
        assertSame(fixture.cloneB, fixture.cloneA.getOwners().get(0));
    }

    @Test
    public void validateSetChecksNamesAndStringsAgainstTheRename()
    {
        Fixture fixture = new Fixture();
        fixture.retarget();
        fixture.cloneA.getAttributes().get(0).setName("set_Link");
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            fixture::validate);
        assertTrue(failure.getMessage(), failure.getMessage().contains("set_Link"));
        fixture.cloneA.getAttributes().get(0).setName("tests_Link");

        fixture.sourceA.setComment("calls set_B.Run()");
        fixture.cloneA.setComment("calls set_B.Run()");
        assertThrows("A string that kept the prefix", IllegalStateException.class,
            fixture::validate);
        fixture.cloneA.setComment("calls tests_B.Run()");
        fixture.validate();
    }

    /** Review 1 point 1: with Old_ -> Old_New_ the destination name of one member is the source name of another. */
    @Test
    public void aSetThatHoldsOldAAndOldNewAKeepsEveryReferenceOnItsOwnClone()
    {
        PrefixRename rename = new PrefixRename("Old_", "Old_New_");
        Catalog sourceA = catalog("Old_A", "Value");
        Catalog sourceNewA = catalog("Old_New_A", "Value");
        Catalog cloneA = catalog("Old_New_A", "Value");
        Catalog cloneNewA = catalog("Old_New_New_A", "Value");
        EObject producedOfOldNewA = EcoreUtil.create(McorePackage.Literals.TYPE);
        EObject producedOfOldNewNewA = EcoreUtil.create(McorePackage.Literals.TYPE);
        Map<String, EObject> known = new HashMap<>();
        known.put(top(SRC, "Catalog.Old_A").toString(), sourceA);
        known.put(top(SRC, "Catalog.Old_New_A").toString(), sourceNewA);
        known.put(member(DST, "Catalog.Old_New_A", TYPE_PATH).toString(), producedOfOldNewA);
        known.put(member(DST, "Catalog.Old_New_New_A", TYPE_PATH).toString(), producedOfOldNewNewA);
        // The SOURCE objects: a self reference each, and Old_A points to Old_New_A.
        sourceA.getAttributes().get(0).getType().getTypes()
            .add(proxy(McorePackage.Literals.TYPE, member(SRC, "Catalog.Old_A", TYPE_PATH)));
        sourceNewA.getAttributes().get(0).getType().getTypes()
            .add(proxy(McorePackage.Literals.TYPE, member(SRC, "Catalog.Old_New_A", TYPE_PATH)));
        sourceA.getOwners().add(proxy(top(SRC, "Catalog.Old_New_A")));
        known.put(member(SRC, "Catalog.Old_A", TYPE_PATH).toString(), EcoreUtil.create(McorePackage.Literals.TYPE));
        known.put(member(SRC, "Catalog.Old_New_A", TYPE_PATH).toString(), EcoreUtil.create(McorePackage.Literals.TYPE));
        // What EDT leaves: each clone's self reference already redirected to the clone's own produced type, and a
        // verbatim address for the other member.
        cloneA.getAttributes().get(0).getType().getTypes()
            .add(proxy(McorePackage.Literals.TYPE, member(DST, "Catalog.Old_New_A", TYPE_PATH)));
        cloneNewA.getAttributes().get(0).getType().getTypes()
            .add(proxy(McorePackage.Literals.TYPE, member(DST, "Catalog.Old_New_New_A", TYPE_PATH)));
        cloneA.getOwners().add(proxy(top(DST, "Catalog.Old_New_A")));
        List<Member> members = List.of(new Member(sourceA, cloneA), new Member(sourceNewA, cloneNewA));
        Function<URI, EObject> resolve = uri -> known.get(uri.toString());

        MetadataSetReferences.retarget(members, SRC, DST, rename, resolve);

        assertSame("The self reference stays on the clone's own type", producedOfOldNewA,
            cloneA.getAttributes().get(0).getType().getTypes().get(0));
        assertSame(producedOfOldNewNewA, cloneNewA.getAttributes().get(0).getType().getTypes().get(0));
        assertSame("A reference to the member Old_New_A goes to ITS clone", cloneNewA, cloneA.getOwners().get(0));
        MetadataSetReferences.validateSet(members, SRC, DST, rename, resolve);
    }

    @Test
    public void aReferenceThatEdtAlreadyRedirectedIsNotCountedAsChanged()
    {
        Fixture fixture = new Fixture();
        fixture.retarget();
        assertEquals(0, fixture.retarget());
    }

    @Test
    public void aCloneThatHoldsADifferentNumberOfValuesThanItsSourceIsRefused()
    {
        Fixture fixture = new Fixture();
        fixture.cloneA.getOwners().add(proxy(top(DST, "Catalog.Extra")));
        IllegalStateException failure = assertThrows(IllegalStateException.class, fixture::retarget);
        assertTrue(failure.getMessage(), failure.getMessage().contains("owners"));
    }

    @Test
    public void sourceTopsAreTheLookupSetOfTheMissingReferenceCheck()
    {
        assertEquals(java.util.Set.of("Catalog.set_A", "Catalog.set_B"),
            MetadataSetReferences.sourceTops(new Fixture().members()));
    }

    /** The code field is derived by EDT: the clone has no object for it until the transaction computes it. */
    @Test
    public void aStandardAttributeOfAMemberGetsTheAddressOfTheSameAttributeOfItsClone()
    {
        Fixture fixture = new Fixture();
        String code = "/fields:StandardAttribute:Code";
        sourceField(fixture, "Catalog.set_A", code);
        sourceField(fixture, "Catalog.set_B", code);
        fixture.sourceA.getInputByString().add(derived(top(SRC, "Catalog.set_A"), code));
        fixture.cloneA.getInputByString().add(derived(top(DST, "Catalog.set_A"), code));
        fixture.sourceB.getInputByString().add(derived(top(SRC, "Catalog.set_B"), code));
        fixture.cloneB.getInputByString().add(derived(top(DST, "Catalog.tests_B"), code));
        fixture.retarget();
        fixture.validate();
        assertEquals(member(DST, "Catalog.tests_A", code),
            ((InternalEObject)fixture.cloneA.getInputByString().get(0)).eProxyURI());
        assertEquals("A reference that EDT already redirected stays", member(DST, "Catalog.tests_B", code),
            ((InternalEObject)fixture.cloneB.getInputByString().get(0)).eProxyURI());
        assertEquals("A second run finds nothing left to move", 0, fixture.retarget());
    }

    @Test
    public void aStandardFieldOfATabularSectionOfAnotherMemberIsMappedToItsClone()
    {
        Fixture fixture = new Fixture();
        String path = "/tabularSections:set_Rows/fields:StandardAttribute:LineNumber";
        sourceField(fixture, "Catalog.set_B", path);
        fixture.sourceA.getDataLockFields().add(derived(top(SRC, "Catalog.set_B"), path));
        fixture.cloneA.getDataLockFields().add(derived(top(DST, "Catalog.set_B"), path));
        fixture.retarget();
        fixture.validate();
        assertEquals(member(DST, "Catalog.tests_B",
            "/tabularSections:tests_Rows/fields:StandardAttribute:LineNumber"),
            ((InternalEObject)fixture.cloneA.getDataLockFields().get(0)).eProxyURI());
    }

    @Test
    public void aDerivedElementOfAnObjectOutsideTheSetIsNotTouched()
    {
        Fixture fixture = new Fixture();
        String code = "/fields:StandardAttribute:Code";
        fixture.sourceA.getInputByString().add(derived(top(SRC, "Catalog.Other"), code));
        fixture.cloneA.getInputByString().add(derived(top(DST, "Catalog.Other"), code));
        fixture.retarget();
        assertEquals(member(DST, "Catalog.Other", code),
            ((InternalEObject)fixture.cloneA.getInputByString().get(0)).eProxyURI());
    }

    /** The types EDT produces for the objects of a set: built with each object, never copied. */
    private static final class Produced
    {
        final Fixture fixture = new Fixture();
        final Type sourceRefA = refType(fixture.sourceA);
        final Type sourceRefB = refType(fixture.sourceB);
        final Type cloneRefA = refType(fixture.cloneA);
        final Type cloneRefB = refType(fixture.cloneB);
        final CatalogTabularSection sourceRows = rows(fixture.sourceB, "set_Rows");
        final CatalogTabularSection cloneRows = rows(fixture.cloneB, "tests_Rows");
        final List<TypeItem> sourceTypes = fixture.sourceA.getAttributes().get(0).getType().getTypes();
        final List<TypeItem> cloneTypes = fixture.cloneA.getAttributes().get(0).getType().getTypes();

        Produced()
        {
            sourceTypes.clear();
            cloneTypes.clear();
        }

        /** A reference of the source and what the native copy leaves for it in the clone. */
        void link(TypeItem source, TypeItem left)
        {
            sourceTypes.add(source);
            cloneTypes.add(left);
        }
    }

    private static final String ROW_PATH = "/producedTypes/rowType/type";

    /** b66: A's attribute is of the type CatalogRef.B, and another one is of A's own reference type. */
    @Test
    public void aProducedTypeOfAnotherMemberAndOfTheObjectItselfIsTheTypeOfTheClone()
    {
        Produced set = new Produced();
        set.link(set.sourceRefB, type(member(DST, "Catalog.set_B", TYPE_PATH)));
        set.link(set.sourceRefA, type(member(DST, "Catalog.set_A", TYPE_PATH)));
        set.fixture.retarget();
        set.fixture.validate();
        assertSame(set.cloneRefB, set.cloneTypes.get(0));
        assertSame(set.cloneRefA, set.cloneTypes.get(1));
        assertEquals("A second run finds nothing left to move", 0, set.fixture.retarget());
    }

    /** The same through addresses: the source value is a proxy and the clone's type has no readable address yet. */
    @Test
    public void anAddressOfAProducedTypeIsFollowedFromTheCloneItself()
    {
        Produced set = new Produced();
        set.link(type(member(SRC, "Catalog.set_B", TYPE_PATH)), type(member(DST, "Catalog.set_B", TYPE_PATH)));
        set.fixture.known.put(member(SRC, "Catalog.set_B", TYPE_PATH).toString(), set.sourceRefB);
        set.fixture.known.remove(member(DST, "Catalog.tests_B", TYPE_PATH).toString());
        set.fixture.retarget();
        set.fixture.validate();
        assertSame(set.cloneRefB, set.cloneTypes.get(0));
    }

    @Test
    public void anotherTypeItemOfTheProducedTypesIsMatchedBySamePath()
    {
        Produced set = new Produced();
        Type sourceObject = objectType(set.fixture.sourceB);
        Type cloneObject = objectType(set.fixture.cloneB);
        set.link(sourceObject, type(member(DST, "Catalog.set_B", "/producedTypes/objectType/type")));
        set.fixture.retarget();
        set.fixture.validate();
        assertSame(cloneObject, set.cloneTypes.get(0));
        assertNotSame(set.cloneRefB, set.cloneTypes.get(0));
    }

    /** The path runs through a member whose name the prefix swap changed. */
    @Test
    public void aTypeProducedByARenamedMemberOfAMemberIsMatched()
    {
        Produced set = new Produced();
        Type sourceRow = set.sourceRows.getProducedTypes().getRowType().getType();
        set.link(sourceRow, type(member(DST, "Catalog.set_B", "/tabularSections:set_Rows" + ROW_PATH)));
        set.fixture.retarget();
        set.fixture.validate();
        assertSame(set.cloneRows.getProducedTypes().getRowType().getType(), set.cloneTypes.get(0));
    }

    @Test
    public void theAddressUnderARenamedMemberCarriesItsNewName()
    {
        Produced set = new Produced();
        String sourcePath = "/tabularSections:set_Rows" + ROW_PATH;
        URI expected = member(DST, "Catalog.tests_B", "/tabularSections:tests_Rows" + ROW_PATH);
        // Only an existing source member may get a not-yet-materialized clone address.
        set.link(type(member(SRC, "Catalog.set_B", sourcePath)), type(member(DST, "Catalog.set_B", sourcePath)));
        set.fixture.known.put(member(SRC, "Catalog.set_B", sourcePath).toString(),
            set.sourceRows.getProducedTypes().getRowType().getType());
        // The clone has not produced the types of its tabular section yet.
        set.cloneRows.setProducedTypes(null);
        set.fixture.retarget();
        set.fixture.validate();
        assertEquals(expected, ((InternalEObject)set.cloneTypes.get(0)).eProxyURI());
    }

    @Test
    public void anItemOfAnAddressThatIsNotANameIsKept()
    {
        Produced set = new Produced();
        String path = "/fields:set_Kind:Code";
        sourceField(set.fixture, "Catalog.set_B", path);
        set.fixture.sourceA.getInputByString().add(derived(top(SRC, "Catalog.set_B"), path));
        set.fixture.cloneA.getInputByString().add(derived(top(DST, "Catalog.set_B"), path));
        set.fixture.retarget();
        assertEquals(member(DST, "Catalog.tests_B", path),
            ((InternalEObject)set.fixture.cloneA.getInputByString().get(0)).eProxyURI());
    }

    @Test
    public void aProducedTypeOfAnObjectOutsideTheSetIsNotTouched()
    {
        Produced set = new Produced();
        Catalog other = catalog("set_Other", "Value");
        Type live = refType(other);
        TypeItem address = type(member(DST, "Catalog.set_Other", TYPE_PATH));
        set.link(type(member(SRC, "Catalog.set_Other", TYPE_PATH)), address);
        set.link(live, live);
        set.fixture.retarget();
        assertSame(address, set.cloneTypes.get(0));
        assertEquals(member(DST, "Catalog.set_Other", TYPE_PATH), ((InternalEObject)address).eProxyURI());
        assertSame(live, set.cloneTypes.get(1));
    }

    @Test
    public void customAttributeFieldIdsFollowTheRenameInInputByStringAndDataLocks()
    {
        Fixture fixture = new Fixture();
        String oldPath = "/fields:Attribute:set_Link";
        String newPath = "/fields:Attribute:tests_Link";
        sourceField(fixture, "Catalog.set_B", oldPath);
        fixture.sourceA.getInputByString().add(derived(top(SRC, "Catalog.set_B"), oldPath));
        fixture.sourceA.getDataLockFields().add(derived(top(SRC, "Catalog.set_B"), oldPath));
        fixture.cloneA.getInputByString().add(derived(top(DST, "Catalog.tests_B"), oldPath));
        fixture.cloneA.getDataLockFields().add(derived(top(DST, "Catalog.tests_B"), oldPath));
        fixture.retarget();
        fixture.validate();
        assertEquals(member(DST, "Catalog.tests_B", newPath), EcoreUtil.getURI(fixture.cloneA.getInputByString().get(0)));
        assertEquals(member(DST, "Catalog.tests_B", newPath), EcoreUtil.getURI(fixture.cloneA.getDataLockFields().get(0)));
        fixture.cloneA.getDataLockFields().set(0, derived(top(DST, "Catalog.tests_B"), oldPath));
        assertThrows("An old-name field address in the DESTINATION is stale too", IllegalStateException.class,
            fixture::validate);
    }

    @Test
    public void nestedTabularSectionFieldIdsAreRebuiltAtEveryLevel()
    {
        Fixture fixture = new Fixture();
        String path = "/tabularSections:set_Rows/fields:Attribute:set_Amount";
        sourceField(fixture, "Catalog.set_B", path);
        fixture.sourceA.getDataLockFields().add(derived(top(SRC, "Catalog.set_B"), path));
        fixture.cloneA.getDataLockFields().add(derived(top(DST, "Catalog.set_B"), path));
        fixture.retarget();
        fixture.validate();
        assertEquals(member(DST, "Catalog.tests_B",
            "/tabularSections:tests_Rows/fields:Attribute:tests_Amount"),
            EcoreUtil.getURI(fixture.cloneA.getDataLockFields().get(0)));
    }

    @Test
    public void registerDimensionResourceAndAttributeFieldIdsFollowTheirOwnNames()
    {
        var source = MdClassFactory.eINSTANCE.createInformationRegister();
        source.setName("set_Register");
        var copy = MdClassFactory.eINSTANCE.createInformationRegister();
        copy.setName("tests_Register");
        Catalog holder = catalog("set_Holder", "set_Link");
        Catalog clonedHolder = catalog("tests_Holder", "tests_Link");
        List<Member> members = List.of(new Member(source, copy), new Member(holder, clonedHolder));
        Map<String, EObject> known = new HashMap<>();
        for (String kind : List.of("Dimension", "Resource", "Attribute"))
        {
            String path = "/fields:" + kind + ":set_Value";
            var field = McoreFactory.eINSTANCE.createField();
            field.setName("set_Value");
            field.setFieldIdPrefix(kind);
            source.getFields().add(field);
            known.put(member(SRC, "InformationRegister.set_Register", path).toString(), field);
            holder.getDataLockFields().add(derived(top(SRC, "InformationRegister.set_Register"), path));
            clonedHolder.getDataLockFields().add(derived(top(DST, "InformationRegister.set_Register"), path));
        }
        MetadataSetReferences.retarget(members, SRC, DST, RENAME, uri -> known.get(uri.toString()));
        MetadataSetReferences.validateSet(members, SRC, DST, RENAME, uri -> known.get(uri.toString()));
        for (int i = 0; i < 3; i++)
        {
            String kind = List.of("Dimension", "Resource", "Attribute").get(i);
            assertEquals(member(DST, "InformationRegister.tests_Register", "/fields:" + kind + ":tests_Value"),
                EcoreUtil.getURI(clonedHolder.getDataLockFields().get(i)));
        }
    }

    @Test
    public void materializedFieldIdentityMatchesTheRetargetedAddress()
    {
        Fixture fixture = new Fixture();
        var sourceField = McoreFactory.eINSTANCE.createField();
        sourceField.setName("set_Link");
        sourceField.setFieldIdPrefix("Attribute");
        fixture.sourceB.getFields().add(sourceField);
        String path = "/fields:Attribute:set_Link";
        fixture.known.put(member(SRC, "Catalog.set_B", path).toString(), sourceField);
        fixture.sourceA.getInputByString().add(derived(top(SRC, "Catalog.set_B"), path));
        fixture.cloneA.getInputByString().add(derived(top(DST, "Catalog.set_B"), path));
        fixture.retarget();
        fixture.validate();
        URI rewritten = EcoreUtil.getURI(fixture.cloneA.getInputByString().get(0));
        assertEquals(member(DST, "Catalog.tests_B", "/fields:Attribute:tests_Link"), rewritten);
        // Stand in for EDT materializing the clone's derived fields after the write transaction.
        var cloneField = McoreFactory.eINSTANCE.createField();
        cloneField.setName(fixture.cloneB.getAttributes().get(0).getName());
        cloneField.setFieldIdPrefix(sourceField.getFieldIdPrefix());
        fixture.cloneB.getFields().add(cloneField);
        URI materialized = member(DST, "Catalog." + fixture.cloneB.getName(), "/fields:" + cloneField.getFieldId());
        assertEquals(materialized, rewritten);
        fixture.known.put(materialized.toString(), cloneField);
        fixture.cloneA.getInputByString().set(0, derived(top(DST, "Catalog.set_B"), path));
        fixture.retarget();
        fixture.validate();
        assertSame(cloneField, fixture.cloneA.getInputByString().get(0));
    }

    @Test
    public void renamedMemberReferencedFromAFormUsesTheClonesActualIdentity()
    {
        var source = MdClassFactory.eINSTANCE.createCommonForm();
        source.setName("set_Form");
        var copy = MdClassFactory.eINSTANCE.createCommonForm();
        copy.setName("tests_Form");
        var form = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        var clonedForm = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        source.setForm(form);
        copy.setForm(clonedForm);
        for (var owner : List.of(form, clonedForm))
        {
            var attr = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createFormAttribute();
            attr.setName(owner == form ? "set_Object" : "tests_Object");
            attr.setValueType(McoreFactory.eINSTANCE.createTypeDescription());
            String ns = owner == form ? SRC : DST;
            attr.getValueType().getTypes().add(type(member(ns, "Catalog.set_Data",
                "/tabularSections:set_Rows" + ROW_PATH)));
            owner.getAttributes().add(attr);
        }
        Catalog data = catalog("set_Data", "set_Value");
        Catalog clonedData = catalog("tests_Data", "tests_Value");
        var sourceRows = rows(data, "set_Rows");
        var clonedRows = rows(clonedData, "tests_Rows");
        clonedRows.setProducedTypes(null);
        List<Member> members = List.of(new Member(source, copy), new Member(data, clonedData));
        MetadataSetReferences.retarget(members, SRC, DST, RENAME, uri -> uri.equals(member(SRC, "Catalog.set_Data",
            "/tabularSections:set_Rows" + ROW_PATH)) ? sourceRows.getProducedTypes().getRowType().getType() : null);
        MetadataSetReferences.validateSet(members, SRC, DST, RENAME, uri -> uri.equals(member(SRC, "Catalog.set_Data",
            "/tabularSections:set_Rows" + ROW_PATH)) ? sourceRows.getProducedTypes().getRowType().getType() : null);
        assertEquals(member(DST, "Catalog.tests_Data", "/tabularSections:tests_Rows" + ROW_PATH),
            EcoreUtil.getURI(clonedForm.getAttributes().get(0).getValueType().getTypes().get(0)));
        assertEquals("tests_Rows", clonedRows.getName());
    }

    @Test
    public void tablePathCollectionIdsAndTheirStringSegmentsFollowTheClone()
    {
        var source = MdClassFactory.eINSTANCE.createCommonForm();
        source.setName("set_Form");
        var copy = MdClassFactory.eINSTANCE.createCommonForm();
        copy.setName("tests_Form");
        var form = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        var clonedForm = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        source.setForm(form);
        copy.setForm(clonedForm);
        for (var owner : List.of(form, clonedForm))
        {
            boolean original = owner == form;
            var factory = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE;
            var attr = factory.createFormAttribute();
            attr.setName("Data");
            var additional = factory.createFormAttributeAdditionalColumns();
            var tablePath = factory.createDataPath();
            tablePath.getSegments().addAll(List.of("Object", original ? "set_Rows" : "tests_Rows"));
            additional.setTablePath(tablePath);
            var column = factory.createFormAttributeColumn();
            column.setName(original ? "set_Column" : "tests_Column");
            additional.getColumns().add(column);
            attr.getAdditionalColumns().add(additional);
            owner.getAttributes().add(attr);
        }
        List<Member> members = List.of(new Member(source, copy));
        Function<URI, EObject> resolve = uri -> uri.equals(top(SRC, "CommonForm.set_Form.Form")) ? form : null;
        MetadataSetReferences.retarget(members, SRC, DST, RENAME, resolve);
        MetadataSetReferences.validateSet(members, SRC, DST, RENAME, resolve);
        var additional = clonedForm.getAttributes().get(0).getAdditionalColumns().get(0);
        var original = form.getAttributes().get(0).getAdditionalColumns().get(0);
        String identity = MetadataCloneIdentity.renamed(
            com._1c.g5.v8.dt.form.model.FormPackage.Literals.FORM_ATTRIBUTE_ADDITIONAL_COLUMNS__TABLE_PATH,
            original.getTablePath().toString(), RENAME);
        assertEquals(additional.getTablePath().toString(), identity);
        assertEquals("tests_Column", additional.getColumns().get(0).getName());
        additional.getTablePath().getSegments().set(1, "set_Rows");
        assertThrows(IllegalStateException.class,
            () -> MetadataSetReferences.validateSet(members, SRC, DST, RENAME, resolve));
    }

    @Test
    public void edtsFindByNameInSubtreeAddressesFollowTheMemberName()
    {
        var factory = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE;
        var source = MdClassFactory.eINSTANCE.createCommonForm();
        source.setName("set_Form");
        var copy = MdClassFactory.eINSTANCE.createCommonForm();
        copy.setName("tests_Form");
        var form = factory.createForm();
        var clonedForm = factory.createForm();
        source.setForm(form);
        copy.setForm(clonedForm);
        for (var owner : List.of(form, clonedForm))
        {
            var command = factory.createFormCommand();
            command.setName(owner == form ? "set_Run" : "tests_Run");
            owner.getFormCommands().add(command);
            var button = factory.createButton();
            button.setName("RunButton");
            button.setCommandName(proxy(com._1c.g5.v8.dt.form.model.FormPackage.Literals.FORM_COMMAND,
                member(owner == form ? SRC : DST, "CommonForm.set_Form.Form", "/@findByNameInSubtree:set_Run")));
            owner.getItems().add(button);
        }
        List<Member> members = List.of(new Member(source, copy));
        Function<URI, EObject> resolve = uri -> uri.equals(member(SRC, "CommonForm.set_Form.Form",
            "/@findByNameInSubtree:set_Run")) ? form.getFormCommands().get(0) : null;
        MetadataSetReferences.retarget(members, SRC, DST, RENAME, resolve);
        MetadataSetReferences.validateSet(members, SRC, DST, RENAME, resolve);
        var button = (com._1c.g5.v8.dt.form.model.Button)clonedForm.getItems().get(0);
        assertSame(clonedForm.getFormCommands().get(0), button.getCommandName());
        assertEquals("tests_Run", ((com._1c.g5.v8.dt.form.model.FormCommand)button.getCommandName()).getName());
    }

    @Test
    public void unknownAddressFeaturesAreRefusedInsteadOfKeepingUnclassifiedOldNames()
    {
        Fixture fixture = new Fixture();
        String path = "/unclassified:set_Field";
        fixture.sourceA.getInputByString().add(derived(top(SRC, "Catalog.set_B"), path));
        fixture.cloneA.getInputByString().add(derived(top(DST, "Catalog.set_B"), path));
        assertThrows(IllegalStateException.class, fixture::retarget);
        assertThrows(IllegalStateException.class, fixture::validate);
    }

    /** A successful derived fallback must resolve a real source field, not infer one from path syntax. */
    private static void sourceField(Fixture fixture, String top, String path)
    {
        Catalog source = top.endsWith("set_A") ? fixture.sourceA : fixture.sourceB;
        Catalog copy = source == fixture.sourceA ? fixture.cloneA : fixture.cloneB;
        com._1c.g5.v8.dt.mcore.FieldSource owner = source;
        if (path.startsWith("/tabularSections:"))
        {
            String section = path.substring("/tabularSections:".length(), path.indexOf('/', 1));
            owner = rows(source, section);
            rows(copy, RENAME.name(section));
        }
        String id = path.substring(path.lastIndexOf("/fields:") + "/fields:".length());
        var field = McoreFactory.eINSTANCE.createField();
        field.setName(id.substring(id.indexOf(':') + 1));
        field.setFieldIdPrefix(id.substring(0, id.indexOf(':')));
        owner.getFields().add(field);
        fixture.known.put(member(SRC, top, path).toString(), field);
    }

    @Test
    public void anUnresolvedPersistedMemberIsRefusedEvenIfADestinationExists()
    {
        Fixture fixture = new Fixture();
        // A type reference under a nonexistent persisted member must not acquire a clone proxy.
        String dangling = "/tabularSections:set_Gone" + ROW_PATH;
        fixture.sourceA.getAttributes().get(0).getType().getTypes().add(type(member(SRC, "Catalog.set_B", dangling)));
        fixture.cloneA.getAttributes().get(0).getType().getTypes().add(type(member(DST, "Catalog.tests_B", dangling)));
        fixture.known.put(member(DST, "Catalog.tests_B", dangling).toString(), McoreFactory.eINSTANCE.createType());
        for (Runnable operation : List.<Runnable>of(fixture::retarget, fixture::validate))
        {
            var error = assertThrows(IllegalStateException.class, operation::run);
            assertTrue(error.getMessage(), error.getMessage().contains("Catalog.set_B#"));
            assertTrue(error.getMessage(), error.getMessage().contains("set_Gone"));
        }
    }

    @Test
    public void aMissingPersistedAttributeCannotBecomeAProxyInFunctionalOptionContent()
    {
        Fixture fixture = new Fixture();
        var source = MdClassFactory.eINSTANCE.createFunctionalOption();
        source.setName("set_Option");
        var copy = MdClassFactory.eINSTANCE.createFunctionalOption();
        copy.setName("tests_Option");
        URI sourceAddress = member(SRC, "Catalog.set_B", "/attributes:set_Gone");
        URI destinationAddress = member(DST, "Catalog.tests_B", "/attributes:tests_Gone");
        source.getContent().add(proxy(MdClassPackage.Literals.CATALOG_ATTRIBUTE, sourceAddress));
        copy.getContent().add(proxy(MdClassPackage.Literals.CATALOG_ATTRIBUTE, destinationAddress));
        List<Member> members = new ArrayList<>(fixture.members());
        members.add(new Member(source, copy));
        fixture.known.put(destinationAddress.toString(), MdClassFactory.eINSTANCE.createCatalogAttribute());
        for (Runnable operation : List.<Runnable>of(
            () -> MetadataSetReferences.retarget(members, SRC, DST, RENAME, fixture.resolve()),
            () -> MetadataSetReferences.validateSet(members, SRC, DST, RENAME, fixture.resolve())))
        {
            var error = assertThrows(IllegalStateException.class, operation::run);
            assertTrue(error.getMessage(), error.getMessage().contains("Catalog.set_B#/attributes:set_Gone"));
            assertTrue(error.getMessage(), error.getMessage().contains("content"));
        }
    }

    @Test
    public void aResolverReturningAnUnresolvedProxyIsRefused()
    {
        Fixture fixture = new Fixture();
        URI uri = member(SRC, "Catalog.set_B", TYPE_PATH);
        fixture.known.put(uri.toString(), type(uri));
        assertThrows(IllegalStateException.class, fixture::retarget);
        assertThrows(IllegalStateException.class, fixture::validate);
    }

    @Test
    public void sourceResolutionExceptionsKeepTheSourceAddress()
    {
        Fixture fixture = new Fixture();
        URI broken = member(SRC, "Catalog.set_B", TYPE_PATH);
        var cause = new IllegalStateException("source address unavailable");
        var error = assertThrows(IllegalStateException.class, () -> MetadataSetReferences.retarget(fixture.members(),
            SRC, DST, RENAME, uri -> {
                if (uri.equals(broken)) throw cause;
                return fixture.known.get(uri.toString());
            }));
        assertSame(cause, error.getCause());
        assertTrue(error.getMessage(), error.getMessage().contains("Catalog.set_B#" + TYPE_PATH));
    }

    @Test
    public void aResolvedPersistedMemberWithoutItsCloneCannotGetAnInventedProxy()
    {
        Fixture fixture = new Fixture();
        URI uri = member(SRC, "Catalog.set_B", "/attributes:set_Gone/type");
        var unattached = McoreFactory.eINSTANCE.createType();
        fixture.known.put(uri.toString(), unattached);
        fixture.sourceA.getAttributes().get(0).getType().getTypes().add(type(uri));
        fixture.cloneA.getAttributes().get(0).getType().getTypes().add(type(uri));
        assertThrows(IllegalStateException.class, fixture::retarget);
    }

    private static Type refType(Catalog owner)
    {
        if (owner.getProducedTypes() == null)
        {
            owner.setProducedTypes(MdTypeFactory.eINSTANCE.createCatalogTypes());
        }
        MdRefType holder = MdTypeFactory.eINSTANCE.createMdRefType();
        holder.setType(McoreFactory.eINSTANCE.createType());
        owner.getProducedTypes().setRefType(holder);
        return holder.getType();
    }

    private static Type objectType(Catalog owner)
    {
        MdObjectType holder = MdTypeFactory.eINSTANCE.createMdObjectType();
        holder.setType(McoreFactory.eINSTANCE.createType());
        owner.getProducedTypes().setObjectType(holder);
        return holder.getType();
    }

    private static CatalogTabularSection rows(Catalog owner, String name)
    {
        CatalogTabularSection section = MdClassFactory.eINSTANCE.createCatalogTabularSection();
        section.setName(name);
        TabularSectionTypes types = MdTypeFactory.eINSTANCE.createTabularSectionTypes();
        MdRowType row = MdTypeFactory.eINSTANCE.createMdRowType();
        row.setType(McoreFactory.eINSTANCE.createType());
        types.setRowType(row);
        section.setProducedTypes(types);
        owner.getTabularSections().add(section);
        return section;
    }

    private static TypeItem type(URI uri)
    {
        return proxy(McorePackage.Literals.TYPE, uri);
    }

    private static com._1c.g5.v8.dt.mcore.Field derived(URI top, String path)
    {
        return proxy(McorePackage.Literals.FIELD,
            member(BmUriUtil.extractNamespace(top), BmUriUtil.extractTopObjectFqn(top), path));
    }

    private static Catalog catalog(String name, String attributeName)
    {
        Catalog result = MdClassFactory.eINSTANCE.createCatalog();
        result.setName(name);
        CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName(attributeName);
        TypeDescription type = McoreFactory.eINSTANCE.createTypeDescription();
        attribute.setType(type);
        result.getAttributes().add(attribute);
        return result;
    }

    private static URI top(String namespace, String fqn)
    {
        return BmUriUtil.createTopBmObjectUri(namespace, fqn);
    }

    private static URI member(String namespace, String fqn, String path)
    {
        String[] segments = path.split("/", -1);
        for (int i = 0; i < segments.length; i++)
        {
            int colon = segments[i].indexOf(':');
            if (colon >= 0)
            {
                segments[i] = segments[i].substring(0, colon + 1) + BmUriUtil.encodeCollectionItemId(
                    BmUriUtil.decodeCollectionItemId(segments[i].substring(colon + 1)));
            }
        }
        return BmUriUtil.createContainedBmObjectUri(namespace, fqn, String.join("/", segments));
    }

    private static Catalog proxy(URI uri)
    {
        return proxy(MdClassPackage.Literals.CATALOG, uri);
    }

    @SuppressWarnings("unchecked")
    private static <T extends EObject> T proxy(EClass type, URI uri)
    {
        EObject result = EcoreUtil.create(type);
        ((InternalEObject)result).eSetProxyURI(uri);
        return (T)result;
    }
}
