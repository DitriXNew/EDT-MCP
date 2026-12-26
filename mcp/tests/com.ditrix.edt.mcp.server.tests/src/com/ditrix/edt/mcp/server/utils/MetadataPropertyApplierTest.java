// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.Test;
import com._1c.g5.v8.dt.metadata.mdclass.CommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Exact integer properties reject fractional values before preparing a mutation. */
public class MetadataPropertyApplierTest
{
    @Test
    public void exchangePlanNodeUsesUuidFactoryBeforeSettingTheFeature()
    {
        var plan = MdClassFactory.eINSTANCE.createExchangePlan();
        var feature = MetadataPropertyIntrospector.findFeature(plan, "thisNode");
        assertEquals(MetadataPropertyIntrospector.ValueKind.UUID, feature.valueKind);
        String value = "2BC60566-BC4B-4562-93C5-42512DD76D2F";
        var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
        assertNull(prepare(plan, "thisNode", value, changes));
        assertEquals(UUID.fromString(value), changes.get(0).value());
        changes.get(0).applyTo(plan, null);
        assertEquals(UUID.fromString(value), plan.getThisNode());
        assertEquals(value.toLowerCase(java.util.Locale.ROOT), MetadataPropertyIntrospector.introspect(plan).stream()
            .filter(info -> info.name.equals("thisNode")).findFirst().orElseThrow().currentValue);
        for (String invalid : new String[] { "bad-uuid", "1-1-1-1-1", "", null })
        {
            changes.clear();
            String error = prepare(plan, "thisNode", invalid, changes);
            assertTrue(error, error.contains("Invalid UUID '" + invalid + "' for 'thisNode'"));
            assertTrue(error, error.contains("random UUID"));
            assertTrue(changes.isEmpty());
        }
    }

    @Test
    public void metadataIdentityAndOriginLinkAreReadOnly()
    {
        var plan = MdClassFactory.eINSTANCE.createExchangePlan();
        var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
        for (String name : List.of("uuid", "extendedConfigurationObject"))
        {
            assertNull(MetadataPropertyIntrospector.findFeature(plan, name));
            assertFalse(MetadataPropertyIntrospector.introspect(plan).stream().anyMatch(info -> info.name.equals(name)));
            String error = prepare(plan, name, UUID.randomUUID().toString(), changes);
            assertTrue(error, error.contains("'" + name + "' is a read-only identifier"));
            assertTrue(error, error.contains("Remove it from properties"));
            assertTrue(changes.isEmpty());
        }
        String predefined = PredefinedProperties.parseProperties(List.of(property("id", UUID.randomUUID().toString())),
            true, new PredefinedWriter.ItemProps());
        assertTrue(predefined, predefined.contains("'id' is a read-only predefined item identifier"));
    }

    @Test
    public void fromBaseIsRejectedOnANativeType()
    {
        var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
        String error = prepare(MdClassFactory.eINSTANCE.createCatalogAttribute(), "type", "fromBase", changes);
        assertTrue(error, error.contains("'fromBase' requires an adopted metadata"));
        assertTrue(error, error.contains("structured type value"));
        assertTrue(changes.isEmpty());
    }

    static String prepare(org.eclipse.emf.ecore.EObject target, String name, String value,
        List<MetadataPropertyApplier.PreparedChange> changes)
    {
        return MetadataPropertyApplier.prepare(new MetadataPropertyApplier.PrepareContext(null, null, null, null, null),
            target, null, property(name, value), changes, new MdNameNormalizer.Report(false), true);
    }

    private static JsonObject property(String name, String value)
    {
        JsonObject prop = new JsonObject();
        prop.addProperty("name", name);
        prop.addProperty("value", value);
        return prop;
    }

    @Test public void integerPropertiesRetainExactValuesAndBounds()
    {
        assertEquals(Integer.valueOf(Integer.MIN_VALUE), MetadataPropertyValues.parseInteger("-2147483648.0"));
        assertEquals(Integer.valueOf(Integer.MAX_VALUE), MetadataPropertyValues.parseInteger("2147483647.0"));
        assertEquals(Integer.valueOf(100), MetadataPropertyValues.parseInteger("1e2"));
        assertEquals(Integer.valueOf(0), MetadataPropertyValues.parseInteger("0.0"));
    }

