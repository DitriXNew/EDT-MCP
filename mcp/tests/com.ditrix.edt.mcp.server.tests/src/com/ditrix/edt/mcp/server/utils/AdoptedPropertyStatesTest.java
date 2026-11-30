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
import org.eclipse.emf.ecore.EStructuralFeature;
import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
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
        AdoptedPropertyStates.Plan plan = plan(root, platform(), (p, a, f) ->
        {
            throw new AssertionError("None reads no base value"); //$NON-NLS-1$
        }, "compatibilityMode", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error(), plan.error());
        assertTrue(plan.changes());
        assertEquals(List.of("compatibilityMode"), plan.changedNames()); //$NON-NLS-1$
        FakeAccess access = new FakeAccess();
        AdoptedPropertyStates.apply(root, plan, access);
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
        AdoptedPropertyStates.apply(root, plan, access);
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
        AdoptedPropertyStates.Plan plan = plan(root(MdPropertyState.CHECKED), platform().withoutPropertyTypes(),
            baseHolding(null), "compatibilityMode", "None"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(plan.error(), plan.error().contains("not available"));
    }

    @Test
    public void testAStateTheObjectAlreadyHasChangesNothing()
    {
        AdoptedPropertyStates.Plan plan = plan(root(MdPropertyState.CHECKED), platform(), baseHolding(null),
            "compatibilityMode", "Checked"); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull(plan.error());
        assertFalse(plan.changes());
        assertTrue(plan.notes().get(0), plan.notes().get(0).contains("already has the state Checked"));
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
}
