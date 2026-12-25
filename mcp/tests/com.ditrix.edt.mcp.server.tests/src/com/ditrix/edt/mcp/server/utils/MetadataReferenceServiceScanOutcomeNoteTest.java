/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.xtext.resource.IResourceServiceProvider;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.PredefinedItem;
import com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceCollector;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;

/**
 * The scan-incomplete note follows the BSL step's actual outcome, not only the readiness snapshot:
 * a ready scope whose adopted copies could not be inspected, or an unavailable finder, still tells
 * the reader the count may be low - and a scan that provably missed nothing never carries the note.
 */
public class MetadataReferenceServiceScanOutcomeNoteTest
{
    private static final String FQN = "CommonModule.Calc";
    static final String GENERIC = "**Scan incomplete:** the BSL code scan for CommonModule.Calc could not "
        + "inspect every module (the code index or adopted copies in extensions were unavailable), so the "
        + "count above may be low. Retry once list_projects reports every project ready.";
    private static final String HEADER = "# References to CommonModule.Calc\n\n**Total references found:** 0\n\n";
    private static final String NO_REFERENCES = MetadataReferenceService.indexCoverageNote()
        + "\n\nNo references found.\n"; //$NON-NLS-1$

    private static ReferenceCollector collector(IBmObject target)
    {
        IProject source = mock(IProject.class);
        when(source.getName()).thenReturn("TestConfiguration");
        return new ReferenceCollector(source, mock(IBmModel.class), target, 100);
    }

    private static IBmObject plainTarget()
    {
        IBmObject target = mock(IBmObject.class);
        when(target.eClass()).thenReturn(EcorePackage.Literals.EOBJECT);
        return target;
    }

    /** EcoreUtil.getURI casts a container-less object to InternalEObject, so the BSL step completes. */
    private static IBmObject eObjectTarget()
    {
        IBmObject target = mock(IBmObject.class, withSettings().extraInterfaces(InternalEObject.class));
        when(target.eClass()).thenReturn(EcorePackage.Literals.EOBJECT);
        return target;
    }

    /**
     * A detached predefined item: AdoptedReferenceTargets.resolve deterministically reports the
     * augmentation incomplete (its owner cannot be determined) even on a ready scope.
     */
    private static IBmObject detachedPredefinedItem()
    {
        PredefinedItem item = MdClassFactory.eINSTANCE.createCatalogPredefinedItem();
        item.setName("Detached"); //$NON-NLS-1$
        return (IBmObject)item;
    }

    private static SearchDependenciesResult readyWithExtension() throws Exception
    {
        Map<String, ProjectState> readiness = MetadataReferenceServiceScanGapTest.readiness();
        readiness.put("ExternalObjects", ProjectState.READY);
        return MetadataReferenceServiceScanGapTest.snapshot(readiness, "TestConfiguration.tests");
    }

    /** Runs the production BSL step on a ready scope whose check switches are the given ones. */
    private static String reportOf(boolean jvmFlag, ICheckRepository repository) throws Exception
    {
        IBmObject target = eObjectTarget();
        ReferenceCollector collector = collector(target);
        IResourceServiceProvider provider = mock(IResourceServiceProvider.class);
        BslReferenceSearch search = new BslReferenceSearch(provider, new RecordingReferenceFinder());
        SearchDependenciesResult snapshot = readyWithExtension();

        collector.collectBslReferences(target, () -> search, project -> snapshot,
            scope -> SkippedChecks.in(scope, jvmFlag, repository));

        assertTrue("the strict result is unaffected", collector.isBslScanComplete());
        return MetadataReferenceService.formatOutput(FQN, collector);
    }

    private static ICheckRepository settingOnIn(String... projects)
    {
        ICheckRepository repository = mock(ICheckRepository.class);
        when(repository.isMassiveCheckProcessDisabled(any(IProject.class))).thenAnswer(
            call -> List.of(projects).contains(call.<IProject> getArgument(0).getName()));
        return repository;
    }

    private static String settingNote(String projects)
    {
        return "**Scan incomplete:** the setting 'Disable massive checks computation' is on in project(s) "
            + projects + ", so EDT does not check modules changed outside its module editor there. "
            + MetadataReferenceServiceScanGapTest.INDEXED_AFTER_CHECKS + ", so BSL references to "
            + "CommonModule.Calc in these projects may be missing and the count above may be low. "
            + "Use search_in_code for a literal search of the object name, or ask the user to turn the setting "
            + "off in Project > Properties > V8 > Validation > Check development preferences and retry once "
            + "list_projects reports every project ready.";
    }

    private static SearchDependenciesResult notReadyWithoutExtensions() throws Exception
    {
        return MetadataReferenceServiceScanGapTest.snapshot(MetadataReferenceServiceScanGapTest.readiness());
    }