    @Test public void invalidIntegersKeepTheModifyMetadataErrorAndPrepareNothing()
    {
        for (String raw : new String[] {null, "", "NaN", "Infinity", "1.5", "1.0000000000000001",
            "2147483647.00000001", "2147483648", "-2147483649"})
        {
            assertNull(raw, MetadataPropertyValues.parseInteger(raw));
            var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
            String result = MetadataScalarPreparation.prepareInteger("codeLength", raw, null, changes);
            assertEquals("'" + raw + "' is not a valid integer for 'codeLength'.",
                JsonParser.parseString(result).getAsJsonObject().get("error").getAsString());
            assertTrue(changes.isEmpty());
        }
    }

    @Test
    public void optionCommandsResolveInBothLanguagesAndAreFetchedInTheWrite()
    {
        var factory = MdClassFactory.eINSTANCE;
        Configuration config = factory.createConfiguration();
        var processor = factory.createDataProcessor();
        processor.setName("Import");
        config.getDataProcessors().add(processor);
        var command = factory.createDataProcessorCommand();
        command.setName("Open");
        processor.getCommands().add(command);
        String address = "DataProcessor.Import.Command.Open";
        var scope = MetadataScope.ofConfiguration(config);
        assertNull(contentRefusal(scope, address));
        assertNull(contentRefusal(scope, "\u041e\u0431\u0440\u0430\u0431\u043e\u0442\u043a\u0430.Import."
            + "\u041a\u043e\u043c\u0430\u043d\u0434\u0430.Open"));
        assertEquals(com.ditrix.edt.mcp.server.protocol.ToolResult.error("Reference target '" + address
            + "' for 'content' must be a top-level object; references to members are not supported here.").toJson(),
            MetadataReferenceCheckPreparation.validateReferenceTarget("content",
                MdClassPackage.Literals.SUBSYSTEM__CONTENT, command, address));
        var option = factory.createFunctionalOption();
        var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
        var prop = JsonParser.parseString("{\"name\":\"content\",\"value\":[\"" + address + "\"]}").getAsJsonObject();
        assertNull(MetadataReferencePreparation.prepareManyReference(scope, "content", prop,
            MetadataPropertyIntrospector.find(option, "content"), changes));
        var tx = org.mockito.Mockito.mock(com._1c.g5.v8.bm.core.IBmTransaction.class);
        option.getContent().add(command);
        assertEquals(address, MetadataPropertyIntrospector.find(option, "content").currentValue);
        var fetched = factory.createDataProcessorCommand();
        org.mockito.Mockito.doReturn(fetched).when(tx).getObjectById(((com._1c.g5.v8.bm.core.IBmObject)command).bmGetId());
        MetadataPropertyApplier.applyChanges(option, changes, tx);
        assertEquals(List.of(fetched), option.getContent());
    }

    @Test
    public void optionContentAcceptsPlatformMemberKindsButNotEnumValues()
    {
        var factory = MdClassFactory.eINSTANCE;
        var register = factory.createInformationRegister();
        register.setName("Prices");
        var section = factory.createDocumentTabularSection();
        var column = factory.createTabularSectionAttribute();
        section.getAttributes().add(column);
        var document = factory.createDocument();
        document.setName("Sale");
        document.getTabularSections().add(section);
        var dimension = factory.createInformationRegisterDimension();
        var resource = factory.createInformationRegisterResource();
        var attribute = factory.createInformationRegisterAttribute();
        register.getDimensions().add(dimension);
        register.getResources().add(resource);
        register.getAttributes().add(attribute);
        var config = factory.createConfiguration();
        config.getDocuments().add(document);
        config.getInformationRegisters().add(register);
        var scope = MetadataScope.ofConfiguration(config);
        for (MdObject member : List.<MdObject>of(section, column, dimension, resource, attribute))
        {
            member.setName("Item");
            String address = MetadataNodeResolver.resolvableAddressOf(member);
            assertNotNull(address);
            assertNull(address, contentRefusal(scope, address));
        }
        var colors = factory.createEnum();
        colors.setName("Colors");
        config.getEnums().add(colors);
        var red = factory.createEnumValue();
        red.setName("Red");
        colors.getEnumValues().add(red);
        assertEquals(com.ditrix.edt.mcp.server.protocol.ToolResult.error("Reference target 'Enum.Colors.EnumValue.Red'"
            + " for 'content' must be a top-level object; references to members are not supported here.").toJson(),
            contentRefusal(scope, "Enum.Colors.EnumValue.Red"));
    }

