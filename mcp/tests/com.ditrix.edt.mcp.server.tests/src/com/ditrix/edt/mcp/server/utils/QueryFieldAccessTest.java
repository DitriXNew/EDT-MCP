/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.eclipse.core.resources.IProject;
import org.junit.Test;

import com._1c.g5.v8.dt.ql.typesystem.services.DbViewFieldAccessContext;
import com._1c.g5.v8.dt.ql.typesystem.services.IFieldAccessContextManagementService;

/**
 * Tests for {@link QueryFieldAccess}: the project's field access context must reach the query
 * resource, and a resource or a service that cannot take part must leave the resource alone.
 */
public class QueryFieldAccessTest
{
    @Test
    public void testTheProjectContextIsSetOnTheResource()
    {
        IProject project = mock(IProject.class);
        DbViewFieldAccessContext accessContext = new DbViewFieldAccessContext();
        IFieldAccessContextManagementService service = mock(IFieldAccessContextManagementService.class);
        when(service.getFieldComputationContext(project)).thenReturn(accessContext);
        ContextAwareResource resource = new ContextAwareResource();

        assertTrue(QueryFieldAccess.bind(resource, service, project));

        assertSame("the resource must carry the context of the requested project", //$NON-NLS-1$
            accessContext, resource.context);
    }

    @Test
    public void testNoContextFromTheServiceLeavesTheResourceAlone()
    {
        IProject project = mock(IProject.class);
        IFieldAccessContextManagementService service = mock(IFieldAccessContextManagementService.class);
        ContextAwareResource resource = new ContextAwareResource();

        assertFalse(QueryFieldAccess.bind(resource, service, project));

        assertNull(resource.context);
    }

    @Test
    public void testAResourceWithoutTheSetterIsNotAFailure()
    {
        IProject project = mock(IProject.class);
        IFieldAccessContextManagementService service = mock(IFieldAccessContextManagementService.class);
        when(service.getFieldComputationContext(project)).thenReturn(new DbViewFieldAccessContext());

        assertFalse(QueryFieldAccess.bind(new Object(), service, project));
    }

    @Test
    public void testAServiceOfAnotherShapeIsNotAFailure()
    {
        ContextAwareResource resource = new ContextAwareResource();

        assertFalse(QueryFieldAccess.bind(resource, new Object(), mock(IProject.class)));

        assertNull(resource.context);
    }

    /** Stands in for the platform query resource: same setter, public like the real one. */
    public static final class ContextAwareResource
    {
        private DbViewFieldAccessContext context;

        public void setComputationContext(DbViewFieldAccessContext computationContext)
        {
            this.context = computationContext;
        }
    }
}
