/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.emf.common.util.ECollections;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.eclipse.xtext.util.IAcceptor;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.md.extension.adopt.IModelObjectAdopter;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceCollector;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;

/** An extension's adopted object is searched for BSL callers from its base project (#1373). */
public class MetadataReferenceServiceAdoptedCopyTest
{
    private static final String FQN = "CommonModule.Calc"; //$NON-NLS-1$
    private static final String BASE = "TestConfiguration"; //$NON-NLS-1$
    private static final String EXTENSION = "TestConfiguration.tests"; //$NON-NLS-1$
    private static final String BASE_CALLER = "/" + BASE + "/src/CommonModules/P7CalcUser/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
    private static final String EXT_CALLER = "/" + EXTENSION + "/src/CommonModules/tests_SampleTests/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$

    @Test
    public void theBasePassListsBaseCallersWithTheirProjectAndNamesTheAdoptedCopy() throws Exception
    {
        IProject extension = project(EXTENSION);
        IProject base = project(BASE);
        CommonModule adopted = mock(CommonModule.class, withSettings().extraInterfaces(IBmObject.class));
        when(adopted.eClass()).thenReturn(MdClassPackage.Literals.COMMON_MODULE);
        CommonModule baseObject = module("bm://" + BASE + "/CommonModule.Calc"); //$NON-NLS-1$ //$NON-NLS-2$
        ReferenceCollector collector = new FixedLineCollector(extension, adopted);
        collector.bslFromBase = true;
        collector.collect(() -> {
            throw new AssertionError("the extension pass leaves the BSL step to the base pass"); //$NON-NLS-1$
        }, project -> {
            throw new AssertionError("the extension pass samples no BSL scope"); //$NON-NLS-1$
        });

        Finder finder = new Finder(List.of(BASE_CALLER, EXT_CALLER));
        List<String> scopes = new ArrayList<>();
        Map<String, ProjectState> readiness = new LinkedHashMap<>();
        readiness.put(BASE, ProjectState.READY);
        readiness.put(EXTENSION, ProjectState.READY);
        var snapshot = MetadataReferenceServiceScanGapTest.snapshot(readiness);
        collector.collectBslReferencesFromBase(base, (IBmObject)baseObject,
            () -> new BslReferenceSearch(mock(IResourceServiceProvider.class), finder),
            project -> {
                scopes.add(project.getName());
                return snapshot;
            }, scope -> SkippedChecks.NONE);

        assertEquals(List.of(BASE), scopes);
        assertEquals(List.of(URI.createURI("bm://" + BASE + "/CommonModule.Calc#/")), finder.targets); //$NON-NLS-1$ //$NON-NLS-2$
        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains("**Total references found:** 2\n")); //$NON-NLS-1$
        assertTrue(report, report.contains("- CommonModule.P7CalcUser Module (project " + BASE + ") [Line 7]\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(report, report.contains("- CommonModule.tests_SampleTests Module [Line 7]\n")); //$NON-NLS-1$
        assertTrue(report, report.contains(MetadataReferenceService.adoptionNote(FQN, EXTENSION, BASE, List.of())));
    }

    @Test
    public void aBaseWithoutTheObjectSaysSoInsteadOfAnEmptyScan() throws Exception
    {
        ReferenceCollector collector = new FixedLineCollector(project(EXTENSION),
            module("bm://" + EXTENSION + "/CommonModule.Calc")); //$NON-NLS-1$ //$NON-NLS-2$
        collector.collectBslReferencesFromBase(project(BASE), null, () -> {
            throw new AssertionError("no base object, no search"); //$NON-NLS-1$
        }, project -> null, scope -> SkippedChecks.NONE);

        assertFalse(collector.isBslScanComplete());
        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains("**Scan incomplete:** BSL targets for " + FQN //$NON-NLS-1$
            + " could not be fully resolved (EDT finds no base object of the adopted copy in base project " + BASE //$NON-NLS-1$
            + ")")); //$NON-NLS-1$
    }