    // ===== issue #1053: a nested subsystem as a reference target (FunctionalOption.content) =========

    private static Subsystem nested(String name, Subsystem parent, Configuration config)
    {
        Subsystem sub = MdClassFactory.eINSTANCE.createSubsystem();
        sub.setName(name);
        if (parent == null)
        {
            config.getSubsystems().add(sub);
        }
        else
        {
            parent.getSubsystems().add(sub);
            sub.setParentSubsystem(parent);
        }
        return sub;
    }

    private static String contentRefusal(MetadataScope scope, String fqn)
    {
        var option = MdClassFactory.eINSTANCE.createFunctionalOption();
        var info = MetadataPropertyIntrospector.find(option, "content");
        assertNotNull("precondition: 'content' must be an addressable property", info);
        JsonObject prop = new JsonObject();
        prop.addProperty("name", "content");
        prop.add("value", new com.google.gson.JsonArray());
        prop.getAsJsonArray("value").add(fqn);
        return MetadataReferencePreparation.prepareManyReference(scope, "content", prop, info, new ArrayList<>());
    }

    @Test
    public void nestedSubsystemFqnResolvesToTheLeafNotItsParent()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Subsystem sales = nested("Sales", null, config);
        Subsystem orders = nested("Orders", sales, config);
        Subsystem backlog = nested("Backlog", orders, config);
        var option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.getContent().add(backlog);
        assertEquals("Subsystem.Sales.Subsystem.Orders.Subsystem.Backlog",
            MetadataPropertyIntrospector.find(option, "content").collectionItems.get(0).identity());

