// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.UUID;

import org.junit.Test;
import org.eclipse.core.runtime.NullProgressMonitor;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.bm.core.IBmTransaction;

import com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.metadata.mdclass.extension.MdClassExtensionFactory;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyState;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.version.Version;

public class AdoptedMappingModelTest
{
    private final Configuration root = MdClassFactory.eINSTANCE.createConfiguration();
    private final Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();

    private void fixture()
    {
        root.setName("Extension"); //$NON-NLS-1$
        root.setUuid(UUID.randomUUID());
        root.setObjectBelonging(ObjectBelonging.ADOPTED);
        root.setExtension(MdClassExtensionFactory.eINSTANCE.createConfigurationExtension());
        catalog.setName("Товары"); //$NON-NLS-1$
        catalog.setObjectBelonging(ObjectBelonging.ADOPTED);
        var block = MdClassExtensionFactory.eINSTANCE.createCatalogExtension();
        block.setExtendedConfigurationObject(MdPropertyState.CHECKED);
        catalog.setExtension(block);
        root.getCatalogs().add(catalog);
        var form = MdClassFactory.eINSTANCE.createCatalogForm();
        form.setName("Форма"); //$NON-NLS-1$
        form.setObjectBelonging(ObjectBelonging.ADOPTED);
        form.setExtension(MdClassExtensionFactory.eINSTANCE.createBasicFormExtension());
        catalog.getForms().add(form);
        var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Код"); //$NON-NLS-1$
        attribute.setObjectBelonging(ObjectBelonging.ADOPTED);
        attribute.setExtension(MdClassExtensionFactory.eINSTANCE.createBasicFeatureExtension());
        catalog.getAttributes().add(attribute);
        var language = MdClassFactory.eINSTANCE.createLanguage();
        language.setName("English"); //$NON-NLS-1$
        language.setObjectBelonging(ObjectBelonging.ADOPTED);
        language.setExtension(MdClassExtensionFactory.eINSTANCE.createLanguageExtension());
        root.getLanguages().add(language);
        var own = MdClassFactory.eINSTANCE.createCatalog();
        own.setName("Own"); //$NON-NLS-1$
        own.setObjectBelonging(ObjectBelonging.NATIVE);
        root.getCatalogs().add(own);
    }

    private AdoptedMappingModel.Snapshot snapshot(List<String> selectors)
    {
        IMdPropertyTypeProvider provider = mock(IMdPropertyTypeProvider.class);
        var values = List.of(MdPropertyType.CHECKABLE);
        when(provider.getPropertyTypes(any(), any(), any())).thenReturn(values);
        return AdoptedMappingModel.snapshot(root, selectors, provider, Version.V8_3_27,
            object -> "Configuration"); //$NON-NLS-1$
    }

    @Test
    public void coversLanguageMembersAndRootWithoutIncludingOwnObjects()
    {
        fixture();
        var snapshot = snapshot(List.of());
        assertEquals(5, snapshot.refs().size());
        assertTrue(snapshot.refs().stream().anyMatch(ref -> "Language.English".equals(ref.fqn()))); //$NON-NLS-1$
        assertTrue(snapshot.refs().stream().anyMatch(ref -> "Catalog.Товары.Form.Форма".equals(ref //$NON-NLS-1$
            .fqn())));
        assertTrue(snapshot.refs().stream().anyMatch(ref -> "Catalog.Товары.Attribute.Код".equals(ref //$NON-NLS-1$
            .fqn())));
        assertTrue(snapshot.refs().stream().allMatch(ref -> "Configuration".equals(ref.owner()))); //$NON-NLS-1$
        assertEquals("Checked", //$NON-NLS-1$
            snapshot.refs().stream().filter(ref -> "Catalog.Товары".equals(ref.fqn())) //$NON-NLS-1$
            .findFirst().orElseThrow().state());
    }

