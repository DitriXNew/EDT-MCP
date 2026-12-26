/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.util.IAcceptor;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.bm.xtext.IResourceDescriptionRepository;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.Progress;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceCollector;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;

/** Issue #1651: a budget that ends before the walk reaches a referring module must not answer 0 references. */
public class MetadataReferenceServiceLikelyModulesTest
{
    private static final String FQN = "CommonModule.Calc"; //$NON-NLS-1$
    private static final URI USER_1 = module("User1"); //$NON-NLS-1$
    private static final URI USER_2 = module("User2"); //$NON-NLS-1$

    private final AtomicLong now = new AtomicLong();
    private final List<String> walks = new ArrayList<>();
    private final CommonModule target = commonModule();
    private Runnable fullWalk = () -> { };
    private Runnable afterReferences = () -> { };
    private final IResourceServiceProvider provider = mock(IResourceServiceProvider.class);

    /** A full walk over 1000 unrelated modules at 10 ms each before the two that refer to the target. */
    private final BslReferenceSearch.Finder finder = new BslReferenceSearch.Finder()
    {
        @Override
        public void findReferences(Iterable<URI> targets, Iterable<URI> sources,
            IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor)
        {
            walks.add("scoped " + sources); //$NON-NLS-1$
            sources.forEach(source -> refer(source, acceptor));
        }

        @Override
        public void findAllReferences(Iterable<URI> targets, IAcceptor<IReferenceDescription> acceptor,
            IProgressMonitor monitor)
        {
            walks.add("all"); //$NON-NLS-1$
            fullWalk.run();
            for (int i = 0; i < 1000; i++)
            {
                if (monitor.isCanceled())
                {
                    throw new OperationCanceledException();
                }
                now.addAndGet(10_000_000L);
            }
            refer(USER_1, acceptor);
            refer(USER_2, acceptor);
            afterReferences.run();
        }

        private void refer(URI source, IAcceptor<IReferenceDescription> acceptor)
        {
            IReferenceDescription description = mock(IReferenceDescription.class);
            when(description.getSourceEObjectUri()).thenReturn(source.appendFragment("/0")); //$NON-NLS-1$
            acceptor.accept(description);
        }
    };

