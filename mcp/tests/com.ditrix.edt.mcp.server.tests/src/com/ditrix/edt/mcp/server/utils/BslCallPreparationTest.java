/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static com.ditrix.edt.mcp.server.utils.BslCallTargetResolverTest.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.eclipse.xtext.nodemodel.impl.NodeModelBuilder;
import org.eclipse.xtext.nodemodel.util.NodeModelUtils;
import org.eclipse.xtext.parser.IParseResult;
import org.eclipse.xtext.parser.ParseResult;
import org.eclipse.xtext.service.OperationCanceledError;
import org.eclipse.xtext.util.CancelIndicator;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslContextDefFactory;
import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.FeatureEntry;
import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.resource.BslResource;
import com.ditrix.edt.mcp.server.utils.BslCallPreparation.Snapshot;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.Match;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver.Target;

/** Real in-memory ASTs, recording native preparation. Does not prove EDT's type inference. */
public class BslCallPreparationTest
{
    private static final String OBJECT = "Documents/QueryOrder/ObjectModule.bsl"; //$NON-NLS-1$
    private static final String MANAGER = "Documents/QueryOrder/ManagerModule.bsl"; //$NON-NLS-1$
    private static final String NAME = "Probe1094"; //$NON-NLS-1$
    private final BslCallTargetResolver empty = new BslCallTargetResolver((a, cancel) -> List.of());

    public static Invocation call(String receiver)
    {
        return call(receiver, NAME);
    }

