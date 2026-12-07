// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import org.eclipse.core.runtime.Platform;
import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import com.ditrix.edt.mcp.server.semantic.api.SemanticHost;
import com.ditrix.edt.mcp.server.semantic.api.SemanticSearchService;

public final class SemanticComponent
{
    private SemanticHost host;
    private KeywordSearchService search;
    private ServiceRegistration<SemanticSearchService> registration;

    public void bindHost(SemanticHost value) { host = value; }

    public void activate(BundleContext context)
    {
        search = new KeywordSearchService(host, Platform.getStateLocation(context.getBundle()).toFile().toPath(),
            SemanticSettings.from(System.getenv()));
        try { registration = context.registerService(SemanticSearchService.class, search, null); }
        catch (RuntimeException e) { search.close(); search = null; throw e; }
    }

    public void deactivate()
    {
        try {
            if (registration != null) { registration.unregister(); registration = null; }
        } finally {
            if (search != null) { search.close(); search = null; }
        }
    }
}