    @Test
    public void theNoteNamesTheBaseOrTheAdoptingExtensionsOrNothing()
    {
        assertEquals("**Adopted object:** CommonModule.Calc in TestConfiguration.tests is an adopted copy of the " //$NON-NLS-1$
            + "object in base project TestConfiguration. BSL references were searched from the base project: rows " //$NON-NLS-1$
            + "marked (project TestConfiguration) are callers in the base, rows of another extension carry its project, and " //$NON-NLS-1$
            + "the metadata references are this project's.", //$NON-NLS-1$
            MetadataReferenceService.adoptionNote(FQN, EXTENSION, BASE, List.of(EXTENSION)));
        assertEquals("**Adopted copies:** CommonModule.Calc is adopted by TestConfiguration.tests, Ext2; BSL " //$NON-NLS-1$
            + "references to the copies are marked with their project.", //$NON-NLS-1$
            MetadataReferenceService.adoptionNote(FQN, BASE, null, List.of(EXTENSION, "Ext2"))); //$NON-NLS-1$
        assertNull(MetadataReferenceService.adoptionNote(FQN, BASE, null, List.of()));
    }

    @Test
    public void anOwnExtensionObjectAndABaseObjectAreNotRedirected()
    {
        CommonModule own = MdClassFactory.eINSTANCE.createCommonModule();
        assertNull(MetadataReferenceService.adoptedCopyBase(project(EXTENSION), own));
    }

    @Test
    public void theBaseOfARenamedCopyIsTheObjectEdtLinksItToNotAnObjectOfItsName()
    {
        boolean[] inBaseRead = { false };
        IBmModel baseModel = mock(IBmModel.class);
        IBmTransaction tx = mock(IBmTransaction.class);
        doAnswer(invocation -> {
            inBaseRead[0] = true;
            try
            {
                return ((IBmTask<?>)invocation.getArgument(0)).execute(tx, null);
            }
            finally
            {
                inBaseRead[0] = false;
            }
        }).when(baseModel).executeReadonlyTask(any());
        // The copy was renamed: the base object of its UUID link keeps the old name, and another base
        // object now holds the copy's name.
        CommonModule copy = module("bm://" + EXTENSION + "/CommonModule.CalcRenamed"); //$NON-NLS-1$ //$NON-NLS-2$
        copy.setName("CalcRenamed"); //$NON-NLS-1$
        CommonModule linked = module("bm://" + BASE + "/CommonModule.Calc"); //$NON-NLS-1$ //$NON-NLS-2$
        CommonModule source = mock(CommonModule.class, withSettings().extraInterfaces(IBmObject.class));
        doReturn(Long.valueOf(42L)).when((IBmObject)source).bmGetId();
        doReturn(linked).when(tx).getObjectById(42L);
        CommonModule sameName = module("bm://" + BASE + "/CommonModule.CalcRenamed"); //$NON-NLS-1$ //$NON-NLS-2$
        doReturn(sameName).when(tx).getObjectByUri(any());
        // EDT's adopter reads the copy: the mock rejects a call outside a read of the copy's own model.
        boolean[] inCopyRead = { false };
        IBmModel copyModel = model();
        doAnswer(invocation -> {
            inCopyRead[0] = true;
            try
            {
                return ((IBmTask<?>)invocation.getArgument(0)).execute(mock(IBmTransaction.class), null);
            }
            finally
            {
                inCopyRead[0] = false;
            }
        }).when(copyModel).executeReadonlyTask(any());
        IModelObjectAdopter adopter = mock(IModelObjectAdopter.class);
        doAnswer(invocation -> {
            if (!inCopyRead[0] || !inBaseRead[0])
            {
                throw new IllegalStateException("getSource outside the copy's or the base's read"); //$NON-NLS-1$
            }
            return source;
        }).when(adopter).getSource(copy);
        List<Object> passes = new ArrayList<>();

        MetadataReferenceService.searchBaseOfAdoptedCopy(copyModel, project(BASE), baseModel, adopter, copy,
            (base, target) -> passes.add(inBaseRead[0] && inCopyRead[0] ? target : "outside the reads")); //$NON-NLS-1$

        assertEquals("one pass, on the linked base object, inside the copy's and the base model's reads", //$NON-NLS-1$
            List.of(linked), passes);

        passes.clear();
        doReturn(null).when(adopter).getSource(copy);
        assertTrue(passes.isEmpty());
        MetadataReferenceService.searchBaseOfAdoptedCopy(project(BASE), baseModel, adopter, copy,
            (base, target) -> passes.add(String.valueOf(target)));
        assertEquals("no link: one pass without a target, which reports the scan incomplete", //$NON-NLS-1$
            List.of("null"), passes); //$NON-NLS-1$
    }

