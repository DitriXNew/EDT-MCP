/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.eclipse.core.runtime.CoreException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.utils.ObjectScopeFilter;
import com.ditrix.edt.mcp.server.utils.ResourceTextSearch;
import com.ditrix.edt.mcp.server.utils.SearchFixtureProject;
import com.ditrix.edt.mcp.server.utils.SearchScope;

/**
 * The scope and the hit names of {@code search_in_code} and {@code search_in_dcs} through the tools on a real
 * workspace project: {@code objects} (substring over each hit's FQN, Russian or English type tokens),
 * {@code moduleTypes} (English or Russian kind tokens), the exclusivity with {@code objectFqns}, hits named by
 * ({@code fqn}, {@code moduleType}) or the template FQN and never by a path, and a scope that selects no file.
 */
public class SearchScopeToolTest
{
    private static final String ALPHA = "CommonModules/Alpha/Module.bsl"; //$NON-NLS-1$
    private static final String MY_MODULE = "\u041c\u043e\u0439\u041c\u043e\u0434\u0443\u043b\u044c"; //$NON-NLS-1$
    private static final String GOODS = "\u0422\u043e\u0432\u0430\u0440\u044b"; //$NON-NLS-1$
    private static final String BETA = "CommonModules/" + MY_MODULE + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
    private static final String MANAGER = "Catalogs/" + GOODS + "/ManagerModule.bsl"; //$NON-NLS-1$ //$NON-NLS-2$

    private static final String NO_FILE_WARNING = "**Warning:** the scope ('objects', 'objectFqns', 'moduleTypes' " //$NON-NLS-1$
        + "or 'metadataType') selected none of the 3 files, so nothing was searched (files are named like `Catalog." //$NON-NLS-1$
        + GOODS + " ManagerModule`)"; //$NON-NLS-1$

    private SearchFixtureProject fixture;

