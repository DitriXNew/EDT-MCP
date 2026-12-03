/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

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
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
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
        final EObject sourceProducedType = EcoreUtil.create(McorePackage.Literals.TYPE);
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

    @Test
    public void aTargetWithoutACounterpartStopsBeforeCommit()
    {
        Fixture fixture = new Fixture();
        fixture.known.remove(member(DST, "Catalog.tests_B", TYPE_PATH).toString());
        IllegalStateException failure = assertThrows(IllegalStateException.class, fixture::retarget);
        assertTrue(failure.getMessage(), failure.getMessage().contains("Catalog.set_B"));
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
    public void aStandardTabularSectionFieldOfAnotherMemberIsMappedToItsClone()
    {
        Fixture fixture = new Fixture();
        String path = "/fields:StandardTabularSection:Owners/fields:Owner";
        fixture.sourceA.getDataLockFields().add(derived(top(SRC, "Catalog.set_B"), path));
        fixture.cloneA.getDataLockFields().add(derived(top(DST, "Catalog.set_B"), path));
        fixture.retarget();
        fixture.validate();
        assertEquals(member(DST, "Catalog.tests_B", path),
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
        return BmUriUtil.createContainedBmObjectUri(namespace, fqn, path);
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
