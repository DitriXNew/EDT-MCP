/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.Status;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;

/** Bounded real disk reads and production resource scanning/rendering without a live workspace. */
public class TextTemplateSearchTest
{
    private static final String REPORT = "Reports/Отчет/Templates/Запрос/Template.txt"; //$NON-NLS-1$
    private static final String COMMON = "CommonTemplates/Query/Template.txt"; //$NON-NLS-1$
    private static final String REPORT_KEY = "src/" + REPORT; //$NON-NLS-1$
    private static final String REPORT_FQN = "Report.Отчет.Template.Запрос"; //$NON-NLS-1$

    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private IFile file(String displayPath, String text) throws Exception
    {
        return file(displayPath, text.getBytes(StandardCharsets.UTF_8), "UTF-8"); //$NON-NLS-1$
    }

    private IFile file(String displayPath, byte[] bytes, String charset) throws Exception
    {
        Path disk = temporary.newFile().toPath();
        Files.write(disk, bytes);
        return (IFile)Proxy.newProxyInstance(IFile.class.getClassLoader(), new Class<?>[] { IFile.class },
            (proxy, method, args) -> {
                switch (method.getName())
                {
                    case "getName": //$NON-NLS-1$
                        return displayPath.substring(displayPath.lastIndexOf('/') + 1);
                    case "getType": //$NON-NLS-1$
                        return IResource.FILE;
                    case "isLinked": //$NON-NLS-1$
                        return Boolean.FALSE;
                    case "getProject": //$NON-NLS-1$
                        return null;
                    case "getLocation": //$NON-NLS-1$
                        return org.eclipse.core.runtime.Path.fromOSString(disk.toString());
                    case "getProjectRelativePath": //$NON-NLS-1$
                        return new org.eclipse.core.runtime.Path("src/" + displayPath); //$NON-NLS-1$
                    case "getCharset": //$NON-NLS-1$
                        if (charset == null)
                        {
                            throw new CoreException(Status.error("Charset unavailable")); //$NON-NLS-1$
                        }
                        return charset;
                    case "getContents": //$NON-NLS-1$
                        return new ByteArrayInputStream(Files.readAllBytes(disk));
                    default:
                        throw new UnsupportedOperationException(method.getName());
                }
            });
    }

