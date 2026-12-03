/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.runtime.Plugin;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.emf.ecore.xmi.impl.XMLResourceImpl;
import org.junit.Test;
import org.osgi.framework.Bundle;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceReference;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.core.BmObject;
import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsPlacementFragment;
import com._1c.g5.v8.dt.cmi.model.CommandsVisibilityFragment;
import com._1c.g5.v8.dt.cmi.model.util.CmiModelUtil;
import com._1c.g5.v8.dt.core.platform.IConfigurationProvider;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.StandardCommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com._1c.g5.v8.dt.metadata.mdclass.CommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.wiring.ServiceAccess;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Panel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Policy;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Checks produced model values and XML round trips, independently of write-response rendering. */
public class CommandInterfaceMainSectionVisibilityTest
{
    private static final String FQN = "CommonCommand.A"; //$NON-NLS-1$
    private static final String MAIN = "Configuration.MainSectionCommandInterface"; //$NON-NLS-1$
    private final Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
    private final CommandInterface ci = CmiFactory.eINSTANCE.createCommandInterface();
    private final CommandGroup tools = MdClassFactory.eINSTANCE.createCommandGroup();
    private final CommandGroup navigation = MdClassFactory.eINSTANCE.createCommandGroup();
    private final CommonCommand command = MdClassFactory.eINSTANCE.createCommonCommand();
    private final Role role = MdClassFactory.eINSTANCE.createRole();
    private final IBmTransaction tx = mock(IBmTransaction.class);

