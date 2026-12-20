/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.problems;

import static com.ditrix.edt.mcp.server.utils.ExternalDataSourceFixtures.named;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Report;
import com.ditrix.edt.mcp.server.utils.ExternalDataSourceFixtures;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.ObjectScopeFilter;

/**
 * An object-owned template selects itself under {@link AddressLookup.Scoping#EXACT} (the file search and file
 * markers) and adds its owner under {@link AddressLookup.Scoping#MARKER_OWNER} (the problems tools, whose markers
 * name the owner).
 */
public class AddressScopingTest
{
    private static final String OWNER = "Report.Stock"; //$NON-NLS-1$
    private static final String MAIN = OWNER + ".Template.Main"; //$NON-NLS-1$
    private static final String SPARE = OWNER + ".Template.Spare"; //$NON-NLS-1$

    @Test
    public void anExactTemplateScopeExcludesItsSiblingAndItsOwner()
    {
        Set<String> scope = resolvedScope(MAIN, AddressLookup.Scoping.EXACT);
        assertEquals(Set.of(MAIN), scope);
        assertTrue(matches(scope, MAIN));
        assertFalse("a sibling template is not inside the address", matches(scope, SPARE)); //$NON-NLS-1$
        assertFalse("the owner's module is not inside the address", matches(scope, OWNER + ".ObjectModule")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Set.of(SPARE), resolvedScope(SPARE, AddressLookup.Scoping.EXACT));
    }

    @Test
    public void theProblemsScopeStillAddsTheOwnerTheMarkersName()
    {
        Set<String> scope = resolvedScope(MAIN, AddressLookup.Scoping.MARKER_OWNER);
        assertEquals(Set.of(MAIN, OWNER), scope);
        assertTrue("a template's problem is reported on its owner", matches(scope, OWNER)); //$NON-NLS-1$
    }

    private static boolean matches(Set<String> scope, String location)
    {
        Map<String, Set<String>> variants = AddressProblemReport.filterVariantsByProject(
            Collections.singletonMap("ScopeTest", scope)); //$NON-NLS-1$
        return ObjectScopeFilter.matches(
            ProblemMarkers.objectsForProject(variants, Collections.emptySet(), "ScopeTest"), location, true); //$NON-NLS-1$
    }

    private static Set<String> resolvedScope(String address, AddressLookup.Scoping scoping)
    {
        ExternalDataSourceFixtures fixture = new ExternalDataSourceFixtures();
        Report report = named(MdClassFactory.eINSTANCE.createReport(), "Stock"); //$NON-NLS-1$
        report.getTemplates().add(named(MdClassFactory.eINSTANCE.createTemplate(), "Main")); //$NON-NLS-1$
        report.getTemplates().add(named(MdClassFactory.eINSTANCE.createTemplate(), "Spare")); //$NON-NLS-1$
        fixture.config.getReports().add(report);
        MetadataScope scope = fixture.scope();

        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("ScopeTest"); //$NON-NLS-1$
        IBmModel model = mock(IBmModel.class);
        when(model.executeReadonlyTask(any())).thenAnswer(inv -> {
            IBmTask<?> task = inv.getArgument(0);
            return task.execute(mock(IBmTransaction.class), null);
        });
        AddressLookup.ProjectResolution decision =
            ProjectAddressLookup.resolveInProject(project, model, scope, List.of(address), scoping);
        assertTrue("the resolution pass must complete", decision.passCompleted); //$NON-NLS-1$
        assertTrue("the address must resolve: " + address, decision.resolved.containsKey(address)); //$NON-NLS-1$
        return decision.resolved.get(address);
    }
}
