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

import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.OperationCanceledException;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.resource.impl.ResourceImpl;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.eclipse.xtext.resource.IReferenceDescription;
import org.eclipse.xtext.resource.IResourceDescription;
import org.eclipse.xtext.resource.IResourceDescriptions;
import org.eclipse.xtext.util.CancelIndicator;
import org.junit.Test;

import com._1c.g5.v8.dt.bsl.model.BslFactory;
import com._1c.g5.v8.dt.bsl.model.DynamicFeatureAccess;
import com._1c.g5.v8.dt.bsl.model.FeatureEntry;
import com._1c.g5.v8.dt.bsl.model.Module;
import com._1c.g5.v8.dt.bsl.resource.DynamicFeatureAccessComputer;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.util.Environments;
import com._1c.g5.v8.dt.md.resource.MdTypeUtil;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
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
    public void emptyIndexDescriptionsStillFindTheExtensionCallSite()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        var description = description(MODULE);
        when(description.getReferenceDescriptions()).thenReturn(List.of());
        var module = module();
        var access = access(module, "RegisterRecords"); //$NON-NLS-1$
        List<IReferenceDescription> found = new ArrayList<>();
        assertTrue(BslRegisterRecordReferences.findReferences(index(description), scope(project), List.of(TARGET),
            found::add, new NullProgressMonitor(), (owner, uri, scan) -> {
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
        verify(description, never()).getReferenceDescriptions();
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
    public void unavailableIndexOrDependencySnapshotDoesNotReadModules()
    {
        var reader = (BslRegisterRecordReferences.ModuleReader)(owner, uri, scan) -> {
            throw new AssertionError("must not read without a scope"); //$NON-NLS-1$
        };
        assertFalse(BslRegisterRecordReferences.findReferences(null, scope(project("Base.tests")), //$NON-NLS-1$
            List.of(TARGET), reference -> fail(), new NullProgressMonitor(), reader, candidate -> List.of()));
        assertFalse(BslRegisterRecordReferences.findReferences(index(), null, List.of(TARGET),
            reference -> fail(), new NullProgressMonitor(), reader, candidate -> List.of()));
    }

    @Test
    public void sourceScopeExcludesOtherProjectsAndNonBslResourcesAndDeduplicatesModules()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        var selected = description(MODULE);
        AtomicInteger reads = new AtomicInteger();
        assertTrue(BslRegisterRecordReferences.findReferences(index(selected, selected,
            description(URI.createPlatformResourceURI("/Other/src/Module.bsl", true)), //$NON-NLS-1$
            description(URI.createPlatformResourceURI("/Base.tests/src/Doc.mdo", true))), scope(project), //$NON-NLS-1$
            List.of(TARGET), reference -> fail(), new NullProgressMonitor(), (owner, uri, scan) -> {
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
        var second = URI.createPlatformResourceURI("/Base.tests/src/CommonModules/Next/Module.bsl", true); //$NON-NLS-1$
        Module module = module();
        access(module, "RegisterRecords"); //$NON-NLS-1$
        List<IReferenceDescription> found = new ArrayList<>();
        assertFalse(BslRegisterRecordReferences.findReferences(index(description(MODULE), description(second)),
            scope(project), List.of(TARGET), found::add, new NullProgressMonitor(),
            (owner, uri, scan) -> !uri.equals(MODULE) && scan.apply(module), candidate -> List.of(entry(TARGET))));
        assertEquals(1, found.size());
    }

    @Test
    public void unclassifiableSourceRetainsKnownModulesButCannotCertifyTheScope()
    {
        IProject project = project("Base.tests"); //$NON-NLS-1$
        AtomicInteger reads = new AtomicInteger();
        assertFalse(BslRegisterRecordReferences.findReferences(index(description(MODULE),
            description(URI.createURI("file:/unknown/Module.bsl")), //$NON-NLS-1$
            description(URI.createURI("v8:/platform/Types"))), scope(project), List.of(TARGET), //$NON-NLS-1$
            reference -> fail(), new NullProgressMonitor(), (owner, uri, scan) -> {
                assertEquals(MODULE, uri);
                reads.incrementAndGet();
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
        assertThrows(OperationCanceledException.class, () -> BslRegisterRecordReferences.findReferences(
            index(description(MODULE)), scope(project("Base.tests")), List.of(TARGET), //$NON-NLS-1$
            reference -> fail(),
            new NullProgressMonitor(), (owner, uri, scan) -> { throw new OperationCanceledException(); },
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

    private static IResourceDescription description(URI uri)
    {
        IResourceDescription description = mock(IResourceDescription.class);
        when(description.getURI()).thenReturn(uri);
        return description;
    }

    private static IResourceDescriptions index(IResourceDescription... descriptions)
    {
        IResourceDescriptions index = mock(IResourceDescriptions.class);
        when(index.getAllResourceDescriptions()).thenReturn(List.of(descriptions));
        return index;
    }
}