    @Test
    public void bilingualTokensCaseAndYoFallbackSelectSameProgrammaticName()
    {
        fixture();
        assertEquals(snapshot(List.of("Catalog.Товары")).refs(), //$NON-NLS-1$
            snapshot(List.of("Справочник.товары")).refs()); //$NON-NLS-1$
        catalog.setName("елка"); //$NON-NLS-1$
        assertEquals(snapshot(List.of("Catalog.елка")).refs(), //$NON-NLS-1$
            snapshot(List.of("Справочник.ёлка")).refs()); //$NON-NLS-1$
        assertEquals(snapshot(List.of("Language.English")).refs(), //$NON-NLS-1$
            snapshot(List.of("Язык.english")).refs()); //$NON-NLS-1$
        assertEquals(1, snapshot(List.of("Catalog.елка.Attribute.Код")).refs().size()); //$NON-NLS-1$
        assertEquals(snapshot(List.of("Configuration")).refs(), snapshot(List //$NON-NLS-1$
            .of("Конфигурация.Extension")).refs()); //$NON-NLS-1$
    }

    @Test
    public void allBadSelectorsAreReportedTogetherAndSynonymIsNotAnAddress()
    {
        fixture();
        catalog.getSynonym().put("en", "Products"); //$NON-NLS-1$ //$NON-NLS-2$
        var error = assertThrows(IllegalArgumentException.class,
            () -> snapshot(List.of("Catalog.Products", "Catalog.Own", //$NON-NLS-1$ //$NON-NLS-2$
                "Catalog.Missing"))); //$NON-NLS-1$
        assertTrue(error.getMessage().contains("Catalog.Products")); //$NON-NLS-1$
        assertTrue(error.getMessage().contains("Catalog.Own")); //$NON-NLS-1$
        assertTrue(error.getMessage().contains("Catalog.Missing")); //$NON-NLS-1$
    }

    @Test
    public void nestedSubsystemsAreCoveredAlthoughTheirReferencesAreNotContainments()
    {
        fixture();
        var parent = MdClassFactory.eINSTANCE.createSubsystem();
        parent.setName("Parent"); //$NON-NLS-1$
        parent.setObjectBelonging(ObjectBelonging.ADOPTED);
        parent.setExtension(MdClassExtensionFactory.eINSTANCE.createSubsystemExtension());
        var child = MdClassFactory.eINSTANCE.createSubsystem();
        child.setName("Child"); //$NON-NLS-1$
        child.setObjectBelonging(ObjectBelonging.ADOPTED);
        child.setExtension(MdClassExtensionFactory.eINSTANCE.createSubsystemExtension());
        parent.getSubsystems().add(child);
        child.setParentSubsystem(parent);
        root.getSubsystems().add(parent);
        assertTrue(snapshot(List.of()).refs().stream()
            .anyMatch(ref -> "Subsystem.Parent.Subsystem.Child".equals(ref.fqn()))); //$NON-NLS-1$
        assertEquals(1, snapshot(List.of("Подсистема.Parent.Подсистема.Child")).refs().size()); //$NON-NLS-1$
    }

    @Test
    public void emptyOfferedTypesKeepTheControlStateAvailableForDisable()
    {
        fixture();
        IMdPropertyTypeProvider provider = mock(IMdPropertyTypeProvider.class);
        var values = List.<MdPropertyType>of();
        when(provider.getPropertyTypes(any(), any(), any())).thenReturn(values);
        var snapshot = AdoptedMappingModel.snapshot(root, List.of(), provider, Version.V8_3_27,
            object -> "Configuration"); //$NON-NLS-1$
        assertTrue(snapshot.refs().stream().allMatch(AdoptedMappingPlan.Ref::stateAvailable));
        assertTrue(snapshot.refs().stream().noneMatch(AdoptedMappingPlan.Ref::checkedOffered));
    }
    private static void guard(Runnable check, String value, String next)
    {
        RuntimeException failure = assertThrows(RuntimeException.class, check::run);
        assertTrue(failure.getMessage(), failure.getMessage().contains(value));
        assertTrue(failure.getMessage(), failure.getMessage().contains(next));
    }

    @Test
    public void f2MissingAndClosedProjectNameTheProjectAndRecovery()
    {
        guard(() -> AdoptedMappingModel.requireProjectAccess("E", false, false), "E", //$NON-NLS-1$ //$NON-NLS-2$
            "list_projects"); //$NON-NLS-1$
        guard(() -> AdoptedMappingModel.requireProjectAccess("E", true, false), "E", //$NON-NLS-1$ //$NON-NLS-2$
            "Open it"); //$NON-NLS-1$
        AdoptedMappingModel.requireProjectAccess("E", true, true); //$NON-NLS-1$
    }