    @Before
    public void setUp() throws CoreException
    {
        fixture = SearchFixtureProject.create();
        fixture.file("src/" + ALPHA, "Needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/" + BETA, "Needle\nneedle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/" + MANAGER, "x\nneedle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/Reports/Stock/Templates/Main/Template.dcs", "<needle/>\n"); //$NON-NLS-1$ //$NON-NLS-2$
        fixture.file("src/CommonTemplates/Analytics/Template.dcs", "<needle/>\n"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @After
    public void tearDown() throws CoreException
    {
        fixture.close();
    }

    private Map<String, String> params(String... more)
    {
        Map<String, String> params = new HashMap<>();
        params.put("projectName", fixture.name()); //$NON-NLS-1$
        params.put("query", "needle"); //$NON-NLS-1$ //$NON-NLS-2$
        for (int i = 0; i < more.length; i += 2)
        {
            params.put(more[i], more[i + 1]);
        }
        return params;
    }

    /** Every module is read: the project of the fixture has no text index. */
    private String code(String... more)
    {
        Map<String, String> params = params(more);
        params.put("fullScan", "true"); //$NON-NLS-1$ //$NON-NLS-2$
        return new SearchInCodeTool().execute(params);
    }

    private String count(String... more)
    {
        String[] all = java.util.Arrays.copyOf(more, more.length + 2);
        all[more.length] = "outputMode"; //$NON-NLS-1$
        all[more.length + 1] = "count"; //$NON-NLS-1$
        return code(all);
    }

    private static String countText(int matches, int files)
    {
        return "## Search Count for \"needle\"\n\n**Total matching lines:** " + matches + " in **" + files //$NON-NLS-1$ //$NON-NLS-2$
            + "** files\n"; //$NON-NLS-1$
    }

    private static void assertNoPath(String text)
    {
        assertFalse(text, text.contains("src/")); //$NON-NLS-1$
        assertFalse(text, text.contains(".bsl")); //$NON-NLS-1$
        assertFalse(text, text.contains("CommonModules/")); //$NON-NLS-1$
        assertFalse(text, text.contains("Template.dcs")); //$NON-NLS-1$
    }

    // ---- hits are named by the pair, never by a path ----

    @Test
    public void testEveryModeNamesTheModuleByItsPair()
    {
        String full = code();
        assertTrue(full, full.contains("### CommonModule.Alpha Module\n")); //$NON-NLS-1$
        assertTrue(full, full.contains("### CommonModule." + MY_MODULE + " Module\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(full, full.contains("### Catalog." + GOODS + " ManagerModule\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNoPath(full);

        String lines = code("outputMode", "lines"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(lines, lines.contains("CommonModule." + MY_MODULE + " Module:2 [module body]: needle\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(lines, lines.contains("Catalog." + GOODS + " ManagerModule:2 [module body]: needle\n")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNoPath(lines);

        String files = code("outputMode", "files"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(files, files.contains("| fqn | moduleType | Matching lines | Methods |")); //$NON-NLS-1$
        assertTrue(files, files.contains("| CommonModule.Alpha | Module | 1 |")); //$NON-NLS-1$
        assertTrue(files, files.contains("| Catalog." + GOODS + " | ManagerModule | 1 |")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNoPath(files);
    }

    @Test
    public void testAFileOutsideTheMetadataTreeIsNamedByItsProjectRelativeName() throws CoreException
    {
        fixture.file("src/Stray/Loose.bsl", "needle\n"); //$NON-NLS-1$ //$NON-NLS-2$
        String files = code("outputMode", "files"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(files, files.contains("| src/Stray/Loose.bsl | outsideMetadata | 1 |")); //$NON-NLS-1$
        String lines = code("outputMode", "lines"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(lines, lines.contains("src/Stray/Loose.bsl (outsideMetadata):1 [module body]: needle\n")); //$NON-NLS-1$
        assertTrue("a file outside the tree passes no object filter", //$NON-NLS-1$
            count("objects", "[\"Stray\"]").startsWith(countText(0, 0))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ---- objects: a substring of the hit's FQN, either language ----

    @Test
    public void testObjectsSelectByNameInBothLanguages()
    {
        assertEquals(countText(2, 1), count("objects", "[\"" + MY_MODULE + "\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("case-insensitive", countText(2, 1), //$NON-NLS-1$
            count("objects", "[\"commonmodule.\u043c\u043e\u0439\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("a Russian type token", countText(2, 1), //$NON-NLS-1$
            count("objects", "[\"\u041e\u0431\u0449\u0438\u0439\u041c\u043e\u0434\u0443\u043b\u044c." + MY_MODULE //$NON-NLS-1$ //$NON-NLS-2$
                + "\"]")); //$NON-NLS-1$
        assertEquals("entries are alternatives", countText(3, 2), //$NON-NLS-1$
            count("objects", "[\"Alpha\", \"" + MY_MODULE + "\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("the module kind is part of the location", countText(1, 1), //$NON-NLS-1$
            count("objects", "[\"" + GOODS + ".ManagerModule\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    // ---- moduleTypes ----

    @Test
    public void testModuleTypesSelectByKindInBothLanguages()
    {
        assertEquals(countText(1, 1), count("moduleTypes", "[\"ManagerModule\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(countText(1, 1), count("moduleTypes", //$NON-NLS-1$
            "[\"\u041c\u043e\u0434\u0443\u043b\u044c\u041c\u0435\u043d\u0435\u0434\u0436\u0435\u0440\u0430\"]")); //$NON-NLS-1$
        assertEquals(countText(3, 2), count("moduleTypes", "[\"Module\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("moduleTypes and objects combine", //$NON-NLS-1$
            count("moduleTypes", "[\"ManagerModule\"]", "objects", "[\"Alpha\"]").startsWith(countText(0, 0))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void testAnUnknownModuleTypeIsRefusedWithTheKinds()
    {
        String text = code("moduleTypes", "[\"FormModule\"]"); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(text, text.contains("Unknown moduleTypes value 'FormModule'")); //$NON-NLS-1$
        assertTrue(text, text.contains("ObjectModule, ManagerModule")); //$NON-NLS-1$
    }

    @Test
    public void testObjectsAndObjectFqnsAreExclusive()
    {
        for (SearchToolCall tool : List.<SearchToolCall> of(p -> new SearchInCodeTool().execute(p),
            p -> new SearchInDcsTool().execute(p)))
        {
            String text = tool.run(params("objects", "[\"Alpha\"]", "objectFqns", "[\"CommonModule.Alpha\"]")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            assertTrue(text, text.contains("not both")); //$NON-NLS-1$
            assertFalse(text, text.contains("## Search")); //$NON-NLS-1$
        }
    }

    private interface SearchToolCall
    {
        String run(Map<String, String> params);
    }

    // ---- a scope that selects no file says so ----

    @Test
    public void testEveryModeWarnsWhenTheScopeSelectsNoFile()
    {
        String gamma = "[\"Gamma\"]"; //$NON-NLS-1$
        assertEquals(countText(0, 0) + NO_FILE_WARNING + "\n", count("objects", gamma)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("## Search Results for \"needle\"\n\n**Total:** 0 matching lines in 0 files\n" //$NON-NLS-1$
            + NO_FILE_WARNING + "\n\nNo matches found.\n", code("objects", gamma)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("## Search Lines for \"needle\"\n\n**Total:** 0 matching lines in 0 files\n" //$NON-NLS-1$
            + NO_FILE_WARNING + "\n\nNo matches found.\n", code("objects", gamma, "outputMode", "lines")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals("## Search Files for \"needle\"\n\n**Total matching lines:** 0 in **0** files\n\n" //$NON-NLS-1$
            + NO_FILE_WARNING + "\n\nNo matches found.\n", code("objects", gamma, "outputMode", "files")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(count("moduleTypes", "[\"SessionModule\"]").contains("selected none of the 3 files")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testNoWarningWhenTheScopeSelectedAFileWithoutAMatch()
    {
        String text = code("objects", "[\"Alpha\"]", "query", "zzz"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(text, text.contains("No matches found.")); //$NON-NLS-1$
        assertFalse(text, text.contains("selected none")); //$NON-NLS-1$
        String typed = code("objects", "[\"Alpha\"]", "metadataType", "documents"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertTrue(typed, typed.contains("**Total:** 0 matching lines in 0 files")); //$NON-NLS-1$
        assertFalse("the scope did select a module; the type filter is another matter", //$NON-NLS-1$
            typed.contains("selected none")); //$NON-NLS-1$
        assertFalse(code("query", "zzz").contains("selected none")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    // ---- search_in_dcs: the template FQN ----

    @Test
    public void testDcsHitsAreNamedByTheTemplateFqnInEveryMode()
    {
        SearchInDcsTool dcs = new SearchInDcsTool();
        String full = dcs.execute(params());
        assertTrue(full, full.contains("### Report.Stock.Template.Main\n")); //$NON-NLS-1$
        assertTrue(full, full.contains("### CommonTemplate.Analytics\n")); //$NON-NLS-1$
        assertNoPath(full);
        String lines = dcs.execute(params("outputMode", "lines")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(lines, lines.contains("Report.Stock.Template.Main:1: <needle/>\n")); //$NON-NLS-1$
        assertNoPath(lines);
        String files = dcs.execute(params("outputMode", "files")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(files, files.contains("| fqn | Matching lines |")); //$NON-NLS-1$
        assertTrue(files, files.contains("| Report.Stock.Template.Main | 1 |")); //$NON-NLS-1$
        assertNoPath(files);
    }

    @Test
    public void testDcsObjectsSelectTheTemplateInBothLanguages()
    {
        for (String owner : new String[] { "Report.Stock", "\u041e\u0442\u0447\u0435\u0442.Stock" }) //$NON-NLS-1$ //$NON-NLS-2$
        {
            String text = new SearchInDcsTool().execute(params("objects", "[\"" + owner + "\"]", "outputMode", "files")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            assertTrue(text, text.contains("**Total matching lines:** 1 in **1** files")); //$NON-NLS-1$
            assertTrue(text, text.contains("| Report.Stock.Template.Main | 1 |")); //$NON-NLS-1$
            assertFalse(text, text.contains("CommonTemplate")); //$NON-NLS-1$
        }
    }

    @Test
    public void testDcsWarnsWhenTheScopeSelectsNoFile()
    {
        String text = new SearchInDcsTool().execute(params("objects", "[\"DataProcessor.\"]")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(text, text.contains("**Warning:** the scope ('objects' or 'objectFqns') selected none of the 2 " //$NON-NLS-1$
            + "files, so nothing was searched (files are named like `CommonTemplate.Analytics`)\n")); //$NON-NLS-1$
        assertTrue(text, text.contains("No matches found.")); //$NON-NLS-1$
    }

    @Test
    public void testAnInterruptedWalkDoesNotClaimTheScopeMatchedNothing() throws CoreException
    {
        SearchScope scope = SearchScope.of(ObjectScopeFilter.variants(List.of("Gamma"), false), false, Set.of()); //$NON-NLS-1$
        ResourceTextSearch search = new ResourceTextSearch(Pattern.compile("needle"), ".bsl", scope, null, //$NON-NLS-1$ //$NON-NLS-2$
            100, 0, false);
        search.visit(fixture.project().findMember("src/" + MANAGER)); //$NON-NLS-1$
        assertTrue("one file met and rejected by the scope", search.scopeMatchedNoFile()); //$NON-NLS-1$
        Thread.currentThread().interrupt();
        try
        {
            search.visit(fixture.project().findMember("src/CommonModules")); //$NON-NLS-1$
        }
        finally
        {
            Thread.interrupted();
        }
        assertTrue(search.wasInterrupted());
        assertFalse("the walk stopped before it could meet a file the scope selects", //$NON-NLS-1$
            search.scopeMatchedNoFile());
    }
}
