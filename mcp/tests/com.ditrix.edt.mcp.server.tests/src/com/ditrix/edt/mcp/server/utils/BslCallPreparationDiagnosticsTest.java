/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.nodemodel.impl.NodeModelBuilder;
import org.eclipse.xtext.util.CancelIndicator;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslContextDefFactory;
import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.resource.BslResource;
import com.ditrix.edt.mcp.server.utils.BslCallPreparationDiagnostics.Mode;
import com.ditrix.edt.mcp.server.utils.BslCallPreparationDiagnostics.Site;

/** Pure orchestration tests; native type inference and BM scheduling require the stand. */
public class BslCallPreparationDiagnosticsTest
{
    private final BslCallTargetResolver empty = new BslCallTargetResolver((a, cancel) -> List.of());

    private static Invocation call(String receiver, String name)
    {
        Invocation call = BslCallTargetResolverTest.variableCall(receiver, name);
        BslCallTargetResolverTest.moduleWithCall(call);
        String source = receiver + "." + name + "();"; //$NON-NLS-1$ //$NON-NLS-2$
        var nodes = new NodeModelBuilder();
        var root = nodes.newRootNode(source);
        var node = nodes.newCompositeNode(null, 0, root);
        nodes.newLeafNode(0, source.length(), null, false, null, node);
        nodes.associateWithSemanticElement(node, call);
        return call;
    }

    private BslCallPreparationDiagnostics capture(Invocation call)
    {
        var diagnostics = new BslCallPreparationDiagnostics();
        diagnostics.capture(call, empty.resolve(call, () -> false));
        return diagnostics;
    }

    private static List<Site> sites(BslCallPreparationDiagnostics diagnostics)
    {
        List<Site> result = new ArrayList<>();
        diagnostics.runMatrix(() -> false, () -> false, (site, mode) -> result.add(site), message -> { });
        return result;
    }

    @Test
    public void defaultGateIsOnly1094AndOnlyMissingSemanticTargets()
    {
        assertTrue(sites(capture(call("DocObject", "DoWork"))).isEmpty()); //$NON-NLS-1$ //$NON-NLS-2$
        Invocation call = call("DocObject", "Probe1094"); //$NON-NLS-1$ //$NON-NLS-2$
        var wrapper = BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
        wrapper.setSourceUri(BslCallTargetResolverTest.uri("Documents/X/ObjectModule.bsl") //$NON-NLS-1$
            .appendFragment("//@methods.0")); //$NON-NLS-1$
        var entry = BslFactory.eINSTANCE.createFeatureEntry();
        entry.setFeature(wrapper);
        var resolver = new BslCallTargetResolver((a, cancel) -> List.of(entry));
        var resolved = resolver.resolve(call, () -> false);
        assertTrue(resolved.hasSemanticTarget());
        var diagnostics = new BslCallPreparationDiagnostics();
        diagnostics.capture(call, resolved);
        assertTrue(sites(diagnostics).isEmpty());
    }

    @Test
    public void bothDialectsExportOnlyStableCoordinatesAndDeduplicateAcrossLevels()
    {
        for (String receiver : List.of("DocObject", "Объект")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Invocation call = call(receiver, "Probe1094"); //$NON-NLS-1$
            var diagnostics = capture(call);
            diagnostics.capture(call, empty.resolve(call, () -> false));
            List<Site> sites = sites(diagnostics);
            assertEquals(3, sites.size());
            Site site = sites.get(0);
            assertEquals(EcoreUtil.getURI(call), site.invocationUri());
            assertEquals(0, site.offset());
            assertEquals("Probe1094", site.name()); //$NON-NLS-1$
            assertEquals(ContentHash.of(receiver + ".Probe1094();"), site.snapshot()); //$NON-NLS-1$
            // The deferred descriptor is independent of the original live AST.
            call.getMethodAccess().setName("Changed"); //$NON-NLS-1$
            call.eResource().getContents().clear();
            assertEquals(site, sites(diagnostics).get(0));
        }
    }

    @Test
    public void missingNodeAndStaticAccessDoNotSchedulePreparation()
    {
        Invocation call = BslCallTargetResolverTest.variableCall("DocObject", "Probe1094"); //$NON-NLS-1$ //$NON-NLS-2$
        BslCallTargetResolverTest.moduleWithCall(call);
        assertTrue(sites(capture(call)).isEmpty());
        var local = BslFactory.eINSTANCE.createStaticFeatureAccess();
        local.setName("Probe1094"); //$NON-NLS-1$
        call = call("DocObject", "Probe1094"); //$NON-NLS-1$ //$NON-NLS-2$
        call.setMethodAccess(local);
        assertTrue(sites(capture(call)).isEmpty());
    }

