/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.lang.reflect.Field;

import org.eclipse.core.resources.IProject;
import org.eclipse.xtext.util.CancelIndicator;
import org.junit.Test;

import com.ditrix.edt.mcp.server.Activator;
import com.ditrix.edt.mcp.server.utils.QueryValidationService;
import com.google.gson.JsonParser;

/** The tool renders the shared verdict without replacing its completeness contract. */
public class ValidateQueryToolProjectScopeTest
{
    @Test
    public void toolPreservesSharedPartialVerdictAndDcsMode() throws Exception
    {
        Field plugin = Activator.class.getDeclaredField("plugin");
        plugin.setAccessible(true);
        Object previous = plugin.get(null);
        try
        {
            plugin.set(null, mock(Activator.class));
            IProject project = mock(IProject.class);
            when(project.getName()).thenReturn("MyExt");
            var headless = new QueryValidationService()
            {
                @Override
                protected void dispatch(Runnable work) { work.run(); }
            };
            var unavailable = headless.validate(project, "SELECT 1", true);
            QueryValidationService service = mock(QueryValidationService.class);
            when(service.validate(project, "SELECT 1", true, CancelIndicator.NullImpl)).thenReturn(unavailable);

            String json = new ValidateQueryTool(service).doValidateQuery(project, "SELECT 1", true, CancelIndicator.NullImpl);

            assertEquals(unavailable.toJson(), json);
            var result = JsonParser.parseString(json).getAsJsonObject();
            assertEquals("PARTIAL", result.get("validationState").getAsString());
            assertFalse(result.get("validationComplete").getAsBoolean());
            assertFalse(result.get("valid").getAsBoolean());
            assertTrue(result.get("dcsMode").getAsBoolean());
            assertTrue(result.get("error").getAsString().contains("MyExt"));
            verify(service).validate(project, "SELECT 1", true, CancelIndicator.NullImpl);
        }
        finally
        {
            plugin.set(null, previous);
        }
    }

    @Test
    public void toolPassesIncludeFieldsThroughToTheVerdict()
    {
        IProject project = mock(IProject.class);
        QueryValidationService service = mock(QueryValidationService.class);
        var valid = com.ditrix.edt.mcp.server.utils.QueryValidationFixture.withField(false);
        when(service.validate(project, "SELECT 1", false, CancelIndicator.NullImpl)).thenReturn(valid);
        var tool = new ValidateQueryTool(service);
        assertFalse(tool.doValidateQuery(project, "SELECT 1", false, CancelIndicator.NullImpl, null)
            .contains("availableFields"));
        assertTrue(tool.doValidateQuery(project, "SELECT 1", false, CancelIndicator.NullImpl, Boolean.TRUE)
            .contains("availableFields"));
        assertFalse(tool.doValidateQuery(project, "SELECT 1", false, CancelIndicator.NullImpl, Boolean.FALSE)
            .contains("availableFields"));
    }
}
