/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.doc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.xtext.naming.QualifiedName;
import org.eclipse.xtext.resource.IEObjectDescription;
import org.junit.Test;
import org.mockito.Mockito;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.Method;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;

/** What a type lookup answers when the name it missed is that of a global function (#1628). */
public class PlatformBuiltinLookupTest
{
    @Test
    public void testAGlobalFunctionNameIsAnsweredWithItsDocumentation()
    {
        for (String name : List.of("StrFind", "СтрНайти", "strfind")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String answer = lookup(name, false);
            assertTrue(answer, answer.startsWith("# StrFind / СтрНайти")); //$NON-NLS-1$
            assertTrue(answer, answer.contains("Built-in function")); //$NON-NLS-1$
            assertFalse(PlatformDocumentationService.isNotFoundBanner(answer));
        }
    }

    @Test
    public void testMembersOfAFunctionAreRefusedByWhatTheNameIs()
    {
        String answer = lookup("StrFind", true); //$NON-NLS-1$
        assertTrue(PlatformDocumentationService.isNotFoundBanner(answer));
        assertEquals("'StrFind' is a global built-in function, not a type, so it has no members. " //$NON-NLS-1$
            + "Repeat with category='builtin' and without memberName and memberType.", //$NON-NLS-1$
            PlatformDocumentationService.stripNotFoundBanner(answer));
    }

    @Test
    public void testANameThatExistsNowhereIsLeftToTheTypeBanner()
    {
        assertNull(lookup("NoSuchName", false)); //$NON-NLS-1$
        assertNull(lookup("NoSuchName", true)); //$NON-NLS-1$
    }

    private static String lookup(String name, boolean members)
    {
        Method function = McoreFactory.eINSTANCE.createMethod();
        function.setName("StrFind"); //$NON-NLS-1$
        function.setNameRu("СтрНайти"); //$NON-NLS-1$
        List<IEObjectDescription> descriptions = new ArrayList<>();
        for (String key : List.of("Message", "StrFind", "СтрНайти")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            IEObjectDescription description = Mockito.mock(IEObjectDescription.class);
            Mockito.doReturn(QualifiedName.create(key)).when(description).getName();
            Mockito.doReturn(function).when(description).getEObjectOrProxy();
            descriptions.add(description);
        }
        IEObjectProvider provider = Mockito.mock(IEObjectProvider.class);
        Mockito.doReturn(descriptions).when(provider).getEObjectDescriptions(Mockito.any());
        return PlatformBuiltinLookup.documentationInsteadOfType(provider, null, name, Version.LATEST, members, false,
            false);
    }
}