    private static URI module(String name)
    {
        return URI.createPlatformResourceURI("/Shop/src/CommonModules/" + name + "/Module.bsl", true); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static CommonModule commonModule()
    {
        CommonModule module = MdClassFactory.eINSTANCE.createCommonModule();
        module.setName("Calc"); //$NON-NLS-1$
        new ResourceImpl(URI.createURI("bm://Shop/CommonModule.Calc")).getContents().add(module); //$NON-NLS-1$
        return module;
    }

    private void indexUses(URI... modules)
    {
        List<IResourceDescription> uses = new ArrayList<>();
        for (URI module : modules)
        {
            IResourceDescription description = mock(IResourceDescription.class);
            when(description.getURI()).thenReturn(module);
            uses.add(description);
        }
        IResourceDescriptionRepository repository = mock(IResourceDescriptionRepository.class);
        when(repository.getResourceDescriptionsByImportedName(
            org.mockito.ArgumentMatchers.eq(LikelyReferrers.usedName("Shop", "Calc")), //$NON-NLS-1$ //$NON-NLS-2$
            org.mockito.ArgumentMatchers.any(IProject.class))).thenReturn(uses);
        when(provider.get(IResourceDescriptionRepository.class)).thenReturn(repository);
    }

    private ReferenceCollector search(ReferenceSearchBound bound) throws Exception
    {
        ReferenceCollector collector =
            new ReferenceCollector(project("Shop"), mock(IBmModel.class), (IBmObject)target, bound.limit(), bound)
            {
                @Override
                int resolveLine(URI sourceUri)
                {
                    return 7;
                }
            };
        Map<String, ProjectState> readiness = new LinkedHashMap<>();
        readiness.put("Shop", ProjectState.READY); //$NON-NLS-1$
        var scope = MetadataReferenceServiceScanGapTest.snapshot(readiness);
        collector.collectBslReferences((IBmObject)target, () -> new BslReferenceSearch(provider, finder),
            searched -> scope);
        return collector;
    }

    @Test
    public void aBudgetThatEndsInTheFullWalkKeepsTheModulesThatUseTheModuleByName() throws Exception
    {
        indexUses(USER_1, USER_2);
        ReferenceSearchBound bound = ReferenceSearchBound.of(20, 45_000L / 10, now::get);

        String report = MetadataReferenceService.formatOutput(FQN, search(bound));

        assertEquals(List.of("scoped [" + USER_1 + ", " + USER_2 + "]", "all"), walks); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(ReferenceSearchBound.StopReason.TIME_BUDGET, bound.stopReason());
        assertTrue(report, report.contains("**References shown:** 2\n")); //$NON-NLS-1$
        assertTrue(report, report.contains(MetadataReferenceService.timeBudgetStopNote(4_500L, 2)));
        assertTrue(report, report.contains("- CommonModule.User1 Module [Line 7]\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User2 Module [Line 7]\n")); //$NON-NLS-1$
    }

    @Test
    public void theFullWalkAddsWhatTheUsedNamesMissAndRepeatsNothing() throws Exception
    {
        indexUses(USER_1);
        ReferenceSearchBound bound = ReferenceSearchBound.of(20, 60_000L, now::get);

        String report = MetadataReferenceService.formatOutput(FQN, search(bound));

        assertEquals(List.of("scoped [" + USER_1 + "]", "all"), walks); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(bound.isStopped());
        assertTrue(report, report.contains("**Total references found:** 2\n")); //$NON-NLS-1$
    }

    @Test
    public void anIndexWithoutTheRepositoryIsSearchedByTheFullWalkAlone() throws Exception
    {
        String report = MetadataReferenceService.formatOutput(FQN,
            search(ReferenceSearchBound.of(20, 60_000L, now::get)));

        assertEquals(List.of("all"), walks); //$NON-NLS-1$
        assertTrue(report, report.contains("**Total references found:** 2\n")); //$NON-NLS-1$
    }

    @Test
    public void aCancelledSearchStopsAndSaysSo() throws Exception
    {
        ReferenceSearchBound bound =
            ReferenceSearchBound.of(20, 60_000L, now::get, () -> now.get() >= 50_000_000L);

        String report = MetadataReferenceService.formatOutput(FQN, search(bound));

        assertEquals(50_000_000L, now.get());
        assertEquals(ReferenceSearchBound.StopReason.CANCELLED, bound.stopReason());
        assertTrue(report, report.contains("**References shown:** 0\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("**Search stopped early:** it was cancelled, so more references may exist")); //$NON-NLS-1$
        assertFalse(report, report.contains("time budget")); //$NON-NLS-1$
    }

    /** The interrupt of a cancellation can end the walk by an exception before the bound is polled again. */
    @Test
    public void aCancellationThatInterruptsTheWalkKeepsTheRowsFound() throws Exception
    {
        indexUses(USER_1);
        AtomicBoolean cancelled = new AtomicBoolean();
        fullWalk = () -> {
            cancelled.set(true);
            throw new IllegalStateException("interrupted"); //$NON-NLS-1$
        };

        ReferenceCollector collector = search(ReferenceSearchBound.of(20, 60_000L, now::get, cancelled::get));

        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains("**References shown:** 1\n\n" + MetadataReferenceService.cancelStopNote(false))); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User1 Module [Line 7]\n")); //$NON-NLS-1$
        assertFalse(report, report.contains("**Scan incomplete:**")); //$NON-NLS-1$
    }

    @Test
    public void aCancellationBeforeTheLinesAreReadNamesTheModulesAndNoBudget() throws Exception
    {
        AtomicBoolean cancelled = new AtomicBoolean();
        afterReferences = () -> cancelled.set(true);

        String report = MetadataReferenceService.formatOutput(FQN,
            search(ReferenceSearchBound.of(20, 60_000L, now::get, cancelled::get)));

        assertTrue(report, report.contains("**References shown:** 2\n\n" + MetadataReferenceService.cancelStopNote(true))); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User1 Module [line not resolved]\n")); //$NON-NLS-1$
        assertFalse(report, report.contains("time budget")); //$NON-NLS-1$
    }

    /** The lookups for every pair of projects poll the bound: one that ran out starts no other lookup. */
    @Test
    public void aBudgetThatEndsInALookupStartsNoOther() throws Exception
    {
        IResourceDescriptionRepository repository = mock(IResourceDescriptionRepository.class);
        ReferenceSearchBound bound = ReferenceSearchBound.of(20, 1_000L, now::get);
        List<String> lookups = new ArrayList<>();
        when(repository.getResourceDescriptionsByImportedName(any(),
            any())).thenAnswer(call -> {
                lookups.add(((IProject)call.getArgument(1)).getName());
                now.addAndGet(1_000_000_000L);
                return List.of();
            });

        assertThrows(OperationCanceledException.class, () -> LikelyReferrers.of(repository, "Calc", //$NON-NLS-1$
            List.of(project("Shop"), project("Shop.ext")), bound.monitor(() -> 0))); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(List.of("Shop"), lookups); //$NON-NLS-1$
        assertEquals(ReferenceSearchBound.StopReason.TIME_BUDGET, bound.stopReason());

        now.set(0);
        when(provider.get(IResourceDescriptionRepository.class)).thenReturn(repository);
        ReferenceSearchBound whole = ReferenceSearchBound.of(20, 1_000L, now::get);
        String report = MetadataReferenceService.formatOutput(FQN, search(whole));
        assertEquals("the full walk does not start either", List.of(), walks); //$NON-NLS-1$
        assertTrue(report, report.contains(MetadataReferenceService.timeBudgetStopNote(1_000L, 0)));
    }

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    @Test
    public void theProgressReportListsTheRowsFoundSoFarAndClaimsNoTotal() throws Exception
    {
        Progress progress = new Progress();
        assertEquals("# References to CommonModule.Calc\n\n**References found so far:** 0\n\nNOTE\n\n" //$NON-NLS-1$
            + "No references found yet.\n", progress.report(FQN, "NOTE")); //$NON-NLS-1$ //$NON-NLS-2$

        indexUses(USER_1);
        progress.collector = search(ReferenceSearchBound.of(20, 4_500L, now::get));

        String report = progress.report(FQN, "NOTE"); //$NON-NLS-1$
        assertTrue(report, report.startsWith("# References to CommonModule.Calc\n\n**References found so far:** 1\n\nNOTE\n\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.User1 Module [Line 7]\n")); //$NON-NLS-1$
        assertFalse(report, report.contains("Total")); //$NON-NLS-1$
    }

    @Test
    public void theUsedNameIsTheLowerCaseUriOfTheModuleTextWithoutItsExtension()
    {
        assertEquals(List.of("platform:/resource/shop/src/commonmodules/calc/module"), //$NON-NLS-1$
            LikelyReferrers.usedName("Shop", "Calc").getSegments()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("platform:/resource/shop/src/commonmodules/\u043e\u0431\u0449\u0438\u0439/module"), //$NON-NLS-1$
            LikelyReferrers.usedName("Shop", "\u041e\u0431\u0449\u0438\u0439").getSegments()); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