    /** The production BSL step: ready snapshot, so no gap is captured, yet the adopted lookup fails. */
    @Test
    public void aResolveFailureWithAReadySnapshotRendersTheGenericNote() throws Exception
    {
        IBmObject target = detachedPredefinedItem();
        ReferenceCollector collector = collector(target);
        IResourceServiceProvider provider = mock(IResourceServiceProvider.class);
        BslReferenceSearch search = new BslReferenceSearch(provider, new RecordingReferenceFinder());
        SearchDependenciesResult snapshot = readyWithExtension();

        collector.collectBslReferences(target, () -> search, project -> snapshot);

        assertFalse(collector.isBslScanComplete());
        assertEquals(HEADER + GENERIC + "\n\n" + NO_REFERENCES,
            MetadataReferenceService.formatOutput(FQN, collector));
    }

    /** The adopted-target outcome alone - nothing else failed - reaches the report. */
    @Test
    public void anIncompleteAugmentationOfAReadyScopeRendersTheGenericNote() throws Exception
    {
        ReferenceCollector collector = collector(plainTarget());
        SearchDependenciesResult snapshot = readyWithExtension();
        assertNull(collector.captureScanGap(snapshot));

        collector.recordAdoptedTargetsOutcome(false, snapshot);

        assertFalse(collector.isBslScanComplete());
        assertEquals(HEADER + GENERIC + "\n\n" + NO_REFERENCES,
            MetadataReferenceService.formatOutput(FQN, collector));
    }

    @Test
    public void aCompleteAugmentationRendersNoNote() throws Exception
    {
        ReferenceCollector collector = collector(plainTarget());
        SearchDependenciesResult snapshot = readyWithExtension();
        assertNull(collector.captureScanGap(snapshot));

        collector.recordAdoptedTargetsOutcome(true, snapshot);

        assertTrue(collector.isBslScanComplete());
        assertEquals(HEADER + NO_REFERENCES, MetadataReferenceService.formatOutput(FQN, collector));
    }

