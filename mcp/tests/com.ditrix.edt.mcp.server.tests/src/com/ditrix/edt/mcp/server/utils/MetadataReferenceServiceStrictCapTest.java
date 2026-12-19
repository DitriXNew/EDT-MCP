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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.util.IAcceptor;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceCollector;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceScanResult;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;

/** A strict scan that filled its retention cap is not complete: a later BSL caller was dropped (#1371). */
public class MetadataReferenceServiceStrictCapTest
{
    private static final String PROJECT = "TestConfiguration"; //$NON-NLS-1$
    private static final String EXTERNAL = "CommonModules/CalcUser/Module.bsl"; //$NON-NLS-1$

    @Test
    public void aFullCapReportsTheScanIncompleteInsteadOfDroppingTheCallerSilently()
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
    public void aScanBelowTheCapStaysComplete()
    {
        ReferenceScanResult result = scan(List.of("CommonModules/Calc/Module.bsl", EXTERNAL)); //$NON-NLS-1$

        assertEquals(2, result.refs.size());
        assertTrue(result.complete);
    }

    private static ReferenceScanResult scan(List<String> sources)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(PROJECT);
        CommonModule target = MdClassFactory.eINSTANCE.createCommonModule();
        target.setName("Calc"); //$NON-NLS-1$
        new ResourceImpl(URI.createURI("bm://" + PROJECT + "/CommonModule.Calc")).getContents().add(target); //$NON-NLS-1$ //$NON-NLS-2$
        IBmModel model = mock(IBmModel.class);
        when(model.getEngine()).thenReturn(mock(IBmEngine.class));
        ReferenceCollector collector = new ReferenceCollector(project, model, (IBmObject)target, 100)
        {
            @Override
            int resolveLine(URI sourceUri)
            {
                return 7;
            }
        };
        Map<String, ProjectState> readiness = new LinkedHashMap<>();
        readiness.put(PROJECT, ProjectState.READY);
        var snapshot = MetadataReferenceServiceScanGapTest.snapshot(readiness);
        collector.collect(() -> new BslReferenceSearch(mock(IResourceServiceProvider.class), new Finder(sources)),
            scope -> snapshot);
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
