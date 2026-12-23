/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouterTestAccess.description;
import static com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouterTestAccess.type;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.BasicEList;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.EventSubscription;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceCollector;

/** String-valued handlers and job methods do not appear in BM's back-reference index (#998, #1368). */
public class EventSubscriptionReferencesTest
{
    private static final String FQN = "CommonModule.MyEventHandlers"; //$NON-NLS-1$

    @Test
    public void handlerAppearsInReportWithoutAnIndexedBackReference()
    {
        EventSubscription handler = subscription("MyBeforeWrite", FQN + ".BeforeWriteDocument"); //$NON-NLS-1$ //$NON-NLS-2$
        EventSubscription sameNamePrefix = subscription("PrefixOnly", "CommonModule.MyEventHandlers2.Run"); //$NON-NLS-1$ //$NON-NLS-2$
        EventSubscription wrongType = subscription("WrongType", "Document.MyEventHandlers.Run"); //$NON-NLS-1$ //$NON-NLS-2$
        EventSubscription broken = subscription("MissingMethod", FQN + "."); //$NON-NLS-1$ //$NON-NLS-2$
        EventSubscription bilingual = subscription("Localized", "ОбщийМодуль.myeventhandlers.Run"); //$NON-NLS-1$ //$NON-NLS-2$
        ReferenceCollector collector = run(ReferenceSearchBound.of(10, 1000, () -> 0L),
            handler, sameNamePrefix, wrongType, broken, bilingual);

        assertEquals(2, collector.getTotalCount());
        assertSame(handler, collector.getAllReferences().get(0).sourceObject);
        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains("- EventSubscription.MyBeforeWrite - Handler: MyEventHandlers.BeforeWriteDocument" //$NON-NLS-1$
            + "; event (not set); source (not set)\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- EventSubscription.Localized - Handler: MyEventHandlers.Run" //$NON-NLS-1$
            + "; event (not set); source (not set)\n")); //$NON-NLS-1$
        assertFalse(report, report.contains("PrefixOnly")); //$NON-NLS-1$
        assertFalse(report, report.contains("WrongType")); //$NON-NLS-1$
        assertFalse(report, report.contains("MissingMethod")); //$NON-NLS-1$
    }

    /** The row names the subscription's event and source; a long source is cut after five types. */
    @Test
    public void handlerRowNamesTheEventAndTheSource()
    {
        EventSubscription subscription = MdClassFactory.eINSTANCE.createEventSubscription();
        subscription.setName("OnWriteProducts"); //$NON-NLS-1$
        subscription.setHandler(FQN + ".OnWrite"); //$NON-NLS-1$
        subscription.setEvent("BeforeWrite"); //$NON-NLS-1$
        subscription.setSource(description(type("CatalogObject.Products"), type("DocumentObject.Order"), //$NON-NLS-1$ //$NON-NLS-2$
            type("DocumentObject.Invoice"), type("DocumentObject.Receipt"), type("DocumentObject.Return"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            type("DocumentObject.Transfer"), type("DocumentObject.WriteOff"))); //$NON-NLS-1$ //$NON-NLS-2$
        ReferenceCollector collector = run(ReferenceSearchBound.of(10, 1000, () -> 0L), subscription);

        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains("- EventSubscription.OnWriteProducts - Handler: MyEventHandlers.OnWrite" //$NON-NLS-1$
            + "; event BeforeWrite; source CatalogObject.Products, DocumentObject.Order, DocumentObject.Invoice" //$NON-NLS-1$
            + ", DocumentObject.Receipt, DocumentObject.Return, and 2 more\n")); //$NON-NLS-1$
    }

    @Test
    public void limitStopsHandlerTraversalAndReportsThatMoreReferencesExist()
    {
        EventSubscription first = subscription("First", FQN + ".Run"); //$NON-NLS-1$ //$NON-NLS-2$
        EventSubscription second = subscription("Second", FQN + ".Run"); //$NON-NLS-1$ //$NON-NLS-2$
        EventSubscription unseen = subscription("Unseen", FQN + ".Run"); //$NON-NLS-1$ //$NON-NLS-2$
        ReferenceCollector collector = run(ReferenceSearchBound.of(1, 1000, () -> 0L), first, second, unseen);

        verify(unseen, never()).getHandler();
        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains("more than 1 reference(s) exist")); //$NON-NLS-1$
        assertTrue(report, report.contains("EventSubscription.First")); //$NON-NLS-1$
        assertFalse(report, report.contains("EventSubscription.Second")); //$NON-NLS-1$
    }

    @Test
    public void noMatchStillPaysTimeBudgetAndCannotTurnPartialScanIntoZero()
    {
        AtomicLong nanos = new AtomicLong();
        EventSubscription first = subscription("First", "AnotherModule.Run"); //$NON-NLS-1$ //$NON-NLS-2$
        when(first.getHandler()).thenAnswer(call -> {
            nanos.set(TimeUnit.MILLISECONDS.toNanos(2));
            return "AnotherModule.Run"; //$NON-NLS-1$
        });
        EventSubscription unseen = subscription("Unseen", FQN + ".Run"); //$NON-NLS-1$ //$NON-NLS-2$
        ReferenceSearchBound bound = ReferenceSearchBound.of(10, 1, nanos::get);
        ReferenceCollector collector = run(bound, first, unseen);

        verify(unseen, never()).getHandler();
        assertEquals(ReferenceSearchBound.StopReason.TIME_BUDGET, bound.stopReason());
        assertTrue(MetadataReferenceService.formatOutput(FQN, collector).contains("Search stopped early")); //$NON-NLS-1$
    }

    @Test
    public void scheduledJobMethodAppearsNextToUnchangedSubscriptionRows()
    {
        EventSubscription handler = subscription("MyBeforeWrite", FQN + ".BeforeWriteDocument"); //$NON-NLS-1$ //$NON-NLS-2$
        ScheduledJob job = job("NightlyJob", FQN + ".JobMethod"); //$NON-NLS-1$ //$NON-NLS-2$
        ScheduledJob localized = job("LocalizedJob", "ОбщийМодуль.MyEventHandlers.JobMethod"); //$NON-NLS-1$ //$NON-NLS-2$
        ScheduledJob bare = job("BareJob", "myeventhandlers.JobMethod"); //$NON-NLS-1$ //$NON-NLS-2$
        ScheduledJob otherModule = job("OtherModuleJob", "CommonModule.MyEventHandlers2.JobMethod"); //$NON-NLS-1$ //$NON-NLS-2$
        ScheduledJob empty = job("EmptyJob", ""); //$NON-NLS-1$ //$NON-NLS-2$
        ScheduledJob unset = job("UnsetJob", null); //$NON-NLS-1$
        ScheduledJob noMethod = job("NoMethodJob", FQN + "."); //$NON-NLS-1$ //$NON-NLS-2$
        ReferenceCollector collector = run(ReferenceSearchBound.of(10, 1000, () -> 0L),
            List.of(handler), List.of(job, localized, bare, otherModule, empty, unset, noMethod));

        assertEquals(4, collector.getTotalCount());
        assertSame(handler, collector.getAllReferences().get(0).sourceObject);
        assertSame(job, collector.getAllReferences().get(1).sourceObject);
        assertEquals("Scheduled jobs", collector.getAllReferences().get(1).category); //$NON-NLS-1$
        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains("- EventSubscription.MyBeforeWrite - Handler: MyEventHandlers.BeforeWriteDocument" //$NON-NLS-1$
            + "; event (not set); source (not set)\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- ScheduledJob.NightlyJob - Method name\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- ScheduledJob.LocalizedJob - Method name\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- ScheduledJob.BareJob - Method name\n")); //$NON-NLS-1$
        for (String absent : List.of("OtherModuleJob", "EmptyJob", "UnsetJob", "NoMethodJob")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        {
            assertFalse(report, report.contains(absent));
        }
    }

    @Test
    public void limitReachedOnSubscriptionsSkipsTheJobs()
    {
        EventSubscription first = subscription("First", FQN + ".Run"); //$NON-NLS-1$ //$NON-NLS-2$
        EventSubscription second = subscription("Second", FQN + ".Run"); //$NON-NLS-1$ //$NON-NLS-2$
        ScheduledJob unseen = job("Unseen", FQN + ".Run"); //$NON-NLS-1$ //$NON-NLS-2$
        run(ReferenceSearchBound.of(1, 1000, () -> 0L), List.of(first, second), List.of(unseen));

        verify(unseen, never()).getMethodName();
    }

    private static ReferenceCollector run(ReferenceSearchBound bound, EventSubscription... subscriptions)
    {
        return run(bound, List.of(subscriptions), List.of());
    }

    private static ReferenceCollector run(ReferenceSearchBound bound, List<EventSubscription> subscriptions,
        List<ScheduledJob> jobs)
    {
        Configuration config = mock(Configuration.class);
        when(config.getEventSubscriptions()).thenReturn(new BasicEList<>(subscriptions));
        when(config.getScheduledJobs()).thenReturn(new BasicEList<>(jobs));
        IBmModel model = mock(IBmModel.class);
        IBmEngine engine = mock(IBmEngine.class);
        CommonModule module = mock(CommonModule.class, withSettings().extraInterfaces(IBmObject.class));
        when(module.getName()).thenReturn("MyEventHandlers"); //$NON-NLS-1$
        when(module.eClass()).thenReturn(MdClassPackage.Literals.COMMON_MODULE);
        when(model.getEngine()).thenReturn(engine);
        when(engine.getBackReferences((IBmObject)module)).thenReturn(List.of());

        ReferenceCollector collector = new ReferenceCollector(mock(IProject.class), model, (IBmObject)module,
            bound.limit(), bound, config);
        collector.collect(() -> null, project -> null);
        return collector;
    }

    private static EventSubscription subscription(String name, String value)
    {
        // Mockito's OSGi class loader cannot mock private nested interfaces. Only use public EDT types.
        EventSubscription subscription = mock(EventSubscription.class, withSettings().extraInterfaces(IBmObject.class));
        when(subscription.getName()).thenReturn(name);
        when(subscription.getHandler()).thenReturn(value);
        when(subscription.eClass()).thenReturn(MdClassPackage.Literals.EVENT_SUBSCRIPTION);
        return subscription;
    }

    private static ScheduledJob job(String name, String methodName)
    {
        ScheduledJob job = mock(ScheduledJob.class, withSettings().extraInterfaces(IBmObject.class));
        when(job.getName()).thenReturn(name);
        when(job.getMethodName()).thenReturn(methodName);
        when(job.eClass()).thenReturn(MdClassPackage.Literals.SCHEDULED_JOB);
        return job;
    }
}
