/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.Map;

import org.eclipse.core.resources.IMarker;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.Path;
import org.eclipse.debug.core.model.IBreakpoint;
import org.eclipse.debug.core.model.ILineBreakpoint;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool.ResponseType;

/**
 * Tests for {@link ListBreakpointsTool}.
 * <p>
 * Optional project names are checked before the live debug manager lookup.
 * DTO construction is tested through package-visible helpers; manager
 * enumeration and project-filter behaviour are covered by the E2E suite.
 */
public class ListBreakpointsToolTest
{
    public enum TestHitCondition
    {
        EQUALS,
        MULTIPLIER
    }

    public interface ExtendedLineConfiguration
    {
        String getCondition();

        int getHitCount();

        TestHitCondition getHitCondition();
    }

    @Test
    public void testName()
    {
        assertEquals("list_breakpoints", new ListBreakpointsTool().getName()); //$NON-NLS-1$
    }

    @Test
    public void testNameConstant()
    {
        assertEquals(ListBreakpointsTool.NAME, new ListBreakpointsTool().getName());
    }

    @Test
    public void testResponseTypeJson()
    {
        assertEquals(ResponseType.JSON, new ListBreakpointsTool().getResponseType());
    }

    @Test
    public void testDescriptionNotEmpty()
    {
        String desc = new ListBreakpointsTool().getDescription();
        assertNotNull(desc);
        assertTrue(desc.length() > 0);
    }

    @Test
    public void testSchemaDeclaresParameters()
    {
        String schema = new ListBreakpointsTool().getInputSchema();
        assertNotNull(schema);
        assertTrue(schema.contains("\"projectName\"")); //$NON-NLS-1$
    }

