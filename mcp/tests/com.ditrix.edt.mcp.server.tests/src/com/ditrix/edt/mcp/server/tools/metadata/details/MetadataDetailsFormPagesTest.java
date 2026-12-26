/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.details;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.form.model.CommandHandlerExtension;
import com._1c.g5.v8.dt.form.model.EventHandler;
import com._1c.g5.v8.dt.form.model.EventHandlerExtension;
import com._1c.g5.v8.dt.form.model.ExtendedMethodCallType;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttribute;
import com._1c.g5.v8.dt.form.model.FormCommand;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com._1c.g5.v8.dt.mcore.Event;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CommonForm;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.protocol.OutputSizeGuard;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** A form of any size is read to its end, and one element or handler by its own address (#1641). */
public class MetadataDetailsFormPagesTest
{
    private static final FormFactory F = FormFactory.eINSTANCE;

    private static final int CAP = OutputSizeGuard.MAX_CONTENT_CHARS;

    private static final String PROJECT = "Demo";

    private static final String BIG = "CommonForm.Big";

    /** The Russian CommonForm, Group, Field, Handler and Command tokens, and OnChange. */
    private static final String RU_BIG = "\u041e\u0431\u0449\u0430\u044f\u0424\u043e\u0440\u043c\u0430.Big";
    private static final String RU_GROUP = "\u0413\u0440\u0443\u043f\u043f\u0430";
    private static final String RU_FIELD = "\u041f\u043e\u043b\u0435";
    private static final String RU_HANDLER = "\u041e\u0431\u0440\u0430\u0431\u043e\u0442\u0447\u0438\u043a";
    private static final String RU_COMMAND = "\u041a\u043e\u043c\u0430\u043d\u0434\u0430";
    private static final String RU_ACTION = "\u0414\u0435\u0439\u0441\u0442\u0432\u0438\u0435";
    private static final String RU_ON_CHANGE =
        "\u041f\u0440\u0438\u0418\u0437\u043c\u0435\u043d\u0435\u043d\u0438\u0438";

    private static final Pattern NEXT = Pattern.compile("Next page: `([^`]+)`");
    private static final Pattern OUTLINE = Pattern.compile("^( *)- (\\w+) \\((type: .*|continued)\\)$");

    private final Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
    private final Form form = F.createForm();
    private String language = "en";

    public MetadataDetailsFormPagesTest()
    {
        config.setName("Cfg");
        CommonForm mdForm = mock(CommonForm.class, withSettings().extraInterfaces(IBmObject.class, InternalEObject.class));
        when(mdForm.getName()).thenReturn("Big");
        when(mdForm.eClass()).thenReturn(MdClassPackage.Literals.COMMON_FORM);
        when(mdForm.getForm()).thenReturn(form);
        when(((IBmObject)mdForm).bmGetId()).thenReturn(1L);
        config.getCommonForms().add(mdForm);
        IBmTransaction tx = mock(IBmTransaction.class);
        when(tx.getObjectById(1L)).thenReturn((IBmObject)mdForm);
        when(model.executeReadonlyTask(any())).thenAnswer(inv -> ((IBmTask<?>)inv.getArgument(0)).execute(tx, null));
    }

    private final IBmModel model = mock(IBmModel.class);

    // ---------------------------------------------------------------- the whole form

    @Test
    public void testAFormThatFitsKeepsItsWholeAnswer()
    {
        fill(20, 5);
        String expected = "# Metadata Details: Demo\n\n"
            + FormStructureReader.render(BIG, form, "en", FormStructureReader.MAX_NODES) + "\n---\n\n";
        assertEquals(expected, read(BIG));
        assertEquals("a page as large as the form is the whole form", expected, read(0, 1000, BIG));
        form.getItems().clear();
        assertTrue(read(BIG).contains("## Items\n\n_(no items)_\n\n## Attributes"));
    }

    @Test
    public void testTheFirstPageOfABigFormHasEveryShortSectionInBothLanguages()
    {
        fill(100, 10);
        for (String fqn : new String[] {BIG, RU_BIG})
        {
            for (String lang : new String[] {"en", "ru"})
            {
                language = lang;
                String text = read(fqn);
                assertTrue(text.length() + "", text.length() <= CAP && text.length() > CAP * 9 / 10);
                assertTrue(text.contains("# Form Structure: CommonForm.Big\n"));
                assertTrue(text.contains("| Attr29 |"));
                assertTrue(text.contains("| Cmd9 | "));
                String event = "ru".equals(lang) ? RU_ON_CHANGE : "OnChange";
                assertTrue(text.contains("| Field_99_9 | " + event + " | Field_99_9OnChange |"));
                assertTrue(text, text.contains("**Elements:** 1100 (showing 1-"));
                assertFalse(text.contains("[OUTPUT TRUNCATED]"));
                JsonObject next = next(text);
                assertEquals("[\"CommonForm.Big\"]", next.get("objectFqns").toString());
                assertFalse("the default page size is not a number", next.has("limit"));
            }
        }
    }

    @Test
    public void testTheChainOfPagesListsEveryElementOnceUnderItsParent()
    {
        fill(100, 10);
        for (int limit : new int[] {0, 7, 1000})
        {
            Map<String, String> parents = new LinkedHashMap<>();
            String text = read(0, limit, BIG);
            String last;
            do
            {
                last = text;
                assertTrue(text.length() <= CAP);
                collect(text, parents);
                JsonObject next = next(text);
                text = next == null ? null : read(next.get("offset").getAsInt(), limit, BIG);
            }
            while (text != null);
            assertEquals(1100, parents.size());
            assertEquals("", parents.get("Group_42"));
            assertEquals("Group_42", parents.get("Field_42_0"));
            assertEquals("Group_99", parents.get("Field_99_9"));
            assertTrue(last, last.contains("-1100 of 1100)"));
            assertFalse(last.contains("next page"));
            assertTrue("a later page names what the first one holds", last.contains(
                "Attributes, Commands, Event handlers: on the first page, `{\"objectFqns\":[\"CommonForm.Big\"]"));
        }
    }

    @Test
    public void testAnOffsetPastTheEndSaysHowManyElementsThereAre()
    {
        fill(3, 3);
        String text = read(12, 0, BIG);
        assertTrue(text, text.contains("**Elements:** 12 (no elements at offset 12)"));
        assertTrue(text, text.contains("First page: `{\"objectFqns\":[\"CommonForm.Big\"]}`"));
        assertTrue(read(11, 0, BIG).contains("(showing 12-12 of 12)"));
        assertEquals("a negative offset is the start", read(BIG), read(-5, 0, BIG));
    }

    @Test
    public void testTheCapBoundaryIsExact()
    {
        fill(60, 10);
        FormField last = field("Last");
        last.getTitle().put("en", "x");
        form.getItems().add(last);
        int rest = CAP - read(BIG).length();
        assertTrue("the fixture fits: " + rest, rest > 0 && !read(BIG).contains("Next page"));
        last.getTitle().put("en", "x".repeat(rest + 1));
        String full = read(BIG);
        assertEquals(CAP, full.length());
        assertFalse(full.contains("Next page"));
        last.getTitle().put("en", "x".repeat(rest + 2));
        String paged = read(BIG);
        assertTrue(paged.length() <= CAP);
        assertTrue(paged.contains("next page: offset="));
        assertTrue(paged.contains("| Attr29 |"));
    }

    @Test
    public void testATableTooLargeForTheFirstPageGoesOnAfterTheElements()
    {
        fill(3, 3);
        for (int i = 0; i < 3000; i++)
        {
            FormAttribute attribute = F.createFormAttribute();
            attribute.setName("Many" + i);
            form.getAttributes().add(attribute);
        }
        String text = read(BIG);
        assertTrue("the other sections are whole", text.contains("| Field_2_2 | OnChange | Field_2_2OnChange |"));
        assertTrue(text, text.contains(" of 3030 rows shown; the rest: offset=12)_"));
        Set<String> seen = new HashSet<>();
        int pages = 0;
        for (JsonObject next = null; text != null; pages++)
        {
            assertTrue(text.length() <= CAP);
            Matcher row = Pattern.compile("(?m)^\\| (Many\\d+) \\|").matcher(text);
            while (row.find())
            {
                assertTrue("listed twice: " + row.group(1), seen.add(row.group(1)));
            }
            next = next(text);
            text = next == null ? null : read(next.get("offset").getAsInt(), 0, BIG);
            assertTrue(text == null || text.contains("## Attributes (continued)\n\n| Name |"));
        }
        assertEquals(3000, seen.size());
        assertTrue(pages > 1);
    }

    @Test
    public void testHugeTitlesAndDeepNestingStayUnderTheCap()
    {
        FormGroup parent = null;
        for (int i = 0; i < 2500; i++)
        {
            FormGroup group = F.createFormGroup();
            group.setName("Deep" + i);
            group.getTitle().put("en", i % 500 == 0 ? "t".repeat(150_000) : "t");
            (parent == null ? form.getItems() : parent.getItems()).add(group);
            parent = group;
        }
        int listed = 0;
        String text = read(BIG);
        while (text != null)
        {
            assertTrue("" + text.length(), text.length() <= CAP);
            assertFalse(text.contains("[OUTPUT TRUNCATED]"));
            Matcher showing = Pattern.compile("showing (\\d+)-(\\d+) of 2500").matcher(text);
            assertTrue(showing.find());
            assertEquals(listed + 1, Integer.parseInt(showing.group(1)));
            listed = Integer.parseInt(showing.group(2));
            JsonObject next = next(text);
            text = next == null ? null : read(next.get("offset").getAsInt(), 0, BIG);
        }
        assertEquals(2500, listed);
    }

    // ---------------------------------------------------------------- one member, one handler

    @Test
    public void testAGroupRendersItsSubtreeHandlersAndPropertiesInBothLanguages()
    {
        fill(100, 10);
        FormGroup outer = F.createFormGroup();
        outer.setName("Outer");
        outer.getItems().add(form.getItems().get(42));
        form.getItems().add(outer);
        for (String fqn : new String[] {BIG + ".Group.Group_42", RU_BIG + "." + RU_GROUP + ".Group_42"})
        {
            String text = read(fqn);
            assertTrue(text, text.contains("# Form Element: CommonForm.Big.Group.Group_42\n\n**Inside:** Outer\n"));
            assertTrue(text, text.contains("- Group_42 (type: FormGroup"));
            assertTrue(text, text.contains("  - Field_42_9 (type: FormField"));
            assertFalse(text, text.contains("Field_41_0"));
            assertTrue(text, text.contains("| Field_42_9 | OnChange | Field_42_9OnChange |"));
            assertTrue(text, text.contains("## Properties\n\n| Property | Value |"));
            assertFalse("no owner data and no error", text.contains("## Errors") || text.contains("**Origin:**"));
        }
        String field = read(BIG + ".Field.Field_1_1");
        assertTrue(field.contains("**Inside:** Group_1\n"));
        assertFalse("an empty list is not a set property", field.contains("| [] |"));
        assertTrue(read(BIG + ".Group.Outer").contains("**Inside:** (form)\n"));
    }

    @Test
    public void testAWrongKindOrAMissingNameIsAnErrorThatSaysWhy()
    {
        fill(2, 2);
        String kind = read(BIG + ".Button.Field_1_1");
        assertTrue(kind, kind.contains("| ERROR | no such member 'Field_1_1' in CommonForm.Big - there IS an element"));
        assertTrue(kind, kind.contains("Use 'CommonForm.Big.Field.Field_1_1'"));
        String missing = read(BIG + ".Field.Nope");
        assertTrue(missing, missing.contains("| ERROR | no such member 'Nope' in CommonForm.Big |"));
        String noForm = read("CommonForm.Nope.Field.X");
        assertTrue(noForm, noForm.contains("Common form 'Nope' not found"));
    }

    @Test
    public void testDataMembersRenderTheirOwnRow()
    {
        fill(1, 1);
        String attribute = read(BIG + ".Attribute.Attr3");
        assertTrue(attribute, attribute.contains("# Form Element: CommonForm.Big.Attribute.Attr3\n"));
        assertTrue(attribute, attribute.contains("## Attributes\n\n"));
        assertFalse(attribute, attribute.contains("Attr4") || attribute.contains("## Items"));
        assertEquals("nothing to page, so an offset meant for a form beside it changes nothing", attribute,
            read(500, 0, BIG + ".Attribute.Attr3"));
        String command = read(BIG + ".Command.Cmd1");
        assertTrue(command, command.contains("| Cmd1 | Title of Cmd1 | Cmd1Action (Instead) |"));
    }

    @Test
    public void testAHandlerRendersItsBindingWithTheCallTypesOfAnExtension()
    {
        fill(2, 2);
        FormField target = field("Target");
        form.getItems().add(target);
        target.getHandlers().add(extension("ext_Before", ExtendedMethodCallType.BEFORE));
        target.getHandlers().add(extension("ext_After", ExtendedMethodCallType.AFTER));
        for (String fqn : new String[] {BIG + ".Field.Target.Handler.OnChange",
            RU_BIG + "." + RU_FIELD + ".Target." + RU_HANDLER + "." + RU_ON_CHANGE})
        {
            String text = read(fqn);
            assertTrue(text, text.contains("# Form Event Handler: CommonForm.Big.Field.Target.Handler."));
            assertTrue(text, text.contains("| Element | Event | Handler |"));
            assertTrue(text, text.contains("| Target | OnChange | ext_Before (Before) |\n"
                + "| Target | OnChange | ext_After (After) |\n"));
        }
        String base = read(BIG + ".Field.Field_1_1.Handler.OnChange");
        assertTrue(base, base.contains("| Field_1_1 | OnChange | Field_1_1OnChange |"));
        String root = read(BIG + ".Handler.OnOpen");
        assertTrue(root, root.contains("| (form) | OnOpen | FormOnOpen |"));
        for (String fqn : new String[] {BIG + ".Command.Cmd1.Handler.Action",
            RU_BIG + "." + RU_COMMAND + ".Cmd1." + RU_HANDLER + "." + RU_ACTION})
        {
            String action = read(fqn);
            assertTrue(action, action.contains("| Cmd1 | Action | Cmd1Action (Instead) |"));
        }
    }

    @Test
    public void testAMissingHandlerNamesTheBoundEvents()
    {
        fill(2, 2);
        String text = read(BIG + ".Field.Field_1_1.Handler.StartChoice");
        assertTrue(text, text.contains("no handler is bound to 'StartChoice' here. Bound events: OnChange."));
        assertTrue(text, text.contains("create_metadata"));
        String owner = read(BIG + ".Button.Field_1_1.Handler.OnChange");
        assertTrue(owner, owner.contains("no such member 'Field_1_1'") && owner.contains("it is a Field"));
        assertTrue(read(BIG + ".Group.Group_1.Handler.OnChange").contains("Bound events: none."));
    }

    // ---------------------------------------------------------------- several objects

    @Test
    public void testABigFormLeavesRoomForTheNextObjectAndTheErrors()
    {
        fill(100, 10);
        Catalog goods = MdClassFactory.eINSTANCE.createCatalog();
        goods.setName("Goods");
        config.getCatalogs().add(goods);
        String text = read(BIG, "Catalog.Goods", "Catalog.Nope");
        assertTrue("" + text.length(), text.length() <= CAP);
        assertTrue(text.contains("| Attr29 |"));
        assertTrue(text.contains("## Catalog: Goods"));
        assertTrue(text.contains("| Catalog.Nope | ERROR |"));
        assertFalse(text.contains("[OUTPUT TRUNCATED]"));
        // The pages of a form do not depend on what stands beside it.
        JsonObject next = next(text);
        assertEquals("[\"CommonForm.Big\"]", next.get("objectFqns").toString());
        int offset = next.get("offset").getAsInt();
        assertTrue(read(offset, 0, BIG).contains("(showing " + (offset + 1) + "-"));
    }

    @Test
    public void testManyBigObjectsAreSharedAndTheOnesWithoutRoomAreNamed()
    {
        fill(100, 10);
        String[] twenty = new String[20];
        java.util.Arrays.fill(twenty, BIG);
        String text = read(twenty);
        assertTrue("" + text.length(), text.length() <= CAP);
        int shown = text.split("# Form Structure: ", -1).length - 1;
        assertTrue("" + shown, shown > 5 && shown < 20);
        assertTrue(text.contains("NOT SHOWN AT ALL: read them with `{\"objectFqns\":[\"CommonForm.Big\""));
        String named = text.substring(text.indexOf("NOT SHOWN AT ALL"));
        assertEquals(20 - shown, named.split("CommonForm.Big", -1).length - 1);
        assertTrue("a table cut only by the company it is in points to the form alone",
            text.contains("read this address alone for the rest: `{\"objectFqns\":[\"CommonForm.Big\"]}`"));
    }

    /** Whatever shares the first call, its answer leads to every element and every row exactly once. */
    @Test
    public void testNoCompanyLosesOrRepeatsAnElementOrARow()
    {
        Random random = new Random(1649);
        int chains = 0;
        int excerpts = 0;
        for (int i = 0; i < 60; i++)
        {
            int[] size = fillAtRandom(random);
            String[] company = new String[1 + random.nextInt(10)];
            java.util.Arrays.fill(company, BIG);
            int limit = random.nextInt(4) == 0 ? 200 + random.nextInt(800) : 0;
            String answer = read(0, limit, company);
            assertTrue("" + answer.length(), answer.length() <= CAP);
            assertTrue(answer.contains("# Form Structure: "));
            assertFalse(answer, answer.contains("at offset 0"));
            for (String text : answer.split("(?=# Form Structure: )"))
            {
                if (!text.startsWith("# Form Structure: "))
                {
                    continue;
                }
                if (text.contains("Read it alone: `"))
                {
                    excerpts++;
                    assertEquals(null, next(text));
                    assertTrue("an excerpt shows rows or elements", text.contains("\n- ") || rows(text).size() > 0);
                    text = read(0, limit, BIG);
                }
                Map<String, String> parents = new LinkedHashMap<>();
                Set<String> rows = new HashSet<>();
                while (text != null)
                {
                    collect(text, parents);
                    for (String row : rows(text))
                    {
                        assertTrue("listed twice: " + row, rows.add(row));
                    }
                    JsonObject next = next(text);
                    chains += next == null ? 0 : 1;
                    text = next == null ? null : read(next.get("offset").getAsInt(), limit, BIG);
                }
                assertEquals("elements, round " + i, size[0], parents.size());
                assertEquals("rows, round " + i, size[1], rows.size());
            }
        }
        assertTrue(chains + " and " + excerpts, chains > 50 && excerpts > 10);
    }

    @Test
    public void testAFormOfTablesOnlyShowsThemInAnyCompany()
    {
        for (int i = 0; i < 1000; i++)
        {
            FormAttribute attribute = F.createFormAttribute();
            attribute.setName("OnlyAttribute" + i);
            form.getAttributes().add(attribute);
        }
        String text = read(BIG, BIG, BIG);
        assertFalse(text, text.contains("at offset 0"));
        assertEquals(3, text.split("\\| OnlyAttribute0 \\|", -1).length - 1);
    }

    @Test
    public void testEveryFailedAddressStaysNamed()
    {
        fill(100, 10);
        for (int failed : new int[] {300, 900, 1500})
        {
            List<String> fqns = new ArrayList<>(List.of(BIG));
            for (int i = 0; i < failed; i++)
            {
                fqns.add("Catalog.Missing" + i);
            }
            String text = read(fqns.toArray(new String[0]));
            assertTrue("" + text.length(), text.length() <= CAP);
            for (String fqn : fqns.subList(1, fqns.size()))
            {
                assertTrue(fqn, text.contains("| " + fqn + " |"));
            }
            assertTrue(text.contains("# Form Structure: CommonForm.Big") || text.contains("NOT SHOWN AT ALL"));
        }
    }

    @Test
    public void testEveryRequestedObjectIsShownOrNamed()
    {
        Random random = new Random(1650);
        for (int i = 0; i < 40; i++)
        {
            int count = 1 + random.nextInt(i % 4 == 0 ? 700 : 40);
            List<DetailsAnswer.Part> parts = new ArrayList<>();
            List<String[]> failures = new ArrayList<>();
            for (int j = 0; j < count; j++)
            {
                String fqn = "XDTOPackage.P" + j + ".Property.\"" + "n".repeat(random.nextInt(60)) + '"';
                boolean failed = random.nextInt(3) == 0;
                parts.add(new DetailsAnswer.Part(fqn, failed ? "" : "## Object: " + fqn + "\n\n"
                    + "## Section\n\n| a row |\n".repeat(random.nextInt(random.nextInt(3) == 0 ? 3000 : 20)), fqn, false));
                if (failed)
                {
                    failures.add(new String[] {fqn, "r".repeat(random.nextInt(400))});
                }
            }
            String text = join(parts, failures);
            assertTrue("" + text.length(), text.length() <= CAP);
            for (DetailsAnswer.Part part : parts)
            {
                String fqn = part.fqn();
                assertTrue(fqn, text.contains("## Object: " + fqn + "\n") || text.contains("| " + fqn + " |")
                    || text.contains('"' + fqn.replace("\"", "\\\"") + '"'));
            }
        }
    }

    @Test
    public void testAddressesWhoseNamesAloneDoNotFitAreCounted()
    {
        List<DetailsAnswer.Part> parts = new ArrayList<>();
        List<String[]> failures = new ArrayList<>();
        for (int i = 0; i < 3000; i++)
        {
            String fqn = "Catalog.N" + i + "n".repeat(60) + ".";
            parts.add(new DetailsAnswer.Part("Good" + fqn, "## Good" + fqn + "\n\ntext\n", null, false));
            parts.add(new DetailsAnswer.Part("Bad" + fqn, "", null, false));
            failures.add(new String[] {"Bad" + fqn, "a | reason"});
        }
        String text = join(parts, failures);
        assertTrue("" + text.length(), text.length() <= CAP);
        assertTrue("the notice is whole", text.contains("[OUTPUT TRUNCATED]") && text.endsWith("separately."));
        for (String[] kind : new String[][] {{"GoodCatalog\\.N", " and (\\d+) more, requested after them"},
            {"BadCatalog\\.N", "_\\((\\d+) more addresses failed, requested after these"}})
        {
            Matcher counted = Pattern.compile(kind[1]).matcher(text);
            assertTrue(kind[1], counted.find());
            assertEquals(3000, text.split(kind[0], -1).length - 1 + Integer.parseInt(counted.group(1)));
        }
    }

    private static String join(List<DetailsAnswer.Part> parts, List<String[]> failures)
    {
        return DetailsAnswer.join("# H\n\n", parts, failures,
            (fqn, room) -> { throw new AssertionError("nothing here has pages"); });
    }

    @Test
    public void testALargeDocumentIsCutBySectionsNotAtItsEnd()
    {
        String text = "# Role Rights: Role.R\n\n## Properties\n\nshort\n\n## Rights matrix\n\n"
            + "| a | b |\n".repeat(20_000) + "\n## RLS templates\n\nlast\n";
        String joined = DetailsAnswer.join("# H\n\n", List.of(new DetailsAnswer.Part("Role.R", text, null, false)),
            List.<String[]> of(new String[] {"Role.No", "gone"}), (fqn, room) -> { throw new AssertionError("a role has no pages"); });
        assertTrue("" + joined.length(), joined.length() <= CAP);
        assertTrue(joined.contains("## RLS templates\n\nlast\n"));
        assertTrue(joined.contains("characters are shown)_"));
        assertTrue(joined.contains("| Role.No | ERROR | gone |\n"));
        String notice = joined.substring(joined.indexOf("[OUTPUT TRUNCATED]"));
        assertTrue(notice, notice.contains("roleObjectOffset"));
        assertFalse("a lone object is not told to be read alone", notice.contains("in a call of its own"));
    }

    // ---------------------------------------------------------------- fixture

    private void fill(int groups, int fields)
    {
        for (int i = 0; i < 30; i++)
        {
            FormAttribute attribute = F.createFormAttribute();
            attribute.setName("Attr" + i);
            form.getAttributes().add(attribute);
        }
        for (int i = 0; i < 10; i++)
        {
            FormCommand command = F.createFormCommand();
            command.setName("Cmd" + i);
            command.getTitle().put("en", "Title of Cmd" + i);
            CommandHandlerExtension handler = F.createCommandHandlerExtension();
            handler.setName("Cmd" + i + "Action");
            handler.setCallType(ExtendedMethodCallType.OVERRIDE);
            var action = F.createFormExtensionCommandHandlerContainer();
            action.getHandlers().add(handler);
            command.setAction(action);
            form.getFormCommands().add(command);
        }
        form.getHandlers().add(handler(F.createEventHandler(), "FormOnOpen", "OnOpen", "OnOpenRu"));
        for (int i = 0; i < groups; i++)
        {
            FormGroup group = F.createFormGroup();
            group.setName("Group_" + i);
            for (int j = 0; j < fields; j++)
            {
                FormField field = field("Field_" + i + "_" + j);
                field.getTitle().put("en", "The title of the field number " + j + " in the group " + i);
                field.getTitle().put("ru", "\u041f\u043e\u043b\u0435 \u043d\u043e\u043c\u0435\u0440 " + j
                    + " \u0432 \u0433\u0440\u0443\u043f\u043f\u0435 \u043d\u043e\u043c\u0435\u0440 " + i);
                field.getHandlers().add(handler(F.createEventHandler(), field.getName() + "OnChange", "OnChange",
                    RU_ON_CHANGE));
                group.getItems().add(field);
            }
            form.getItems().add(group);
        }
    }

    /** Replaces the form's content; returns the number of its elements and of its table rows. */
    private int[] fillAtRandom(Random random)
    {
        form.getAttributes().clear();
        form.getItems().clear();
        int attributes = random.nextInt(random.nextBoolean() ? 2500 : 50);
        for (int i = 0; i < attributes; i++)
        {
            FormAttribute attribute = F.createFormAttribute();
            attribute.setName("A" + i + "a".repeat(random.nextInt(60)));
            form.getAttributes().add(attribute);
        }
        int elements = random.nextInt(4) == 0 ? 0 : random.nextInt(1500);
        int handlers = 0;
        boolean bound = random.nextBoolean();
        FormGroup group = null;
        for (int i = 0; i < elements; i++)
        {
            if (group == null || random.nextInt(20) == 0)
            {
                FormGroup inner = F.createFormGroup();
                inner.setName("G" + i);
                (group == null || random.nextBoolean() ? form.getItems() : group.getItems()).add(inner);
                group = inner;
                continue;
            }
            FormField field = field("F" + i);
            field.getTitle().put("en", "t".repeat(random.nextInt(200)));
            if (bound)
            {
                field.getHandlers().add(handler(F.createEventHandler(), "H" + i, "OnChange", RU_ON_CHANGE));
                handlers++;
            }
            group.getItems().add(field);
        }
        return new int[] {elements, attributes + handlers};
    }

    /** The table rows of a page, without the header and separator lines. */
    private static List<String> rows(String text)
    {
        return text.lines().filter(line -> line.matches("\\| (A\\d|F\\d+ \\| OnChange).*")).toList();
    }

    private static FormField field(String name)
    {
        FormField field = F.createFormField();
        field.setName(name);
        return field;
    }

    private static EventHandlerExtension extension(String name, ExtendedMethodCallType callType)
    {
        EventHandlerExtension handler = F.createEventHandlerExtension();
        handler.setCallType(callType);
        return handler(handler, name, "OnChange", RU_ON_CHANGE);
    }

    private static <T extends EventHandler> T handler(T handler, String name, String eventName, String eventNameRu)
    {
        Event event = McoreFactory.eINSTANCE.createEvent();
        event.setName(eventName);
        event.setNameRu(eventNameRu);
        handler.setName(name);
        handler.setEvent(event);
        return handler;
    }

    private String read(String... fqns)
    {
        return read(0, 0, fqns);
    }

    private String read(int offset, int limit, String... fqns)
    {
        VendorSupportGuard.setServiceForTests(() -> null);
        try
        {
            return MetadataDetailsRead.readAll(PROJECT, List.of(fqns), new MetadataDetailsRead.RenderContext(null,
                MetadataScope.ofConfiguration(config), model, language, false, false, false, 0, limit, offset));
        }
        finally
        {
            VendorSupportGuard.setServiceForTests(null);
        }
    }

    /** The arguments of the next page, or {@code null} on the last one. */
    private static JsonObject next(String text)
    {
        Matcher matcher = NEXT.matcher(text);
        return matcher.find() ? JsonParser.parseString(matcher.group(1)).getAsJsonObject() : null;
    }

    /** Adds the listed elements with their parents, both read off the page alone. */
    private static void collect(String text, Map<String, String> parents)
    {
        List<String> path = new ArrayList<>();
        for (String line : text.split("\n"))
        {
            Matcher matcher = OUTLINE.matcher(line);
            if (!matcher.matches())
            {
                continue;
            }
            int depth = matcher.group(1).length() / 2;
            assertTrue("the page shows no parent for " + line, depth <= path.size());
            path = new ArrayList<>(path.subList(0, depth));
            path.add(matcher.group(2));
            if (!"continued".equals(matcher.group(3)))
            {
                String before = parents.put(matcher.group(2), depth == 0 ? "" : path.get(depth - 1));
                assertEquals("listed twice: " + line, null, before);
            }
        }
    }
}
