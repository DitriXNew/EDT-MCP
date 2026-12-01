/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EEnum;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogForm;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.BasicFeatureExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.BasicFormExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.CatalogExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.ConfigurationExtension;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionFactory;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseValue;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouterTestAccess.FakeAccess;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouterTestAccess.FakePlatform;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties.Row;
import com.ditrix.edt.mcp.server.utils.ControlledMetadataProperties.Status;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** The control state of an adopted root's properties: parsing, planning, applying and the state rows. */
public class AdoptedPropertyStatesTest
{
    private static final EStructuralFeature COMPAT = MdClassPackage.Literals.CONFIGURATION__COMPATIBILITY_MODE;
    private static final EStructuralFeature INTERFACE = MdClassPackage.Literals.CONFIGURATION__INTERFACE_COMPATIBILITY_MODE;
    private static final EStructuralFeature LANGUAGE = MdClassPackage.Literals.CONFIGURATION__DEFAULT_LANGUAGE;
    private static final EStructuralFeature SYNONYM = MdClassPackage.Literals.MD_OBJECT__SYNONYM;
    private static final EStructuralFeature SESSION_MODULE = MdClassPackage.Literals.CONFIGURATION__SESSION_MODULE;
    private static final EStructuralFeature COMMAND_INTERFACE =
        MdClassPackage.Literals.CONFIGURATION__COMMAND_INTERFACE;
    private static final EStructuralFeature FORM_CONTENT = MdClassPackage.Literals.BASIC_FORM__FORM;

    /** A base reader for the calls that must not reach the base. */
    private static final AdoptedPropertyStates.BaseReader NO_BASE = (project, adopted, features) ->
    {
        throw new AssertionError("no base value is read"); //$NON-NLS-1$
    };

    private static List<JsonObject> props(String... json)
    {
        return java.util.Arrays.stream(json).map(j -> JsonParser.parseString(j).getAsJsonObject()).toList();
    }

    /** An adopted root whose compatibility mode is the second literal, with the given extension state. */
    private static Configuration root(MdPropertyState compat)
    {
        Configuration root = MdClassFactory.eINSTANCE.createConfiguration();
        root.setObjectBelonging(ObjectBelonging.ADOPTED);
        ConfigurationExtension extension = MdClassExtensionFactory.eINSTANCE.createConfigurationExtension();
        extension.setCompatibilityMode(compat);
        root.setExtension(extension);
        root.eSet(COMPAT, literal(COMPAT, 1));
        return root;
    }

    private static Object literal(EStructuralFeature feature, int index)
    {
        return ((EEnum)feature.getEType()).getELiterals().get(index).getInstance();
    }

    private static AdoptedPropertyStates.BaseReader baseHolding(Object compat)
    {
        return (project, adopted, features) ->
        {
            Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
            base.eSet(COMPAT, compat);
            Map<String, AdoptedPropertyStates.Snap> snaps = new LinkedHashMap<>();
            for (EStructuralFeature feature : features)
            {
                snaps.put(feature.getName(), AdoptedPropertyStates.snapshot(base, feature));
            }
            return new BaseValue<>(BaseRead.Status.FOUND, null, snaps);
        };
    }

    private static FakePlatform platform()
    {
        return new FakePlatform().propertyTypes(COMPAT, MdPropertyType.CHECKABLE, MdPropertyType.NORMAL)
            .propertyTypes(INTERFACE, MdPropertyType.CHECKABLE, MdPropertyType.CHECKABLE_OR_NOTIFY,
                MdPropertyType.NORMAL);
    }

