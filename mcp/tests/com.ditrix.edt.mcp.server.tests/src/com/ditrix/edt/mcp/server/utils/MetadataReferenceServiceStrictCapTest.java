/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.util.IAcceptor;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceCollector;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceScanResult;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;

/** A strict scan that filled its retention cap is not complete: a later BSL caller was dropped (#1371). */
public class MetadataReferenceServiceStrictCapTest
{
    private static final String PROJECT = "TestConfiguration"; //$NON-NLS-1$
    private static final String EXTERNAL = "CommonModules/CalcUser/Module.bsl"; //$NON-NLS-1$

    @Test
    public void aFullCapReportsTheScanIncompleteInsteadOfDroppingTheCallerSilently() throws Exception
    {
        List<String> sources = new ArrayList<>();
        for (int i = 0; i < 1000; i++)
        {
            sources.add("CommonModules/Calc/Part" + i + "/Module.bsl"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        sources.add(EXTERNAL);

        ReferenceScanResult result = scan(sources);

        assertEquals(1000, result.refs.size());
        assertTrue(result.refs.stream().noneMatch(ref -> EXTERNAL.equals(ref.sourcePath)));
        assertFalse("the caller after the cap was dropped, so the scan is not complete", result.complete); //$NON-NLS-1$
    }

    @Test
    public void aScanBelowTheCapStaysComplete() throws Exception
    {
        ReferenceScanResult result = scan(List.of("CommonModules/Calc/Module.bsl", EXTERNAL)); //$NON-NLS-1$

        assertEquals(2, result.refs.size());
        assertTrue(result.complete);
    }

    @Test
    public void theStrictResultNamesWhereChecksAreSkippedAndAClonePlanDisclosesThem() throws Exception
    {
        SkippedChecks skipped = new SkippedChecks(false, List.of(PROJECT));
        ReferenceScanResult result = scan(List.of(EXTERNAL), skipped);
        assertTrue(result.complete);
        assertEquals(skipped, result.skippedChecks);

        List<String> warnings = new ArrayList<>();
        MetadataClonePlan.addSkippedChecksWarning(warnings, result);
        assertEquals(List.of(skipped.referencesNote()), warnings);
        assertFalse("the plan must not call the scan complete", MetadataClonePlan.scanComplete(result)); //$NON-NLS-1$

        ReferenceScanResult checked = scan(List.of(EXTERNAL));
        warnings.clear();
        MetadataClonePlan.addSkippedChecksWarning(warnings, checked);
        assertEquals(List.of(), warnings);
        assertTrue(MetadataClonePlan.scanComplete(checked));
    }

    private static ReferenceScanResult scan(List<String> sources) throws Exception
    {
        return scan(sources, SkippedChecks.NONE);
    }

    private static ReferenceScanResult scan(List<String> sources, SkippedChecks skipped) throws Exception
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(PROJECT);
        // A plain EObject target, as in MetadataReferenceServiceScanOutcomeNoteTest: its BSL step completes headless.
        IBmObject target = mock(IBmObject.class, withSettings().extraInterfaces(InternalEObject.class));
        when(target.eClass()).thenReturn(EcorePackage.Literals.EOBJECT);
        IBmModel model = mock(IBmModel.class);
        when(model.getEngine()).thenReturn(mock(IBmEngine.class));
        ReferenceCollector collector = new ReferenceCollector(project, model, target, 100)
        {
            @Override
            int resolveLine(URI sourceUri)
            {
                return 7;
            }
        };
        Map<String, ProjectState> readiness = MetadataReferenceServiceScanGapTest.readiness();
        readiness.put("ExternalObjects", ProjectState.READY); //$NON-NLS-1$
        var snapshot = MetadataReferenceServiceScanGapTest.snapshot(readiness, "TestConfiguration.tests"); //$NON-NLS-1$
        collector.collectBslReferences(target,
            () -> new BslReferenceSearch(mock(IResourceServiceProvider.class), new Finder(sources)), scope -> snapshot,
            scope -> skipped);
        assertTrue("the BSL step itself ran to completion", collector.isBslScanComplete()); //$NON-NLS-1$
        return MetadataReferenceService.strictResult(collector);
    }

    /** Reports one reference per source path, in order. */
    private static final class Finder implements BslReferenceSearch.Finder
    {
        private final List<String> sources;

        Finder(List<String> sources)
        {
            this.sources = sources;
        }

        @Override
        public void findReferences(Iterable<URI> targetUris, Iterable<URI> sourceUris,
            IAcceptor<IReferenceDescription> acceptor, IProgressMonitor monitor)
        {
            findAllReferences(targetUris, acceptor, monitor);
        }

        @Override
        public void findAllReferences(Iterable<URI> targetUris, IAcceptor<IReferenceDescription> acceptor,
            IProgressMonitor monitor)
        {
            for (String source : sources)
            {
                IReferenceDescription description = mock(IReferenceDescription.class);
                when(description.getSourceEObjectUri()).thenReturn(URI
                    .createPlatformResourceURI("/" + PROJECT + "/src/" + source, true).appendFragment("//@methods.0")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                acceptor.accept(description);
            }
        }
    }
}