    @Test
    public void f3ConfigurationExternalAndUnknownKindsAreRefused()
    {
        guard(() -> AdoptedMappingModel.requireExtensionKind("E", false, false, false), "E", //$NON-NLS-1$ //$NON-NLS-2$
            "list_projects"); //$NON-NLS-1$
        guard(() -> AdoptedMappingModel.requireExtensionKind("E", true, false, true), "E", //$NON-NLS-1$ //$NON-NLS-2$
            "list_projects"); //$NON-NLS-1$
        guard(() -> AdoptedMappingModel.requireExtensionKind("E", false, true, true), "E", //$NON-NLS-1$ //$NON-NLS-2$
            "list_projects"); //$NON-NLS-1$
        AdoptedMappingModel.requireExtensionKind("E", false, false, true); //$NON-NLS-1$
    }

    @Test
    public void f7RuntimeAndDeclaredBasesMustAgreeInBothDirections()
    {
        for (String runtime : List.of("A", "B")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String manifest = runtime.equals("A") ? "B" : "A"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            var declared = new ExtensionOriginUtils.DeclaredBase(
                ExtensionOriginUtils.DeclaredBaseProject.DECLARED, manifest);
            guard(() -> AdoptedMappingModel.requireBase("relink", runtime, declared, true), runtime, //$NON-NLS-1$
                "set_extension_base_project"); //$NON-NLS-1$
            AdoptedMappingModel.requireBase("disable", runtime, declared, true); //$NON-NLS-1$
        }
        var unreadable = new ExtensionOriginUtils.DeclaredBase(
            ExtensionOriginUtils.DeclaredBaseProject.UNREADABLE, null);
        guard(() -> AdoptedMappingModel.requireBase("relink", "B", unreadable, true), //$NON-NLS-1$ //$NON-NLS-2$
            "B", "preview again"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void f8ReservationPendingRestartAndChangedBaseAreRefused()
    {
        guard(() -> AdoptedMappingModel.requireStableBase("E", true, false, true), "E", //$NON-NLS-1$ //$NON-NLS-2$
            "retry"); //$NON-NLS-1$
        guard(() -> AdoptedMappingModel.requireStableBase("E", false, true, true), "E", //$NON-NLS-1$ //$NON-NLS-2$
            "retry"); //$NON-NLS-1$
        guard(() -> AdoptedMappingModel.requireStableBase("E", false, false, false), "E", //$NON-NLS-1$ //$NON-NLS-2$
            "without confirm"); //$NON-NLS-1$
        AdoptedMappingModel.requireStableBase("E", false, false, true); //$NON-NLS-1$
    }

    @Test
    public void f9AndF14RefuseUnavailableReadinessAndServices()
    {
        guard(() -> AdoptedMappingModel.requireReady("E", "building"), "E", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Retry"); //$NON-NLS-1$
        guard(() -> AdoptedMappingModel.requireServices("E", false), "E", //$NON-NLS-1$ //$NON-NLS-2$
            "Retry"); //$NON-NLS-1$
        AdoptedMappingModel.requireReady("E", null); //$NON-NLS-1$
        AdoptedMappingModel.requireServices("E", true); //$NON-NLS-1$
    }

    @Test
    public void f13DirtyAndUnverifiedEditorsFailClosed()
    {
        guard(() -> AdoptedMappingModel.requireSaved("E", new UnsavedModelContexts.Result(List //$NON-NLS-1$
            .of("E"), null)), //$NON-NLS-1$
            "E", "Save"); //$NON-NLS-1$ //$NON-NLS-2$
        guard(() -> AdoptedMappingModel.requireSaved("E", new UnsavedModelContexts.Result(List.of(), //$NON-NLS-1$
            "E")), //$NON-NLS-1$
            "E", "Save"); //$NON-NLS-1$ //$NON-NLS-2$
        AdoptedMappingModel.requireSaved("E", new UnsavedModelContexts.Result(List.of(), null)); //$NON-NLS-1$
    }

    @Test
    public void referencedTableCubeAndDimensionTableMembersAreNotLost()
    {
        var fixture = new ExternalDataSourceFixtures();
        List<MdObject> adopted = List.of(fixture.eds, fixture.table, fixture.field, fixture.function,
            fixture.cube, fixture.dimensionTable, fixture.dimensionField, fixture.dimension, fixture.resource);
        adopted.forEach(object -> object.setObjectBelonging(ObjectBelonging.ADOPTED));
        IMdPropertyTypeProvider provider = mock(IMdPropertyTypeProvider.class);
        var values = List.<MdPropertyType>of();
        when(provider.getPropertyTypes(any(), any(), any())).thenReturn(values);
        var found = AdoptedMappingModel.snapshot(fixture.config, List.of(), provider, Version.V8_3_27,
            object -> "owner"); //$NON-NLS-1$
        assertEquals(9, found.refs().size());
        var fqns = found.refs().stream().map(AdoptedMappingPlan.Ref::fqn).toList();
        assertTrue(fqns.contains(ExternalDataSourceFixtures.DIMENSION_FIELD));
        assertTrue(fqns.contains(ExternalDataSourceFixtures.FIELD));
        assertTrue(fqns.contains(ExternalDataSourceFixtures.RESOURCE));
    }

    @Test
    public void frameworkFailureAfterBodyIsUnknownButBodyFailureStillPropagatesForRollback()
    {
        IBmModel model = mock(IBmModel.class);
        when(model.execute(any())).thenAnswer(invocation -> {
            IBmTask<?> task = (IBmTask<?>)invocation.getArguments()[0];
            task.execute(null, new NullProgressMonitor());
            throw new AssertionError("EDT commit callback failed"); //$NON-NLS-1$
        });
        int[] changes = {0};
        var uncertain = assertThrows(AdoptedMappingWriter.UncertainWriteException.class,
            () -> AdoptedMappingModel.writeBoundary(model, () -> changes[0]++));
        assertTrue(uncertain.getCause() instanceof AssertionError);
        assertEquals(1, changes[0]);
        AssertionError inside = new AssertionError("task body failed"); //$NON-NLS-1$
        var failure = assertThrows(AssertionError.class, () -> AdoptedMappingModel.writeBoundary(model, () -> {
            throw inside;
        }));
        assertSame(inside, failure);
    }

    @Test
    public void duplicateCaseInsensitiveAddressesCannotSilentlyCoverOnlyOneObject()
    {
        fixture();
        var duplicate = MdClassFactory.eINSTANCE.createCatalog();
        duplicate.setName("товары"); //$NON-NLS-1$
        duplicate.setObjectBelonging(ObjectBelonging.ADOPTED);
        duplicate.setExtension(MdClassExtensionFactory.eINSTANCE.createCatalogExtension());
        root.getCatalogs().add(duplicate);
        var failure = assertThrows(IllegalStateException.class, () -> snapshot(List.of()));
        assertTrue(failure.getMessage().contains("Duplicate adopted FQN")); //$NON-NLS-1$
        assertTrue(failure.getMessage().contains("EDT")); //$NON-NLS-1$
    }

    private void ambiguous(String address, String first, String second)
    {
        var failure = assertThrows(MetadataNodeResolver.AmbiguousAddressException.class,
            () -> AdoptedMappingModel.resolve(root, address));
        assertTrue(failure.getMessage(), failure.getMessage().contains(first));
        assertTrue(failure.getMessage(), failure.getMessage().contains(second));
        assertTrue(failure.getMessage().contains("UUID=")); //$NON-NLS-1$
        assertTrue(failure.getMessage().contains("preview again")); //$NON-NLS-1$
    }

    @Test
    public void baseObjectAmbiguityRefusesEvenExactCaseAndBilingualSelectors()
    {
        fixture();
        catalog.setUuid(UUID.randomUUID());
        var duplicate = MdClassFactory.eINSTANCE.createCatalog();
        duplicate.setName("товары"); //$NON-NLS-1$
        duplicate.setUuid(UUID.randomUUID());
        root.getCatalogs().add(duplicate);
        ambiguous("Catalog.Товары", "Товары", "товары"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        ambiguous("Справочник.ТОВАРЫ", catalog.getUuid().toString(), duplicate.getUuid().toString()); //$NON-NLS-1$
        var ref = new AdoptedMappingPlan.Ref("Catalog.Товары", "Catalog.Товары", //$NON-NLS-1$ //$NON-NLS-2$
            "Checked", UUID.randomUUID(), true, true); //$NON-NLS-1$
        assertThrows(MetadataNodeResolver.AmbiguousAddressException.class,
            () -> AdoptedMappingModel.indexBase(root, List.of(ref)));
    }

    @Test
    public void ambiguousMembersFormsAndParentsCannotSelectTheFirstMatch()
    {
        fixture();
        var duplicate = MdClassFactory.eINSTANCE.createCatalogAttribute();
        duplicate.setName("код"); //$NON-NLS-1$
        catalog.getAttributes().add(duplicate);
        ambiguous("Catalog.Товары.Attribute.Код", "Код", "код"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        ambiguous("Справочник.Товары.Реквизит.КОД", "Код", "код"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        var form = MdClassFactory.eINSTANCE.createCatalogForm();
        form.setName("форма"); //$NON-NLS-1$
        catalog.getForms().add(form);
        ambiguous("Catalog.Товары.Form.Форма", "Форма", "форма"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        var parent = MdClassFactory.eINSTANCE.createCatalog();
        parent.setName("товары"); //$NON-NLS-1$
        root.getCatalogs().add(parent);
        ambiguous("Catalog.Товары.Attribute.Missing", "Товары", "товары"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void ambiguityAppearingInsideWriteIsRefusedBeforeTheFirstMutation()
    {
        fixture();
        var refs = snapshot(List.of("Catalog.Товары.Attribute.Код")).refs(); //$NON-NLS-1$
        catalog.getAttributes().get(0).setUuid(UUID.randomUUID());
        var context = new AdoptedMappingPlan.Context("E", root.getUuid(), //$NON-NLS-1$
            "B", "B", root.getUuid(), true, true); //$NON-NLS-1$ //$NON-NLS-2$
        var before = AdoptedMappingPlan.build("relink", context, refs, //$NON-NLS-1$
            AdoptedMappingModel.indexBase(root, refs));
        int[] writes = {0};
        var environment = new AdoptedMappingWriter.Environment()
        {
            @Override
            public void write(Runnable work)
            {
                var duplicate = MdClassFactory.eINSTANCE.createCatalogAttribute();
                duplicate.setName("код"); //$NON-NLS-1$
                duplicate.setUuid(UUID.randomUUID());
                catalog.getAttributes().add(duplicate);
                work.run();
            }

            @Override
            public AdoptedMappingPlan replan()
            {
                return AdoptedMappingPlan.build("relink", context, refs, //$NON-NLS-1$
                    AdoptedMappingModel.indexBase(root, refs));
            }

            @Override
            public void apply(AdoptedMappingPlan.Row row)
            {
                writes[0]++;
            }
        };
        assertThrows(MetadataNodeResolver.AmbiguousAddressException.class,
            () -> AdoptedMappingWriter.apply(environment, before));
        assertEquals(0, writes[0]);
    }

    @Test
    public void committedReadbackUsesAReadTransactionWhileTheWriteGateRemainsBusy()
    {
        fixture();
        var model = mock(IBmModel.class);
        var tx = mock(IBmTransaction.class);
        Configuration bmRoot = mock(Configuration.class, withSettings()
            .extraInterfaces(com._1c.g5.v8.bm.core.IBmObject.class)
            .defaultAnswer(org.mockito.AdditionalAnswers.delegatesTo(root)));
        var bmObject = (com._1c.g5.v8.bm.core.IBmObject)bmRoot;
        when(tx.getTopObjectByFqn("Configuration")).thenReturn(bmObject); //$NON-NLS-1$
        when(model.executeReadonlyTask(any())).thenAnswer(invocation -> {
            IBmTask<?> task = (IBmTask<?>)invocation.getArguments()[0];
            return task.execute(tx, new NullProgressMonitor());
        });
        IMdPropertyTypeProvider provider = mock(IMdPropertyTypeProvider.class);
        var offered = List.of(MdPropertyType.CHECKABLE);
        when(provider.getPropertyTypes(any(), any(), any())).thenReturn(offered);
        int[] probes = {0};
        java.util.function.Supplier<String> busy = () -> {
            probes[0]++;
            return "Derived data is building"; //$NON-NLS-1$
        };
        assertThrows(IllegalStateException.class,
            () -> AdoptedMappingModel.requireWriteReady(true, "E", busy)); //$NON-NLS-1$
        AdoptedMappingModel.requireWriteReady(false, "E", busy); //$NON-NLS-1$
        var read = AdoptedMappingModel.readSnapshot(model, List.of(), provider, Version.V8_3_27,
            object -> "Configuration"); //$NON-NLS-1$
        assertEquals(1, probes[0]);
        assertEquals(5, read.refs().size());
        verify(model).executeReadonlyTask(any());
        verify(model, never()).execute(any());
    }

}
