// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.junit.Test;
import org.mockito.InOrder;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.derived.IDerivedDataManager;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.e1c.g5.dt.core.api.dependencies.IDependenciesManager;
import com.e1c.g5.v8.dt.check.ICheckScheduler;

/** What {@link CheckPermits} lets through in a project that skips massive checks. */
public class CheckPermitsTest
{
    private final IDependenciesManager dependencies = mock(IDependenciesManager.class);

    private final IBmTransaction tx = mock(IBmTransaction.class);

    private static IBmObject top(long id, String fqn, EClass type)
    {
        IBmObject object = mock(IBmObject.class);
        when(object.bmGetId()).thenReturn(id);
        when(object.bmIsTop()).thenReturn(true);
        when(object.bmGetFqn()).thenReturn(fqn);
        when(object.eClass()).thenReturn(type);
        return object;
    }

    private void owns(IBmObject owner, List<IBmObject> nested, String... modules)
    {
        when(dependencies.getDependentObjects(owner, tx)).thenReturn(nested);
        when(dependencies.getDependentModules(owner, tx)).thenReturn(
            List.of(modules).stream().map(path -> URI.createPlatformResourceURI(path, false)).toList());
    }

    @Test
    public void anObjectBringsItsNestedObjectsFormsAndModules()
    {
        IBmObject catalog = top(1, "Catalog.Goods", MdClassPackage.Literals.CATALOG); //$NON-NLS-1$
        IBmObject attribute = mock(IBmObject.class);
        when(attribute.bmGetId()).thenReturn(2L);
        when(attribute.bmGetTopObject()).thenReturn(catalog);
        IBmObject form = top(3, "Catalog.Goods.Form.Item.Form", MdClassPackage.Literals.CATALOG_FORM); //$NON-NLS-1$
        IBmObject similar = top(4, "Catalog.GoodsArchive", MdClassPackage.Literals.CATALOG); //$NON-NLS-1$
        owns(catalog, List.of(attribute, form, similar), "/P/src/Catalogs/Goods/ObjectModule.bsl"); //$NON-NLS-1$
        // A form refers back to its owner: the walk must end.
        owns(form, List.of(catalog), "/P/src/Catalogs/Goods/Forms/Item/Module.bsl"); //$NON-NLS-1$

        assertEquals(Set.of(1L, 2L, 3L, "/P/src/Catalogs/Goods/ObjectModule.bsl", //$NON-NLS-1$
            "/P/src/Catalogs/Goods/Forms/Item/Module.bsl"), CheckPermits.ownedBy(catalog, dependencies, tx)); //$NON-NLS-1$
    }

    @Test
    public void aConfigurationOrASubsystemDoesNotBringItsContent()
    {
        IBmObject module = top(9, "CommonModule.Calc", MdClassPackage.Literals.COMMON_MODULE); //$NON-NLS-1$
        String moduleFile = "/P/src/CommonModules/Calc/Module.bsl"; //$NON-NLS-1$
        owns(module, List.of(), moduleFile);
        IBmObject configuration = top(1, "Configuration", MdClassPackage.Literals.CONFIGURATION); //$NON-NLS-1$
        owns(configuration, List.of(module), moduleFile, "/P/src/Configuration/SessionModule.bsl"); //$NON-NLS-1$
        IBmObject nested = top(3, "Subsystem.Sales.Subsystem.Retail", MdClassPackage.Literals.SUBSYSTEM); //$NON-NLS-1$
        IBmObject subsystem = top(2, "Subsystem.Sales", MdClassPackage.Literals.SUBSYSTEM); //$NON-NLS-1$
        owns(subsystem, List.of(module, nested), moduleFile);

        assertEquals(Set.of(1L, "/P/src/Configuration/SessionModule.bsl"), //$NON-NLS-1$
            CheckPermits.ownedBy(configuration, dependencies, tx));
        assertEquals(Set.of(2L, 3L), CheckPermits.ownedBy(subsystem, dependencies, tx));
        assertEquals("a named common module brings its own module", Set.of(9L, moduleFile), //$NON-NLS-1$
            CheckPermits.ownedBy(module, dependencies, tx));
    }

    @Test
    public void permitsPrecedeTheScheduleAndNoneIsLeftBehind()
    {
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IProject project = mock(IProject.class);
        CheckPermits.schedule(scheduler, project, List.of(1L), List.of(1L, "m"), null); //$NON-NLS-1$

        InOrder order = inOrder(scheduler);
        order.verify(scheduler).permitDeactivatedCheckRequest(1L, project);
        order.verify(scheduler).permitDeactivatedCheckRequest("m", project); //$NON-NLS-1$
        order.verify(scheduler).scheduleValidation(eq(project), eq(Set.of()), eq(List.of(1L)), any());
        order.verify(scheduler).isDeactivatedCheckPermitted(1L, project);
        order.verify(scheduler).isDeactivatedCheckPermitted("m", project); //$NON-NLS-1$
    }

    @Test
    public void aFailedScheduleTakesThePermitsBackToo()
    {
        ICheckScheduler scheduler = mock(ICheckScheduler.class);
        IProject project = mock(IProject.class);
        doThrow(new IllegalStateException("busy")).when(scheduler) //$NON-NLS-1$
            .scheduleValidation(any(), any(), any(), any());
        assertThrows(IllegalStateException.class,
            () -> CheckPermits.schedule(scheduler, project, List.of(1L), List.of(1L), null));
        org.mockito.Mockito.verify(scheduler).isDeactivatedCheckPermitted(1L, project);
    }

    @Test
    public void onlyAComputedCheckCountsAsRun()
    {
        IDerivedDataManager derivedData = mock(IDerivedDataManager.class);
        when(derivedData.isComputed(anyLong(), anyCollection())).thenReturn(true);
        assertTrue(CheckPermits.ran(derivedData, List.of(1L, 2L, "m"))); //$NON-NLS-1$
        when(derivedData.isComputed(eq(2L), anyCollection())).thenReturn(false);
        assertFalse(CheckPermits.ran(derivedData, List.of(1L, 2L, "m"))); //$NON-NLS-1$
        when(derivedData.isComputed(eq(2L), anyCollection())).thenThrow(new IllegalStateException("closing")); //$NON-NLS-1$
        assertFalse(CheckPermits.ran(derivedData, List.of(1L, 2L)));
        assertFalse(CheckPermits.ran(null, List.of(1L)));
    }
}