    public static Invocation call(String receiver, String name)
    {
        return call(receiver, name, "", ""); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static Invocation call(String receiver, String name, String prefix, String suffix)
    {
        Invocation call = variableCall(receiver, name);
        Module module = moduleWithCall(call);
        var nodes = new NodeModelBuilder();
        String text = receiver + "." + name + "();"; //$NON-NLS-1$ //$NON-NLS-2$
        var root = nodes.newRootNode(prefix + text + suffix);
        var moduleNode = nodes.newCompositeNode(null, 0, root);
        nodes.newLeafNode(0, prefix.length(), null, true, null, moduleNode);
        var callNode = nodes.newCompositeNode(null, 0, moduleNode);
        nodes.newLeafNode(prefix.length(), text.length(), null, false, null, callNode);
        nodes.newLeafNode(prefix.length() + text.length(), suffix.length(), null, true, null, moduleNode);
        nodes.associateWithSemanticElement(moduleNode, module);
        nodes.associateWithSemanticElement(callNode, call);
        return call;
    }

    private static Module module(Invocation call)
    {
        return (Module)call.eResource().getContents().get(0);
    }

    private static Target target(String path)
    {
        return new Target(uri(path).appendFragment("//@methods.0"), NAME, path, true); //$NON-NLS-1$
    }

    private BslCallPreparation collect(Invocation call)
    {
        var preparation = new BslCallPreparation(empty);
        preparation.preparedCalls(module(call)).resolve(call, () -> false);
        return preparation;
    }

    /** Supplies detached native evidence to exercise the actual production scanners. */
    public static BslCallPreparation prepared(Invocation call, URI target)
    {
        var preparation = new BslCallPreparation(new BslCallTargetResolver((a, cancel) -> List.of()));
        preparation.preparedCalls(module(call)).resolve(call, () -> false);
        supplySemantics(preparation, call, target);
        return preparation;
    }

    /** Test-only native boundary for scanner orchestration tests; must run outside their host slice. */
    public static void supplySemantics(BslCallPreparation preparation, Invocation call, URI target)
    {
        preparation.runPending(() -> false, () -> false, snapshot -> Map.of(BslCallPreparation.site(call),
            new BslCallTargetResolver.SemanticTargets(Set.of(target), false, true)));
    }

    @Test
    public void bothDialectsPrepareOncePerSnapshotAcrossLevelsAndRetryExistingResolver()
    {
        for (String receiver : List.of("DocObject", "Объект")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Invocation original = call(receiver);
            Invocation fresh = call(receiver);
            var resource = new RecordingResource(module(fresh));
            var wrapper = BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
            wrapper.setSourceUri(target(OBJECT).uri());
            var entry = BslFactory.eINSTANCE.createFeatureEntry(); entry.setFeature(wrapper);
            var lookups = new AtomicInteger();
            var resolver = new BslCallTargetResolver((a, cancel) -> {
                lookups.incrementAndGet();
                return a.eResource() == resource && resource.links > 0 ? List.of(entry) : List.of();
            });
            var preparation = new BslCallPreparation(resolver);
            var snapshot = BslCallPreparation.snapshot(module(original));
            var resources = new ResourceSetImpl()
            {
                @Override public Resource createResource(URI uri)
                {
                    resource.setURI(uri); getResources().add(resource); return resource;
                }
            };
            var prepares = new AtomicInteger();
            for (int level = 0; level < 2; level++)
            {
                preparation.preparedCalls(module(original)).resolve(original, () -> false);
                preparation.runPending(() -> false, () -> false, key -> {
                    prepares.incrementAndGet(); assertEquals(snapshot, key);
                    return preparation.prepareResource(key, resources, () -> false);
                });
            }
            assertEquals(1, prepares.get()); assertEquals(1, resource.loads); assertEquals(1, resource.links);
            assertTrue(resource.deepAtLoad); assertTrue(resource.deepAtLink);
            assertTrue(resource.unloaded);
            assertSame(CancelIndicator.NullImpl, resource.getGlobalResourceOperationCancelIndicator());
            assertTrue(resources.getResources().isEmpty());
            assertTrue(lookups.get() >= 2);
            // The original, unprepared AST has no entries; prepared evidence must survive unload.
            var resolved = preparation.preparedCalls(module(original)).resolve(original, () -> false);
            assertEquals(Match.MATCH, resolved.match(target(OBJECT), false));
            assertEquals(Match.NO_MATCH, resolved.match(target(MANAGER), false));
        }
    }

    @Test
    public void preparedEvidenceRequiresTheSameSnapshotOffsetNameAndModule()
    {
        Invocation original = call("DocObject"); //$NON-NLS-1$
        var preparation = prepared(original, target(OBJECT).uri());
        assertEquals(Match.MATCH, preparation.preparedCalls(module(original)).resolve(original, () -> false)
            .match(target(OBJECT), false));
        Invocation changed = call("DifferentSource"); //$NON-NLS-1$
        assertEquals(Match.UNRESOLVED, preparation.preparedCalls(module(changed)).resolve(changed, () -> false)
            .match(target(OBJECT), false));
        original.eResource().setURI(uri("CommonModules/Other/Module.bsl")); //$NON-NLS-1$
        assertEquals(Match.UNRESOLVED, preparation.preparedCalls(module(original)).resolve(original, () -> false)
            .match(target(OBJECT), false));
    }

    @Test
    public void lineEndingOnlyChangesRejectPreparedEvidenceEvenAtTheSameCallCoordinates()
    {
        Invocation original = call("DocObject", NAME, "", "\r\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Invocation changed = call("DocObject", NAME, "", "\n"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(BslCallPreparation.site(original), BslCallPreparation.site(changed));
        assertNotEquals(BslCallPreparation.snapshot(module(original)), BslCallPreparation.snapshot(module(changed)));
        var preparation = prepared(original, target(OBJECT).uri());
        assertEquals(Match.UNRESOLVED, preparation.preparedCalls(module(changed)).resolve(changed, () -> false)
            .match(target(OBJECT), false));
    }

    @Test
    public void lineEndingOnlyChangesBeforeCallsRejectFreshResourceBeforeLinking()
    {
        for (String originalEol : List.of("\r\n", "\n")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String freshEol = originalEol.equals("\n") ? "\r\n" : "\n"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            Invocation original = call("DocObject", NAME, originalEol, ""); //$NON-NLS-1$ //$NON-NLS-2$
            Invocation fresh = call("DocObject", NAME, freshEol, ""); //$NON-NLS-1$ //$NON-NLS-2$
            assertNotEquals(BslCallPreparation.site(original).offset(), BslCallPreparation.site(fresh).offset());
            assertEquals(ContentHash.of(NodeModelUtils.getNode(original).getRootNode().getText()),
                ContentHash.of(NodeModelUtils.getNode(fresh).getRootNode().getText()));
            var resource = new RecordingResource(module(fresh));
            var resources = resourceSet(resource);
            assertTrue(new BslCallPreparation(empty).prepareResource(
                BslCallPreparation.snapshot(module(original)), resources, () -> false).isEmpty());
            assertEquals(0, resource.links);
            assertTrue(resource.unloaded);
            assertTrue(resources.getResources().isEmpty());
        }
    }

    @Test
    public void sameSnapshotCannotReuseEvidenceFromAnotherCallCoordinate()
    {
        Invocation call = call("DocObject"); //$NON-NLS-1$
        var site = BslCallPreparation.site(call);
        for (var wrong : List.of(
            new BslCallPreparation.Site(site.offset() + 1, site.length(), site.name()),
            new BslCallPreparation.Site(site.offset(), site.length() + 1, site.name()),
            new BslCallPreparation.Site(site.offset(), site.length(), "AnotherMethod"))) //$NON-NLS-1$
        {
            var preparation = collect(call);
            preparation.runPending(() -> false, () -> false, key -> Map.of(wrong,
                new BslCallTargetResolver.SemanticTargets(Set.of(target(OBJECT).uri()), false, true)));
            assertEquals(Match.UNRESOLVED, preparation.preparedCalls(module(call)).resolve(call, () -> false)
                .match(target(OBJECT), false));
        }
    }

    @Test
    public void freshNativeSemanticEvidenceWinsOverPreparedEvidence()
    {
        Invocation call = call("DocObject"); //$NON-NLS-1$
        AtomicBoolean ready = new AtomicBoolean();
        var wrapper = BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
        wrapper.setSourceUri(target(MANAGER).uri());
        var entry = BslFactory.eINSTANCE.createFeatureEntry(); entry.setFeature(wrapper);
        var resolver = new BslCallTargetResolver((a, cancel) -> ready.get() ? List.of(entry) : List.of());
        var preparation = new BslCallPreparation(resolver);
        preparation.preparedCalls(module(call)).resolve(call, () -> false);
        preparation.runPending(() -> false, () -> false, key -> Map.of(BslCallPreparation.site(call),
            new BslCallTargetResolver.SemanticTargets(Set.of(target(OBJECT).uri()), false, true)));
        ready.set(true);
        var result = preparation.preparedCalls(module(call)).resolve(call, () -> false);
        assertEquals(Match.MATCH, result.match(target(MANAGER), false));
        assertEquals(Match.NO_MATCH, result.match(target(OBJECT), false));
    }

    @Test
    public void semanticTargetsAvoidPreparation()
    {
        Invocation call = call("DocObject"); //$NON-NLS-1$
        var entry = BslFactory.eINSTANCE.createFeatureEntry();
        var wrapper = BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
        wrapper.setSourceUri(target(OBJECT).uri()); entry.setFeature(wrapper);
        var preparation = new BslCallPreparation(new BslCallTargetResolver((a, cancel) -> List.of(entry)));
        preparation.preparedCalls(module(call)).resolve(call, () -> false);
        preparation.runPending(() -> false, () -> { fail(); return false; }, key -> { fail(); return Map.of(); });
    }

    @Test
    public void mixedKnownAndUnknownSemanticEntriesStillQueuePreparation()
    {
        for (String receiver : List.of("DocObject", "Объект")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            // Cover missing URI, relative URI, absent fragment and an unrecognized feature.
            for (FeatureEntry unknown : List.of(sourceEntry(null),
                sourceEntry(URI.createURI("relative#method")), //$NON-NLS-1$
                sourceEntry(uri(OBJECT)), BslFactory.eINSTANCE.createFeatureEntry()))
            {
                Invocation call = call(receiver);
                var resolver = new BslCallTargetResolver((a, cancel) ->
                    List.of(sourceEntry(target(MANAGER).uri()), unknown));
                var preparation = new BslCallPreparation(resolver);
                var initial = preparation.preparedCalls(module(call)).resolve(call, () -> false);
                assertEquals(Match.MATCH, initial.match(target(MANAGER), false));
                assertEquals(Match.UNRESOLVED, initial.match(target(OBJECT), false));
                assertTrue(preparation.hasPending(module(call)));
                var attempts = new AtomicInteger();
                preparation.runPending(() -> false, () -> false, key -> {
                    attempts.incrementAndGet();
                    return Map.of(BslCallPreparation.site(call), new BslCallTargetResolver.SemanticTargets(
                        Set.of(target(OBJECT).uri(), target(MANAGER).uri()), false, true));
                });
                var prepared = preparation.preparedCalls(module(call)).resolve(call, () -> false);
                assertEquals(1, attempts.get());
                assertEquals(Match.MATCH, prepared.match(target(OBJECT), false));
                assertEquals(Match.MATCH, prepared.match(target(MANAGER), false));
                assertFalse(preparation.hasPending(module(call)));
            }
        }
    }

    private static FeatureEntry sourceEntry(URI uri)
    {
        var method = BslContextDefFactory.eINSTANCE.createBslContextDefMockMethod();
        method.setSourceUri(uri);
        var entry = BslFactory.eINSTANCE.createFeatureEntry();
        entry.setFeature(method);
        return entry;
    }

    @Test
    public void incompletePreparationPreservesKnownFastTargetsAndUnknownGaps()
    {
        var other = new Target(uri("CommonModules/Other/Module.bsl").appendFragment("m"), //$NON-NLS-1$ //$NON-NLS-2$
            NAME, "CommonModules/Other/Module.bsl", true); //$NON-NLS-1$
        for (var targets : List.of(new BslCallTargetResolver.SemanticTargets(Set.of(), false, false),
            new BslCallTargetResolver.SemanticTargets(Set.of(target(OBJECT).uri()), true, true)))
        {
            Invocation call = call("DocObject"); //$NON-NLS-1$
            var resolver = new BslCallTargetResolver((a, cancel) ->
                List.of(sourceEntry(target(MANAGER).uri()), sourceEntry(null)));
            var preparation = new BslCallPreparation(resolver);
            preparation.preparedCalls(module(call)).resolve(call, () -> false);
            preparation.runPending(() -> false, () -> false,
                key -> Map.of(BslCallPreparation.site(call), targets));
            var prepared = preparation.preparedCalls(module(call)).resolve(call, () -> false);
            assertEquals(Match.MATCH, prepared.match(target(MANAGER), false));
            assertEquals(targets.answered() ? Match.MATCH : Match.UNRESOLVED, prepared.match(target(OBJECT), false));
            assertEquals(Match.UNRESOLVED, prepared.match(other, false));
        }
    }

    @Test
    public void uiAndExpiredBudgetDoNotStartPreparation()
    {
        var preparation = collect(call("Объект")); //$NON-NLS-1$
        preparation.runPending(() -> true, () -> { fail(); return false; }, key -> { fail(); return Map.of(); });
        preparation.runPending(() -> false, () -> true, key -> { fail(); return Map.of(); });
    }

    @Test
    public void deadlineDuringPreparationDiscardsEvenAnExactTarget()
    {
        Invocation call = call("DocObject"); //$NON-NLS-1$
        var preparation = collect(call);
        AtomicBoolean expired = new AtomicBoolean();
        preparation.runPending(expired::get, () -> false, key -> {
            expired.set(true);
            return Map.of(BslCallPreparation.site(call),
                new BslCallTargetResolver.SemanticTargets(Set.of(target(OBJECT).uri()), false, true));
        });
        assertEquals(Match.UNRESOLVED, preparation.preparedCalls(module(call)).resolve(call, () -> false)
            .match(target(OBJECT), false));
    }

    @Test
    public void unknownReceiverRemainsUnresolvedAfterPreparation()
    {
        Invocation call = call("Receiver"); //$NON-NLS-1$
        var preparation = collect(call);
        preparation.runPending(() -> false, () -> false, key -> Map.of());
        assertEquals(Match.UNRESOLVED, preparation.preparedCalls(module(call)).resolve(call, () -> false)
            .match(target(OBJECT), false));
    }

    @Test
    public void changedDiskSnapshotAndCancellationAfterLoadNeverStartLinking()
    {
        for (boolean cancelAfterLoad : List.of(false, true))
        {
            Invocation original = call("DocObject"); //$NON-NLS-1$
            var snapshot = BslCallPreparation.snapshot(module(original));
            String receiver = cancelAfterLoad ? "DocObject" : "Changed"; //$NON-NLS-1$ //$NON-NLS-2$
            var resource = new RecordingResource(module(call(receiver)));
            AtomicBoolean expired = new AtomicBoolean();
            if (cancelAfterLoad) { resource.afterLoad = () -> expired.set(true); }
            var resources = resourceSet(resource);
            assertTrue(new BslCallPreparation(empty).prepareResource(snapshot, resources, expired::get).isEmpty());
            assertEquals(0, resource.links); assertTrue(resource.unloaded);
            assertTrue(resources.getResources().isEmpty());
        }
    }

    @Test
    public void deadlineAfterBmAdmissionDoesNotEvenCreateAResource()
    {
        var resources = new ResourceSetImpl()
        {
            @Override public Resource createResource(URI uri) { fail(); return null; }
        };
        assertTrue(new BslCallPreparation(empty).prepareResource(
            new Snapshot(uri(OBJECT), "unused"), resources, () -> true).isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void linkCancellationUnloadsOwnedResourcesBeforeEscaping()
    {
        Invocation original = call("DocObject"); //$NON-NLS-1$
        var snapshot = BslCallPreparation.snapshot(module(original));
        var resource = new RecordingResource(module(call("DocObject"))); //$NON-NLS-1$
        var resources = resourceSet(resource);
        resource.linkFailure = new OperationCanceledException();
        assertSame(resource.linkFailure, assertThrows(OperationCanceledException.class,
            () -> new BslCallPreparation(empty).prepareResource(snapshot, resources, () -> false)));
        assertTrue(resource.unloaded); assertTrue(resources.getResources().isEmpty());
        assertSame(CancelIndicator.NullImpl, resource.getGlobalResourceOperationCancelIndicator());
    }

    @Test
    public void deadlineCancellationDuringLoadLinkOrExtractionLeavesUnresolvedEvidence()
    {
        cancellationDuringPreparation(true, false);
        cancellationDuringPreparation(true, true);
    }

    @Test
    public void actualCancellationDuringLoadLinkOrExtractionEscapesAsOperationCanceledException()
    {
        cancellationDuringPreparation(false, false);
        cancellationDuringPreparation(false, true);
    }

    private void cancellationDuringPreparation(boolean deadline, boolean xtext)
    {
        for (int phase = 0; phase < 3; phase++)
        {
            Invocation original = call("DocObject"); //$NON-NLS-1$
            var resource = new RecordingResource(module(call("DocObject"))); //$NON-NLS-1$
            var resources = resourceSet(resource);
            var expired = new AtomicBoolean();
            var canceled = new OperationCanceledException();
            var error = new OperationCanceledError(canceled);
            Runnable cancel = () -> {
                expired.set(deadline);
                if (xtext) { throw error; }
                throw canceled;
            };
            boolean extraction = phase == 2;
            var resolver = new BslCallTargetResolver((access, signal) -> {
                if (extraction && access.eResource() == resource) { cancel.run(); }
                return List.of();
            });
            var preparation = new BslCallPreparation(resolver);
            preparation.preparedCalls(module(original)).resolve(original, () -> false);
            if (phase == 0) { resource.afterLoad = cancel; }
            if (phase == 1) { resource.beforeLink = cancel; }
            Runnable prepare = () -> preparation.runPending(expired::get, () -> false,
                key -> preparation.prepareResource(key, resources, expired::get));
            if (deadline)
            {
                prepare.run();
                assertTrue(expired.get());
                assertEquals(Match.UNRESOLVED,
                    preparation.preparedCalls(module(original)).resolve(original, () -> false)
                        .match(target(OBJECT), false));
                assertFalse(preparation.hasPending(module(original)));
            }
            else
            {
                var actual = assertThrows(OperationCanceledException.class, prepare::run);
                assertSame(xtext ? error : canceled, xtext ? actual.getCause() : actual);
            }
            assertTrue(resource.unloaded);
            assertTrue(resources.getResources().isEmpty());
            assertSame(CancelIndicator.NullImpl, resource.getGlobalResourceOperationCancelIndicator());
        }
    }

    @Test
    public void xtextCancellationOutsideResourceLoadingAlsoHonorsDeadlineAndInterruption()
    {
        for (boolean interrupted : List.of(false, true))
        {
            var preparation = collect(call("DocObject")); //$NON-NLS-1$
            var expired = new AtomicBoolean();
            var error = new OperationCanceledError(new OperationCanceledException());
            Runnable prepare = () -> preparation.runPending(expired::get, () -> false, key -> {
                expired.set(true);
                if (interrupted) { Thread.currentThread().interrupt(); }
                throw error;
            });
            try
            {
                if (interrupted)
                {
                    assertThrows(OperationCanceledException.class, prepare::run);
                    assertTrue(Thread.currentThread().isInterrupted());
                }
                else { prepare.run(); }
            }
            finally { Thread.interrupted(); }
        }
        var preparation = collect(call("DocObject")); //$NON-NLS-1$
        var error = new OperationCanceledError(new OperationCanceledException());
        assertSame(error, assertThrows(OperationCanceledException.class,
            () -> preparation.runPending(() -> false, () -> false, key -> { throw error; })).getCause());
    }

    @Test
    public void nonCancellationErrorEscapesAfterOwnedResourcesAreUnloaded()
    {
        var preparation = collect(call("DocObject")); //$NON-NLS-1$
        var resource = new RecordingResource(module(call("DocObject"))); //$NON-NLS-1$
        var resources = resourceSet(resource);
        var error = new AssertionError();
        resource.beforeLink = () -> { throw error; };
        assertSame(error, assertThrows(AssertionError.class,
            () -> preparation.runPending(() -> false, () -> false,
                key -> preparation.prepareResource(key, resources, () -> false))));
        assertTrue(resource.unloaded);
        assertTrue(resources.getResources().isEmpty());
        assertSame(CancelIndicator.NullImpl, resource.getGlobalResourceOperationCancelIndicator());
    }

    /** The raw grammar flags every method whose last statement has no semicolon; EDT keeps no error for it. */
    @Test
    public void aModuleEdtAcceptsIsPreparedAlthoughTheRawGrammarFlagsIt()
    {
        var resource = new RecordingResource(module(call("DocObject"))); //$NON-NLS-1$
        resource.rawSyntaxErrors = true;
        var snapshot = BslCallPreparation.snapshot(module(call("DocObject"))); //$NON-NLS-1$
        assertEquals(1, new BslCallPreparation(empty)
            .prepareResource(snapshot, resourceSet(resource), () -> false).size());
        assertEquals(1, resource.links);
    }

    private static ResourceSetImpl resourceSet(RecordingResource resource)
    {
        return new ResourceSetImpl()
        {
            @Override public Resource createResource(URI uri)
            {
                resource.setURI(uri); getResources().add(resource); return resource;
            }
        };
    }

    @Test
    public void cancellationAndRestartEscapeInsteadOfPublishingACompleteNegative()
    {
        var preparation = collect(call("DocObject")); //$NON-NLS-1$
        assertThrows(OperationCanceledException.class, () -> preparation.runPending(() -> false, () -> false,
            key -> { throw new OperationCanceledException(); }));
        var restarting = collect(call("DocObject")); //$NON-NLS-1$
        var failure = HeadlessReadFixture.restartNpe();
        assertSame(failure, assertThrows(NullPointerException.class,
            () -> restarting.runPending(() -> false, () -> false, key -> { throw failure; })));
        Thread.currentThread().interrupt();
        try
        {
            assertThrows(OperationCanceledException.class,
                () -> collect(call("DocObject"))); //$NON-NLS-1$
            assertTrue(Thread.currentThread().isInterrupted());
        }
        finally { Thread.interrupted(); }
    }

    private static final class RecordingResource extends BslResource
    {
        final Module module;
        int loads;
        int links;
        boolean deepAtLoad;
        boolean deepAtLink;
        boolean unloaded;
        Runnable afterLoad = () -> { };
        Runnable beforeLink = () -> { };
        RuntimeException linkFailure;
        boolean rawSyntaxErrors;

        RecordingResource(Module module) { this.module = module; }

        @Override public void load(Map<?, ?> options)
        {
            loads++; deepAtLoad = isDeepAnalysing();
            assertNotNull(getGlobalResourceOperationCancelIndicator());
            getContents().add(module); setLoaded(true);
            afterLoad.run();
        }

        @Override public IParseResult getParseResult()
        {
            return new ParseResult(module, NodeModelUtils.getNode(module).getRootNode(), rawSyntaxErrors);
        }

        @Override public void resolveLazyCrossReferences(CancelIndicator cancel)
        {
            assertFalse(cancel.isCanceled()); links++; deepAtLink = isDeepAnalysing();
            beforeLink.run();
            if (linkFailure != null) { throw linkFailure; }
        }

        @Override protected void doUnload() { unloaded = true; }
    }
}
