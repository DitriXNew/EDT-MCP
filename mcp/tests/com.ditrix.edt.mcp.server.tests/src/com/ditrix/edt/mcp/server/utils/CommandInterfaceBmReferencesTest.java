/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.emf.common.notify.Notification;
import org.eclipse.emf.ecore.util.EContentAdapter;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmObject;
import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.cmi.model.CmiFactory;
import com._1c.g5.v8.dt.cmi.model.CmiPackage;
import com._1c.g5.v8.dt.cmi.model.CommandInterface;
import com._1c.g5.v8.dt.cmi.model.CommandsOrderFragment;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.StandardCommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Group;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Item;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Panel;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Plan;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.PlanResult;
import com.ditrix.edt.mcp.server.utils.CommandInterfaceSection.Visibility;
import com.google.gson.JsonParser;

/** Exercises the real BM namespace guard without starting a BM store or EDT. */
public class CommandInterfaceBmReferencesTest
{
    @Test
    public void testRealBmTransactionRejectsNamespaceLessStandardGroup() throws Exception
    {
        StandardCommandGroup group = group();
        assertNull(((BmObject)group).bmGetNamespace());
        assertNull(((BmObject)group).bmGetEngine());
        IBmTransaction tx = namespaceCheckingTransaction();
        RuntimeException failure = assertThrows(RuntimeException.class, () -> tx.toTransactionObject(group));
        assertEquals("The object does not belong to any namespace", failure.getMessage()); //$NON-NLS-1$
        assertEquals("com._1c.g5.v8.bm.common.check.BmAssertionException", //$NON-NLS-1$
            failure.getClass().getName());
    }

    @Test
    public void testProductionOrderKeepsNamespaceLessReferences() throws Exception
    {
        StandardCommandGroup group = group();
        CommonCommand a = command("A", group); //$NON-NLS-1$
        CommonCommand b = command("B", group); //$NON-NLS-1$
        CommandInterface ci = CmiFactory.eINSTANCE.createCommandInterface();

        CommandInterfaceSupport.applyCustomizations(namespaceCheckingTransaction(), null,
            MdClassFactory.eINSTANCE.createConfiguration(), ci, orderPlan(group, a, b));

        CommandsOrderFragment fragment = ci.getCommandsOrder().getOrderFragments().get(0);
        assertSame(group, fragment.getGroup());
        assertEquals(Arrays.asList(b, a), fragment.getCommands());
    }

    @Test
    public void testProductionOrderConvertsManagedReferences() throws Exception
    {
        StandardCommandGroup group = group();
        CommonCommand a = command("A", group); //$NON-NLS-1$
        CommonCommand b = command("B", group); //$NON-NLS-1$
        Plan plan = orderPlan(group, a, b);
        StandardCommandGroup txGroup = group();
        CommonCommand txA = command("A", txGroup); //$NON-NLS-1$
        CommonCommand txB = command("B", txGroup); //$NON-NLS-1$
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.toTransactionObject(group)).thenReturn(txGroup);
        when(tx.toTransactionObject(a)).thenReturn(txA);
        when(tx.toTransactionObject(b)).thenReturn(txB);
        setEngine(group);
        setEngine(a);
        setEngine(b);
        CommandInterface ci = CmiFactory.eINSTANCE.createCommandInterface();

        CommandInterfaceSupport.applyCustomizations(tx, null, MdClassFactory.eINSTANCE.createConfiguration(), ci, plan);

