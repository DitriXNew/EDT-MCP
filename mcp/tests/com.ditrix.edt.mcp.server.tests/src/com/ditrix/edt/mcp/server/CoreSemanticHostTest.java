// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;

import org.junit.Test;
import org.osgi.framework.FrameworkUtil;

import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

public class CoreSemanticHostTest
{
    @Test public void serviceIsPublishedAndProviderIsTrackedDynamically()
    {
        var context = FrameworkUtil.getBundle(CoreSemanticHost.class).getBundleContext();
        var host = new CoreSemanticHost(context, null);
        try (host) {
            host.publish(context);
            var reference = context.getServiceReference(SemanticHost.class);
            assertNotNull(reference);
            assertSame(host, context.getService(reference));
            context.ungetService(reference);
            assertNull(host.searchService());

            var provider = mock(SemanticSearchService.class);
            var registration = context.registerService(SemanticSearchService.class, provider, null);
            try { assertSame(provider, host.searchService()); }
            finally { registration.unregister(); }
            assertNull(host.searchService());
        }
        assertNull(context.getServiceReference(SemanticHost.class));
    }
}