    /**
     * No extension project means no adopted copy can exist, but a building project may not have indexed
     * its manager references yet: the report names the unready project, not the adopted copies.
     */
    @Test
    public void aNotReadyScopeWithoutExtensionsStillRendersTheIndexNote() throws Exception
    {
        ReferenceCollector collector = collector(plainTarget());
        SearchDependenciesResult snapshot = notReadyWithoutExtensions();
        assertNotNull(collector.captureScanGap(snapshot));

        collector.recordAdoptedTargetsOutcome(false, snapshot);

        assertFalse("the strict result stays incomplete", collector.isBslScanComplete());
        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.startsWith(HEADER
            + "**Scan incomplete:** search-scope project(s) still not ready: ExternalObjects (building). "
            + MetadataReferenceServiceScanGapTest.INDEXED_AFTER_CHECKS));
        assertFalse(report, report.contains("Adopted copies"));
    }

    /** The production BSL step: checks disabled means a ready, complete scan still says the index is partial. */
    @Test
    public void disabledProjectChecksRenderTheIndexNoteOnAReadyScope() throws Exception
    {
        assertEquals(HEADER + "**Scan incomplete:** EDT runs with project checks disabled (-DdisableProjectChecks). "
            + MetadataReferenceServiceScanGapTest.INDEXED_AFTER_CHECKS + ", so BSL references to "
            + "CommonModule.Calc may be missing and the count above may be low. "
            + "Use search_in_code for a literal search of the object name.\n\n" + NO_REFERENCES,
            reportOf(true, settingOnIn("TestConfiguration")));
    }

    /** The mixed scope: only the project whose setting is on is named, the base or a dependent one. */
    @Test
    public void theProjectSettingRendersTheIndexNoteNamingOnlyItsProject() throws Exception
    {
        assertEquals(HEADER + settingNote("TestConfiguration") + "\n\n" + NO_REFERENCES,
            reportOf(false, settingOnIn("TestConfiguration")));
        assertEquals(HEADER + settingNote("TestConfiguration.tests") + "\n\n" + NO_REFERENCES,
            reportOf(false, settingOnIn("TestConfiguration.tests")));
        assertEquals(HEADER + settingNote("TestConfiguration, ExternalObjects") + "\n\n" + NO_REFERENCES,
            reportOf(false, settingOnIn("ExternalObjects", "TestConfiguration")));
    }

    /** One project's unreadable setting neither breaks the search nor hides another project's setting. */
    @Test
    public void anUnreadableProjectSettingDoesNotBreakTheSearch() throws Exception
    {
        ICheckRepository unreadable = mock(ICheckRepository.class);
        when(unreadable.isMassiveCheckProcessDisabled(any(IProject.class)))
            .thenThrow(new IllegalStateException("no settings"));
        assertEquals(HEADER + NO_REFERENCES, reportOf(false, unreadable));

        ICheckRepository partly = mock(ICheckRepository.class);
        when(partly.isMassiveCheckProcessDisabled(any(IProject.class))).thenAnswer(call -> {
            if ("TestConfiguration".equals(call.<IProject> getArgument(0).getName()))
            {
                throw new NullPointerException();
            }
            return true;
        });
        assertEquals(HEADER + settingNote("TestConfiguration.tests, ExternalObjects") + "\n\n" + NO_REFERENCES,
            reportOf(false, partly));
        assertEquals(HEADER + NO_REFERENCES, reportOf(false, null));
    }

    /** The search over the whole index reads the dependent project too, although nothing names it dependent. */
    @Test
    public void anUndeterminedScopeNamesADependentProjectThatSkipsChecks()
    {
        IProject base = mock(IProject.class);
        when(base.getName()).thenReturn("TestConfiguration");
        IProject dependent = mock(IProject.class);
        when(dependent.getName()).thenReturn("TestConfiguration.tests");
        IBmObject target = eObjectTarget();
        ReferenceCollector collector = new ReferenceCollector(base, mock(IBmModel.class), target, 100)
        {
            @Override
            Collection<IProject> indexedProjects()
            {
                return List.of(base, dependent);
            }
        };
        BslReferenceSearch search =
            new BslReferenceSearch(mock(IResourceServiceProvider.class), new RecordingReferenceFinder());

        collector.collectBslReferences(target, () -> search, project -> SearchDependenciesResult.undetermined(),
            scope -> SkippedChecks.in(scope, false, settingOnIn("TestConfiguration.tests")));

        String report = MetadataReferenceService.formatOutput(FQN, collector);
        assertTrue(report, report.contains(settingNote("TestConfiguration.tests")));
    }

    @Test
    public void enabledProjectChecksOnAReadyScopeRenderNoNote() throws Exception
    {
        assertEquals(HEADER + NO_REFERENCES, reportOf(false, settingOnIn()));
    }

    @Test
    public void aCapturedGapKeepsItsSpecificTextOverTheGenericOne() throws Exception
    {
        ReferenceCollector collector = collector(plainTarget());
        SearchDependenciesResult snapshot = MetadataReferenceServiceScanGapTest.snapshot(
            MetadataReferenceServiceScanGapTest.readiness(), "TestConfiguration.tests");
        assertNotNull(collector.captureScanGap(snapshot));

        collector.recordAdoptedTargetsOutcome(false, snapshot);

        assertEquals(HEADER + MetadataReferenceServiceScanGapTest.NOT_READY + "\n\n" + NO_REFERENCES,
            MetadataReferenceService.formatOutput(FQN, collector));
    }

    @Test
    public void anUnavailableFinderRendersTheGenericNote() throws Exception
    {
        ReferenceCollector collector = collector(plainTarget());
        IResourceServiceProvider provider = mock(IResourceServiceProvider.class);

        collector.collectBslReferences(plainTarget(), () -> BslReferenceSearch.from(provider), project -> {
            fail("the scope is only sampled once the finder is available");
            return null;
        });

        assertFalse(collector.isBslScanComplete());
        assertEquals(HEADER + GENERIC + "\n\n" + NO_REFERENCES,
            MetadataReferenceService.formatOutput(FQN, collector));
    }

    @Test
    public void anUntouchedCollectorRendersNoNote()
    {
        assertEquals(HEADER + NO_REFERENCES, MetadataReferenceService.formatOutput(FQN, collector(plainTarget())));
    }

    /** A module written just before the search may be missing: the report says so and stops saying it later. */
    @Test
    public void aSearchBeforeTheIndexingBuildEndedSaysThatTheCountMayBeLow() throws Exception
    {
        ReferenceCollector collector = collector(eObjectTarget());
        assertFalse(MetadataReferenceService.formatOutput(FQN, collector).contains("Scan incomplete")); //$NON-NLS-1$

        collector.indexPending = true;
        String report = MetadataReferenceService.formatOutput(FQN, collector);

        assertTrue(report, report.startsWith(HEADER + "**Scan incomplete:** the workspace build that indexes " //$NON-NLS-1$
            + "changed BSL modules has not finished, so references to " + FQN + " written since the last build may " //$NON-NLS-1$ //$NON-NLS-2$
            + "be missing and the count above may be low. Retry in a few seconds.")); //$NON-NLS-1$
        assertFalse("one cause, one note", report.contains(GENERIC)); //$NON-NLS-1$
    }
}
