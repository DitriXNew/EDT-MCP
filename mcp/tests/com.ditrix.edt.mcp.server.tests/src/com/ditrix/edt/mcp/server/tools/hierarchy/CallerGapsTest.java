/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.hierarchy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceVisitor;
import org.eclipse.core.runtime.IPath;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.ecore.resource.impl.ResourceSetImpl;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com._1c.g5.v8.dt.bsl.model.Invocation;
import com._1c.g5.v8.dt.bsl.model.Module;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.CallerNode;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerExpansion.TransitiveContext;
import com.ditrix.edt.mcp.server.tools.hierarchy.CallerLocations.UnresolvedCall;
import com.ditrix.edt.mcp.server.tools.hierarchy.HierarchyRequest.RequestArgs;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolver;
import com.ditrix.edt.mcp.server.utils.BslCallTargetResolverTest;
import com.ditrix.edt.mcp.server.utils.BslTestModules;
import com.ditrix.edt.mcp.server.utils.CallGraphTraversal;

/** What the callers answer names when its search has gaps: modules EDT parsed, no type inference. */
public class CallerGapsTest
{
    private static final String PROJECT = "TestConfiguration"; //$NON-NLS-1$

    private static final List<String> ENGLISH = List.of(
        "Procedure Other(Receiver) Export", "\tReceiver.Price(1);", "EndProcedure", "", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "Function Total(Item, HasPrices) Export", "\tModule = Undefined;", "\tIf HasPrices Then", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "\t\tModule = Common.CommonModule(\"Prices\");", "\tEndIf;", "\tReturn Module.Price(Item);", "EndFunction"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    private static final List<String> RUSSIAN = List.of(
        "Процедура Другая(Получатель) Экспорт", "\tПолучатель.Цена(1);", "КонецПроцедуры", "", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "Функция Итог(Товар, ЕстьЦены) Экспорт", "\tМодуль = Неопределено;", "\tЕсли ЕстьЦены Тогда", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "\t\tМодуль = ОбщегоНазначения.ОбщийМодуль(\"Цены\");", "\tКонецЕсли;", "\tВозврат Модуль.Цена(Товар);", "КонецФункции"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$

    @Rule
    public final TemporaryFolder folder = new TemporaryFolder();

    /** Both answers of a search for {@code method} of the common module: depth 1, then depth 2. */
    private List<String> answers(String targetModule, String method, Map<String, List<String>> sources) throws Exception
    {
        List<String> answers = new ArrayList<>();
        for (int depth : List.of(1, 2))
        {
            TransitiveContext ctx = context(sources);
            String target = "CommonModules/" + targetModule + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            CallerNode root = new CallerNode(target, method, uri(target).appendFragment("//@methods.0"), 0, true); //$NON-NLS-1$
            if (depth == 1)
            {
                answers.add(new DirectCallers(resolver()).findSingleHopCallers(ctx, root, 100, false, () -> false));
                continue;
            }
            var result = CallGraphTraversal.traverse(new CallGraphTraversal.Node("root", root, true), depth, 100, //$NON-NLS-1$
                () -> false, (frontier, budget, expired) -> CallerExpansion.expandCallers(ctx, frontier, expired));
            answers.add(CallerReport.formatTransitiveCallersOutput(target, method,
                new RequestArgs(HierarchyRequest.KEY_CALLERS, method, null, 100, depth), result)
                + CallerReport.gapTables(ctx.unresolved.values(), ctx.unverified));
        }
        return answers;
    }

    private static BslCallTargetResolver resolver()
    {
        return new BslCallTargetResolver((access, expired) -> List.of());
    }

    private static URI uri(String path)
    {
        return BslCallTargetResolverTest.uri(path);
    }

    /** A project whose files hold {@code sources} by module name, each already parsed by EDT into the walk's set. */
    private TransitiveContext context(Map<String, List<String>> sources) throws Exception
    {
        var resources = new ResourceSetImpl();
        List<IFile> files = new ArrayList<>();
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(PROJECT);
        for (var source : sources.entrySet())
        {
            String path = "CommonModules/" + source.getKey() + "/Module.bsl"; //$NON-NLS-1$ //$NON-NLS-2$
            Resource resource = BslTestModules.parse(source.getValue()).eResource();
            resource.setURI(uri(path));
            resources.getResources().add(resource);
            files.add(file(project, path, source.getValue()));
        }
        IFolder src = mock(IFolder.class);
        when(src.exists()).thenReturn(true);
        doAnswer(call -> {
            for (IFile file : files)
            {
                call.<IResourceVisitor>getArgument(0).visit(file);
            }
            return null;
        }).when(src).accept(any(IResourceVisitor.class));
        when(project.getFolder("src")).thenReturn(src); //$NON-NLS-1$
        return new TransitiveContext(project, PROJECT, resources, Runnable::run, resolver(),
            List.copyOf(resources.getResources()));
    }

    private IFile file(IProject project, String path, List<String> lines) throws Exception
    {
        IPath location = new Path(folder.getRoot().getAbsolutePath()).append(path);
        Files.createDirectories(location.toFile().getParentFile().toPath());
        Files.write(location.toFile().toPath(), lines);
        IFile file = mock(IFile.class);
        when(file.getProject()).thenReturn(project);
        when(file.getType()).thenReturn(IResource.FILE);
        when(file.getFileExtension()).thenReturn("bsl"); //$NON-NLS-1$
        when(file.getLocation()).thenReturn(location);
        when(file.getProjectRelativePath()).thenReturn(new Path("src/" + path)); //$NON-NLS-1$
        when(file.getFullPath()).thenReturn(new Path(PROJECT + "/src/" + path)); //$NON-NLS-1$
        return file;
    }

    private static void assertContains(String text, String part)
    {
        assertTrue("Expected <" + part + "> in:\n" + text, text.contains(part)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void unresolvedCallsAreListedAtEveryDepthTheLikelyCallerFirst() throws Exception
    {
        String header = "| fqn | moduleType | Method | Line | Receiver set by |\n| --- | --- | --- | --- | --- |\n"; //$NON-NLS-1$
        for (String answer : answers("Prices", "Price", Map.of("Orders", ENGLISH))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertContains(answer, "no - 2 same-name call(s) could not be resolved"); //$NON-NLS-1$
            assertContains(answer, header + "| CommonModule.Orders | Module | Total | 10 | Common.CommonModule(\"Prices\") |\n" //$NON-NLS-1$
                + "| CommonModule.Orders | Module | Other | 2 | - |\n"); //$NON-NLS-1$
            // The hint is no proof: the call is not reported as a caller.
            assertContains(answer, "No callers were found, but the search "); //$NON-NLS-1$
        }
        for (String answer : answers("Цены", "Цена", Map.of("Заказы", RUSSIAN))) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertContains(answer, header + "| CommonModule.Заказы | Module | Итог | 10 | ОбщегоНазначения.ОбщийМодуль(\"Цены\") |\n" //$NON-NLS-1$
                + "| CommonModule.Заказы | Module | Другая | 2 | - |\n"); //$NON-NLS-1$
            assertContains(answer, "No callers were found, but the search "); //$NON-NLS-1$
        }
    }

    @Test
    public void aModuleWithASyntaxErrorIsNamedWithItAndOneEdtAcceptsIsNot() throws Exception
    {
        Map<String, List<String>> sources = new LinkedHashMap<>();
        // The last statement of a method and of a region needs no semicolon.
        sources.put("Accepted", List.of("Procedure Run() Export", "\t#Region Body", "\tPrices.Price(1)", "\t#EndRegion", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
            "EndProcedure", "Function Last() Export", "\tReturn Prices.Price(2)", "EndFunction")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        sources.put("Broken", List.of("Procedure Run() Export", "\tPrices.Price(1);", "\tA = = \"private-token\";", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        for (String answer : answers("Prices", "Price", sources)) //$NON-NLS-1$ //$NON-NLS-2$
        {
            assertContains(answer, "no - 1 module(s) have a syntax error"); //$NON-NLS-1$
            assertFalse(answer, answer.contains("no parse result")); //$NON-NLS-1$
            assertContains(answer, "| fqn | moduleType | Cause |\n| --- | --- | --- |\n| CommonModule.Broken | Module | syntax error at line 3 |\n"); //$NON-NLS-1$
            assertFalse("the parser's message may quote the source", answer.contains("private-token")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse(answer, answer.contains("| CommonModule.Accepted | Module | syntax error")); //$NON-NLS-1$
            assertContains(answer, "| CommonModule.Accepted | Module | Last | 7 |"); //$NON-NLS-1$
        }
        sources.remove("Broken"); //$NON-NLS-1$
        List<String> clean = answers("Prices", "Price", sources); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(clean.get(0), clean.get(0).contains("**Complete:** no")); //$NON-NLS-1$
        assertContains(clean.get(1), "**Complete through depth 2:** yes"); //$NON-NLS-1$
    }

    @Test
    public void aModuleWithoutAParseResultIsASeparateCause() throws Exception
    {
        TransitiveContext ctx = context(Map.of());
        Module module = BslCallTargetResolverTest.moduleWithCall(BslCallTargetResolverTest.variableCall("Prices", "Price")); //$NON-NLS-1$ //$NON-NLS-2$
        ctx.resourceSet.getResources().add(module.eResource());
        var diag = new CallGraphTraversal.Diagnostics();
        CandidateModules.loadCandidate(ctx, "CommonModules/OK/Module.bsl", diag); //$NON-NLS-1$
        CandidateModules.loadCandidate(ctx, "CommonModules/OK/Module.bsl", diag); //$NON-NLS-1$

        assertEquals(List.of("1 module(s) have no parse result, so it is unknown whether all their calls were searched " //$NON-NLS-1$
            + "(listed below)"), CallerReport.searchGapReasons(diag, false)); //$NON-NLS-1$
        assertContains(CallerReport.gapTables(List.of(), ctx.unverified),
            "| CommonModule.OK | Module | no parse result |\n"); //$NON-NLS-1$
    }

    @Test
    public void longListsAreCappedAndTheRestCounted()
    {
        List<UnresolvedCall> calls = new ArrayList<>();
        for (int i = 1; i <= CallerReport.GAP_ROWS + 3; i++)
        {
            calls.add(new UnresolvedCall("CommonModules/Orders/Module.bsl", null, i, null, false)); //$NON-NLS-1$
        }
        String table = CallerReport.gapTables(calls, Map.of());
        assertContains(table, "| CommonModule.Orders | Module | (module level) | 20 | - |\n\nand 3 more\n"); //$NON-NLS-1$
        assertFalse(table, table.contains("| 21 |")); //$NON-NLS-1$
        assertEquals("", CallerReport.gapTables(List.of(), Map.of())); //$NON-NLS-1$
        assertFalse(CallerReport.gapTables(calls.subList(0, CallerReport.GAP_ROWS), Map.of()).contains(" more")); //$NON-NLS-1$
    }

    @Test
    public void theReceiverHintNeedsOneNameOnEveryAssignment()
    {
        assertHint("Common.CommonModule(\"Prices\")", "M = common.commonmodule(\"prices\");", //$NON-NLS-1$ //$NON-NLS-2$
            "M = Common.CommonModule(\"Prices\");"); //$NON-NLS-1$
        assertHint("CommonModule(\"Catalogs.Prices\")", "M = CommonModule(\"Catalogs.Prices\");"); //$NON-NLS-1$ //$NON-NLS-2$
        assertHint(null, "M = Common.CommonModule(\"Prices\");", "M = Common.CommonModule(\"Costs\");"); //$NON-NLS-1$ //$NON-NLS-2$
        assertHint(null, "M = Common.CommonModule(\"Prices\");", "M = Costs;"); //$NON-NLS-1$ //$NON-NLS-2$
        assertHint(null, "M = Common.CommonModule(\"Prices\");", "For Each M In List Do", "EndDo;"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertHint(null, "M = Common.CommonModule(Name);"); //$NON-NLS-1$
        assertHint(null, "M = Undefined;"); //$NON-NLS-1$
        assertHint(null, "Other = Common.CommonModule(\"Prices\");"); //$NON-NLS-1$
        // Only a name is repeated in the answer, never another literal.
        assertHint(null, "M = Connections.Open(\"Usr=admin;Pwd=1\");"); //$NON-NLS-1$

        Invocation chained = priceCall(List.of("Procedure Run()", "\tCommon.CommonModule(\"Prices\").Price(1);", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Common.CommonModule(\"Prices\")", ReceiverHint.of(chained).text()); //$NON-NLS-1$
    }

    @Test
    public void aHintNameIsCheckedWithoutARegexThatCanOverflowTheStack()
    {
        assertTrue(ReceiverHint.isObjectName("Prices")); //$NON-NLS-1$
        assertTrue(ReceiverHint.isObjectName("Catalogs._Prices2")); //$NON-NLS-1$
        assertTrue(ReceiverHint.isObjectName("\u0426\u0435\u043d\u044b")); //$NON-NLS-1$
        assertFalse(ReceiverHint.isObjectName("")); //$NON-NLS-1$
        assertFalse(ReceiverHint.isObjectName("2Prices")); //$NON-NLS-1$
        assertFalse(ReceiverHint.isObjectName("Catalogs.")); //$NON-NLS-1$
        assertFalse(ReceiverHint.isObjectName(".Prices")); //$NON-NLS-1$
        assertFalse(ReceiverHint.isObjectName("Catalogs..Prices")); //$NON-NLS-1$
        assertFalse(ReceiverHint.isObjectName("Usr=admin;Pwd=1")); //$NON-NLS-1$
        // The old pattern's repeated group threw StackOverflowError on a name this long.
        assertTrue(ReceiverHint.isObjectName("A" + ".B".repeat(100_000))); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static void assertHint(String expected, String... statements)
    {
        List<String> lines = new ArrayList<>(List.of("Procedure Run(List, Name)")); //$NON-NLS-1$
        lines.addAll(List.of(statements));
        lines.addAll(List.of("M.Price(1);", "EndProcedure")); //$NON-NLS-1$ //$NON-NLS-2$
        ReceiverHint hint = ReceiverHint.of(priceCall(lines));
        if (expected == null)
        {
            assertNull(lines.toString(), hint);
            return;
        }
        assertTrue(lines.toString(), expected.equalsIgnoreCase(hint.text()));
    }

    private static Invocation priceCall(List<String> lines)
    {
        for (var contents = BslTestModules.parse(lines).eAllContents(); contents.hasNext();)
        {
            if (contents.next() instanceof Invocation call && "Price".equals(InvocationText.resolveInvocationName(call))) //$NON-NLS-1$
            {
                return call;
            }
        }
        throw new AssertionError("No Price call in " + lines); //$NON-NLS-1$
    }
}
