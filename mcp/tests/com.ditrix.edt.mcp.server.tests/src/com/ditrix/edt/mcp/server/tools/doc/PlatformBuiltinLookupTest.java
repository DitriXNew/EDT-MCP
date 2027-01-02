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
import java.util.Arrays;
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

    /** BeginPutFileToServer exists since 8.3.15, so the version searched has to be the named project's (#1693). */
    @Test
    public void testABuiltinIsSearchedInTheVersionOfTheNamedProject()
    {
        for (String name : List.of("BeginPutFileToServer", "НачатьПомещениеФайлаНаСервер")) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String found = builtin(name, "New"); //$NON-NLS-1$
            assertTrue(found, found.startsWith("# BeginPutFileToServer / НачатьПомещениеФайлаНаСервер")); //$NON-NLS-1$

            for (String project : Arrays.asList("Old", null)) //$NON-NLS-1$
            {
                String missed = builtin(name, project);
                assertTrue(missed, PlatformDocumentationService.isNotFoundBanner(missed));
                assertTrue(missed, missed.contains("Searched platform version 8.3.14")); //$NON-NLS-1$
                assertTrue(missed, missed.contains("Pass projectName")); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void testABuiltinOfAProjectWithoutAVersionIsSearchedInTheLatestOne()
    {
        String found = builtin("BeginPutFileToServer", "NoVersion"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(found, found.startsWith("# BeginPutFileToServer")); //$NON-NLS-1$
    }

    /** "Old" (8.3.14) is also the first project of the workspace, the one a call without a project gets. */
    private static String builtin(String name, String projectName)
    {
        IEObjectProvider old = provider("StrFind", "СтрНайти"); //$NON-NLS-1$ //$NON-NLS-2$
        IEObjectProvider current = provider("BeginPutFileToServer", "НачатьПомещениеФайлаНаСервер"); //$NON-NLS-1$ //$NON-NLS-2$
        return PlatformBuiltinLookup.getBuiltinFunctionDocumentationInternal(name, projectName, false, false,
            PlatformBuiltinLookupTest::versionOf,
            version -> Version.V8_3_14.equals(version) ? old : current);
    }

    private static Version versionOf(String projectName)
    {
        if ("NoVersion".equals(projectName)) //$NON-NLS-1$
        {
            return null;
        }
        return "New".equals(projectName) ? Version.V8_3_27 : Version.V8_3_14; //$NON-NLS-1$
    }

    private static String lookup(String name, boolean members)
    {
        return PlatformBuiltinLookup.documentationInsteadOfType(provider("StrFind", "СтрНайти"), null, name, //$NON-NLS-1$ //$NON-NLS-2$
            Version.LATEST, members, false, false);
    }

    /** A provider that publishes the function under both its names, after another one. */
    private static IEObjectProvider provider(String english, String russian)
    {
        Method function = McoreFactory.eINSTANCE.createMethod();
        function.setName(english);
        function.setNameRu(russian);
        List<IEObjectDescription> descriptions = new ArrayList<>();
        for (String key : List.of("Message", english, russian)) //$NON-NLS-1$
        {
            IEObjectDescription description = Mockito.mock(IEObjectDescription.class);
            Mockito.doReturn(QualifiedName.create(key)).when(description).getName();
            Mockito.doReturn(function).when(description).getEObjectOrProxy();
            descriptions.add(description);
        }
        IEObjectProvider provider = Mockito.mock(IEObjectProvider.class);
        Mockito.doReturn(descriptions).when(provider).getEObjectDescriptions(Mockito.any());
        return provider;
    }
}