    private static AdoptedPropertyStates.Plan plan(Configuration root, FakePlatform platform,
        AdoptedPropertyStates.BaseReader reader, String property, String state)
    {
        AdoptedPropertyStates.Parsed parsed = AdoptedPropertyStates.parse(props(
            "{name:'" + property + "', state:'" + state + "'}")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(parsed.error(), parsed.error());
        return AdoptedPropertyStates.plan(null, root, "Configuration", Version.V8_3_24, parsed.requests(), //$NON-NLS-1$
            platform, reader);
    }

    // ==================== the request ====================

    @Test
    public void testParseTakesNameAndStateOnly()
    {
        assertTrue(AdoptedPropertyStates.hasStateEntries(props("{name:'a', state:'None'}"))); //$NON-NLS-1$
        assertFalse(AdoptedPropertyStates.hasStateEntries(props("{name:'a', value:'x'}"))); //$NON-NLS-1$
        AdoptedPropertyStates.Parsed ok = AdoptedPropertyStates.parse(props(
            "{name:'compatibilityMode', state:'none'}", "{name:'defaultLanguage', state:'CHECKED'}")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(ok.error());
        assertEquals(MdPropertyState.NONE, ok.requests().get(0).state());
        assertEquals(MdPropertyState.CHECKED, ok.requests().get(1).state());
    }

    @Test
    public void testParseRefusesMixedBadAndDuplicateEntries()
    {
        String mixed = AdoptedPropertyStates.parse(props("{name:'a', state:'None', value:'x'}")).error(); //$NON-NLS-1$
        assertTrue(mixed, mixed.contains("'a'") && mixed.contains("'value'")); //$NON-NLS-1$ //$NON-NLS-2$
        String unknown = AdoptedPropertyStates.parse(props("{name:'a', state:'None', valuee:'x'}")).error(); //$NON-NLS-1$
        assertTrue(unknown, unknown.contains("'a'") && unknown.contains("'valuee'") && unknown.contains("'name' and 'state'")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        String noState = AdoptedPropertyStates.parse(props("{name:'a', state:'None'}", "{name:'b', value:'x'}")).error(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(noState, noState.contains("'b'") && noState.contains("no 'state'")); //$NON-NLS-1$ //$NON-NLS-2$
        String bad = AdoptedPropertyStates.parse(props("{name:'a', state:'Controlled'}")).error(); //$NON-NLS-1$
        assertTrue(bad, bad.contains("'Controlled'") && bad.contains("None, Checked, Extended, Notify")); //$NON-NLS-1$ //$NON-NLS-2$
        String twice = AdoptedPropertyStates.parse(props("{name:'a', state:'None'}", "{name:'A', state:'Checked'}")).error(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(twice, twice.contains("twice"));
    }

    // ==================== planning ====================

    @Test
    public void testNoneNeedsNoBaseAndKeepsTheValue()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.BaseReader noBase = (p, a, f) ->
        {
            throw new AssertionError("None reads no base value"); //$NON-NLS-1$
        };
        AdoptedPropertyStates.Plan plan = plan(root, platform(), noBase, "compatibilityMode", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error(), plan.error());
        assertTrue(plan.changes());
        assertEquals(List.of("compatibilityMode"), plan.changedNames()); //$NON-NLS-1$
        FakeAccess access = new FakeAccess();
        AdoptedPropertyStates.apply(null, root, plan, access, noBase);
        assertEquals(List.of("setPropertyState compatibilityMode NONE"), access.calls); //$NON-NLS-1$
        assertEquals(MdPropertyState.NONE, AdoptedPropertyRouter.stateOf(root, COMPAT));
        assertEquals(literal(COMPAT, 1), root.eGet(COMPAT));
    }

    @Test
    public void testCheckedCopiesTheBaseValueAndSaysSo()
    {
        Configuration root = root(MdPropertyState.NONE);
        AdoptedPropertyStates.Plan plan = plan(root, platform(), baseHolding(literal(COMPAT, 0)),
            "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error(), plan.error());
        assertTrue(plan.notes().get(0), plan.notes().get(0).contains("was copied into the extension"));
        FakeAccess access = new FakeAccess();
        AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(literal(COMPAT, 0)));
        assertEquals(literal(COMPAT, 0), root.eGet(COMPAT));
        assertEquals(MdPropertyState.CHECKED, AdoptedPropertyRouter.stateOf(root, COMPAT));
        assertEquals(List.of("setPropertyState compatibilityMode CHECKED"), access.calls); //$NON-NLS-1$
    }

    @Test
    public void testCheckedOverAnEqualValueCopiesNothing()
    {
        Configuration root = root(MdPropertyState.NONE);
        AdoptedPropertyStates.Plan plan = plan(root, platform(), baseHolding(literal(COMPAT, 1)),
            "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error());
        assertFalse(plan.steps().get(0).copyValue());
        assertTrue(plan.notes().get(0), plan.notes().get(0).contains("already is the base"));
    }

    @Test
    public void testAStateEDTDoesNotOfferIsRefusedWithWhatItOffers()
    {
        AdoptedPropertyStates.Plan plan = plan(root(MdPropertyState.CHECKED), platform(), baseHolding(null),
            "compatibilityMode", "Extended"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(plan.error());
        assertTrue(plan.error(), plan.error().contains("cannot be Extended")
            && plan.error().contains("offers None, Checked"));
        assertTrue(plan.error(), plan.error().contains("Nothing was changed"));
        AdoptedPropertyStates.Plan notify = plan(root(MdPropertyState.NONE), platform(), baseHolding(null),
            "interfaceCompatibilityMode", "Notify"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(notify.error(), notify.error());
    }

    @Test
    public void testUnknownPropertyAndAPropertyWithoutAStateAreRefused()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan unknown = plan(root, platform(), baseHolding(null), "noSuchThing", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(unknown.error(), unknown.error().contains("'noSuchThing' is not a property")
            && unknown.error().contains("compatibilityMode"));
        AdoptedPropertyStates.Plan noState = plan(root, platform(), baseHolding(null), "version", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(noState.error(), noState.error().contains("has no control state"));
    }

    @Test
    public void testNoPropertyRulesIsARefusalNotAGuess()
    {
        AdoptedPropertyStates.Plan plan = plan(root(MdPropertyState.EXTENDED), platform().withoutPropertyTypes(),
            baseHolding(null), "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(plan.error(), plan.error().contains("not available"));
    }

    @Test
    public void testANoneStateTheObjectAlreadyHasChangesNothing()
    {
        AdoptedPropertyStates.Plan plan = plan(root(MdPropertyState.NONE), platform(), baseHolding(null),
            "compatibilityMode", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error());
        assertFalse(plan.changes());
        assertTrue(plan.notes().get(0), plan.notes().get(0).contains("already has the state None"));
    }

    @Test
    public void testCheckedAgainOverAMatchingValueChangesNothing()
    {
        AdoptedPropertyStates.Plan plan = plan(root(MdPropertyState.CHECKED), platform(),
            baseHolding(literal(COMPAT, 1)), "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error(), plan.error());
        assertFalse(plan.changes());
        assertTrue(plan.notes().get(0), plan.notes().get(0).contains("already has the state Checked"));
    }

    @Test
    public void testCheckedAgainRecopiesAMismatchedBaseValue()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan plan = plan(root, platform(), baseHolding(literal(COMPAT, 0)),
            "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error(), plan.error());
        assertTrue(plan.changes());
        assertTrue(plan.steps().get(0).copyValue());
        assertTrue(plan.notes().get(0), plan.notes().get(0).contains("was copied into the extension"));
        FakeAccess access = new FakeAccess();
        AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(literal(COMPAT, 0)));
        assertEquals(literal(COMPAT, 0), root.eGet(COMPAT));
        assertEquals(MdPropertyState.CHECKED, AdoptedPropertyRouter.stateOf(root, COMPAT));
        assertTrue(access.calls.isEmpty());
    }

    @Test
    public void testAReferenceIsCheckedOnlyWhenItAlreadyMatchesTheBase()
    {
        Configuration root = root(MdPropertyState.NONE);
        ((ConfigurationExtension)root.getExtension()).setDefaultLanguage(MdPropertyState.NONE);
        com._1c.g5.v8.dt.metadata.mdclass.Language english = MdClassFactory.eINSTANCE.createLanguage();
        english.setName("English"); //$NON-NLS-1$
        root.setDefaultLanguage(english);
        FakePlatform platform = platform().propertyTypes(LANGUAGE, MdPropertyType.CHECKABLE);
        AdoptedPropertyStates.BaseReader sameName = (p, a, f) -> new BaseValue<>(BaseRead.Status.FOUND, null,
            Map.of("defaultLanguage", new AdoptedPropertyStates.Snap(null, "English", true))); //$NON-NLS-1$ //$NON-NLS-2$
        AdoptedPropertyStates.BaseReader otherName = (p, a, f) -> new BaseValue<>(BaseRead.Status.FOUND, null,
            Map.of("defaultLanguage", new AdoptedPropertyStates.Snap(null, "Russian", true))); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan(root, platform, sameName, "defaultLanguage", "Checked").error()); //$NON-NLS-1$ //$NON-NLS-2$
        String refusal = plan(root, platform, otherName, "defaultLanguage", "Checked").error(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(refusal, refusal.contains("English") && refusal.contains("Russian")
            && refusal.contains("cannot be copied"));
    }

    @Test
    public void testAnObjectThatIsNotAdoptedOrHasNoBlockIsRefused()
    {
        Configuration nativeRoot = MdClassFactory.eINSTANCE.createConfiguration();
        AdoptedPropertyStates.Plan notAdopted = plan(nativeRoot, platform(), baseHolding(null), "compatibilityMode", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(notAdopted.error(), notAdopted.error().contains("not adopted"));
        Configuration noBlock = MdClassFactory.eINSTANCE.createConfiguration();
        noBlock.setObjectBelonging(ObjectBelonging.ADOPTED);
        AdoptedPropertyStates.Plan missing = plan(noBlock, platform(), baseHolding(null), "compatibilityMode", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(missing.error(), missing.error().contains("no extension block"));
    }

    @Test
    public void testAnUnreadableBaseRefusesChecked()
    {
        AdoptedPropertyStates.Plan plan = plan(root(MdPropertyState.NONE), platform(),
            (p, a, f) -> new BaseValue<>(BaseRead.Status.BASE_NOT_READY, null, null), "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(plan.error(), plan.error().contains("cannot be read") && plan.error().contains("base project"));
    }

    // ==================== the state rows ====================

    @Test
    public void testStateRowsListEveryNonNoneStateWithItsBaseValue()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        ConfigurationExtension extension = (ConfigurationExtension)root.getExtension();
        extension.setInterfaceCompatibilityMode(MdPropertyState.EXTENDED);
        extension.setDefaultRunMode(MdPropertyState.NONE);
        List<Row> rows = AdoptedPropertyStates.stateRows(null, root, baseHolding(literal(COMPAT, 0)));
        assertEquals(rows.toString(), 2, rows.size());
        Row compat = rows.stream().filter(r -> r.property().equals("compatibilityMode")).findFirst().orElseThrow(); //$NON-NLS-1$
        assertEquals(Status.MISMATCH, compat.status());
        assertTrue(compat.controlled(), compat.controlled().startsWith("Checked: "));
        Row iface = rows.stream().filter(r -> r.property().equals("interfaceCompatibilityMode")).findFirst().orElseThrow(); //$NON-NLS-1$
        assertEquals(Status.UNCHECKED, iface.status());
        assertTrue(iface.controlled(), iface.controlled().startsWith("Extended: "));
        List<Row> match = AdoptedPropertyStates.stateRows(null, root, baseHolding(literal(COMPAT, 1)));
        assertEquals(Status.MATCH, match.stream().filter(r -> r.property().equals("compatibilityMode")).findFirst() //$NON-NLS-1$
            .orElseThrow().status());
    }

    @Test
    public void testStateRowsWithAnUnreadableBaseAreUnavailableNotDropped()
    {
        List<Row> rows = AdoptedPropertyStates.stateRows(null, root(MdPropertyState.CHECKED),
            (p, a, f) -> new BaseValue<>(BaseRead.Status.BASE_NOT_READY, null, null));
        assertEquals(1, rows.size());
        assertEquals(Status.UNAVAILABLE, rows.get(0).status());
    }

    @Test
    public void testNoStatesNoRows()
    {
        assertTrue(AdoptedPropertyStates.stateRows(null, root(MdPropertyState.NONE), baseHolding(null)).isEmpty());
    }

    // ==================== #1063 review: UUID mapping, lists, None, concurrency ====================

    private static final EStructuralFeature MAPPING = MdClassPackage.Literals.MD_OBJECT__EXTENDED_CONFIGURATION_OBJECT;
    private static final EStructuralFeature PURPOSES = MdClassPackage.Literals.CONFIGURATION__USE_PURPOSES;

    /** A reader answering the way production does: through {@code baseSnapshot} of a base object. */
    private static AdoptedPropertyStates.BaseReader readingFrom(Configuration base)
    {
        return (project, adopted, features) ->
        {
            Map<String, AdoptedPropertyStates.Snap> snaps = new LinkedHashMap<>();
            for (EStructuralFeature feature : features)
            {
                snaps.put(feature.getName(), AdoptedPropertyStates.baseSnapshot(base, feature));
            }
            return new BaseValue<>(BaseRead.Status.FOUND, null, snaps);
        };
    }

    @Test
    public void testCheckedOnTheMappingCopiesTheUuidOfTheBaseObject()
    {
        java.util.UUID baseId = java.util.UUID.randomUUID();
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        base.setUuid(baseId);
        Configuration root = root(MdPropertyState.CHECKED);
        ((ConfigurationExtension)root.getExtension()).setExtendedConfigurationObject(MdPropertyState.NONE);
        FakePlatform platform = platform().propertyTypes(MAPPING, MdPropertyType.CHECKABLE, MdPropertyType.NORMAL);
        AdoptedPropertyStates.Plan plan = plan(root, platform, readingFrom(base), "extendedConfigurationObject", //$NON-NLS-1$
            "Checked"); //$NON-NLS-1$
        assertNull(plan.error(), plan.error());
        assertTrue(plan.steps().get(0).copyValue());
        assertEquals(baseId, plan.steps().get(0).baseValue());
        AdoptedPropertyStates.apply(null, root, plan, new FakeAccess(), readingFrom(base));
        assertEquals("the by-ID link is restored, not unset", baseId, root.getExtendedConfigurationObject()); //$NON-NLS-1$

        List<Row> rows = AdoptedPropertyStates.stateRows(null, root, readingFrom(base)).stream()
            .filter(r -> r.property().equals("extendedConfigurationObject")).toList(); //$NON-NLS-1$
        assertEquals(Status.MATCH, rows.get(0).status());
        assertEquals(baseId.toString(), rows.get(0).base());
        root.setExtendedConfigurationObject(null);
        assertEquals(Status.MISMATCH, AdoptedPropertyStates.stateRows(null, root, readingFrom(base)).stream()
            .filter(r -> r.property().equals("extendedConfigurationObject")).findFirst().orElseThrow().status()); //$NON-NLS-1$
    }

    @Test
    public void testAManyValuedPropertyIsComparedAsAListAndShownJoined()
    {
        Configuration root = root(MdPropertyState.NONE);
        ((ConfigurationExtension)root.getExtension()).setUsePurposes(MdPropertyState.CHECKED);
        root.getUsePurposes().add(com._1c.g5.v8.dt.metadata.common.ApplicationUsePurpose.PERSONAL_COMPUTER);
        root.getUsePurposes().add(com._1c.g5.v8.dt.metadata.common.ApplicationUsePurpose.MOBILE_DEVICE);
        Configuration same = MdClassFactory.eINSTANCE.createConfiguration();
        same.getUsePurposes().addAll(root.getUsePurposes());
        Row match = AdoptedPropertyStates.stateRows(null, root, readingFrom(same)).stream()
            .filter(r -> r.property().equals("usePurposes")).findFirst().orElseThrow(); //$NON-NLS-1$
        assertEquals(match.toString(), Status.MATCH, match.status());
        assertTrue(match.controlled(), match.controlled().contains(", ")); //$NON-NLS-1$
        assertEquals(match.controlled().substring("Checked: ".length()), match.base()); //$NON-NLS-1$
        Configuration other = MdClassFactory.eINSTANCE.createConfiguration();
        other.getUsePurposes().add(com._1c.g5.v8.dt.metadata.common.ApplicationUsePurpose.PERSONAL_COMPUTER);
        Row mismatch = AdoptedPropertyStates.stateRows(null, root, readingFrom(other)).stream()
            .filter(r -> r.property().equals("usePurposes")).findFirst().orElseThrow(); //$NON-NLS-1$
        assertEquals(Status.MISMATCH, mismatch.status());
        assertFalse(mismatch.controlled(), mismatch.controlled().endsWith(": -")); //$NON-NLS-1$
    }

    @Test
    public void testNoneIsAllowedWhateverEDTOffersAndNamesTheExtensionsCompatibilityMode()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        root.setConfigurationExtensionCompatibilityMode(
            (com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode)literal(COMPAT, 2));
        // no property types at all: Checked would be refused, None is not
        AdoptedPropertyStates.Plan plan = plan(root, new FakePlatform().withoutPropertyTypes(), baseHolding(null),
            "compatibilityMode", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error(), plan.error());
        assertTrue(plan.changes());
        String note = plan.notes().get(0);
        assertTrue(note, note.contains("configurationExtensionCompatibilityMode")
            && !note.contains("follows the base"));
        // a property EDT offers no state for at this version (a plain value) can still be set to None
        AdoptedPropertyStates.Plan plain = plan(root, platform().propertyTypes(COMPAT, MdPropertyType.NORMAL),
            NO_BASE, "compatibilityMode", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plain.error(), plain.error());
        assertTrue(plain.changes());
    }

    @Test
    public void testApplyRefusesAChangedStateAndTouchesNothing()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan plan = plan(root, platform(), baseHolding(null), "compatibilityMode", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        ((ConfigurationExtension)root.getExtension()).setCompatibilityMode(MdPropertyState.EXTENDED);
        FakeAccess access = new FakeAccess();
        try
        {
            AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(null));
            org.junit.Assert.fail("a state that changed since the plan must be refused"); //$NON-NLS-1$
        }
        catch (AdoptedPropertyStates.ConcurrentChangeException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("changed concurrently, nothing changed")); //$NON-NLS-1$
        }
        assertTrue(access.calls.isEmpty());
    }

    @Test
    public void testApplyRefusesAChangedBaseValueForACopyingStep()
    {
        Configuration root = root(MdPropertyState.NONE);
        AdoptedPropertyStates.Plan plan = plan(root, platform(), baseHolding(literal(COMPAT, 0)),
            "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        FakeAccess access = new FakeAccess();
        try
        {
            AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(literal(COMPAT, 2)));
            org.junit.Assert.fail("a base value that changed since the plan must be refused"); //$NON-NLS-1$
        }
        catch (AdoptedPropertyStates.ConcurrentChangeException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("changed concurrently")); //$NON-NLS-1$
        }
        assertTrue(access.calls.isEmpty());
        assertEquals(literal(COMPAT, 1), root.eGet(COMPAT));
        AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(literal(COMPAT, 0)));
        assertEquals(literal(COMPAT, 0), root.eGet(COMPAT));
    }

    // ==================== #1063 review round 1: many-valued Checked, base recheck ====================

    private static final EStructuralFeature DEFAULT_ROLES = MdClassPackage.Literals.CONFIGURATION__DEFAULT_ROLES;

    @Test
    public void testCheckedOnAManyValuedAttributeCopiesTheBaseList()
    {
        Configuration root = root(MdPropertyState.NONE);
        ((ConfigurationExtension)root.getExtension()).setUsePurposes(MdPropertyState.NONE);
        root.getUsePurposes().add(com._1c.g5.v8.dt.metadata.common.ApplicationUsePurpose.PERSONAL_COMPUTER);
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        base.getUsePurposes().add(com._1c.g5.v8.dt.metadata.common.ApplicationUsePurpose.PERSONAL_COMPUTER);
        base.getUsePurposes().add(com._1c.g5.v8.dt.metadata.common.ApplicationUsePurpose.MOBILE_DEVICE);
        FakePlatform platform = platform().propertyTypes(PURPOSES, MdPropertyType.CHECKABLE);
        AdoptedPropertyStates.Plan plan = plan(root, platform, readingFrom(base), "usePurposes", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error(), plan.error());
        assertTrue(plan.steps().get(0).copyValue());
        FakeAccess access = new FakeAccess();
        AdoptedPropertyStates.apply(null, root, plan, access, readingFrom(base));
        assertEquals(base.getUsePurposes(), root.getUsePurposes());
        assertEquals(List.of("setPropertyState usePurposes CHECKED"), access.calls); //$NON-NLS-1$

        // an equal list is not copied
        Configuration equal = root(MdPropertyState.NONE);
        ((ConfigurationExtension)equal.getExtension()).setUsePurposes(MdPropertyState.NONE);
        equal.getUsePurposes().addAll(base.getUsePurposes());
        AdoptedPropertyStates.Plan same = plan(equal, platform, readingFrom(base), "usePurposes", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(same.error(), same.error());
        assertFalse(same.steps().get(0).copyValue());
    }

    @Test
    public void testCheckedOnAManyValuedReferenceNeedsTheSameNamesAsTheBase()
    {
        Configuration root = root(MdPropertyState.NONE);
        root.getExtension().eSet(root.getExtension().eClass().getEStructuralFeature("defaultRoles"), //$NON-NLS-1$
            MdPropertyState.NONE);
        com._1c.g5.v8.dt.metadata.mdclass.Role role = MdClassFactory.eINSTANCE.createRole();
        role.setName("Admin"); //$NON-NLS-1$
        @SuppressWarnings("unchecked")
        List<Object> roles = (List<Object>)root.eGet(DEFAULT_ROLES);
        roles.add(role);
        FakePlatform platform = platform().propertyTypes(DEFAULT_ROLES, MdPropertyType.CHECKABLE);
        AdoptedPropertyStates.BaseReader sameNames = (p, a, f) -> new BaseValue<>(BaseRead.Status.FOUND, null,
            Map.of("defaultRoles", new AdoptedPropertyStates.Snap(List.of("Admin"), "Admin", true))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        AdoptedPropertyStates.BaseReader otherNames = (p, a, f) -> new BaseValue<>(BaseRead.Status.FOUND, null,
            Map.of("defaultRoles", new AdoptedPropertyStates.Snap(List.of("Admin", "User"), "Admin, User", true))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        AdoptedPropertyStates.Plan ok = plan(root, platform, sameNames, "defaultRoles", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(ok.error(), ok.error());
        assertFalse(ok.steps().get(0).copyValue());
        String refusal = plan(root, platform, otherNames, "defaultRoles", "Checked").error(); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(refusal);
        assertTrue(refusal, refusal.contains("cannot be copied") && refusal.contains("User"));
    }

    @Test
    public void testApplyRefusesAChangedOwnValueForACheckedStepThatCopiesNothing()
    {
        Configuration root = root(MdPropertyState.NONE);
        AdoptedPropertyStates.Plan plan = plan(root, platform(), baseHolding(literal(COMPAT, 1)),
            "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error(), plan.error());
        assertFalse(plan.steps().get(0).copyValue());
        // the extension's value changes after planning; the base and the state stay as planned
        root.eSet(COMPAT, literal(COMPAT, 2));
        FakeAccess access = new FakeAccess();
        try
        {
            AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(literal(COMPAT, 1)));
            org.junit.Assert.fail("an extension value that changed since the plan must be refused"); //$NON-NLS-1$
        }
        catch (AdoptedPropertyStates.ConcurrentChangeException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("changed concurrently, nothing changed")); //$NON-NLS-1$
        }
        assertTrue(access.calls.isEmpty());
        assertEquals(MdPropertyState.NONE, AdoptedPropertyRouter.stateOf(root, COMPAT));
        assertEquals(literal(COMPAT, 2), root.eGet(COMPAT));
    }

    @Test
    public void testApplyRefusesAChangedBaseForACheckedStepThatCopiesNothing()
    {
        Configuration root = root(MdPropertyState.NONE);
        // the extension's value (literal 1) already equals the base's at planning: nothing to copy
        AdoptedPropertyStates.Plan plan = plan(root, platform(), baseHolding(literal(COMPAT, 1)),
            "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error(), plan.error());
        assertFalse(plan.steps().get(0).copyValue());
        FakeAccess access = new FakeAccess();
        try
        {
            AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(literal(COMPAT, 2)));
            org.junit.Assert.fail("a base that changed since the plan must be refused even without a copy"); //$NON-NLS-1$
        }
        catch (AdoptedPropertyStates.ConcurrentChangeException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("changed concurrently, nothing changed")); //$NON-NLS-1$
        }
        assertTrue(access.calls.isEmpty());
        assertEquals(MdPropertyState.NONE, AdoptedPropertyRouter.stateOf(root, COMPAT));
        AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(literal(COMPAT, 1)));
        assertEquals(MdPropertyState.CHECKED, AdoptedPropertyRouter.stateOf(root, COMPAT));
    }

    @Test
    public void testApplyRechecksAnUnchangedCheckedStepWhenTheBatchWrites()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Parsed parsed = AdoptedPropertyStates.parse(props(
            "{name:'compatibilityMode', state:'Checked'}", //$NON-NLS-1$
            "{name:'interfaceCompatibilityMode', state:'Notify'}")); //$NON-NLS-1$
        assertNull(parsed.error(), parsed.error());
        AdoptedPropertyStates.Plan plan = AdoptedPropertyStates.plan(null, root, "Configuration", //$NON-NLS-1$
            Version.V8_3_24, parsed.requests(), platform(), baseHolding(literal(COMPAT, 1)));
        assertNull(plan.error(), plan.error());
        assertFalse(plan.steps().get(0).changed());
        assertTrue(plan.steps().get(1).changed());
        FakeAccess access = new FakeAccess();
        try
        {
            AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(literal(COMPAT, 2)));
            org.junit.Assert.fail("an unchanged Checked step whose base changed must refuse the whole batch"); //$NON-NLS-1$
        }
        catch (AdoptedPropertyStates.ConcurrentChangeException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("changed concurrently, nothing changed")); //$NON-NLS-1$
        }
        assertTrue(access.calls.isEmpty());
        AdoptedPropertyStates.apply(null, root, plan, access, baseHolding(literal(COMPAT, 1)));
        assertFalse(access.calls.isEmpty());
    }

    // ==================== #1063 review: the write confirms every requested step ====================

    private static AdoptedPropertyStates.Plan planBatch(Configuration root, FakePlatform platform,
        AdoptedPropertyStates.BaseReader reader, String... entries)
    {
        AdoptedPropertyStates.Parsed parsed = AdoptedPropertyStates.parse(props(entries));
        assertNull(parsed.error(), parsed.error());
        AdoptedPropertyStates.Plan plan = AdoptedPropertyStates.plan(null, root, "Configuration", //$NON-NLS-1$
            Version.V8_3_24, parsed.requests(), platform, reader);
        assertNull(plan.error(), plan.error());
        return plan;
    }

    /** Applies a plan that no longer holds: the refusal's message, after checking that nothing was set. */
    private static String refusedApply(Configuration root, AdoptedPropertyStates.Plan plan,
        AdoptedPropertyStates.BaseReader reader)
    {
        FakeAccess access = new FakeAccess();
        try
        {
            AdoptedPropertyStates.apply(null, root, plan, access, reader);
        }
        catch (AdoptedPropertyStates.ConcurrentChangeException e)
        {
            assertTrue(access.calls.toString(), access.calls.isEmpty());
            return e.getMessage();
        }
        throw new AssertionError("the plan no longer holds, so the whole call must be refused"); //$NON-NLS-1$
    }

    /** An adopted root that controls its compatibility mode and holds {@code held} for the interface one. */
    private static Configuration rootHolding(MdPropertyState held)
    {
        Configuration root = root(MdPropertyState.CHECKED);
        ((ConfigurationExtension)root.getExtension()).setInterfaceCompatibilityMode(held);
        return root;
    }

    @Test
    public void testApplyRechecksTheStateOfEveryUnchangedStepWhenTheBatchWrites()
    {
        FakePlatform platform = platform().propertyTypes(INTERFACE, MdPropertyType.CHECKABLE_OR_EXTENSIBLE,
            MdPropertyType.CHECKABLE_OR_NOTIFY);
        for (MdPropertyState held : List.of(MdPropertyState.NONE, MdPropertyState.EXTENDED, MdPropertyState.NOTIFY))
        {
            // the changing step comes first: nothing of it may be written before the whole plan is confirmed
            String[] batch = { "{name:'compatibilityMode', state:'None'}", //$NON-NLS-1$
                "{name:'interfaceCompatibilityMode', state:'" + held.getName() + "'}" }; //$NON-NLS-1$ //$NON-NLS-2$

            Configuration steady = rootHolding(held);
            AdoptedPropertyStates.Plan steadyPlan = planBatch(steady, platform, baseHolding(null), batch);
            assertTrue(steadyPlan.steps().get(0).changed());
            assertFalse(held.getName(), steadyPlan.steps().get(1).changed());
            assertTrue(steadyPlan.notes().get(1),
                steadyPlan.notes().get(1).contains("already has the state " + held.getName())); //$NON-NLS-1$
            FakeAccess access = new FakeAccess();
            AdoptedPropertyStates.apply(null, steady, steadyPlan, access, baseHolding(null));
            assertEquals(held.getName(), List.of("setPropertyState compatibilityMode NONE"), access.calls); //$NON-NLS-1$

            // the state the answer would call "already ..." changes between the plan and the write
            Configuration drifted = rootHolding(held);
            AdoptedPropertyStates.Plan plan = planBatch(drifted, platform, baseHolding(null), batch);
            ((ConfigurationExtension)drifted.getExtension()).setInterfaceCompatibilityMode(MdPropertyState.CHECKED);
            String refusal = refusedApply(drifted, plan, baseHolding(null));
            assertTrue(refusal, refusal.contains("the state of 'interfaceCompatibilityMode'") //$NON-NLS-1$
                && refusal.contains(held.getName() + " when the call was planned, Checked now") //$NON-NLS-1$
                && refusal.contains("changed concurrently, nothing changed")); //$NON-NLS-1$
            assertEquals(held.getName(), MdPropertyState.CHECKED, AdoptedPropertyRouter.stateOf(drifted, COMPAT));
        }
    }

    @Test
    public void testApplyRefusesAStateOnlyStepWhoseReportedValueChanged()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan plan = planBatch(root, platform(), baseHolding(null),
            "{name:'compatibilityMode', state:'None'}"); //$NON-NLS-1$
        assertTrue(plan.notes().get(0), plan.notes().get(0).contains("drops the stored value")); //$NON-NLS-1$
        // the value the note names is replaced after planning; the state stays as planned
        root.eSet(COMPAT, literal(COMPAT, 2));
        String refusal = refusedApply(root, plan, baseHolding(null));
        assertTrue(refusal, refusal.contains("a value reported for 'compatibilityMode'") //$NON-NLS-1$
            && refusal.contains("changed concurrently, nothing changed")); //$NON-NLS-1$
        assertEquals(MdPropertyState.CHECKED, AdoptedPropertyRouter.stateOf(root, COMPAT));
    }

    @Test
    public void testApplyRefusesACopyingCheckedStepWhoseOwnValueChanged()
    {
        Configuration root = root(MdPropertyState.NONE);
        AdoptedPropertyStates.Plan plan = planBatch(root, platform(), baseHolding(literal(COMPAT, 0)),
            "{name:'compatibilityMode', state:'Checked'}"); //$NON-NLS-1$
        assertTrue(plan.steps().get(0).copyValue());
        // the value the copy would overwrite, and the note calls "it held", is replaced after planning
        root.eSet(COMPAT, literal(COMPAT, 2));
        String refusal = refusedApply(root, plan, baseHolding(literal(COMPAT, 0)));
        assertTrue(refusal, refusal.contains("a value reported for 'compatibilityMode'") //$NON-NLS-1$
            && refusal.contains("changed concurrently, nothing changed")); //$NON-NLS-1$
        assertEquals("the concurrent value is not overwritten", literal(COMPAT, 2), root.eGet(COMPAT)); //$NON-NLS-1$
        assertEquals(MdPropertyState.NONE, AdoptedPropertyRouter.stateOf(root, COMPAT));
    }

    @Test
    public void testApplyRefusesAnUnchangedCheckedStepWhoseOwnValueChanged()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan plan = planBatch(root, platform(), baseHolding(literal(COMPAT, 1)),
            "{name:'compatibilityMode', state:'Checked'}", //$NON-NLS-1$
            "{name:'interfaceCompatibilityMode', state:'Notify'}"); //$NON-NLS-1$
        assertFalse(plan.steps().get(0).changed());
        assertTrue(plan.steps().get(1).changed());
        root.eSet(COMPAT, literal(COMPAT, 2));
        String refusal = refusedApply(root, plan, baseHolding(literal(COMPAT, 1)));
        assertTrue(refusal, refusal.contains("'compatibilityMode'") //$NON-NLS-1$
            && refusal.contains("changed concurrently, nothing changed")); //$NON-NLS-1$
        assertEquals(literal(COMPAT, 2), root.eGet(COMPAT));
    }

    @Test
    public void testApplySaysTheBaseCannotBeReadAgainInsteadOfChanged()
    {
        Configuration root = root(MdPropertyState.NONE);
        AdoptedPropertyStates.Plan plan = planBatch(root, platform(), baseHolding(literal(COMPAT, 1)),
            "{name:'compatibilityMode', state:'Checked'}"); //$NON-NLS-1$
        String notReady = refusedApply(root, plan,
            (p, a, f) -> new BaseValue<>(BaseRead.Status.BASE_NOT_READY, null, null));
        assertTrue(notReady, notReady.contains("cannot be read again") && notReady.contains("base project")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a failed read is not a changed value: " + notReady, notReady.contains("changed concurrently")); //$NON-NLS-1$ //$NON-NLS-2$
        String failed = refusedApply(root, plan,
            (p, a, f) -> new BaseValue<>(BaseRead.Status.UNAVAILABLE, "the read broke", null)); //$NON-NLS-1$
        assertTrue(failed, failed.contains("cannot be read again") && failed.contains("the read broke")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(failed, failed.contains("changed concurrently")); //$NON-NLS-1$
        assertEquals(MdPropertyState.NONE, AdoptedPropertyRouter.stateOf(root, COMPAT));
    }

    @Test
    public void testApplyRefusesAnObjectThatIsNoLongerAdoptedOrLostItsBlock()
    {
        Configuration notAdopted = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan plan = planBatch(notAdopted, platform(), baseHolding(null),
            "{name:'compatibilityMode', state:'None'}"); //$NON-NLS-1$
        notAdopted.setObjectBelonging(ObjectBelonging.NATIVE);
        String refusal = refusedApply(notAdopted, plan, baseHolding(null));
        assertTrue(refusal, refusal.contains("no longer an adopted object")); //$NON-NLS-1$
        assertEquals(MdPropertyState.CHECKED, AdoptedPropertyRouter.stateOf(notAdopted, COMPAT));

        Configuration noBlock = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan second = planBatch(noBlock, platform(), baseHolding(null),
            "{name:'compatibilityMode', state:'None'}"); //$NON-NLS-1$
        noBlock.setExtension(null);
        String lost = refusedApply(noBlock, second, baseHolding(null));
        assertTrue(lost, lost.contains("no longer an adopted object")); //$NON-NLS-1$
    }

    @Test
    public void testACheckedReferenceRowIsComparedByNameLikeThePlan()
    {
        Configuration root = root(MdPropertyState.NONE);
        ((ConfigurationExtension)root.getExtension()).setDefaultLanguage(MdPropertyState.CHECKED);
        com._1c.g5.v8.dt.metadata.mdclass.Language english = MdClassFactory.eINSTANCE.createLanguage();
        english.setName("English"); //$NON-NLS-1$
        root.setDefaultLanguage(english);
        AdoptedPropertyStates.BaseReader sameName = (p, a, f) -> new BaseValue<>(BaseRead.Status.FOUND, null,
            Map.of("defaultLanguage", new AdoptedPropertyStates.Snap(null, "English", true))); //$NON-NLS-1$ //$NON-NLS-2$
        AdoptedPropertyStates.BaseReader otherName = (p, a, f) -> new BaseValue<>(BaseRead.Status.FOUND, null,
            Map.of("defaultLanguage", new AdoptedPropertyStates.Snap(null, "Russian", true))); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Status.MATCH, AdoptedPropertyStates.stateRows(null, root, sameName).get(0).status());
        assertEquals(Status.MISMATCH, AdoptedPropertyStates.stateRows(null, root, otherName).get(0).status());
    }

    // ==================== states that are not the state of a value in the .mdo ====================

    @Test
    public void testTheSynonymOfAnExtensionRootHasNoStateToSetListOrRead()
    {
        // EDT's formatter always writes it and EDT offers no state for it: a state line that got into the
        // block must not be answered with "the writer drops the value", whatever a provider would offer.
        Configuration root = root(MdPropertyState.CHECKED);
        ConfigurationExtension block = (ConfigurationExtension)root.getExtension();
        block.setSynonym(MdPropertyState.CHECKED);
        FakePlatform platform = platform().propertyTypes(SYNONYM, MdPropertyType.EXTENSIBLE,
            MdPropertyType.CHECKABLE);
        for (String state : List.of("None", "Checked", "Extended", "Notify")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            String refusal = plan(root, platform, NO_BASE, "synonym", state).error(); //$NON-NLS-1$
            assertNotNull(state, refusal);
            assertTrue(refusal, refusal.contains("'synonym' of Configuration has no control state") //$NON-NLS-1$
                && refusal.contains("always writes its value") //$NON-NLS-1$
                && refusal.contains("{name: 'synonym', value}") //$NON-NLS-1$
                && refusal.contains("Nothing was changed")); //$NON-NLS-1$
            assertFalse(refusal, refusal.contains("drops")); //$NON-NLS-1$
        }
        assertEquals(MdPropertyState.CHECKED, block.getSynonym());
        assertFalse(AdoptedPropertyStates.stateFeatures(root).containsKey("synonym")); //$NON-NLS-1$
        String listed = plan(root, platform, NO_BASE, "version", "None").error(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(listed, listed.contains("compatibilityMode") && !listed.contains("synonym")); //$NON-NLS-1$ //$NON-NLS-2$
        List<Row> rows = AdoptedPropertyStates.stateRows(null, root, baseHolding(literal(COMPAT, 1)));
        assertEquals(List.of("compatibilityMode"), rows.stream().map(Row::property).toList()); //$NON-NLS-1$
    }

    @Test
    public void testTheSynonymOfAnyOtherAdoptedObjectKeepsItsState()
    {
        // The exemption is the root's alone: EDT's formatter does drop the synonym of an adopted catalog.
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setObjectBelonging(ObjectBelonging.ADOPTED);
        CatalogExtension block = MdClassExtensionFactory.eINSTANCE.createCatalogExtension();
        block.setSynonym(MdPropertyState.EXTENDED);
        catalog.setExtension(block);
        assertTrue(AdoptedPropertyRouter.isStateDependent(block,
            block.eClass().getEStructuralFeature("synonym"))); //$NON-NLS-1$
        Configuration root = root(MdPropertyState.CHECKED);
        assertFalse(AdoptedPropertyRouter.isStateDependent(root.getExtension(),
            root.getExtension().eClass().getEStructuralFeature("synonym"))); //$NON-NLS-1$
        assertTrue(AdoptedPropertyRouter.isStateDependent(root.getExtension(),
            root.getExtension().eClass().getEStructuralFeature("compatibilityMode"))); //$NON-NLS-1$

        AdoptedPropertyStates.Plan plan = AdoptedPropertyStates.plan(null, catalog, "Catalog.Goods", //$NON-NLS-1$
            Version.V8_3_24, AdoptedPropertyStates.parse(props("{name:'synonym', state:'None'}")).requests(), //$NON-NLS-1$
            new FakePlatform(), NO_BASE);
        assertNull(plan.error(), plan.error());
        assertTrue(plan.notes().get(0), plan.notes().get(0).contains("is now None") //$NON-NLS-1$
            && plan.notes().get(0).contains("drops the stored value")); //$NON-NLS-1$
        AdoptedPropertyStates.apply(null, catalog, plan, new FakeAccess(), NO_BASE);
        assertEquals(MdPropertyState.NONE, block.getSynonym());
        assertTrue(AdoptedPropertyRouter.wouldDrop(catalog, SYNONYM));
    }

    @Test
    public void testAStateOfContentInAFileOfItsOwnIsNotSet()
    {
        // A module or a command interface is never in the .mdo: there is no value for None to drop or for
        // Extended to keep, and the state has to agree with the files EDT manages.
        Configuration root = root(MdPropertyState.CHECKED);
        ConfigurationExtension block = (ConfigurationExtension)root.getExtension();
        block.setSessionModule(MdPropertyState.EXTENDED);
        FakePlatform platform = platform().propertyTypes(SESSION_MODULE, MdPropertyType.EXTENSIBLE)
            .propertyTypes(COMMAND_INTERFACE, MdPropertyType.EXTENSIBLE);
        String none = plan(root, platform, NO_BASE, "sessionModule", "None").error(); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(none);
        assertTrue(none, none.contains("'sessionModule' of Configuration is content the extension keeps in a " //$NON-NLS-1$
            + "file of its own") && none.contains("Nothing was changed")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(none, none.contains("drops")); //$NON-NLS-1$
        String extended = plan(root, platform, NO_BASE, "commandInterface", "Extended").error(); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull(extended);
        assertTrue(extended, extended.contains("'commandInterface' of Configuration is content")); //$NON-NLS-1$
        assertEquals(MdPropertyState.EXTENDED, block.getSessionModule());
        assertEquals(MdPropertyState.NONE, block.getCommandInterface());
        // the list a refusal offers holds the states a call can set, so no content
        String listed = plan(root, platform, NO_BASE, "version", "None").error(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(listed, listed.contains("compatibilityMode") && !listed.contains("sessionModule") //$NON-NLS-1$ //$NON-NLS-2$
            && !listed.contains("commandInterface")); //$NON-NLS-1$
    }

    @Test
    public void testTheRowsNameContentAndNeverReadIt()
    {
        Configuration root = root(MdPropertyState.NONE);
        ((ConfigurationExtension)root.getExtension()).setCommandInterface(MdPropertyState.EXTENDED);
        List<Row> rows = AdoptedPropertyStates.stateRows(null, root, baseHolding(literal(COMPAT, 1)));
        assertEquals(1, rows.size());
        assertEquals("commandInterface", rows.get(0).property()); //$NON-NLS-1$
        assertEquals("Extended: " + AdoptedPropertyStates.CONTENT_TEXT, rows.get(0).controlled()); //$NON-NLS-1$
        assertEquals(AdoptedPropertyStates.CONTENT_TEXT, rows.get(0).base());
        assertEquals(Status.UNCHECKED, rows.get(0).status());
        // reading the feature would load the form, the module, the rights it stands for
        EObject untouchable = (EObject)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[] { EObject.class }, (proxy, method, args) ->
            {
                throw new AssertionError("content is not read: " + method.getName()); //$NON-NLS-1$
            });
        assertEquals(AdoptedPropertyStates.CONTENT_TEXT,
            AdoptedPropertyStates.snapshot(untouchable, FORM_CONTENT).text());
        assertFalse(AdoptedPropertyStates.snapshot(untouchable, SESSION_MODULE).comparable());
    }

    @Test
    public void testAnAdoptedFormSetsTheStateOfItsMappingAndRefusesTheStateOfItsContent()
    {
        CatalogForm form = MdClassFactory.eINSTANCE.createCatalogForm();
        form.setName("ItemForm"); //$NON-NLS-1$
        form.setObjectBelonging(ObjectBelonging.ADOPTED);
        BasicFormExtension block = MdClassExtensionFactory.eINSTANCE.createBasicFormExtension();
        block.setExtendedConfigurationObject(MdPropertyState.CHECKED);
        block.setForm(MdPropertyState.EXTENDED);
        form.setExtension(block);
        String fqn = "Catalog.Goods.Form.ItemForm"; //$NON-NLS-1$
        FakePlatform platform = new FakePlatform().propertyTypes(FORM_CONTENT, MdPropertyType.EXTENSIBLE);

        AdoptedPropertyStates.Plan mapping = AdoptedPropertyStates.plan(null, form, fqn, Version.V8_3_24,
            AdoptedPropertyStates.parse(props("{name:'extendedConfigurationObject', state:'None'}")).requests(), //$NON-NLS-1$
            platform, NO_BASE);
        assertNull(mapping.error(), mapping.error());
        assertEquals(List.of("extendedConfigurationObject"), mapping.changedNames()); //$NON-NLS-1$
        FakeAccess access = new FakeAccess();
        AdoptedPropertyStates.apply(null, form, mapping, access, NO_BASE);
        assertEquals(List.of("setPropertyState extendedConfigurationObject NONE"), access.calls); //$NON-NLS-1$
        assertEquals(MdPropertyState.NONE, AdoptedPropertyRouter.stateOf(form, MAPPING));

        String content = AdoptedPropertyStates.plan(null, form, fqn, Version.V8_3_24,
            AdoptedPropertyStates.parse(props("{name:'form', state:'None'}")).requests(), platform, NO_BASE).error(); //$NON-NLS-1$
        assertNotNull(content);
        assertTrue(content, content.contains("'form' of " + fqn + " is content the extension keeps in a file of " //$NON-NLS-1$ //$NON-NLS-2$
            + "its own")); //$NON-NLS-1$
        assertEquals(MdPropertyState.EXTENDED, block.getForm());
    }

    // ==================== #1063 review: what fits no state is judged before None ====================

    private static final EStructuralFeature ATTRIBUTE_TYPE = MdClassPackage.Literals.BASIC_FEATURE__TYPE;

    private static final String ATTRIBUTE_FQN = "Catalog.Goods.Attribute.Weight"; //$NON-NLS-1$

    /** An adopted catalog attribute whose block holds {@code held} as the state of the whole {@code type}. */
    private static CatalogAttribute attribute(MdPropertyState held)
    {
        CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Weight"); //$NON-NLS-1$
        attribute.setObjectBelonging(ObjectBelonging.ADOPTED);
        BasicFeatureExtension block = MdClassExtensionFactory.eINSTANCE.createBasicFeatureExtension();
        block.eSet(block.eClass().getEStructuralFeature("type"), held); //$NON-NLS-1$
        attribute.setExtension(block);
        return attribute;
    }

    private static AdoptedPropertyStates.Plan planType(CatalogAttribute attribute, Version version,
        AdoptedPropertyRouter.Environment env, String state)
    {
        return AdoptedPropertyStates.plan(null, attribute, ATTRIBUTE_FQN, version,
            AdoptedPropertyStates.parse(props("{name:'type', state:'" + state + "'}")).requests(), env, NO_BASE); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A platform no call may reach. */
    private static AdoptedPropertyRouter.Environment unasked()
    {
        return (AdoptedPropertyRouter.Environment)java.lang.reflect.Proxy.newProxyInstance(
            AdoptedPropertyStatesTest.class.getClassLoader(),
            new Class<?>[] { AdoptedPropertyRouter.Environment.class }, (proxy, method, args) ->
            {
                throw new AssertionError("the platform is not asked: " + method.getName()); //$NON-NLS-1$
            });
    }

    @Test
    public void testAPropertyControlledPerTypeTakesNoStateOfItsOwnNotNoneEither()
    {
        // From 8.3.18 EDT answers MULTI_STATE for a type: control belongs to the entries of the type extension
        // and MdAdoptedPropertyAccess.setValue writes no state of the whole property. A None that returned
        // before the provider was asked set that aggregate state while the three other states were refused.
        for (MdPropertyState held : List.of(MdPropertyState.CHECKED, MdPropertyState.NONE))
        {
            for (String state : List.of("None", "Checked", "Extended", "Notify")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            {
                CatalogAttribute attribute = attribute(held);
                AdoptedPropertyStates.Plan plan = planType(attribute, Version.V8_3_24, new FakePlatform(), state);
                assertNotNull(state + " over " + held, plan.error()); //$NON-NLS-1$
                assertTrue(plan.error(), plan.error().contains("'type' has a state per type, not one state") //$NON-NLS-1$
                    && plan.error().contains("None included") && plan.error().contains("Nothing was changed")); //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(plan.steps().isEmpty());
                assertEquals(held, AdoptedPropertyRouter.stateOf(attribute, ATTRIBUTE_TYPE));
            }
        }
    }

    @Test
    public void testNoneStaysUnconditionalForATypeThatHasOneStateAtThisVersion()
    {
        // Below 8.3.18 the same property has one state of the whole property (EDT answers CHECKABLE), and where
        // EDT offers nothing for it None still removes a state the block holds.
        for (FakePlatform platform : List.of(
            new FakePlatform().propertyTypes(ATTRIBUTE_TYPE, MdPropertyType.CHECKABLE, MdPropertyType.NORMAL),
            new FakePlatform().propertyTypes(ATTRIBUTE_TYPE)))
        {
            CatalogAttribute attribute = attribute(MdPropertyState.CHECKED);
            AdoptedPropertyStates.Plan plan = planType(attribute, Version.V8_3_17, platform, "None"); //$NON-NLS-1$
            assertNull(plan.error(), plan.error());
            FakeAccess access = new FakeAccess();
            AdoptedPropertyStates.apply(null, attribute, plan, access, NO_BASE);
            assertEquals(List.of("setPropertyState type NONE"), access.calls); //$NON-NLS-1$
            assertEquals(MdPropertyState.NONE, AdoptedPropertyRouter.stateOf(attribute, ATTRIBUTE_TYPE));
        }
    }

    @Test
    public void testNoneOnATypeIsNotSetWhileTheRulesThatTellWhetherItIsPerTypeCannotBeRead()
    {
        // the property-type service is missing
        CatalogAttribute attribute = attribute(MdPropertyState.CHECKED);
        String noService = planType(attribute, Version.V8_3_24, new FakePlatform().withoutPropertyTypes(), "None") //$NON-NLS-1$
            .error();
        assertNotNull(noService);
        assertTrue(noService, noService.contains("EDT's property rules are not available") //$NON-NLS-1$
            && noService.contains("one state or a state per type, so None is not set either") //$NON-NLS-1$
            && noService.contains("Nothing was changed")); //$NON-NLS-1$
        // the runtime version is not known yet: the provider cannot even be asked
        String noVersion = planType(attribute, null, unasked(), "None").error(); //$NON-NLS-1$
        assertNotNull(noVersion);
        assertTrue(noVersion, noVersion.contains("runtime version of the extension is not known yet") //$NON-NLS-1$
            && noVersion.contains("one state or a state per type, so None is not set either")); //$NON-NLS-1$
        assertEquals(MdPropertyState.CHECKED, AdoptedPropertyRouter.stateOf(attribute, ATTRIBUTE_TYPE));
        // a property that is no type has one state at every version, so its None needs no rules at all
        Configuration root = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan plan = AdoptedPropertyStates.plan(null, root, "Configuration", null, //$NON-NLS-1$
            AdoptedPropertyStates.parse(props("{name:'compatibilityMode', state:'None'}")).requests(), unasked(), //$NON-NLS-1$
            NO_BASE);
        assertNull(plan.error(), plan.error());
        assertTrue(plan.changes());
        // and any other state of it is still refused without them, with nothing said about types
        String checked = AdoptedPropertyStates.plan(null, root, "Configuration", null, //$NON-NLS-1$
            AdoptedPropertyStates.parse(props("{name:'compatibilityMode', state:'Checked'}")).requests(), unasked(), //$NON-NLS-1$
            NO_BASE).error();
        assertNotNull(checked);
        assertTrue(checked, checked.contains("runtime version of the extension is not known yet") //$NON-NLS-1$
            && !checked.contains("per type")); //$NON-NLS-1$
    }

    @Test
    public void testEveryPropertyEDTControlsPerTypeIsTheTypeDescriptionOfItsObject()
    {
        // The native features the delegates of EDT 2026.2.2 answer MULTI_STATE for (v8.3.18 - v8.5.1; the
        // command's from v8.3.25). mayBePerType has to know each of them without the provider.
        List<EStructuralFeature> perType = List.of(MdClassPackage.Literals.BASIC_FEATURE__TYPE,
            MdClassPackage.Literals.BASIC_COMMAND__COMMAND_PARAMETER_TYPE, MdClassPackage.Literals.CONSTANT__TYPE,
            MdClassPackage.Literals.DEFINED_TYPE__TYPE, MdClassPackage.Literals.SESSION_PARAMETER__TYPE,
            MdClassPackage.Literals.CHART_OF_CHARACTERISTIC_TYPES__TYPE,
            MdClassPackage.Literals.SEQUENCE_DIMENSION__TYPE, MdClassPackage.Literals.FILTER_CRITERION__TYPE,
            MdClassPackage.Literals.FIELD__TYPE, MdClassPackage.Literals.DIMENSION__TYPE,
            MdClassPackage.Literals.RESOURCE__TYPE, MdClassPackage.Literals.FUNCTION__TYPE);
        java.util.Set<EStructuralFeature> seen = new java.util.HashSet<>();
        for (org.eclipse.emf.ecore.EClassifier classifier : MdClassPackage.eINSTANCE.getEClassifiers())
        {
            if (!(classifier instanceof org.eclipse.emf.ecore.EClass eClass) || eClass.isAbstract()
                || eClass.isInterface() || !MdClassPackage.Literals.MD_OBJECT.isSuperTypeOf(eClass))
            {
                continue;
            }
            MdObject object = (MdObject)org.eclipse.emf.ecore.util.EcoreUtil.create(eClass);
            for (EStructuralFeature feature : eClass.getEAllStructuralFeatures())
            {
                assertEquals(eClass.getName() + "." + feature.getName(), perType.contains(feature), //$NON-NLS-1$
                    AdoptedPropertyStates.mayBePerType(object, feature));
                if (perType.contains(feature))
                {
                    seen.add(feature);
                }
            }
        }
        assertEquals(new java.util.HashSet<>(perType), seen);
    }

    // ==================== #1063 review: only what needs the base depends on it ====================

    private static final BaseValue<Map<String, AdoptedPropertyStates.Snap>> LOADING =
        new BaseValue<>(BaseRead.Status.BASE_NOT_READY, null, null);

    private static Row row(List<Row> rows, String property)
    {
        return rows.stream().filter(r -> r.property().equals(property)).findFirst().orElseThrow();
    }

    @Test
    public void testRowsOfContentAreNotReadFromTheBase()
    {
        // Only content has a state: the base is not read at all, whatever it is doing.
        Configuration root = root(MdPropertyState.NONE);
        ConfigurationExtension block = (ConfigurationExtension)root.getExtension();
        block.setCommandInterface(MdPropertyState.EXTENDED);
        block.setSessionModule(MdPropertyState.EXTENDED);
        List<Row> rows = AdoptedPropertyStates.stateRows(null, root, NO_BASE);
        assertEquals(rows.toString(), 2, rows.size());
        for (Row row : rows)
        {
            assertEquals("Extended: " + AdoptedPropertyStates.CONTENT_TEXT, row.controlled()); //$NON-NLS-1$
            assertEquals(AdoptedPropertyStates.CONTENT_TEXT, row.base());
            assertEquals(Status.UNCHECKED, row.status());
        }
    }

    @Test
    public void testAnUnreadableBaseMakesOnlyTheRowsOfValuesUnavailable()
    {
        Configuration root = root(MdPropertyState.CHECKED);
        ConfigurationExtension block = (ConfigurationExtension)root.getExtension();
        block.setInterfaceCompatibilityMode(MdPropertyState.EXTENDED);
        block.setCommandInterface(MdPropertyState.EXTENDED);
        List<Row> readable = AdoptedPropertyStates.stateRows(null, root, baseHolding(literal(COMPAT, 1)));
        for (BaseValue<Map<String, AdoptedPropertyStates.Snap>> failure : List.of(LOADING,
            new BaseValue<Map<String, AdoptedPropertyStates.Snap>>(BaseRead.Status.UNAVAILABLE,
                "EDT's IModelObjectAdopter service is unavailable", null))) //$NON-NLS-1$
        {
            List<String> asked = new java.util.ArrayList<>();
            List<Row> rows = AdoptedPropertyStates.stateRows(null, root, (p, a, features) ->
            {
                features.forEach(feature -> asked.add(feature.getName()));
                return failure;
            });
            assertEquals(rows.toString(), 3, rows.size());
            // the base is asked for the values alone
            assertEquals(List.of("compatibilityMode", "interfaceCompatibilityMode"), //$NON-NLS-1$ //$NON-NLS-2$
                asked.stream().sorted().toList());
            // the row of content is the row a readable base gives: the marker, not the read error
            Row content = row(rows, "commandInterface"); //$NON-NLS-1$
            assertEquals(row(readable, "commandInterface"), content); //$NON-NLS-1$
            assertEquals(Status.UNCHECKED, content.status());
            assertEquals(AdoptedPropertyStates.CONTENT_TEXT, content.base());
            // a row of a value shows the base's value, Checked or not, so it says why it cannot
            for (String value : List.of("compatibilityMode", "interfaceCompatibilityMode")) //$NON-NLS-1$ //$NON-NLS-2$
            {
                assertEquals(value, Status.UNAVAILABLE, row(rows, value).status());
                assertEquals(failure.statusText(), row(rows, value).base());
            }
            assertTrue(row(rows, "compatibilityMode").controlled().startsWith("Checked: ")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        // the order is the model's, whichever rows needed the base
        assertEquals(readable.stream().map(Row::property).toList(),
            AdoptedPropertyStates.stateRows(null, root, (p, a, f) -> LOADING).stream().map(Row::property).toList());
    }

    @Test
    public void testOnlyCheckedReadsTheBaseWhenStatesAreSet()
    {
        // None and Notify are decided from the extension alone, in the plan and again in the write.
        Configuration root = root(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan plan = planBatch(root, platform(), NO_BASE,
            "{name:'compatibilityMode', state:'None'}", "{name:'interfaceCompatibilityMode', state:'Notify'}"); //$NON-NLS-1$ //$NON-NLS-2$
        FakeAccess access = new FakeAccess();
        AdoptedPropertyStates.apply(null, root, plan, access, NO_BASE);
        assertEquals(List.of("setPropertyState compatibilityMode NONE", //$NON-NLS-1$
            "setPropertyState interfaceCompatibilityMode NOTIFY"), access.calls); //$NON-NLS-1$
    }

    @Test
    public void testACallRefusedForAnUnreadableBaseNamesItsEntriesThatNeedNoBase()
    {
        // One call is one write: a Checked entry whose base cannot be read refuses the entries beside it too,
        // and the refusal says which of them can be sent alone.
        Configuration root = root(MdPropertyState.NONE);
        ((ConfigurationExtension)root.getExtension()).setInterfaceCompatibilityMode(MdPropertyState.CHECKED);
        AdoptedPropertyStates.Plan mixed = AdoptedPropertyStates.plan(null, root, "Configuration", //$NON-NLS-1$
            Version.V8_3_24, AdoptedPropertyStates.parse(props("{name:'compatibilityMode', state:'Checked'}", //$NON-NLS-1$
                "{name:'interfaceCompatibilityMode', state:'None'}")).requests(), platform(), (p, a, f) -> LOADING); //$NON-NLS-1$
        assertNotNull(mixed.error());
        assertTrue(mixed.error(), mixed.error().contains("cannot be read: base project") //$NON-NLS-1$
            && mixed.error().contains("applied as a whole") //$NON-NLS-1$
            && mixed.error().contains("(interfaceCompatibilityMode: None)") //$NON-NLS-1$
            && mixed.error().contains("call of their own") && mixed.error().endsWith("Nothing was changed.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(mixed.steps().isEmpty());
        // a call of Checked entries alone has nothing to send separately
        String alone = plan(root, platform(), (p, a, f) -> LOADING, "compatibilityMode", "Checked").error(); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(alone, alone.contains("cannot be read: base project") && !alone.contains("applied as a whole")); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