    public CommandInterfaceMainSectionVisibilityTest()
    {
        tools.setName("Tools"); //$NON-NLS-1$
        navigation.setName("Navigation"); //$NON-NLS-1$
        command.setName("A"); //$NON-NLS-1$
        command.setGroup(tools);
        role.setName("Manager"); //$NON-NLS-1$
        config.getRoles().add(role);
        config.getCommonCommands().add(command);
        config.setMainSectionCommandInterface(ci);
        Subsystem subsystem = MdClassFactory.eINSTANCE.createSubsystem();
        subsystem.setIncludeInCommandInterface(true);
        config.getSubsystems().add(subsystem);
        when(tx.toTransactionObject(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    public void testAddAndFalseVisibilitySurviveSerializationAsTheDefault() throws Exception
    {
        apply(section(false), "{command:'CommonCommand.A',mainSection:'add',visible:false}"); //$NON-NLS-1$
        assertFalse(visible(ci).isCommon());
        assertTrue(visible(ci).getFor().isEmpty());
        assertEquals(Boolean.FALSE, MdClassPackage.Literals.ADJUSTABLE_BOOLEAN__COMMON.getDefaultValue());
        assertFalse(visible(ci).eIsSet(MdClassPackage.Literals.ADJUSTABLE_BOOLEAN__COMMON));
        assertFalse(visible(roundTrip()).isCommon());
        assertPlacement(ci, tools);
    }

    @Test
    public void testAddAndTrueVisibilityUseTheCommandDefault() throws Exception
    {
        apply(section(false), "{command:'CommonCommand.A',mainSection:'add',visible:true}"); //$NON-NLS-1$
        assertNull(ci.getCommandsVisibility());
        assertNull(roundTrip().getCommandsVisibility());
        assertPlacement(ci, tools);
    }

    @Test
    public void testAddAndRolesKeepTheCommonValue() throws Exception
    {
        apply(section(false), "{command:'CommonCommand.A',mainSection:'add'," //$NON-NLS-1$
            + "roles:[{role:'Role.Manager',visible:false}]}"); //$NON-NLS-1$
        assertRole(visible(ci), true, false);
        assertRole(visible(roundTrip()), true, false);
        assertPlacement(ci, tools);
    }

    @Test
    public void testAddGroupAndFalseVisibilitySurvivePlacementAndSerialization() throws Exception
    {
        // Only the EDT service is stubbed. The real placement task and all model objects execute.
        try (AutoCloseable service = configurationService())
        {
            apply(section(false), "{command:'CommonCommand.A',mainSection:'add'," //$NON-NLS-1$
                + "group:'CommandGroup.Navigation',visible:false}"); //$NON-NLS-1$
        }
        assertFalse(visible(ci).isCommon());
        assertFalse(visible(roundTrip()).isCommon());
        assertPlacement(ci, navigation);
    }

    @Test
    public void testAddGroupVisibilityAndRolesSurvivePlacementAndSerialization() throws Exception
    {
        try (AutoCloseable service = configurationService())
        {
            apply(section(false), "{command:'CommonCommand.A',mainSection:'add'," //$NON-NLS-1$
                + "group:'CommandGroup.Navigation',visible:false," //$NON-NLS-1$
                + "roles:[{role:'Role.Manager',visible:true}]}"); //$NON-NLS-1$
        }
        assertRole(visible(ci), false, true);
        assertRole(visible(roundTrip()), false, true);
        assertPlacement(ci, navigation);
    }

    @Test
    public void testRemoveAfterVisibilityClearsOnlyThatCommandsOverrides() throws Exception
    {
        apply(section(false), "{command:'CommonCommand.A',mainSection:'add',visible:false," //$NON-NLS-1$
            + "roles:[{role:'Role.Manager',visible:true}]}"); //$NON-NLS-1$
        assertRole(visible(ci), false, true);
        CommonCommand other = MdClassFactory.eINSTANCE.createCommonCommand();
        other.setName("B"); //$NON-NLS-1$
        config.getCommonCommands().add(other);
        CommandsVisibilityFragment keep = CmiFactory.eINSTANCE.createCommandsVisibilityFragment();
        keep.setCommand(other);
        keep.setVisible(MdClassFactory.eINSTANCE.createAdjustableBoolean());
        keep.getVisible().setCommon(true);
        ci.getCommandsVisibility().getVisibilityFragments().add(keep);

        apply(section(true), "{command:'CommonCommand.A',mainSection:'remove'}"); //$NON-NLS-1$

        assertNull(ci.getCommandsPlacement());
        assertEquals(Collections.singletonList(keep), ci.getCommandsVisibility().getVisibilityFragments());
        assertTrue(keep.getVisible().isCommon());
        CommandInterface loaded = roundTrip();
        assertNull(loaded.getCommandsPlacement());
        assertEquals(1, loaded.getCommandsVisibility().getVisibilityFragments().size());
        assertTrue(loaded.getCommandsVisibility().getVisibilityFragments().get(0).getVisible().isCommon());
    }

    @Test
    public void testRegroupClearsEveryOccurrenceWithDefaultPlacementFirst() throws Exception
    {
        assertRegroupClearsAllFragments(true);
    }

    @Test
    public void testRegroupToAutomaticDefaultClearsEveryOccurrence() throws Exception
    {
        config.getSubsystems().clear();
        assertRegroupClearsAllFragments(false);
    }

    @Test
    public void testRegroupToNamespaceLessStandardGroup() throws Exception
    {
        StandardCommandGroup target = McoreFactory.eINSTANCE.createStandardCommandGroup();
        target.setName("NavigationPanelOrdinary"); //$NON-NLS-1$
        IBmTransaction realTx = CommandInterfaceBmReferencesTest.namespaceCheckingTransaction();
        when(tx.toTransactionObject(any())).thenAnswer(inv -> {
            Object object = inv.getArgument(0);
            return object instanceof StandardCommandGroup
                ? realTx.toTransactionObject((StandardCommandGroup)object) : object;
        });
        Group targetGroup = new Group("NavigationPanelOrdinary", null, //$NON-NLS-1$
            Panel.NAVIGATION, true, target, false);
        CommandInterfaceSection original = section(false);
        CommandInterfaceSection section = new CommandInterfaceSection("Configuration", MAIN, //$NON-NLS-1$
            Arrays.asList(original.groups().get(0), targetGroup));
        section.mainSectionCandidates.putAll(original.mainSectionCandidates);
        section.defaultGroups.putAll(original.defaultGroups);
        section.defaultVisibility.putAll(original.defaultVisibility);

        try (AutoCloseable service = configurationService())
        {
            apply(section, "{command:'CommonCommand.A',mainSection:'add'," //$NON-NLS-1$
                + "group:'NavigationPanelOrdinary',visible:false}"); //$NON-NLS-1$
        }

        assertEquals(1, ci.getCommandsPlacement().getPlacementFragments().size());
        CommandsPlacementFragment fragment = ci.getCommandsPlacement().getPlacementFragments().get(0);
        assertSame(target, fragment.getGroup());
        assertEquals(Collections.singletonList(command), fragment.getCommands());
        assertFalse(visible(ci).isCommon());
    }

    private void assertRegroupClearsAllFragments(boolean managed) throws Exception
    {
        // Native tasks compare BM ids, including the shared -1 of detached factory objects.
        setBmId(command, 101L);
        setBmId(tools, 102L);
        setBmId(navigation, 103L);
        apply(section(false), "{command:'CommonCommand.A',mainSection:'add',visible:false}"); //$NON-NLS-1$
        CommonCommand other = MdClassFactory.eINSTANCE.createCommonCommand();
        setBmId(other, 104L);
        other.setName("B"); //$NON-NLS-1$
        other.setGroup(tools);
        config.getCommonCommands().add(other);
        ci.getCommandsPlacement().getPlacementFragments().get(0).getCommands().add(other);
        CommandsPlacementFragment later = CmiFactory.eINSTANCE.createCommandsPlacementFragment();
        later.setGroup(navigation);
        later.getCommands().add(command);
        later.getCommands().add(other);
        ci.getCommandsPlacement().getPlacementFragments().add(later);
        for (CommandGroup group : Arrays.asList(tools, tools, navigation, navigation))
        {
            if (ci.getCommandsOrder() == null)
            {
                ci.setCommandsOrder(CmiFactory.eINSTANCE.createCommandsOrder());
            }
            CommandsOrderFragment order = CmiFactory.eINSTANCE.createCommandsOrderFragment();
            order.setGroup(group);
            order.getCommands().addAll(Arrays.asList(command, other));
            ci.getCommandsOrder().getOrderFragments().add(order);
        }
        CommandInterfaceSection section = section(true);
        // The later placement makes Navigation the effective source group.
        Item item = section.groups().get(0).items.remove(0);
        section.groups().get(1).items.add(item);

        try (AutoCloseable service = configurationService())
        {
            apply(section, "{command:'CommonCommand.A',group:'CommandGroup.Tools'}"); //$NON-NLS-1$
        }

        for (CommandInterface stored : Arrays.asList(ci, roundTrip()))
        {
            assertEquals(2, stored.getCommandsPlacement().getPlacementFragments().size());
            List<CommonCommand> target = managed ? Arrays.asList(other, command) : Collections.singletonList(other);
            assertEquals(target, stored.getCommandsPlacement().getPlacementFragments().get(0).getCommands());
            assertEquals(Collections.singletonList(other),
                stored.getCommandsPlacement().getPlacementFragments().get(1).getCommands());
            assertEquals(2, stored.getCommandsOrder().getOrderFragments().size());
            for (CommandsOrderFragment order : stored.getCommandsOrder().getOrderFragments())
            {
                List<CommonCommand> expected = order.getGroup() == tools
                    ? Arrays.asList(other, command) : Collections.singletonList(other);
                assertEquals(expected, order.getCommands());
            }
            assertFalse(visible(stored).isCommon());
        }
    }

    private CommandInterfaceSection section(boolean present)
    {
        Group group = new Group("CommandGroup.Tools", null, Panel.ACTIONS, true, tools, false); //$NON-NLS-1$
        Group target = new Group("CommandGroup.Navigation", null, Panel.NAVIGATION, //$NON-NLS-1$
            true, navigation, false);
        AdjustableBoolean natural = CmiModelUtil.getDefaultCommandVisible(command);
        Visibility value = CommandInterfaceSupport.visibilityOf(present ? visible(ci) : natural);
        Item item = new Item(FQN, null, command, value, present, false, true);
        CommandInterfaceSection section = new CommandInterfaceSection("Configuration", MAIN, //$NON-NLS-1$
            Arrays.asList(group, target));
        section.defaultGroups.put(item, group);
        section.defaultVisibility.put(item, CommandInterfaceSupport.visibilityOf(natural));
        if (present)
        {
            group.items.add(item);
            section.mainSectionPlacements.add(item);
        }
        else
        {
            section.mainSectionCandidates.put(item, group);
        }
        return section;
    }

    private void apply(CommandInterfaceSection section, String entry)
    {
        JsonObject json = JsonParser.parseString(entry).getAsJsonObject();
        PlanResult result = section.plan(Collections.singletonList(json),
            ref -> CommandInterfaceSupport.canonicalRole(config, ref), Policy.extensionChanges(MAIN, null));
        assertNull(result.error, result.error);
        CommandInterfaceSupport.applyCustomizations(tx, null, config, ci, result.plan);
    }

    private AdjustableBoolean visible(CommandInterface source)
    {
        assertNotNull(source.getCommandsVisibility());
        List<CommandsVisibilityFragment> fragments = source.getCommandsVisibility().getVisibilityFragments().stream()
            .filter(f -> f.getCommand() == command).toList();
        assertEquals(1, fragments.size());
        assertNotNull(fragments.get(0).getVisible());
        return fragments.get(0).getVisible();
    }

    private void assertRole(AdjustableBoolean value, boolean common, boolean roleValue)
    {
        assertEquals(common, value.isCommon());
        assertEquals(1, value.getFor().size());
        assertSame(role, value.getFor().get(0).getRole());
        assertEquals(roleValue, value.getFor().get(0).isValue());
    }

    private void assertPlacement(CommandInterface source, CommandGroup group)
    {
        assertEquals(1, source.getCommandsPlacement().getPlacementFragments().size());
        assertSame(group, source.getCommandsPlacement().getPlacementFragments().get(0).getGroup());
        assertEquals(Collections.singletonList(command),
            source.getCommandsPlacement().getPlacementFragments().get(0).getCommands());
    }

    private CommandInterface roundTrip() throws Exception
    {
        var resources = new ResourceSetImpl();
        var metadata = new XMLResourceImpl(URI.createURI("memory:/metadata.mdo")); //$NON-NLS-1$
        resources.getResources().add(metadata);
        metadata.getContents().addAll(Arrays.asList(config, tools, navigation, role));
        metadata.getContents().addAll(config.getCommonCommands());
        var source = new XMLResourceImpl(URI.createURI("memory:/main.cmi")); //$NON-NLS-1$
        resources.getResources().add(source);
        source.getContents().add(ci);
        var output = new ByteArrayOutputStream();
        source.save(output, Collections.emptyMap());
        String xml = output.toString(StandardCharsets.UTF_8);
        assertTrue(xml, xml.contains("<cmi:CommandInterface")); //$NON-NLS-1$
        var loaded = new XMLResourceImpl(URI.createURI("memory:/loaded.cmi")); //$NON-NLS-1$
        resources.getResources().add(loaded);
        loaded.load(new ByteArrayInputStream(output.toByteArray()), Collections.emptyMap());
        return (CommandInterface)loaded.getContents().get(0);
    }

    /** Scoped service registry, like AdoptMetadataObjectPicturesTestSupport; never starts OSGi. */
    private AutoCloseable configurationService() throws Exception
    {
        return configurationService(config);
    }

    static AutoCloseable configurationService(Configuration config) throws Exception
    {
        IConfigurationProvider provider = mock(IConfigurationProvider.class);
        when(provider.getConfiguration(any(org.eclipse.emf.ecore.EObject.class))).thenReturn(config);
        Class<?> wiringType = ServiceAccess.class.getClassLoader()
            .loadClass("com._1c.g5.internal.wiring.WiringPlugin"); //$NON-NLS-1$
        Field field = wiringType.getDeclaredField("plugin"); //$NON-NLS-1$
        field.setAccessible(true);
        Object previous = field.get(null);
        Plugin wiring = (Plugin)wiringType.getConstructor().newInstance();
        ServiceReference<?> reference = proxy(ServiceReference.class, (p, m, args) -> null);
        BundleContext context = proxy(BundleContext.class, (p, m, args) -> {
            switch (m.getName())
            {
            case "getServiceReferences": //$NON-NLS-1$
                assertSame(IConfigurationProvider.class, args[0]);
                return Collections.singletonList(reference);
            case "getService": //$NON-NLS-1$
                return provider;
            case "ungetService": //$NON-NLS-1$
                return true;
            default:
                throw new AssertionError(m);
            }
        });
        Bundle bundle = proxy(Bundle.class, (p, m, args) -> context);
        Field bundleField = Plugin.class.getDeclaredField("bundle"); //$NON-NLS-1$
        bundleField.setAccessible(true);
        bundleField.set(wiring, bundle);
        field.set(null, wiring);
        return () -> field.set(null, previous);
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler)
    {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    static void setBmId(Object object, long id) throws Exception
    {
        ClassLoader loader = BmObject.class.getClassLoader();
        Class<?> accessType = loader.loadClass("com._1c.g5.v8.bm.core.internal.IBmObjectAccess"); //$NON-NLS-1$
        Class<?> secrets = loader.loadClass("com._1c.g5.v8.bm.core.internal.BmSecrets"); //$NON-NLS-1$
        Object access = secrets.getMethod("getBmObjectAccess").invoke(null); //$NON-NLS-1$
        accessType.getMethod("bmSetId", BmObject.class, long.class).invoke(access, object, id); //$NON-NLS-1$
    }
}