        CommandsOrderFragment fragment = ci.getCommandsOrder().getOrderFragments().get(0);
        assertSame(txGroup, fragment.getGroup());
        assertEquals(Arrays.asList(txB, txA), fragment.getCommands());
        verify(tx).toTransactionObject(group);
        verify(tx).toTransactionObject(a);
        verify(tx).toTransactionObject(b);
    }

    @Test
    public void testNewOrderFragmentIsContainedBeforeCommandReferencesAreAdded()
    {
        StandardCommandGroup group = group();
        CommonCommand a = command("A", group); //$NON-NLS-1$
        CommandInterface ci = CmiFactory.eINSTANCE.createCommandInterface();
        AtomicInteger attached = new AtomicInteger();
        ci.eAdapters().add(new EContentAdapter()
        {
            @Override
            public void notifyChanged(Notification notification)
            {
                super.notifyChanged(notification);
                if (notification.getFeature() == CmiPackage.Literals.COMMANDS_ORDER__ORDER_FRAGMENTS
                    && notification.getEventType() == Notification.ADD)
                {
                    CommandsOrderFragment fragment = (CommandsOrderFragment)notification.getNewValue();
                    assertSame(ci.getCommandsOrder(), fragment.eContainer());
                    assertSame(group, fragment.getGroup());
                    assertTrue(fragment.getCommands().isEmpty());
                    attached.incrementAndGet();
                }
            }
        });

        CommandInterfaceMainSectionAddition.setOrder(ci, group, Collections.singletonList(a));

        assertEquals(1, attached.get());
        assertEquals(Collections.singletonList(a), ci.getCommandsOrder().getOrderFragments().get(0).getCommands());
    }

    private static Plan orderPlan(StandardCommandGroup handle, CommonCommand a, CommonCommand b)
    {
        Group group = new Group("ActionsPanelTools", null, Panel.ACTIONS, true, handle, true); //$NON-NLS-1$
        group.items.add(new Item("CommonCommand.A", null, a, //$NON-NLS-1$
            new Visibility(true, Collections.emptyMap()), false, false, true));
        group.items.add(new Item("CommonCommand.B", null, b, //$NON-NLS-1$
            new Visibility(true, Collections.emptyMap()), false, false, true));
        CommandInterfaceSection section = new CommandInterfaceSection("Configuration", //$NON-NLS-1$
            "Configuration.MainSectionCommandInterface", Collections.singletonList(group)); //$NON-NLS-1$
        PlanResult result = section.plan(Collections.singletonList(JsonParser.parseString(
            "{command:'CommonCommand.B',before:'CommonCommand.A'}").getAsJsonObject()), ref -> null); //$NON-NLS-1$
        assertNull(result.error, result.error);
        return result.plan;
    }

    private static StandardCommandGroup group()
    {
        StandardCommandGroup group = McoreFactory.eINSTANCE.createStandardCommandGroup();
        group.setName("ActionsPanelTools"); //$NON-NLS-1$
        return group;
    }

    private static CommonCommand command(String name, StandardCommandGroup group)
    {
        CommonCommand command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName(name);
        command.setGroup(group);
        return command;
    }

    static IBmTransaction namespaceCheckingTransaction() throws Exception
    {
        // Only constructor services are mocked; toTransactionObject executes EDT's real namespace check.
        ClassLoader loader = IBmTransaction.class.getClassLoader();
        Class<?> type = loader.loadClass("com._1c.g5.v8.bm.core.internal.transaction.Transaction"); //$NON-NLS-1$
        Constructor<?> constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Class<?>[] types = constructor.getParameterTypes();
        Object[] services = Arrays.stream(types).map(t -> mock(t)).toArray();
        return (IBmTransaction)constructor.newInstance(services);
    }

    private static void setEngine(Object object) throws Exception
    {
        // Give a real model handle a namespace service; the production transaction supplies its counterpart.
        ClassLoader loader = IBmTransaction.class.getClassLoader();
        Class<?> namespaceType = loader.loadClass("com._1c.g5.v8.bm.core.internal.IBmInternalNamespace"); //$NON-NLS-1$
        IBmEngine engine = mock(IBmEngine.class);
        Object namespace = Proxy.newProxyInstance(loader, new Class<?>[] {namespaceType}, (p, method, args) -> {
            if ("asEngine".equals(method.getName())) //$NON-NLS-1$
            {
                return engine;
            }
            throw new AssertionError(method);
        });
        Class<?> secrets = loader.loadClass("com._1c.g5.v8.bm.core.internal.BmSecrets"); //$NON-NLS-1$
        Class<?> accessType = loader.loadClass("com._1c.g5.v8.bm.core.internal.IBmObjectAccess"); //$NON-NLS-1$
        Object access = secrets.getMethod("getBmObjectAccess").invoke(null); //$NON-NLS-1$
        accessType.getMethod("bmSetNamespace", BmObject.class, namespaceType) //$NON-NLS-1$
            .invoke(access, object, namespace);
    }
}