        assertSame(orders, MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null,
            "Subsystem.Sales.Subsystem.Orders"));
        assertSame(backlog, MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null,
            "Subsystem.Sales.Subsystem.Orders.Subsystem.Backlog"));
        // Russian type tokens at every level.
        assertSame(orders, MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null,
            "\u041f\u043e\u0434\u0441\u0438\u0441\u0442\u0435\u043c\u0430.Sales."
                + "\u041f\u043e\u0434\u0441\u0438\u0441\u0442\u0435\u043c\u0430.Orders"));
        // A top-level subsystem still resolves as before.
        assertSame(sales, MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "Subsystem.Sales"));
    }

    @Test
    public void missingNestedSubsystemFqnStillDoesNotResolve()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        nested("Orders", nested("Sales", null, config), config);

        assertNull(MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "Subsystem.Sales.Subsystem.Missing"));
        assertNull(MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "Subsystem.Missing.Subsystem.Orders"));
    }

    @Test
    public void nestedSubsystemFqnDoesNotResolveInAnExternalObjectsScope()
    {
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        nested("Orders", nested("Sales", null, base), base);
        MetadataScope scope = MetadataScopeTestFixtures.externalObjectsWithBase(base);

        assertNull(MetadataReferenceLookupPreparation.resolveReferenceTarget(scope, null, "Subsystem.Sales.Subsystem.Orders"));
    }

    @Test
    public void ordinaryReferenceTargetResolutionIsUnchanged()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        CommandGroup group = MdClassFactory.eINSTANCE.createCommandGroup();
        group.setName("MyGroup");
        config.getCommandGroups().add(group);

        MdObject resolved = MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "CommandGroup.MyGroup");
        assertSame(group, resolved);
        assertNull(MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "CommandGroup.Nope"));
    }

    @Test
    public void shortNestedSubsystemNameIsRefusedWithTheFullChains()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        nested("Orders", nested("Sales", null, config), config);
        nested("Orders", nested("Purchases", null, config), config);

        assertNull("a bare child name is never guessed",
            MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "Subsystem.Orders"));
        String error = contentRefusal(MetadataScope.ofConfiguration(config), "Subsystem.Orders");
        assertNotNull(error);
        assertTrue(error, error.contains("Reference target 'Subsystem.Orders' for 'content' was not found."));
        assertTrue(error, error.contains("Subsystem.Sales.Subsystem.Orders"));
        assertTrue(error, error.contains("Subsystem.Purchases.Subsystem.Orders"));
        assertTrue(error, error.contains("whole chain"));
    }

    @Test
    public void shortNameOfAnUnknownSubsystemKeepsTheGenericNotFound()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        nested("Orders", nested("Sales", null, config), config);

        String error = contentRefusal(MetadataScope.ofConfiguration(config), "Subsystem.Nothing");
        assertNotNull(error);
        assertTrue(error, error.contains("was not found."));
        assertFalse(error, error.contains("nested"));
        assertTrue(error, error.contains("Use a valid FQN"));
    }

    @Test
    public void shortNameOfATopLevelSubsystemGetsNoNamesakeRefusal()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Subsystem topOrders = nested("Orders", null, config);
        nested("Orders", nested("Sales", null, config), config);

        assertNull(MetadataReferenceLookupPreparation.namesakeRefusal(MetadataScope.ofConfiguration(config),
            MdClassPackage.Literals.FUNCTIONAL_OPTION__CONTENT, "content", "Subsystem.Orders"));
        assertSame(topOrders, MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "Subsystem.Orders"));
    }

    @Test
    public void shortNestedSubsystemNameGetsNoHintOnAPropertyThatTakesNoSubsystem()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        nested("Orders", nested("Sales", null, config), config);
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        assertNull("a catalog's forms never hold a subsystem: the generic not-found stands",
            MetadataReferenceLookupPreparation.namesakeRefusal(scope, MdClassPackage.Literals.CATALOG__FORMS, "forms",
                "Subsystem.Orders"));
        assertNotNull("the same short name on a property that takes subsystems is still refused with chains",
            MetadataReferenceLookupPreparation.namesakeRefusal(scope, MdClassPackage.Literals.FUNCTIONAL_OPTION__CONTENT,
                "content", "Subsystem.Orders"));
    }

    @Test
    public void subsystemHierarchyLinksDoNotTakeTheNestedChain()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Subsystem orders = nested("Orders", nested("Sales", null, config), config);
        MetadataScope scope = MetadataScope.ofConfiguration(config);
        String chain = "Subsystem.Sales.Subsystem.Orders";

        assertNull("parentSubsystem keeps the master not-found for a chain", MetadataReferenceLookupPreparation
            .resolveReferenceTarget(scope, null, chain, MdClassPackage.Literals.SUBSYSTEM__PARENT_SUBSYSTEM));
        assertNull("subsystems keeps the master not-found for a chain", MetadataReferenceLookupPreparation
            .resolveReferenceTarget(scope, null, chain, MdClassPackage.Literals.SUBSYSTEM__SUBSYSTEMS));
        assertSame("a top-level value still resolves for the hierarchy links", config.getSubsystems().get(0),
            MetadataReferenceLookupPreparation.resolveReferenceTarget(scope, null, "Subsystem.Sales",
                MdClassPackage.Literals.SUBSYSTEM__PARENT_SUBSYSTEM));
        assertSame("FunctionalOption.content resolves the chain", orders, MetadataReferenceLookupPreparation
            .resolveReferenceTarget(scope, null, chain, MdClassPackage.Literals.FUNCTIONAL_OPTION__CONTENT));
        assertNull("no namesake hint on a hierarchy link", MetadataReferenceLookupPreparation.namesakeRefusal(scope,
            MdClassPackage.Literals.SUBSYSTEM__PARENT_SUBSYSTEM, "parentSubsystem", "Subsystem.Orders"));
    }

    // ===== issue #1169: the root's defaultRoles, a list of Role references =============================

    private static Role role(Configuration config, String name)
    {
        Role role = MdClassFactory.eINSTANCE.createRole();
        role.setName(name);
        config.getRoles().add(role);
        return role;
    }

    private static String defaultRolesPreparation(MetadataScope scope, String json, List<MetadataPropertyApplier.PreparedChange> out)
    {
        return defaultRolesPreparation(scope, null, json, out);
    }

    private static String defaultRolesPreparation(MetadataScope scope, Configuration owner, String json,
        List<MetadataPropertyApplier.PreparedChange> out)
    {
        var info = MetadataPropertyIntrospector.find(MdClassFactory.eINSTANCE.createConfiguration(), "defaultRoles");
        assertNotNull("precondition: defaultRoles must be an addressable property", info);
        assertEquals(MetadataPropertyIntrospector.ValueKind.MANY_REFERENCE, info.valueKind);
        JsonObject prop = new JsonObject();
        prop.addProperty("name", "defaultRoles");
        prop.add("value", JsonParser.parseString(json));
        return MetadataReferencePreparation.prepareManyReference(scope, owner, "defaultRoles", prop, info, out);
    }

    @Test
    public void aRoleResolvesByItsEnglishAndRussianTypeToken()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Role admin = role(config, "Admin");
        String ruRole = new String(new int[] { 0x0420, 0x043e, 0x043b, 0x044c }, 0, 4);
        assertSame(admin, MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "Role.Admin"));
        assertSame(admin, MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, ruRole + ".Admin"));
        assertSame(admin, MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "role.admin"));
        assertNull(MetadataReferenceLookupPreparation.resolveReferenceTarget(config, null, "Role.Missing"));
    }

    @Test
    public void anUnknownOrForeignRoleRefusesTheWholeListAndQueuesNothing()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        role(config, "Admin");
        Configuration other = MdClassFactory.eINSTANCE.createConfiguration();
        role(other, "Foreign");
        for (String json : new String[] { "[\"Role.Missing\"]", "[\"Role.Admin\", \"Role.Missing\"]",
            "[\"Role.Foreign\"]" })
        {
            var out = new ArrayList<MetadataPropertyApplier.PreparedChange>();
            String error = defaultRolesPreparation(MetadataScope.ofConfiguration(config), json, out);
            assertNotNull(json, error);
            assertTrue(error, error.contains("was not found") && error.contains("defaultRoles"));
            assertTrue("nothing is queued for a refused list", out.isEmpty());
        }
    }

    @Test
    public void aMemberOfAnotherTypeAndANonListAreRefused()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("Goods");
        config.getCatalogs().add(catalog);
        var out = new ArrayList<MetadataPropertyApplier.PreparedChange>();
        String notRole = defaultRolesPreparation(MetadataScope.ofConfiguration(config), "[\"Catalog.Goods\"]", out);
        assertNotNull(notRole);
        assertTrue(out.isEmpty());
        String scalar = defaultRolesPreparation(MetadataScope.ofConfiguration(config), "\"Role.Admin\"", out);
        assertTrue(scalar, scalar.contains("array of FQNs"));
        String blank = defaultRolesPreparation(MetadataScope.ofConfiguration(config), "[\"\"]", out);
        assertTrue(blank, blank.contains("non-empty FQN"));
        assertTrue(out.isEmpty());
    }

    @Test
    public void anEmptyListClearsTheDefaultRoles()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        config.getDefaultRoles().add(role(config, "Admin"));
        var out = new ArrayList<MetadataPropertyApplier.PreparedChange>();
        assertNull(defaultRolesPreparation(MetadataScope.ofConfiguration(config), "[]", out));
        assertEquals(1, out.size());
        out.get(0).applyTo(config, null);
        assertTrue(config.getDefaultRoles().isEmpty());
    }

    @Test
    public void anExtensionRootRefusesAnAdoptedRoleAndKeepsItsOwn()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        config.setObjectBelonging(ObjectBelonging.ADOPTED);
        Role adopted = role(config, "BaseRole");
        adopted.setObjectBelonging(ObjectBelonging.ADOPTED);
        Role own = role(config, "ext_Own");
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        var out = new ArrayList<MetadataPropertyApplier.PreparedChange>();
        String error = defaultRolesPreparation(scope, config, "[\"Role.ext_Own\", \"Role.BaseRole\"]", out);
        assertNotNull(error);
        assertTrue(error, error.contains("Role.BaseRole") && error.contains("adopted") && error.contains("own roles"));
        assertTrue("nothing is queued for a refused list", out.isEmpty());

        assertNull(defaultRolesPreparation(scope, config, "[\"Role.ext_Own\"]", out));
        assertEquals(1, out.size());
        assertNotNull(own);
        // A native root has no such rule: the owner is a native Configuration, or none is given.
        Configuration nativeRoot = MdClassFactory.eINSTANCE.createConfiguration();
        Role r = role(nativeRoot, "R");
        r.setObjectBelonging(ObjectBelonging.ADOPTED);
        assertNull(defaultRolesPreparation(MetadataScope.ofConfiguration(nativeRoot), nativeRoot, "[\"Role.R\"]",
            new ArrayList<>()));
    }

    @Test
    public void formScaleAcceptsFiniteNumbersOnly()
    {
        var form = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        for (String value : List.of("90", "90.5"))
        {
            var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
            assertNull(prepare(form, "scale", value, changes));
            MetadataPropertyApplier.applyChanges(form, changes, null);
            assertEquals(Double.parseDouble(value), form.getScale(), 0.0);
        }
        for (String value : List.of("bad", "NaN", "1e500"))
        {
            var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
            String error = prepare(form, "scale", value, changes);
            assertTrue(error, error.contains("'" + value + "' is invalid for 'scale'. Supply a finite number"));
            assertTrue(changes.isEmpty());
        }
    }

    @Test
    public void typedReferencesResolveAndRefetchMembers()
    {
        var factory = MdClassFactory.eINSTANCE;
        Configuration config = factory.createConfiguration();
        var doc = factory.createDocument();
        doc.setName("Оплата");
        config.getDocuments().add(doc);
        var amount = factory.createDocumentAttribute();
        amount.setName("Amount");
        doc.getAttributes().add(amount);
        var scope = MetadataScope.ofConfiguration(config);
        var column = factory.createColumn();
        var info = MetadataPropertyIntrospector.find(column, "references");
        for (String address : List.of("Document.Оплата.Attribute.Amount", "Документ.Оплата.Реквизит.Amount"))
        {
            var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
            var prop = JsonParser.parseString("{\"value\":[\"" + address + "\"]}").getAsJsonObject();
            assertNull(MetadataReferencePreparation.prepareManyReference(scope, "references", prop, info, changes));
            var tx = org.mockito.Mockito.mock(com._1c.g5.v8.bm.core.IBmTransaction.class);
            var fetched = factory.createDocumentAttribute();
            org.mockito.Mockito.doReturn(fetched).when(tx).getObjectById(((com._1c.g5.v8.bm.core.IBmObject)amount).bmGetId());
            MetadataPropertyApplier.applyChanges(column, changes, tx);
            assertEquals(List.of(fetched), column.getReferences());
        }
        var task = factory.createTask();
        task.setName("Work");
        config.getTasks().add(task);
        var assignee = factory.createAddressingAttribute();
        assignee.setName("Assignee");
        task.getAddressingAttributes().add(assignee);
        var schedule = factory.createInformationRegister();
        schedule.setName("Calendar");
        config.getInformationRegisters().add(schedule);
        var days = factory.createInformationRegisterResource();
        days.setName("Days");
        schedule.getResources().add(days);
        var date = factory.createInformationRegisterDimension();
        date.setName("Day");
        schedule.getDimensions().add(date);
        var register = factory.createCalculationRegister();
        register.setSchedule(schedule);
        for (var pair : java.util.Map.<String, MdObject>of("scheduleValue", days, "scheduleDate", date,
            "mainAddressingAttribute", assignee).entrySet())
        {
            String name = pair.getKey();
            MdObject owner = pair.getValue() == assignee ? (MdObject)task : register;
            var infoForMember = MetadataPropertyIntrospector.find(owner, name);
            var feature = infoForMember.feature;
            String address = MetadataNodeResolver.resolvableAddressOf(pair.getValue());
            assertNotNull(name, address);
            var changes = new ArrayList<MetadataPropertyApplier.PreparedChange>();
            assertNull(MetadataReferencePreparation.prepareReferenceWith(null, scope, owner, name, address,
                infoForMember, changes));
            var tx = org.mockito.Mockito.mock(com._1c.g5.v8.bm.core.IBmTransaction.class);
            org.mockito.Mockito.doReturn(pair.getValue()).when(tx)
                .getObjectById(((com._1c.g5.v8.bm.core.IBmObject)pair.getValue()).bmGetId());
            MetadataPropertyApplier.applyChanges(owner, changes, tx);
            assertSame(pair.getValue(), owner.eGet(feature));
            assertEquals(address, MetadataPropertyIntrospector.find(owner, name).valueIdentity);
            String refusal = MetadataReferenceCheckPreparation.validateReferenceTarget(name, feature, amount,
                "Document.Оплата.Attribute.Amount");
            assertTrue(refusal, refusal.contains("requires a " + feature.getEType().getName()));
        }
    }
}