    @Test
    public void testConfiguredLineFieldsAppear()
        throws Exception
    {
        ILineBreakpoint breakpoint = configuredBreakpoint("A > 0", 4, TestHitCondition.MULTIPLIER); //$NON-NLS-1$
        IMarker marker = marker();
        when(breakpoint.getMarker()).thenReturn(marker);
        Map<String, Object> dto = ListBreakpointsTool.createLineBreakpointDto(
            breakpoint, marker, project());

        assertEquals("A > 0", dto.get("condition")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Integer.valueOf(4), dto.get("hitCount")); //$NON-NLS-1$
        assertEquals("MULTIPLIER", dto.get("hitCondition")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testUnsetLineFieldsAreOmitted()
        throws Exception
    {
        ILineBreakpoint breakpoint = configuredBreakpoint("", -1, TestHitCondition.EQUALS); //$NON-NLS-1$
        IMarker marker = marker();
        when(breakpoint.getMarker()).thenReturn(marker);
        Map<String, Object> dto = ListBreakpointsTool.createLineBreakpointDto(
            breakpoint, marker, project());

        assertFalse(dto.containsKey("condition")); //$NON-NLS-1$
        assertFalse(dto.containsKey("hitCount")); //$NON-NLS-1$
        assertFalse(dto.containsKey("hitCondition")); //$NON-NLS-1$
    }

    @Test
    public void testExceptionBreakpointIsLabelledWorkspaceWide()
        throws Exception
    {
        IBreakpoint breakpoint = mock(IBreakpoint.class);
        when(breakpoint.isEnabled()).thenReturn(true);
        when(breakpoint.getModelIdentifier()).thenReturn("com._1c.g5.v8.dt.debug"); //$NON-NLS-1$
        IMarker marker = marker();
        // The EXACT platform attribute ids, pinned here on purpose: the flag is stored under
        // 'allExceptions' and not under the setter's name, and reading it by suffix would also
        // answer with a foreign 'vendor.saved.exceptionMessage'.
        when(marker.exists()).thenReturn(Boolean.TRUE);
        when(marker.getAttribute("com._1c.g5.v8.dt.debug.core.allExceptions")) //$NON-NLS-1$
            .thenReturn(Boolean.FALSE);
        when(marker.getAttribute("com._1c.g5.v8.dt.debug.core.exceptionMessage")) //$NON-NLS-1$
            .thenReturn("Expected failure"); //$NON-NLS-1$

        Map<String, Object> dto = ListBreakpointsTool.createExceptionBreakpointDto(breakpoint, marker);

        assertEquals("exception", dto.get("kind")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, dto.get("workspaceWide")); //$NON-NLS-1$
        assertEquals(Boolean.FALSE, dto.get("catchAllExceptions")); //$NON-NLS-1$
        assertEquals("Expected failure", dto.get("exceptionMessage")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, dto.get("enabled")); //$NON-NLS-1$
    }

    @Test
    public void testCatchAllExceptionBreakpointOmitsTheMessageInsteadOfPrintingItEmpty()
        throws Exception
    {
        IBreakpoint breakpoint = mock(IBreakpoint.class);
        IMarker marker = marker();
        when(marker.exists()).thenReturn(Boolean.TRUE);
        when(marker.getAttribute("com._1c.g5.v8.dt.debug.core.allExceptions")) //$NON-NLS-1$
            .thenReturn(Boolean.TRUE);

        Map<String, Object> dto = ListBreakpointsTool.createExceptionBreakpointDto(breakpoint, marker);

        assertEquals(Boolean.TRUE, dto.get("catchAllExceptions")); //$NON-NLS-1$
        // Absent, not "": an empty string reads as "there IS a filter and it matches nothing",
        // which is the opposite of catch-all. Unset fields are left out, as for line breakpoints.
        assertFalse(dto.containsKey("exceptionMessage")); //$NON-NLS-1$
    }

    private static ILineBreakpoint configuredBreakpoint(String condition, int hitCount,
        TestHitCondition hitCondition) throws Exception
    {
        ILineBreakpoint breakpoint = mock(ILineBreakpoint.class,
            withSettings().extraInterfaces(ExtendedLineConfiguration.class));
        ExtendedLineConfiguration configuration = (ExtendedLineConfiguration)breakpoint;
        when(configuration.getCondition()).thenReturn(condition);
        when(configuration.getHitCount()).thenReturn(hitCount);
        when(configuration.getHitCondition()).thenReturn(hitCondition);
        when(breakpoint.getLineNumber()).thenReturn(2);
        when(breakpoint.isEnabled()).thenReturn(true);
        when(breakpoint.getModelIdentifier()).thenReturn("com._1c.g5.v8.dt.debug"); //$NON-NLS-1$
        return breakpoint;
    }

    private static IMarker marker()
    {
        return marker("src/CommonModules/Calc/Module.bsl"); //$NON-NLS-1$
    }

    private static IMarker marker(String projectRelativePath)
    {
        IMarker marker = mock(IMarker.class);
        IResource resource = mock(IResource.class);
        when(marker.getId()).thenReturn(42L);
        when(marker.getResource()).thenReturn(resource);
        when(resource.getFullPath()).thenReturn(new Path("/TestConfiguration/" + projectRelativePath)); //$NON-NLS-1$
        when(resource.getProjectRelativePath()).thenReturn(new Path(projectRelativePath));
        return marker;
    }

    /** A line entry names its module by the pair set_breakpoint takes, never by a path. */
    @Test
    public void testALineEntryNamesItsModuleByAddress()
        throws Exception
    {
        Map<String, Object> common = lineDto("src/CommonModules/Расчет/Module.bsl"); //$NON-NLS-1$
        assertEquals("CommonModule.Расчет", common.get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Module", common.get("moduleType")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("TestConfiguration", common.get("project")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(common.containsKey("file")); //$NON-NLS-1$
        assertFalse(common.containsKey("outsideMetadata")); //$NON-NLS-1$
        assertNoPath(common);

        Map<String, Object> form = lineDto("src/Catalogs/Товары/Forms/ФормаЭлемента/Module.bsl"); //$NON-NLS-1$
        assertEquals("Catalog.Товары.Form.ФормаЭлемента", form.get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Module", form.get("moduleType")); //$NON-NLS-1$ //$NON-NLS-2$

        Map<String, Object> object = lineDto("src/Catalogs/Goods/ObjectModule.bsl"); //$NON-NLS-1$
        assertEquals("Catalog.Goods", object.get("fqn")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ObjectModule", object.get("moduleType")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** A file that is no module of the metadata tree is named by its project-relative name and flagged. */
    @Test
    public void testAFileOutsideTheMetadataTreeIsFlaggedNotAddressed()
        throws Exception
    {
        Map<String, Object> baseForm = lineDto("src/Catalogs/Товары/Forms/Ф/BaseForm/Module.bsl"); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, baseForm.get("outsideMetadata")); //$NON-NLS-1$
        assertEquals("src/Catalogs/Товары/Forms/Ф/BaseForm/Module.bsl", baseForm.get("file")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(baseForm.containsKey("fqn")); //$NON-NLS-1$

        Map<String, Object> stray = lineDto("Scratch/Probe.bsl"); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, stray.get("outsideMetadata")); //$NON-NLS-1$
        assertEquals("Scratch/Probe.bsl", stray.get("file")); //$NON-NLS-1$ //$NON-NLS-2$

        assertEquals(Map.of("outsideMetadata", Boolean.TRUE), ListBreakpointsTool.moduleOf("")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static Map<String, Object> lineDto(String projectRelativePath) throws Exception
    {
        ILineBreakpoint breakpoint = configuredBreakpoint("", -1, TestHitCondition.EQUALS); //$NON-NLS-1$
        IMarker marker = marker(projectRelativePath);
        when(breakpoint.getMarker()).thenReturn(marker);
        return ListBreakpointsTool.createLineBreakpointDto(breakpoint, marker, project());
    }

    private static void assertNoPath(Map<String, Object> dto)
    {
        for (Object value : dto.values())
        {
            String text = String.valueOf(value);
            assertFalse(text, text.contains("/") || text.contains(".bsl")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static IProject project()
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn("TestConfiguration"); //$NON-NLS-1$
        return project;
    }

    @Test
    public void missingAndClosedProjectAreRefusedBeforeLookup() throws Exception
    {
        var tool = new ListBreakpointsTool();
        try (var fixture = com.ditrix.edt.mcp.server.utils.SearchFixtureProject.create())
        {
            String missing = fixture.name() + "Missing";
            assertEquals(com.ditrix.edt.mcp.server.protocol.ToolResult.error("Project not found: " + missing
                + ". Use list_projects to see available projects.").toJson(),
                tool.execute(Map.of("projectName", missing)));
            String closed = fixture.name();
            fixture.project().close(null);
            assertEquals(com.ditrix.edt.mcp.server.protocol.ToolResult.error("Project is closed: " + closed
                + ". Open it in EDT and retry.").toJson(), tool.execute(Map.of("projectName", closed)));
        }
    }
}