    private ResourceTextSearch scan(String query, boolean sensitive, SearchScope scope, String prefix,
        int limit, boolean details, IFile... files) throws Exception
    {
        Pattern pattern = Pattern.compile(Pattern.quote(query), sensitive ? 0
            : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
        // Reader/rendering tests supply known eligibility; separate metadata tests use the real resolver.
        ResourceTextSearch search = ResourceTextSearch.withTextTemplates(pattern, scope, prefix,
            limit, 5, details, path -> true);
        for (IFile file : files)
        {
            search.visit(file);
        }
        search.finish();
        return search;
    }

    private static SearchScope objects(String entry)
    {
        return SearchScope.of(ObjectScopeFilter.variants(List.of(entry), false), false, java.util.Set.of());
    }

    private String render(String mode, ResourceTextSearch search)
    {
        return SearchResultFormatter.forCode().format(mode, "needle", search, 1, 0); //$NON-NLS-1$
    }

    @Test
    public void testOnlyTemplatePathsQualify()
    {
        assertTrue(TextTemplateSearch.isTemplate(REPORT));
        assertTrue(TextTemplateSearch.isTemplate(COMMON));
        assertFalse(TextTemplateSearch.isTemplate("Notes/Template.txt")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("Reports/X/Templates/T/notes.txt")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("Reports/X/Templates/T/Other/Template.txt")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("CommonTemplates/T/Other/Template.txt")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("Reports/X/Templates/T/Template.dcs")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("Arbitrary/X/Templates/T/Template.txt")); //$NON-NLS-1$
        assertFalse(TextTemplateSearch.isTemplate("Reports/X/Forms/F/Templates/T/Template.txt")); //$NON-NLS-1$
    }

    private Configuration metadata()
    {
        var factory = MdClassFactory.eINSTANCE;
        var config = factory.createConfiguration();
        var report = factory.createReport();
        report.setName("Отчет"); //$NON-NLS-1$
        report.getSynonym().put("en", "Report alias"); //$NON-NLS-1$ //$NON-NLS-2$
        config.getReports().add(report);
        var template = factory.createTemplate();
        template.setName("Запрос"); //$NON-NLS-1$
        template.getSynonym().put("en", "Template alias"); //$NON-NLS-1$ //$NON-NLS-2$
        template.setTemplateType(TemplateType.TEXT_DOCUMENT);
        report.getTemplates().add(template);
        var common = factory.createCommonTemplate();
        common.setName("Query"); //$NON-NLS-1$
        common.setTemplateType(TemplateType.TEXT_DOCUMENT);
        config.getCommonTemplates().add(common);
        var processor = factory.createDataProcessor();
        processor.setName("Processor"); //$NON-NLS-1$
        config.getDataProcessors().add(processor);
        var nested = factory.createTemplate();
        nested.setName("Text"); //$NON-NLS-1$
        nested.setTemplateType(TemplateType.TEXT_DOCUMENT);
        processor.getTemplates().add(nested);
        return config;
    }

    @Test
    public void testMetadataRequiresTextDocumentAndExactOwnerNames()
    {
        Configuration config = metadata();
        MetadataScope scope = MetadataScope.ofConfiguration(config);
        assertTrue(TextTemplateSearch.isTextTemplate(scope, REPORT));
        assertTrue(TextTemplateSearch.isTextTemplate(scope, COMMON));
        assertTrue(TextTemplateSearch.isTextTemplate(scope, "DataProcessors/Processor/Templates/Text/Template.txt"));
        for (String path : List.of("Reports/Missing/Templates/Запрос/Template.txt",
            "Reports/Отчет/Templates/Orphan/Template.txt", "Reports/Report alias/Templates/Запрос/Template.txt",
            "Reports/Отчет/Templates/Template alias/Template.txt", "Reports/отчет/Templates/Запрос/Template.txt",
            "DataProcessors/Отчет/Templates/Запрос/Template.txt", "CommonTemplates/Missing/Template.txt",
            "Arbitrary/Отчет/Templates/Запрос/Template.txt"))
        {
            assertFalse(path, TextTemplateSearch.isTextTemplate(scope, path));
        }
        config.getReports().get(0).getTemplates().get(0).setTemplateType(TemplateType.SPREADSHEET_DOCUMENT);
        config.getCommonTemplates().get(0).setTemplateType(TemplateType.HTML_DOCUMENT);
        assertFalse(TextTemplateSearch.isTextTemplate(scope, REPORT));
        assertFalse(TextTemplateSearch.isTextTemplate(scope, COMMON));
    }

    @Test
    public void testOrphanAndNonTextFilesCannotMatchOrConsumeBudget() throws Exception
    {
        Configuration config = metadata();
        config.getCommonTemplates().get(0).setTemplateType(TemplateType.DATA_COMPOSITION_SCHEMA);
        MetadataScope scope = MetadataScope.ofConfiguration(config);
        ResourceTextSearch search = ResourceTextSearch.withTextTemplates(Pattern.compile("needle"),
            null, null, 10, 0, true, path -> TextTemplateSearch.isTextTemplate(scope, path));
        search.visit(file(COMMON, "needle".repeat(50_000)));
        search.visit(file("Reports/Отчет/Templates/Orphan/Template.txt", "needle".repeat(50_000)));
        search.visit(file("Reports/Gone/Templates/Запрос/Template.txt", "needle"));
        search.visit(file("Arbitrary/Отчет/Templates/Запрос/Template.txt", "needle"));
        search.visit(file(REPORT, "needle"));
        search.finish();
        assertEquals(List.of(REPORT_KEY), List.copyOf(search.getMatchCountByFile().keySet()));
        assertEquals(6, search.getTextTemplates().getBytesRead());
        assertEquals(0, search.getTextTemplates().getOversizedFiles());
        assertEquals(0, search.getTextTemplates().getBudgetSkippedFiles());
        assertEquals(0, search.getSkippedFiles());
        assertTrue(search.isComplete());
    }

    @Test
    public void testUnavailableMetadataIsIncompleteInEveryModeBeforeAnyRead() throws Exception
    {
        ResourceTextSearch search = ResourceTextSearch.withTextTemplates(Pattern.compile("needle"),
            null, null, 10, 0, true, path -> TextTemplateSearch.isTextTemplate((MetadataScope)null, path));
        search.visit(file(REPORT, "needle"));
        search.finish();
        assertEquals(1, search.getSkippedFiles());
        assertEquals(0, search.getTextTemplates().getBytesRead());
        assertEquals(0, search.getTotalMatches());
        assertIncomplete(search);
    }

    @Test
    public void testProjectEligibilityUsesSharedReadBoundaryWithoutWorkspaceOrWaits() throws Exception
    {
        var project = org.mockito.Mockito.mock(org.eclipse.core.resources.IProject.class);
        org.mockito.Mockito.when(project.exists()).thenReturn(true);
        var constructor = ProjectContext.class.getDeclaredConstructor(String.class,
            org.eclipse.core.resources.IProject.class);
        constructor.setAccessible(true);
        ProjectContext context = constructor.newInstance("P", project);
        var pluginField = com.ditrix.edt.mcp.server.Activator.class.getDeclaredField("plugin");
        pluginField.setAccessible(true);
        Object savedPlugin = pluginField.get(null);
        var plugin = org.mockito.Mockito.mock(com.ditrix.edt.mcp.server.Activator.class);
        var manager = org.mockito.Mockito.mock(com._1c.g5.v8.dt.core.platform.IBmModelManager.class);
        var model = org.mockito.Mockito.mock(com._1c.g5.v8.bm.integration.IBmModel.class);
        var provider = org.mockito.Mockito.mock(com._1c.g5.v8.dt.core.platform.IConfigurationProvider.class);
        org.mockito.Mockito.when(plugin.getBmModelManager()).thenReturn(manager);
        org.mockito.Mockito.when(plugin.getConfigurationProvider()).thenReturn(provider);
        org.mockito.Mockito.when(manager.getModel(project)).thenReturn(model);
        int[] depth = {0};
        int[] reads = {0};
        Configuration config = metadata();
        org.mockito.Mockito.when(provider.getConfiguration(project)).thenAnswer(invocation -> {
            assertEquals(1, depth[0]);
            return config;
        });
        org.mockito.Mockito.when(model.executeReadonlyTask(org.mockito.ArgumentMatchers.any()))
            .thenAnswer(invocation -> {
                reads[0]++;
                depth[0]++;
                try
                {
                    com._1c.g5.v8.bm.integration.IBmTask<?> task = invocation.getArgument(0);
                    Object result = task.execute(null, null);
                    ReadBoundaryAssertions.assertNoLiveBmValue(result);
                    return result;
                }
                finally
                {
                    depth[0]--;
                }
            });
        pluginField.set(null, plugin);
        try
        {
            assertTrue(TextTemplateSearch.isTextTemplate(context, REPORT));
            assertEquals(1, reads[0]);
            assertEquals(0, depth[0]);
            org.mockito.Mockito.doReturn(null).when(provider).getConfiguration(project);
            assertThrows(IllegalStateException.class, () -> TextTemplateSearch.isTextTemplate(context, REPORT));
            org.mockito.Mockito.when(manager.getModel(project)).thenReturn(null);
            assertThrows(RuntimeException.class, () -> TextTemplateSearch.isTextTemplate(context, REPORT));
        }
        finally
        {
            pluginField.set(null, savedPlugin);
        }
    }

    @Test
    public void testFiltersAvoidMetadataChecksAndFailuresDoNotHideLaterMatches() throws Exception
    {
        int[] checked = {0};
        ResourceTextSearch search = ResourceTextSearch.withTextTemplates(Pattern.compile("needle"),
            objects(".Template."), "Reports/", 10, 0, true, path -> {
                checked[0]++;
                if (path.equals(REPORT_KEY))
                {
                    throw new IllegalStateException("Metadata read failed");
                }
                return true;
            });
        search.visit(file(COMMON, "needle"));
        search.visit(file("Reports/R/Templates/T/notes.txt", "needle"));
        assertEquals(0, checked[0]);
        search.visit(file(REPORT, "needle"));
        search.visit(file("Reports/R/Templates/T/Template.txt", "needle"));
        search.finish();
        assertEquals(2, checked[0]);
        assertEquals(1, search.getTotalMatches());
        assertEquals(6, search.getTextTemplates().getBytesRead());
        assertEquals(1, search.getSkippedFiles());
        assertIncomplete(search);
    }

    private void assertIncomplete(ResourceTextSearch search)
    {
        assertFalse(search.isComplete());
        for (String mode : List.of("full", "lines", "files", "count"))
        {
            String text = render(mode, search);
            assertTrue(text, text.contains("INCOMPLETE"));
            assertFalse(text, text.contains("No matches found."));
            String capped = SearchResultFormatter.forCode().format(mode, "q".repeat(30_000), search, 1, 0);
            assertTrue(capped, capped.contains("INCOMPLETE"));
            assertTrue(capped.length() < OutputSizeGuard.MAX_CONTENT_CHARS);
        }
    }

    @Test
    public void testMalformedBytesNeverFabricateMatchesAndStillConsumeBudget() throws Exception
    {
        for (byte[] bytes : List.of(new byte[] {'a', (byte)0xc3, 0x28},
            new byte[] {(byte)0xef, (byte)0xbb, (byte)0xbf, (byte)0xc3},
            new byte[] {(byte)0xff, (byte)0xfe, 0x00, (byte)0xd8}))
        {
            ResourceTextSearch search = scan("\ufffd", true, null, null, 10, true,
                file(REPORT, bytes, "UTF-8"));
            assertEquals(0, search.getTotalMatches());
            assertEquals(bytes.length, search.getTextTemplates().getBytesRead());
            assertEquals(1, search.getSkippedFiles());
            assertIncomplete(search);
        }
    }

    @Test
    public void testBomEncodingsOverrideWorkspaceCharsetAndKeepColumnOne() throws Exception
    {
        for (String encoding : List.of("UTF-8", "UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE"))
        {
            byte[] bytes = "\ufeffneedle\nВЫБРАТЬ".getBytes(Charset.forName(encoding));
            ResourceTextSearch search = scan("needle", true, null, null, 10, true,
                file(REPORT, bytes, "ISO-8859-1"));
            assertTrue(encoding, search.isComplete());
            assertEquals(encoding, 1, search.getTotalMatches());
            assertEquals(encoding, 1, search.getMatchesByFile().get(REPORT_KEY).get(0).getColumn());
            assertEquals(encoding, bytes.length, search.getTextTemplates().getBytesRead());
        }
        byte[] bytes = "needle ВЫБРАТЬ".getBytes(Charset.forName("windows-1251"));
        assertEquals(1, scan("ВЫБРАТЬ", true, null, null, 10, true,
            file(REPORT, bytes, "windows-1251")).getTotalMatches());
    }

    @Test
    public void testUnavailableOrInvalidCharsetCannotSilentlyFallBack() throws Exception
    {
        for (String charset : new String[] {null, "not-a-charset", "US-ASCII"})
        {
            ResourceTextSearch search = scan("needle", true, null, null, 10, true,
                file(REPORT, "needle я".getBytes(StandardCharsets.UTF_8), charset));
            assertEquals(0, search.getTotalMatches());
            assertEquals(1, search.getSkippedFiles());
            assertIncomplete(search);
        }
    }

    @Test
    public void testUnreadableFileAndInterruptedScanCannotClaimCompleteCounts() throws Exception
    {
        IFile missing = file(REPORT, "needle");
        Files.move(missing.getLocation().toFile().toPath(), temporary.newFolder().toPath().resolve("moved.txt"));
        ResourceTextSearch search = scan("needle", true, null, null, 10, true, missing);
        assertIncomplete(search);
        ResourceTextSearch interrupted = scan("needle", true, null, null, 10, true);
        IFile file = file(REPORT, "needle");
        Thread.currentThread().interrupt();
        try
        {
            interrupted.visit(file);
            assertTrue(interrupted.wasInterrupted());
            assertIncomplete(interrupted);
        }
        finally
        {
            Thread.interrupted();
        }
    }

    @Test
    public void testDefaultScanStillReadsOnlyBslAndDoesNotConsumeTemplateBudget() throws Exception
    {
        ResourceTextSearch search = new ResourceTextSearch(Pattern.compile("needle"), //$NON-NLS-1$
            ".bsl", //$NON-NLS-1$
            null, null, 10, 0, true);
        search.visit(file(REPORT, "needle")); //$NON-NLS-1$
        search.visit(file("CommonModules/A/Module.bsl", "needle\n")); //$NON-NLS-1$ //$NON-NLS-2$
        search.finish();
        assertEquals(1, search.getTotalMatches());
        assertEquals(List.of("src/CommonModules/A/Module.bsl"), //$NON-NLS-1$
            List.copyOf(search.getMatchCountByFile().keySet()));
        assertNull(search.getTextTemplates());
        assertEquals(0, search.getMatchesByFile().values().iterator().next().get(0).getColumn());
        assertEquals("## Search Results for \"needle\"\n\n**Total:** 1 matching lines in 1 files\n\n" //$NON-NLS-1$
            + "### CommonModule.A Module\n\n**Line 1:**\n```bsl\n1: needle\n```\n\n", //$NON-NLS-1$
            render("full", search)); //$NON-NLS-1$
        assertEquals("## Search Lines for \"needle\"\n\n**Total:** 1 matching lines in 1 files\n\n" //$NON-NLS-1$
            + "```text\nCommonModule.A Module:1: needle\n```\n", render("lines", search)); //$NON-NLS-1$
        assertEquals("## Search Count for \"needle\"\n\n**Total matching lines:** 1 in **1** files\n", //$NON-NLS-1$
            render("count", search)); //$NON-NLS-1$
        assertEquals("## Search Files for \"needle\"\n\n**Total matching lines:** 1 in **1** files\n\n" //$NON-NLS-1$
            + MarkdownUtils.tableHeader("fqn", "moduleType", "Matching lines") //$NON-NLS-1$
            + MarkdownUtils.tableRow("CommonModule.A", "Module", "1"), render("files", search)); //$NON-NLS-1$
    }

    @Test
    public void testLiteralBilingualCaseAndOriginalCoordinates() throws Exception
    {
        IFile file = file(REPORT, "\ufeffSELECT\r\n  ВЫБРАТЬ ВТ.Поле\r\nSELECT ВТ.Поле\n"); //$NON-NLS-1$
        ResourceTextSearch search = scan("вт.поле", false, null, null, 10, true, file); //$NON-NLS-1$
        assertEquals(2, search.getTotalMatches());
        assertEquals(2, search.getMatchesByFile().get(REPORT_KEY).get(0).getLineNumber());
        assertEquals(11, search.getMatchesByFile().get(REPORT_KEY).get(0).getColumn());
        assertEquals(8, search.getMatchesByFile().get(REPORT_KEY).get(1).getColumn());
        assertEquals(0, scan("вт.поле", true, null, null, 10, true, file).getTotalMatches()); //$NON-NLS-1$
        assertEquals(1, scan("SELECT", true, null, null, 10, true, //$NON-NLS-1$
            file(COMMON, "SELECT\nВЫБРАТЬ\n")).getTotalMatches()); //$NON-NLS-1$
        assertEquals(0, scan("ВТ.*", false, null, null, 10, true, file).getTotalMatches()); //$NON-NLS-1$
    }

    @Test
    public void testLongHtmlTailIsFoundAndEveryDetailedModeIsBounded() throws Exception
    {
        String source = "<html>" + "x".repeat(200_000) + "needle</html>"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        ResourceTextSearch search = scan("needle", true, null, null, 10, true, file(REPORT, source)); //$NON-NLS-1$
        ResourceTextSearch.Match match = search.getMatchesByFile().get(REPORT_KEY).get(0);
        assertEquals(200_007, match.getColumn());
        assertEquals(300, match.getLineText().length());
        assertTrue(match.getLineText().endsWith("needle</html>")); //$NON-NLS-1$
        assertEquals(List.of(match.getLineText()), match.getContextLines());
        assertTrue(render("full", search).contains("Text template; Line 1, Column 200007")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(render("lines", search) //$NON-NLS-1$
            .contains(REPORT_FQN + ":1:200007 [text template]: ")); //$NON-NLS-1$
        assertTrue(render("files", search).contains("| " + REPORT_FQN + " |  | 1 | text template |")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String mode : List.of("full", "lines", "files")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertTrue(mode, render(mode, search).contains("Read a text template hit with get_metadata_details")); //$NON-NLS-1$
        }
        assertFalse(render("count", search).contains("get_metadata_details")); //$NON-NLS-1$ //$NON-NLS-2$
        for (String mode : List.of("full", "lines", "files", "count")) //$NON-NLS-1$
        {
            assertTrue(mode, render(mode, search).length() < 1000);
        }
    }

    @Test
    public void testContextNeverIncludesLongNeighbouringLinesAndFencesCannotCloseEarly() throws Exception
    {
        ResourceTextSearch search = scan("needle", true, null, null, 10, true, //$NON-NLS-1$
            file(REPORT, "a".repeat(1000) + "\n```needle\n" + "b".repeat(1000))); //$NON-NLS-1$
        String text = render("full", search); //$NON-NLS-1$
        assertTrue(text, text.contains("````text\n```needle\n````")); //$NON-NLS-1$
        assertFalse(text.contains("aaaa")); //$NON-NLS-1$
        assertFalse(text.contains("bbbb")); //$NON-NLS-1$
    }

    @Test
    public void testFileAndMetadataFiltersRunBeforeReadingAndBudgetAccounting() throws Exception
    {
        IFile report = file(REPORT, "needle"); //$NON-NLS-1$
        IFile common = file(COMMON, "needle"); //$NON-NLS-1$
        IFile huge = file("DataProcessors/P/Templates/T/Template.txt", "x".repeat(300_000)); //$NON-NLS-1$
        ResourceTextSearch search = scan("needle", true, objects(".Template."), "Reports/", 10, true, //$NON-NLS-1$
            report, common, huge);
        assertEquals(List.of(REPORT_KEY), List.copyOf(search.getMatchCountByFile().keySet()));
        assertEquals(6, search.getTextTemplates().getBytesRead());
        assertTrue(search.isComplete());
        assertEquals(1, scan("needle", true, objects("запрос"), //$NON-NLS-1$
            null, 10, true, report, common).getTotalMatches());
        assertEquals(1, scan("needle", true, objects("Report."), null, 10, true, report).getTotalMatches()); //$NON-NLS-1$
        ResourceTextSearch rejected = scan("needle", true,
            SearchScope.of(java.util.Set.of(), false, java.util.Set.of(BslModuleAddress.Kind.MODULE)), null, 10, true, report); //$NON-NLS-1$
        assertTrue(rejected.scopeMatchedNoFile());
        assertEquals(0, rejected.getTextTemplates().getBytesRead());
        assertEquals(1, scan("needle", true, null, "CommonTemplates/", //$NON-NLS-1$
            10, true, report, common).getTotalMatches());
    }

    @Test
    public void testLimitCapsDetailsButTotalsAndBudgetContinueAndLinesCountOnce() throws Exception
    {
        ResourceTextSearch search = scan("needle", true, null, null, 1, true, //$NON-NLS-1$
            file(REPORT, "needle needle\nneedle\n"), file(COMMON, "needle")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, search.getTotalMatches());
        assertEquals(2, search.getTotalMatchedFiles());
        assertEquals(1, search.getShownMatches());
        assertEquals(Integer.valueOf(2), search.getMatchCountByFile().get(REPORT_KEY));
        assertEquals(27, search.getTextTemplates().getBytesRead());
        assertEquals(0, scan("needle", true, null, null, 10, false, //$NON-NLS-1$
            file(COMMON, "needle")).getShownMatches()); //$NON-NLS-1$
    }

    @Test
    public void testFileLimitIsInclusiveAndMeasuredInBytes() throws Exception
    {
        TextTemplateSearch reader = new TextTemplateSearch();
        assertEquals(1, reader.read(file(REPORT, //$NON-NLS-1$
            "я".repeat(TextTemplateSearch.MAX_FILE_BYTES / 2))).size()); //$NON-NLS-1$
        assertEquals(TextTemplateSearch.MAX_FILE_BYTES, reader.getBytesRead());
        assertNull(reader.read(file(REPORT, "я".repeat(TextTemplateSearch.MAX_FILE_BYTES / 2) + "x"))); //$NON-NLS-1$
        assertEquals(1, reader.getOversizedFiles());
        assertEquals(TextTemplateSearch.MAX_FILE_BYTES, reader.getBytesRead());
    }

    @Test
    public void testTotalLimitIsInclusiveAndLaterSmallFilesCanUseRemainingBudget() throws Exception
    {
        TextTemplateSearch reader = new TextTemplateSearch();
        IFile full = file(REPORT, "x".repeat(TextTemplateSearch.MAX_FILE_BYTES)); //$NON-NLS-1$
        for (int i = 0; i < 15; i++)
        {
            assertEquals(1, reader.read(full).size());
        }
        reader.read(file(COMMON, "x")); //$NON-NLS-1$
        assertNull(reader.read(full));
        assertEquals(1, reader.getBudgetSkippedFiles());
        assertEquals(1, reader.read(file(COMMON, //$NON-NLS-1$
            "x".repeat(TextTemplateSearch.MAX_FILE_BYTES - 1))).size()); //$NON-NLS-1$
        assertEquals(TextTemplateSearch.MAX_TOTAL_BYTES, reader.getBytesRead());
        assertNull(reader.read(file(COMMON, "x"))); //$NON-NLS-1$
        assertEquals(2, reader.getBudgetSkippedFiles());
    }

    private ResourceTextSearch scanWithBothTemplateLimits(String name) throws Exception
    {
        ResourceTextSearch search = scan("needle", true, null, null, 1, true); //$NON-NLS-1$
        search.visit(file(REPORT, "x".repeat(TextTemplateSearch.MAX_FILE_BYTES + 1))); //$NON-NLS-1$
        String full = "x".repeat(TextTemplateSearch.MAX_FILE_BYTES);
        for (int i = 0; i < 16; i++)
        {
            search.visit(file("CommonTemplates/Query" + i + "/Template.txt", full));
        }
        search.visit(file("CommonTemplates/" + name + "/Template.txt", "needle"));
        search.finish();
        assertFalse(search.isComplete());
        assertEquals(1, search.getTextTemplates().getOversizedFiles());
        assertEquals(1, search.getTextTemplates().getBudgetSkippedFiles());
        for (String mode : List.of("full", "lines", "files", "count")) //$NON-NLS-1$
        {
            String text = render(mode, search);
            assertTrue(text, text.contains("INCOMPLETE")); //$NON-NLS-1$
            assertTrue(text, text.contains("1 template(s) skipped by the 256 KiB/file limit")); //$NON-NLS-1$
            assertTrue(text, text.contains("1 template(s) skipped by the 4 MiB total read limit")); //$NON-NLS-1$
            assertFalse(text, text.contains("No matches found.")); //$NON-NLS-1$
        }
        return search;
    }

    @Test
    public void testLastVisitedTemplateReadsFirstInPathOrder() throws Exception
    {
        // Last sorts before Query0, leaving room for only fifteen full templates.
        ResourceTextSearch search = scanWithBothTemplateLimits("Last");
        assertEquals(15 * TextTemplateSearch.MAX_FILE_BYTES + 6, search.getTextTemplates().getBytesRead());
        assertEquals(1, search.getTotalMatches());
        assertEquals(1, search.getTotalMatchedFiles());
        assertEquals(1, search.getShownMatches());
        assertEquals(List.of("src/CommonTemplates/Last/Template.txt"), List.copyOf(search.getMatchesByFile().keySet()));
        assertTrue(render("full", search).contains("**Text template; Line 1, Column 1:**"));
        assertTrue(render("lines", search).contains("CommonTemplate.Last:1:1 [text template]: needle\n"));
        assertTrue(render("files", search).contains("| CommonTemplate.Last |  | 1 | text template |"));
        assertTrue(render("count", search).contains("**Total matching lines:** 1 in **1** files"));
        search.visit(file("CommonModules/Last/Module.bsl", "needle"));
        search.finish();
        assertEquals(2, search.getTotalMatches());
    }

    @Test
    public void testBothLimitWarningsAndIncompleteAbsenceInEveryMode() throws Exception
    {
        // Tail sorts after all sixteen Query templates, so its only hit cannot be read.
        ResourceTextSearch search = scanWithBothTemplateLimits("Tail");
        assertEquals(TextTemplateSearch.MAX_TOTAL_BYTES, search.getTextTemplates().getBytesRead());
        assertEquals(0, search.getTotalMatches());
        assertEquals(0, search.getShownMatches());
        for (String mode : List.of("full", "lines", "files"))
        {
            String text = render(mode, search);
            assertTrue(text, text.contains("No matches in the files that were read, but the scan is INCOMPLETE "
                + "(text templates were skipped by byte limits)"));
        }
        assertTrue(render("count", search).contains("**Total matching lines:** 0 in **0** files"));
        // The template budget must not stop the BSL walk.
        search.visit(file("CommonModules/Last/Module.bsl", "needle")); //$NON-NLS-1$ //$NON-NLS-2$
        search.finish();
        assertEquals(1, search.getTotalMatches());
    }

    @Test
    public void testLimitWarningsSurviveHugeQueryEchoesInEveryMode() throws Exception
    {
        ResourceTextSearch search = scan("absent", true, null, null, 1, true, //$NON-NLS-1$
            file(REPORT, "x".repeat(TextTemplateSearch.MAX_FILE_BYTES + 1))); //$NON-NLS-1$
        for (String mode : List.of("full", "lines", "files", "count")) //$NON-NLS-1$
        {
            String text = SearchResultFormatter.forCode().format(mode, "q".repeat(30_000), search, 1, 0); //$NON-NLS-1$
            assertTrue(text.length() < OutputSizeGuard.MAX_CONTENT_CHARS);
            assertTrue(text, text.contains("Text template search is INCOMPLETE")); //$NON-NLS-1$
            assertFalse(text, text.contains("No matches found.")); //$NON-NLS-1$
        }
    }

    @Test
    public void testSnippetsDoNotSplitSurrogatePairs()
    {
        String line = "😀".repeat(400) + "needle"; //$NON-NLS-1$ //$NON-NLS-2$
        String snippet = TextTemplateSearch.snippet(line, 800);
        assertTrue(snippet.length() <= 300);
        assertFalse(Character.isLowSurrogate(snippet.charAt(0)));
        assertTrue(snippet.endsWith("needle")); //$NON-NLS-1$
        String middle = TextTemplateSearch.snippet("x" + "😀".repeat(400), 200); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(Character.isHighSurrogate(middle.charAt(middle.length() - 1)));
    }
}