    @Test
    public void theTargetAndItsAdoptionAreReadInsideATransactionOfTheTargetModel()
    {
        boolean[] inRead = { false };
        IBmModel model = model();
        doAnswer(invocation -> {
            inRead[0] = true;
            try
            {
                return ((IBmTask<?>)invocation.getArgument(0)).execute(mock(IBmTransaction.class), null);
            }
            finally
            {
                inRead[0] = false;
            }
        }).when(model).executeReadonlyTask(any());
        List<String> reads = new ArrayList<>();
        CommonModule target = mock(CommonModule.class, withSettings().extraInterfaces(IBmObject.class));
        doAnswer(invocation -> {
            reads.add("getName:" + inRead[0]); //$NON-NLS-1$
            return "Calc"; //$NON-NLS-1$
        }).when(target).getName();
        doAnswer(invocation -> {
            reads.add("getObjectBelonging:" + inRead[0]); //$NON-NLS-1$
            return ObjectBelonging.NATIVE;
        }).when(target).getObjectBelonging();
        Configuration config = mock(Configuration.class);
        when(config.eClass()).thenReturn(MdClassPackage.Literals.CONFIGURATION);
        doAnswer(invocation -> {
            reads.add("configuration:" + inRead[0]); //$NON-NLS-1$
            return ECollections.asEList(target);
        }).when(config).eGet(any(EStructuralFeature.class));

        MetadataReferenceService.ResolvedTarget resolved = MetadataReferenceService.resolveTarget(model,
            project(EXTENSION), config, FQN, ReferenceSearchBound.of(100, 10_000, () -> 0L));

        assertEquals(target, resolved.object());
        assertNull("a native object is not redirected to a base", resolved.base()); //$NON-NLS-1$
        assertFalse(reads.isEmpty());
        assertTrue("every model access runs inside the read task: " + reads, //$NON-NLS-1$
            reads.stream().allMatch(read -> read.endsWith(":true"))); //$NON-NLS-1$
        assertTrue(reads.toString(), reads.contains("getObjectBelonging:true")); //$NON-NLS-1$
        assertNull("an unknown name resolves to nothing", MetadataReferenceService.resolveTarget(model, //$NON-NLS-1$
            project(EXTENSION), config, "CommonModule.Missing", ReferenceSearchBound.of(100, 10_000, () -> 0L))); //$NON-NLS-1$
    }

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    private static CommonModule module(String uri)
    {
        CommonModule module = MdClassFactory.eINSTANCE.createCommonModule();
        module.setName("Calc"); //$NON-NLS-1$
        new ResourceImpl(URI.createURI(uri)).getContents().add(module);
        return module;
    }

    private static IBmModel model()
    {
        IBmModel model = mock(IBmModel.class);
        when(model.getEngine()).thenReturn(mock(IBmEngine.class));
        return model;
    }

    /** Resolving a line parses the module; a headless test gives every row line 7. */
    private static final class FixedLineCollector extends ReferenceCollector
    {
        FixedLineCollector(IProject project, CommonModule target)
        {
            super(project, model(), (IBmObject)target, 100, ReferenceSearchBound.of(100, 10_000, () -> 0L), null);
        }

        @Override
        int resolveLine(URI sourceUri)
        {
            return 7;
        }
    }

    /** Reports one reference per source path from either index operation. */
    private static final class Finder implements BslReferenceSearch.Finder
    {
        private final List<String> sources;
        private final List<URI> targets = new ArrayList<>();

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
            targetUris.forEach(targets::add);
            for (String source : sources)
            {
                IReferenceDescription description = mock(IReferenceDescription.class);
                when(description.getSourceEObjectUri())
                    .thenReturn(URI.createPlatformResourceURI(source, true).appendFragment("//@methods.0")); //$NON-NLS-1$
                acceptor.accept(description);
            }
        }
    }
}
