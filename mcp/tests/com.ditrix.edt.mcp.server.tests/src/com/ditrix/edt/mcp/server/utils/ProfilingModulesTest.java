/** MCP Server for EDT - Tests. Copyright (C) 2026 DitriX. AGPL-3.0-or-later. */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.eclipse.emf.common.util.URI;
import org.junit.Test;

public class ProfilingModulesTest
{
    private static URI module(String projectRelative)
    {
        return URI.createPlatformResourceURI("/Demo/" + projectRelative, true).appendFragment("/0"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test public void aModuleFileIsNamedByItsAddress()
    {
        ModuleAddressAnswer answer = ProfilingModules.ofUri(module("src/Catalogs/Goods/ObjectModule.bsl")); //$NON-NLS-1$
        assertEquals("Catalog.Goods", answer.fqn()); //$NON-NLS-1$
        assertEquals("ObjectModule", answer.moduleType()); //$NON-NLS-1$
        assertEquals("Catalog.Goods.Form.Item", //$NON-NLS-1$
            ProfilingModules.ofUri(module("src/Catalogs/Goods/Forms/Item/Module.bsl")).fqn()); //$NON-NLS-1$
    }

    @Test public void aRussianNameIsDecodedFromTheUri()
    {
        ModuleAddressAnswer answer = ProfilingModules.ofUri(module("src/CommonModules/Код/Module.bsl")); //$NON-NLS-1$
        assertEquals("CommonModule.Код", answer.fqn()); //$NON-NLS-1$
        assertEquals("Module", answer.moduleType()); //$NON-NLS-1$
    }

    @Test public void anythingElseHasNoAddress()
    {
        assertNull(ProfilingModules.ofUri(null));
        assertNull(ProfilingModules.ofUri(URI.createFileURI("/tmp/Demo/src/CommonModules/Calc/Module.bsl"))); //$NON-NLS-1$
        assertNull(ProfilingModules.ofUri(module("CommonModules/Calc/Module.bsl"))); //$NON-NLS-1$
        // A base-form module of an adopted form has no fqn + moduleType pair yet.
        assertNull(ProfilingModules.ofUri(module("src/Catalogs/Goods/Forms/Item/BaseForm/Module.bsl"))); //$NON-NLS-1$
    }

    @Test public void noneResolvesNothing()
    {
        assertNull(ProfilingModules.NONE.resolve(null, null));
    }
}