    @Test
    public void matrixRunsEveryModeInOrderAndContinuesAfterDiagnosticFailures()
    {
        var diagnostics = capture(call("DocObject", "Probe1094")); //$NON-NLS-1$ //$NON-NLS-2$
        List<Mode> modes = new ArrayList<>();
        List<String> log = new ArrayList<>();
        diagnostics.runMatrix(() -> false, () -> false, (site, mode) -> {
            modes.add(mode);
            if (mode == Mode.RESOLVE)
            {
                throw new OperationCanceledException("Diagnostic only"); //$NON-NLS-1$
            }
        }, log::add);
        assertEquals(List.of(Mode.LOAD_ONLY, Mode.RESOLVE, Mode.DEEP_RESOLVE), modes);
        assertEquals(1, log.size());
        assertTrue(log.get(0), log.get(0).contains("mode=RESOLVE")); //$NON-NLS-1$
    }

    @Test
    public void uiGuardNeverQueuesOrWaitsForLinking()
    {
        var diagnostics = capture(call("Объект", "Probe1094")); //$NON-NLS-1$ //$NON-NLS-2$
        List<String> log = new ArrayList<>();
        diagnostics.runMatrix(() -> false, () -> true, (site, mode) -> fail(), log::add);
        assertEquals(1, log.size());
        assertTrue(log.get(0), log.get(0).contains("skipped=UI-thread")); //$NON-NLS-1$
    }

    @Test
    public void deadlineIsCheckedBetweenCellsAndInterruptIsPreserved()
    {
        var diagnostics = capture(call("DocObject", "Probe1094")); //$NON-NLS-1$ //$NON-NLS-2$
        AtomicBoolean expired = new AtomicBoolean();
        List<Mode> modes = new ArrayList<>();
        List<String> log = new ArrayList<>();
        diagnostics.runMatrix(expired::get, () -> false, (site, mode) -> {
            modes.add(mode);
            expired.set(true);
        }, log::add);
        assertEquals(List.of(Mode.LOAD_ONLY), modes);
        assertTrue(log.get(0), log.get(0).contains("skipped=budget-or-cancel")); //$NON-NLS-1$
        Thread.currentThread().interrupt();
        try
        {
            diagnostics.runMatrix(() -> false, () -> false, (site, mode) -> fail(), log::add);
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test
    public void emptyQueueDoesNotInspectUiOrBm()
    {
        new BslCallPreparationDiagnostics().runMatrix(() -> { fail(); return true; },
            () -> { fail(); return true; }, (site, mode) -> fail(), message -> fail());
    }

    @Test
    public void freshModeConfigurationPrecedesLinkingAndPassesCancellation()
    {
        for (Mode mode : Mode.values())
        {
            RecordingResource resource = new RecordingResource();
            AtomicBoolean canceled = new AtomicBoolean();
            CancelIndicator cancel = canceled::get;
            BslCallPreparationDiagnostics.configure(resource, mode, cancel);
            assertEquals(mode == Mode.DEEP_RESOLVE, resource.isDeepAnalysing());
            assertSame(cancel, resource.getGlobalResourceOperationCancelIndicator());
            BslCallPreparationDiagnostics.prepare(resource, mode, cancel);
            assertEquals(mode == Mode.LOAD_ONLY ? 0 : 1, resource.links);
            assertEquals(mode == Mode.DEEP_RESOLVE, resource.deepAtLink || resource.isDeepAnalysing());
            if (mode != Mode.LOAD_ONLY)
            {
                assertSame(cancel, resource.cancel);
            }
            canceled.set(true);
            BslCallPreparationDiagnostics.prepare(resource, mode, cancel);
            assertEquals(mode == Mode.LOAD_ONLY ? 0 : 1, resource.links);
            resource.resetGlobalResourceOperationCancelIndicator();
        }
    }

    private static final class RecordingResource extends BslResource
    {
        int links;
        boolean deepAtLink;
        CancelIndicator cancel;

        @Override
        public void resolveLazyCrossReferences(CancelIndicator indicator)
        {
            links++;
            deepAtLink = isDeepAnalysing();
            cancel = indicator;
        }
    }
}
