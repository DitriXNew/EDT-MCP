/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.Test;

/** A project-relative address is judged by its spelling: relative, inside the project, and not a device. */
public class PathSpellingTest
{
    private static final String[] REFUSED = {
        "", //$NON-NLS-1$
        "C:/Windows/win.ini", //$NON-NLS-1$
        "c:relative.bsl", //$NON-NLS-1$
        "C:\\x\\Module.bsl", //$NON-NLS-1$
        "/etc/passwd", //$NON-NLS-1$
        "\\Windows\\Module.bsl", //$NON-NLS-1$
        "\\\\192.0.2.1\\share\\Module.bsl", //$NON-NLS-1$
        "//192.0.2.1/share/Module.bsl", //$NON-NLS-1$
        "\\\\?\\C:\\x\\Module.bsl", //$NON-NLS-1$
        "\\\\.\\pipe\\x", //$NON-NLS-1$
        "\\??\\C:\\x", //$NON-NLS-1$
        "file:///C:/x/Module.bsl", //$NON-NLS-1$
        "platform:/resource/P/src/Module.bsl", //$NON-NLS-1$
        "CommonModules/Foo/Module.bsl:stream", //$NON-NLS-1$
        "../Other/src/CommonModules/Foo/Module.bsl", //$NON-NLS-1$
        "CommonModules/../../Module.bsl", //$NON-NLS-1$
        "CommonModules\\..\\..\\Module.bsl", //$NON-NLS-1$
        "CommonModules/.../Module.bsl", //$NON-NLS-1$
        "CommonModules/. ./Module.bsl", //$NON-NLS-1$
        "CommonModules/..", //$NON-NLS-1$
        "CommonModules/Foo\u0000/Module.bsl", //$NON-NLS-1$
        "CommonModules/Foo\n/Module.bsl", //$NON-NLS-1$
    };

    private static final String[] ACCEPTED = {
        "CommonModules/Foo/Module.bsl", //$NON-NLS-1$
        "CommonModules\\Foo\\Module.bsl", //$NON-NLS-1$
        "./CommonModules/Foo/Module.bsl", //$NON-NLS-1$
        "Catalogs/Products/Forms/ItemForm/Module.bsl", //$NON-NLS-1$
        "CommonModules/\u041E\u0431\u0449\u0438\u0439\u041C\u043E\u0434\u0443\u043B\u044C/Module.bsl", //$NON-NLS-1$
        "CommonModules/Foo..Bar/Module.bsl", //$NON-NLS-1$
        "CommonModules/.hidden/Module.bsl", //$NON-NLS-1$
        "CommonModules/Console/Module.bsl", //$NON-NLS-1$
    };

    @Test
    public void everyNonRelativeOrClimbingSpellingIsRefusedNamingTheParameter()
    {
        for (String value : REFUSED)
        {
            for (boolean windows : new boolean[] { true, false })
            {
                String problem = PathSpelling.relativeProblem(value, "modulePath", windows); //$NON-NLS-1$
                assertNotNull("must be refused: " + PathSpelling.display(value), problem); //$NON-NLS-1$
                assertTrue(problem, problem.startsWith("modulePath ")); //$NON-NLS-1$
                assertTrue(problem, problem.endsWith('\'' + PathSpelling.display(value) + '\''));
            }
        }
    }

    @Test
    public void ordinaryRelativeModulePathsAreAcceptedIncludingCyrillicNames()
    {
        for (String value : ACCEPTED)
        {
            for (boolean windows : new boolean[] { true, false })
            {
                assertNull(value, PathSpelling.relativeProblem(value, "modulePath", windows)); //$NON-NLS-1$
            }
        }
    }

    @Test
    public void reservedDeviceNamesAreRefusedOnWindowsOnly()
    {
        for (String value : new String[] { "CommonModules/CON/Module.bsl", "nul.bsl", "CommonModules/com1.txt/x", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "CommonModules/LPT\u00B9/Module.bsl", "CommonModules/conout$/Module.bsl", "CommonModules/AUX .bsl" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            String problem = PathSpelling.relativeProblem(value, "modulePath", true); //$NON-NLS-1$
            assertNotNull(value, problem);
            assertTrue(problem, problem.contains("reserved device")); //$NON-NLS-1$
            assertNull(value, PathSpelling.relativeProblem(value, "modulePath", false)); //$NON-NLS-1$
        }
    }

    @Test
    public void absoluteFormsGetTheRelativeRuleAndAColonGetsItsOwnRule()
    {
        assertTrue(PathSpelling.relativeProblem("C:/x", "filePath", true).contains("must be relative")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(PathSpelling.relativeProblem("file:x", "filePath", true).contains("must be relative")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(PathSpelling.relativeProblem("a/b:c", "filePath", true).contains("must not contain ':'")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue(PathSpelling.relativeProblem("a/../b", "filePath", true).contains("'..'")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void controlCharactersAreShownEscapedInTheRefusal()
    {
        String problem = PathSpelling.relativeProblem("a\u0007b", "modulePath", true); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(problem, problem.contains("a\\u0007b")); //$NON-NLS-1$
        assertFalse(problem.contains("\u0007")); //$NON-NLS-1$
        assertEquals("x\\u000Ay", PathSpelling.display("x\ny")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void networkAndDeviceSpellingsAreRecognisedAndLocalPathsAreNot()
    {
        for (String value : new String[] { "\\\\192.0.2.1\\share", "//192.0.2.1/share", "\\/192.0.2.1/share", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "\\\\?\\C:\\x", "\\\\.\\pipe\\x", "\\??\\C:\\x" }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertTrue(value, PathSpelling.isNetworkOrDevice(value));
        }
        for (String value : new String[] { "C:\\x", "/tmp/x", "\\x", "relative/x", "", null }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        {
            assertFalse(String.valueOf(value), PathSpelling.isNetworkOrDevice(value));
        }
    }

    @Test
    public void aNameSegmentHasNoSeparatorColonOrDotsOnlyForm()
    {
        assertTrue(PathSpelling.isNameSegment("Products")); //$NON-NLS-1$
        assertTrue(PathSpelling.isNameSegment("\u0422\u043E\u0432\u0430\u0440\u044B")); //$NON-NLS-1$
        for (String bad : new String[] { "", ".", "..", "a/b", "a\\b", "C:", "a\u0001", null }) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        {
            assertFalse(String.valueOf(bad), PathSpelling.isNameSegment(bad));
        }
    }

    /** The lexical owner must not be able to touch the filesystem: no java.nio import, no File method call. */
    @Test
    public void theSpellingJudgeHasNoFilesystemAccess() throws IOException
    {
        Path source = com.ditrix.edt.mcp.server.SourceTree.root()
            .resolve("mcp/bundles/com.ditrix.edt.mcp.server/src/com/ditrix/edt/mcp/server/utils/PathSpelling.java"); //$NON-NLS-1$
        String text = Files.readString(source, StandardCharsets.UTF_8);
        assertFalse(text.contains("java.nio")); //$NON-NLS-1$
        assertFalse(text.contains("new File(")); //$NON-NLS-1$
        assertFalse(text.contains("ResourcesPlugin")); //$NON-NLS-1$
    }
}
