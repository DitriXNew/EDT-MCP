/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.util.CancelIndicator;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureEntry;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.resource.DynamicFeatureAccessComputer;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.util.Environments;
import com._1c.g5.v8.dt.md.resource.MdTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.Document;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdtype.MdTypeFactory;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.ProjectState;
import com.ditrix.edt.mcp.server.utils.ProjectStateChecker.SearchDependenciesResult;

/** No index reference descriptions are needed; only EDT's resolved source identity admits a row. */
public class BslRegisterRecordReferencesTest
{
    private static final URI TARGET = URI.createURI("bm://Base.tests/AccumulationRegister.Stock#/"); //$NON-NLS-1$
    private static final URI MODULE = URI.createPlatformResourceURI(
        "/Base.tests/src/Documents/Doc/ObjectModule.bsl", true); //$NON-NLS-1$

    @Test
    public void linkedDocumentModuleFindsTheCallSiteWithoutIndexDescriptions()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        var module = module();
        var access = access(module, "RegisterRecords"); //$NON-NLS-1$
        List<IReferenceDescription> found = new ArrayList<>();
        assertTrue(BslRegisterRecordReferences.findReferences(scope(project), List.of(TARGET),
            found::add, new NullProgressMonitor(), documents(project, MODULE), (owner, uri, scan) -> {
                assertSame(project, owner);
                assertEquals(MODULE, uri);
                return scan.apply(module);
            }, candidate -> {
                assertSame(access, candidate);
                return List.of(entry(TARGET), entry(TARGET));
            }));
        assertEquals(1, found.size());
        assertEquals(TARGET, found.get(0).getTargetEObjectUri());
        assertEquals(EcoreUtil.getURI(access), found.get(0).getSourceEObjectUri());
        assertEquals(MODULE, found.get(0).getContainerEObjectURI());
    }

    @Test
    public void russianAndEnglishCollectionsUseTheSameUriMatching()
    {
        Module module = module();
        access(module, "registerrecords"); //$NON-NLS-1$
        var ru = access(module, "ДВИЖЕНИЯ"); //$NON-NLS-1$
        ru.setName("Остатки"); //$NON-NLS-1$
        List<IReferenceDescription> found = new ArrayList<>();
        URI russianTarget = URI.createURI("bm://Base.tests/AccumulationRegister.Остатки#/"); //$NON-NLS-1$
        assertTrue(BslRegisterRecordReferences.scanModule(module, Set.of(TARGET, russianTarget), found::add,
            new NullProgressMonitor(), candidate -> List.of(entry(candidate == ru ? russianTarget : TARGET))));
        assertEquals(List.of(TARGET, russianTarget), found.stream().map(IReferenceDescription::getTargetEObjectUri)
            .toList());
    }

    @Test
    public void sameNameInAnotherProjectAndAnUnrelatedPropertyAreNotReferences()
    {
        Module module = module();
        access(module, "RegisterRecords"); //$NON-NLS-1$
        var plain = BslFactory.eINSTANCE.createFeatureEntry();
        var property = McoreFactory.eINSTANCE.createProperty();
        property.setName("Stock"); //$NON-NLS-1$
        plain.setFeature(property);
        List<IReferenceDescription> found = new ArrayList<>();
        assertTrue(BslRegisterRecordReferences.scanModule(module, Set.of(TARGET), found::add,
            new NullProgressMonitor(), candidate -> List.of(plain,
                entry(URI.createURI("bm://Other/AccumulationRegister.Stock#/"))))); //$NON-NLS-1$
        assertTrue(found.isEmpty());
    }

    @Test
    public void stringsAndOtherCollectionsNeverInvokeTheSemanticResolver()
    {
        Module module = module();
        access(module, "Unrelated"); //$NON-NLS-1$
        var text = BslFactory.eINSTANCE.createStringLiteral();
        text.getLines().add("RegisterRecords.Stock"); //$NON-NLS-1$
        var statement = BslFactory.eINSTANCE.createSimpleStatement();
        statement.setRight(text);
        module.getStatements().add(statement);
        assertTrue(BslRegisterRecordReferences.scanModule(module, Set.of(TARGET), reference -> fail(),
            new NullProgressMonitor(), candidate -> { throw new AssertionError("not a candidate"); })); //$NON-NLS-1$
    }

    @Test
    public void adoptedTargetIsAcceptedWithoutAcceptingTheSameNameFromTheBase()
    {
        Module module = module();
        access(module, "Движения"); //$NON-NLS-1$
        URI base = URI.createURI("bm://Base/AccumulationRegister.Stock#/"); //$NON-NLS-1$
        List<IReferenceDescription> found = new ArrayList<>();
        assertTrue(BslRegisterRecordReferences.scanModule(module, Set.of(base, TARGET), found::add,
            new NullProgressMonitor(), candidate -> List.of(entry(TARGET))));
        assertEquals(List.of(TARGET), found.stream().map(IReferenceDescription::getTargetEObjectUri).toList());
    }

    @Test
    public void unavailableModuleOrResolutionCannotCertifyAbsence()
    {
        assertFalse(BslRegisterRecordReferences.scanModule(null, Set.of(TARGET), reference -> fail(),
            new NullProgressMonitor(), candidate -> List.of()));
        Module module = module();
        access(module, "RegisterRecords"); //$NON-NLS-1$
        assertFalse(BslRegisterRecordReferences.scanModule(module, Set.of(TARGET), reference -> fail(),
            new NullProgressMonitor(), candidate -> null));
    }

    @Test
    public void unavailableDependencySnapshotDoesNotReadProjectsOrModules()
    {
        var reader = (BslRegisterRecordReferences.ModuleReader)(owner, uri, scan) -> {
            throw new AssertionError("must not read without a scope"); //$NON-NLS-1$
        };
        var projects = (BslRegisterRecordReferences.ProjectReader)(owner, scan) -> {
            throw new AssertionError("must not read without a scope"); //$NON-NLS-1$
        };
        assertFalse(BslRegisterRecordReferences.findReferences(null, List.of(TARGET),
            reference -> fail(), new NullProgressMonitor(), projects, reader, candidate -> List.of()));
        IProject project = project("Base.tests"); //$NON-NLS-1$
        var notReady = SearchDependenciesResult.determined(List.of(project), List.of(),
            Map.of(project.getName(), ProjectState.BUILDING));
        assertFalse(BslRegisterRecordReferences.findReferences(notReady, List.of(TARGET),
            reference -> fail(), new NullProgressMonitor(), projects, reader, candidate -> List.of()));
    }

    @Test
    public void duplicateDocumentModuleFilesAreReadOnlyOnce()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        AtomicInteger reads = new AtomicInteger();
        assertTrue(BslRegisterRecordReferences.findReferences(scope(project),
            List.of(TARGET), reference -> fail(), new NullProgressMonitor(), documents(project, MODULE, MODULE),
            (owner, uri, scan) -> {
                reads.incrementAndGet();
                assertSame(project, owner);
                assertEquals(MODULE, uri);
                return true;
            }, candidate -> List.of()));
        assertEquals(1, reads.get());
    }

    @Test
    public void failedModuleStillAllowsLaterReferencesButReportsIncomplete()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        var second = URI.createPlatformResourceURI(
            "/Base.tests/src/Documents/Next/ObjectModule.bsl", true); //$NON-NLS-1$
        Module module = module();
        access(module, "RegisterRecords"); //$NON-NLS-1$
        List<IReferenceDescription> found = new ArrayList<>();
        assertFalse(BslRegisterRecordReferences.findReferences(scope(project), List.of(TARGET), found::add,
            new NullProgressMonitor(), documents(project, MODULE, second),
            (owner, uri, scan) -> !uri.equals(MODULE) && scan.apply(module), candidate -> List.of(entry(TARGET))));
        assertEquals(1, found.size());
    }

    @Test
    public void unavailableProjectRetainsKnownReferencesFromLaterProjects()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        IProject unavailable = project("Unavailable"); //$NON-NLS-1$
        var scope = SearchDependenciesResult.determined(List.of(unavailable, project), List.of(),
            Map.of(unavailable.getName(), ProjectState.READY, project.getName(), ProjectState.READY));
        var loaded = documents(project, MODULE);
        Module module = module();
        access(module, "RegisterRecords"); //$NON-NLS-1$
        List<IReferenceDescription> found = new ArrayList<>();
        assertFalse(BslRegisterRecordReferences.findReferences(scope, List.of(TARGET), found::add,
            new NullProgressMonitor(), (owner, scan) -> owner != unavailable && loaded.read(owner, scan),
            (owner, uri, scan) -> scan.apply(module), candidate -> List.of(entry(TARGET))));
        assertEquals(1, found.size());
    }

    @Test
    public void registerWithoutLinkedDocumentsDoesNotResolveOrScanAnyModule()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        assertTrue(BslRegisterRecordReferences.scanDocuments(project, configuration, null, Set.of(TARGET),
            new NullProgressMonitor(), uri -> { throw new AssertionError("no document modules"); })); //$NON-NLS-1$
        document(configuration, null);
        document(configuration, URI.createURI("bm://Other/AccumulationRegister.Stock#/")); //$NON-NLS-1$
        assertTrue(BslRegisterRecordReferences.scanDocuments(project, configuration, null, Set.of(TARGET),
            new NullProgressMonitor(), uri -> { throw new AssertionError("no linked documents"); })); //$NON-NLS-1$
    }

    @Test
    public void onlyTheLinkedDocumentObjectModuleIsSelectedDespiteBrokenUnrelatedModules()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        Document unrelated = document(configuration,
            URI.createURI("bm://Other/AccumulationRegister.Stock#/")); //$NON-NLS-1$
        unrelated.getSynonym().put("en", "Stock"); //$NON-NLS-1$ //$NON-NLS-2$
        Document linked = document(configuration, TARGET);
        linked.setName("Документ"); //$NON-NLS-1$
        var common = MdClassFactory.eINSTANCE.createCommonModule();
        configuration.getCommonModules().add(common);
        var filesystem = mock(IProjectFileSystemSupport.class);
        IFile selected = file(project, MODULE, true);
        when(filesystem.getFile(any(), any())).thenAnswer(invocation -> {
            assertSame("an unrelated module must not be requested", linked, invocation.getArgument(0)); //$NON-NLS-1$
            assertSame(MdClassPackage.Literals.BASIC_DB_OBJECT__OBJECT_MODULE, invocation.getArgument(1));
            return selected;
        });
        List<URI> modules = new ArrayList<>();
        assertTrue(BslRegisterRecordReferences.scanDocuments(project, configuration, filesystem, Set.of(TARGET),
            new NullProgressMonitor(), uri -> {
                assertEquals(MODULE, uri);
                modules.add(uri);
                return true;
            }));
        assertEquals(List.of(MODULE), modules);
        verify(filesystem, times(1)).getFile(any(), any());
    }

    @Test
    public void baseAndAdoptedDocumentsUseTheirOwnProjectModuleFiles()
    {
        IProject base = project("Base"); //$NON-NLS-1$
        IProject extension = project("Extension"); //$NON-NLS-1$
        URI baseTarget = URI.createURI("bm://Base/AccumulationRegister.Stock#/"); //$NON-NLS-1$
        URI adoptedTarget = URI.createURI("bm://Extension/AccumulationRegister.Stock#/"); //$NON-NLS-1$
        var scope = SearchDependenciesResult.determined(List.of(base, extension), List.of(extension),
            Map.of(base.getName(), ProjectState.READY, extension.getName(), ProjectState.READY));
        Module inheritedModule = module();
        List<URI> modules = new ArrayList<>();
        assertTrue(BslRegisterRecordReferences.findReferences(scope, List.of(baseTarget, adoptedTarget),
            reference -> fail(), new NullProgressMonitor(), (project, scan) -> {
                Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
                Document document = document(configuration, project == base ? baseTarget : adoptedTarget);
                document.setName("Doc"); //$NON-NLS-1$
                if (project == extension)
                {
                    document.setExtendedConfigurationObject(java.util.UUID.randomUUID());
                    document.setObjectModule(inheritedModule);
                }
                URI uri = URI.createPlatformResourceURI(
                    "/" + project.getName() + "/src/Documents/Doc/ObjectModule.bsl", true); //$NON-NLS-1$ //$NON-NLS-2$
                var filesystem = mock(IProjectFileSystemSupport.class);
                IFile file = file(project, uri, true);
                when(filesystem.getFile(document, MdClassPackage.Literals.BASIC_DB_OBJECT__OBJECT_MODULE))
                    .thenReturn(file);
                return scan.apply(configuration, filesystem);
            }, (project, uri, scan) -> {
                String prefix = "/" + project.getName() + "/"; //$NON-NLS-1$ //$NON-NLS-2$
                assertTrue(uri.toPlatformString(true).startsWith(prefix));
                modules.add(uri);
                return true;
            }, candidate -> { throw new AssertionError("module reader did not scan"); })); //$NON-NLS-1$
        assertEquals(List.of(
            URI.createPlatformResourceURI("/Base/src/Documents/Doc/ObjectModule.bsl", true), //$NON-NLS-1$
            URI.createPlatformResourceURI("/Extension/src/Documents/Doc/ObjectModule.bsl", true)), //$NON-NLS-1$
            modules);
    }

    @Test
    public void missingOptionalObjectModuleIsNotAnIncompleteScan()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        Document linked = document(configuration, TARGET);
        var filesystem = mock(IProjectFileSystemSupport.class);
        IFile absent = file(project, MODULE, false);
        when(filesystem.getFile(linked, MdClassPackage.Literals.BASIC_DB_OBJECT__OBJECT_MODULE)).thenReturn(absent);
        assertTrue(BslRegisterRecordReferences.scanDocuments(project, configuration, filesystem, Set.of(TARGET),
            new NullProgressMonitor(), uri -> { throw new AssertionError("absent optional module"); })); //$NON-NLS-1$
    }

    @Test
    public void unavailableConfigurationOrRelevantFileMappingCannotCertifyAbsence()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        var filesystem = mock(IProjectFileSystemSupport.class);
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        Document linked = document(configuration, TARGET);
        Function<URI, Boolean> noScan = uri -> { throw new AssertionError("mapping unavailable"); }; //$NON-NLS-1$
        assertFalse(BslRegisterRecordReferences.scanDocuments(project, null, filesystem, Set.of(TARGET),
            new NullProgressMonitor(), noScan));
        assertFalse(BslRegisterRecordReferences.scanDocuments(project, configuration, null, Set.of(TARGET),
            new NullProgressMonitor(), noScan));
        assertFalse(BslRegisterRecordReferences.scanDocuments(project, configuration, filesystem, Set.of(TARGET),
            new NullProgressMonitor(), noScan));
        IFile foreign = file(project("Base"), MODULE, true); //$NON-NLS-1$
        when(filesystem.getFile(linked, MdClassPackage.Literals.BASIC_DB_OBJECT__OBJECT_MODULE)).thenReturn(foreign);
        assertFalse(BslRegisterRecordReferences.scanDocuments(project, configuration, filesystem, Set.of(TARGET),
            new NullProgressMonitor(), noScan));
    }

    @Test
    public void sharedBoundStopsBeforeSelectingTheNextDocumentModule()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        NullProgressMonitor monitor = new NullProgressMonitor();
        var projects = documents(project, MODULE, MODULE);
        AtomicInteger reads = new AtomicInteger();
        assertThrows(OperationCanceledException.class, () -> BslRegisterRecordReferences.findReferences(
            scope(project), List.of(TARGET), reference -> fail(), monitor, projects, (owner, uri, scan) -> {
                reads.incrementAndGet();
                monitor.setCanceled(true);
                return true;
            }, candidate -> List.of()));
        assertEquals(1, reads.get());
    }

    @Test
    public void sharedBoundStopsBeforeResolvingTheNextAccess()
    {
        Module module = module();
        access(module, "RegisterRecords"); //$NON-NLS-1$
        access(module, "Движения"); //$NON-NLS-1$
        NullProgressMonitor monitor = new NullProgressMonitor();
        AtomicInteger resolutions = new AtomicInteger();
        assertThrows(OperationCanceledException.class,
            () -> BslRegisterRecordReferences.scanModule(module, Set.of(TARGET), reference -> monitor.setCanceled(true),
                monitor, candidate -> {
                    resolutions.incrementAndGet();
                    return List.of(entry(TARGET));
                }));
        assertEquals(1, resolutions.get());
    }

    @Test
    public void cancellationIsNotConvertedToAnIncompleteSuccessfulScan()
    {
        Module module = module();
        access(module, "RegisterRecords"); //$NON-NLS-1$
        IProject project = project("Base.tests"); //$NON-NLS-1$
        assertThrows(OperationCanceledException.class, () -> BslRegisterRecordReferences.findReferences(
            scope(project), List.of(TARGET), reference -> fail(),
            new NullProgressMonitor(), documents(project, MODULE),
            (owner, uri, scan) -> { throw new OperationCanceledException(); },
            candidate -> List.of()));
    }

    @Test
    public void nativeResolutionReceivesTheReversedChainAndCooperativeCancellation()
    {
        Module module = module();
        var access = access(module, "RegisterRecords"); //$NON-NLS-1$
        NullProgressMonitor monitor = new NullProgressMonitor();
        AtomicBoolean called = new AtomicBoolean();
        var computer = new DynamicFeatureAccessComputer()
        {
            @Override
            public List<EObject> dividedIntoParts(DynamicFeatureAccess value)
            {
                assertSame(access, value);
                return List.of(access, access.getSource());
            }

            @Override
            public List<FeatureEntry> getObjectForPartByIndex(List<EObject> parts, int part,
                Environments environment, boolean force, CancelIndicator cancel)
            {
                assertEquals(List.of(access.getSource(), access), parts);
                assertEquals(1, part);
                assertTrue(force);
                assertFalse(cancel.isCanceled());
                monitor.setCanceled(true);
                assertTrue(cancel.isCanceled());
                called.set(true);
                return List.of();
            }
        };
        BslRegisterRecordReferences.resolve(computer, access, monitor);
        assertTrue(called.get());
    }

    @Test
    public void nativeEdtRegisterRecordsPropertyCarriesTheRegisterSource()
    {
        var register = MdClassFactory.eINSTANCE.createAccumulationRegister();
        register.setName("Остатки"); //$NON-NLS-1$
        register.setProducedTypes(MdTypeFactory.eINSTANCE.createAccumulationRegisterTypes());
        var recordSet = MdTypeFactory.eINSTANCE.createMdRecordSetType();
        recordSet.setType(McoreFactory.eINSTANCE.createType());
        register.getProducedTypes().setRecordSetType(recordSet);
        new ResourceImpl(TARGET.trimFragment()).getContents().add(register);
        var document = MdClassFactory.eINSTANCE.createDocument();
        document.getRegisterRecords().add(register);
        var platformType = McoreFactory.eINSTANCE.createType();
        platformType.setContextDef(McoreFactory.eINSTANCE.createContextDef());
        IEObjectProvider provider = (IEObjectProvider)Proxy.newProxyInstance(IEObjectProvider.class.getClassLoader(),
            new Class<?>[] {IEObjectProvider.class}, (proxy, method, args) -> {
                assertEquals("createProxy", method.getName()); //$NON-NLS-1$
                assertEquals("RegisterRecordsCollection", args[0]); //$NON-NLS-1$
                return platformType;
            });
        var collection = MdTypeUtil.createDynamicTypeRegisterRecordsCollection(document, provider);
        var property = collection.getContextDef().getProperties().get(0);
        assertEquals("Остатки", property.getName()); //$NON-NLS-1$
        var entry = BslFactory.eINSTANCE.createFeatureEntry();
        entry.setFeature(property);
        Module module = module();
        access(module, "Движения").setName("Остатки"); //$NON-NLS-1$ //$NON-NLS-2$
        List<IReferenceDescription> found = new ArrayList<>();
        assertTrue(BslRegisterRecordReferences.scanModule(module, Set.of(EcoreUtil.getURI(register)), found::add,
            new NullProgressMonitor(), candidate -> List.of(entry)));
        assertEquals(1, found.size());
        assertEquals(EcoreUtil.getURI(register), found.get(0).getTargetEObjectUri());
    }

    private static Module module()
    {
        Module module = BslFactory.eINSTANCE.createModule();
        new ResourceImpl(MODULE).getContents().add(module);
        return module;
    }

    private static DynamicFeatureAccess access(Module module, String collection)
    {
        var source = BslFactory.eINSTANCE.createStaticFeatureAccess();
        source.setName(collection);
        var access = BslFactory.eINSTANCE.createDynamicFeatureAccess();
        access.setName("Stock"); //$NON-NLS-1$
        access.setSource(source);
        var statement = BslFactory.eINSTANCE.createSimpleStatement();
        statement.setRight(access);
        module.getStatements().add(statement);
        return access;
    }

    private static FeatureEntry entry(URI target)
    {
        var register = MdClassFactory.eINSTANCE.createAccumulationRegister();
        new ResourceImpl(target.trimFragment()).getContents().add(register);
        var property = McoreFactory.eINSTANCE.createDerivedProperty();
        property.setSource(register);
        var entry = BslFactory.eINSTANCE.createFeatureEntry();
        entry.setFeature(property);
        return entry;
    }

    private static IProject project(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    private static SearchDependenciesResult scope(IProject project)
    {
        return SearchDependenciesResult.determined(List.of(project), List.of(),
            Map.of(project.getName(), ProjectState.READY));
    }

    private static Document document(Configuration configuration, URI target)
    {
        Document document = MdClassFactory.eINSTANCE.createDocument();
        document.setName("Doc" + configuration.getDocuments().size()); //$NON-NLS-1$
        if (target != null)
        {
            var register = MdClassFactory.eINSTANCE.createAccumulationRegister();
            new ResourceImpl(target.trimFragment()).getContents().add(register);
            document.getRegisterRecords().add(register);
        }
        configuration.getDocuments().add(document);
        return document;
    }

    private static IFile file(IProject project, URI uri, boolean exists)
    {
        IFile file = mock(IFile.class);
        when(file.getProject()).thenReturn(project);
        when(file.getFullPath()).thenReturn(new Path(uri.toPlatformString(true)));
        when(file.exists()).thenReturn(exists);
        return file;
    }

    private static BslRegisterRecordReferences.ProjectReader documents(IProject project, URI... modules)
    {
        Configuration configuration = MdClassFactory.eINSTANCE.createConfiguration();
        var filesystem = mock(IProjectFileSystemSupport.class);
        for (URI uri : modules)
        {
            Document document = document(configuration, TARGET);
            IFile file = file(project, uri, true);
            when(filesystem.getFile(document, MdClassPackage.Literals.BASIC_DB_OBJECT__OBJECT_MODULE)).thenReturn(file);
        }
        return (owner, scan) -> {
            assertSame(project, owner);
            return scan.apply(configuration, filesystem);
        };
    }
}
