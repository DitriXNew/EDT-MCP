/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.junit.Test;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.CommonCommand;
import com._1c.g5.v8.dt.metadata.mdclass.Constant;
import com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.metadata.mdclass.CommonModule;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.InformationRegister;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.RegisterWriteMode;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.metadata.mdclass.ScheduledJob;
import com.google.gson.JsonArray;

/** Issue #933 PR-1: Constant, Enum, InformationRegister, ScheduledJob, CommonModule and Role clones. */
public class MetadataCloneKindsTest
{
    @Test
    public void constantHasItsOwnCollection()
    {
        assertCollection(MdClassPackage.Literals.CONSTANT, "constants");
    }

    @Test
    public void enumHasItsOwnCollection()
    {
        assertCollection(MdClassPackage.Literals.ENUM, "enums");
    }

    @Test
    public void informationRegisterHasItsOwnCollection()
    {
        assertCollection(MdClassPackage.Literals.INFORMATION_REGISTER, "informationRegisters");
    }

    @Test
    public void scheduledJobHasItsOwnCollection()
    {
        assertCollection(MdClassPackage.Literals.SCHEDULED_JOB, "scheduledJobs");
    }

    @Test
    public void commonModuleHasItsOwnCollection()
    {
        assertCollection(MdClassPackage.Literals.COMMON_MODULE, "commonModules");
    }

    /** Configuration declares defaultRoles before roles; a clone must never land in the default-roles list. */
    @Test
    public void roleIsAttachedToRolesNotToDefaultRoles()
    {
        assertCollection(MdClassPackage.Literals.ROLE, "roles");
    }

    @Test
    public void everyNewKindResolvesBilinguallyFromTheConfiguration()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Role role = MdClassFactory.eINSTANCE.createRole();
        role.setName("Reader");
        config.getRoles().add(role);
        assertSame(role, MetadataClonePlan.source(config, "Role.Reader"));
        assertSame(role, MetadataClonePlan.source(config, "Роль.Reader"));
        CommonModule module = MdClassFactory.eINSTANCE.createCommonModule();
        module.setName("Расчет");
        config.getCommonModules().add(module);
        assertSame(module, MetadataClonePlan.source(config,
            "ОбщийМодуль." + module.getName()));
        assertSame(module, MetadataClonePlan.source(config, "CommonModule." + module.getName()));
    }

    @Test
    public void commonFormAndExchangePlanUseTheirConfigurationCollections()
    {
        assertCollection(MdClassPackage.Literals.COMMON_FORM, "commonForms");
        assertCollection(MdClassPackage.Literals.EXCHANGE_PLAN, "exchangePlans");
    }

    @Test
    public void commonFormAndExchangePlanResolveByNameInBothLanguages()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        var form = MdClassFactory.eINSTANCE.createCommonForm();
        form.setName("Window");
        form.getSynonym().put("en", "WindowLabel");
        config.getCommonForms().add(form);
        assertSame(form, MetadataClonePlan.source(config, "CommonForm.Window"));
        assertSame(form, MetadataClonePlan.source(config, "ОбщаяФорма.Window"));
        assertThrows(IllegalArgumentException.class, () -> MetadataClonePlan.source(config, "ОбщаяФорма.WindowLabel"));

        var plan = MdClassFactory.eINSTANCE.createExchangePlan();
        plan.setName("Очередь");
        plan.getSynonym().put("ru", "СинонимОчереди");
        config.getExchangePlans().add(plan);
        assertSame(plan, MetadataClonePlan.source(config, "ExchangePlan.Очередь"));
        assertSame(plan, MetadataClonePlan.source(config, "ПланОбмена.Очередь"));
        assertThrows(IllegalArgumentException.class, () -> MetadataClonePlan.source(config, "ExchangePlan.СинонимОчереди"));
    }

    @Test
    public void commonFormGraphIncludesExternalContent()
    {
        var owner = MdClassFactory.eINSTANCE.createCommonForm();
        var form = FormFactory.eINSTANCE.createForm();
        owner.setForm(form);
        form.getItems().add(FormFactory.eINSTANCE.createDecoration());
        var graph = MetadataClonePlan.graph(owner);
        assertSame(owner, graph.get(""));
        assertSame(form, graph.get("/form"));
        assertSame(form.getItems().get(0), graph.get("/form/items/0"));
    }

    @Test
    public void unsupportedKindNamesTheWholeSupportedList()
    {
        String error = MetadataClonePlan.requestError("AccumulationRegister.Stock", null, false, null, null);
        assertNotNull(error);
        for (String kind : List.of("Catalog", "Document", "Report", "DataProcessor", "Constant", "Enum",
            "InformationRegister", "ScheduledJob", "CommonModule", "Role", "CommonForm", "ExchangePlan",
            "CommonTemplate", "CommonCommand", "FunctionalOption", "CommonPicture"))
        {
            assertTrue(kind + " missing from: " + error, error.contains(kind));
        }
        assertTrue(error, error.contains("AccumulationRegister.Stock"));
    }

    @Test
    public void globalCommonModuleIsRefusedWithTheReason()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        CommonModule module = MdClassFactory.eINSTANCE.createCommonModule();
        module.setName("Globals");
        module.setGlobal(true);
        config.getCommonModules().add(module);
        try
        {
            MetadataClonePlan.source(config, "CommonModule.Globals");
            fail("A global common module clone would duplicate its exported methods in the global context");
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            String message = expected.getMessage();
            assertTrue(message, message.contains("CommonModule.Globals"));
            assertTrue(message, message.contains("global=true"));
            assertTrue(message, message.contains("non-global"));
        }
        module.setGlobal(false);
        assertSame(module, MetadataClonePlan.source(config, "CommonModule.Globals"));
    }

    @Test
    public void commonModuleTextReferencesIncludeDirectMethodCalls()
    {
        String text = String.join("\n",
            "Result = Calc.Add(1, 2);",
            "Value = Расчет.Add(1);",
            "CalcExtra.Add(1);",
            "Object.Calc.Add(1);",
            "Calc . Add (1);",
            "Total = Calc;",
            "Meta = Metadata.CommonModules.Calc;",
            "Name = \"Calc\";",
            "MyCalc.Add(1);",
            "calc.add(2);");
        JsonArray refs = MetadataClonePlan.textReferences("Module.bsl", text, "CommonModule.Calc");
        assertEquals(List.of(1, 5, 7, 10), lines(refs));
        JsonArray russian = MetadataClonePlan.textReferences("Module.bsl", text,
            "CommonModule.Расчет");
        assertEquals(List.of(2), lines(russian));
    }

    /** Review #940: a qualifying dot is a qualifier however much whitespace or how many line breaks follow it. */
    @Test
    public void qualifiedCallsStayQualifiedHoweverFarTheDotIs()
    {
        String text = String.join("\n",
            "Value = Object." + " ".repeat(17) + "Calc.Add(1);",
            "Value = Object.\t\t  Calc.Add(1);",
            "Value = Object.",
            "",
            "    Calc.Add(1);",
            "Calc.Add(1);",
            "X = Object. Calc.Add(1); Calc.Add(2);");
        assertEquals(List.of(6, 7), lines(MetadataClonePlan.textReferences("Module.bsl", text, "CommonModule.Calc")));
    }

    /** Review #940: a full stop ending a comment is not a qualifier; a code dot before a comment still is. */
    @Test
    public void commentPunctuationDoesNotQualifyTheNextCall()
    {
        String text = String.join("\n",
            "// Explanation.",
            "Calc.Add(1);",
            "Result = Object. // trailing note.",
            "    Calc.Add(2);",
            "Value = Object.Method(\"a//b\").",
            "    Calc.Add(3);",
            "X = 1; // Done.",
            "Calc.Add(4);");
        assertEquals(List.of(2, 8), lines(MetadataClonePlan.textReferences("Module.bsl", text, "CommonModule.Calc")));
        assertEquals("Value = \"a//b\" ", MetadataClonePlan.codeBeforeComment("Value = \"a//b\" // note"));
        assertEquals("|text // inside the literal\";", MetadataClonePlan.codeBeforeComment(
            "|text // inside the literal\";"));
    }

    @Test
    public void bareNameCallsAreNotReferencesForOtherKinds()
    {
        JsonArray refs = MetadataClonePlan.textReferences("Module.bsl", "Calc.Add(1);\nCatalogs.Calc.EmptyRef();",
            "Catalog.Calc");
        assertEquals(List.of(2), lines(refs));
    }

    @Test
    public void enabledScheduledJobWarnsThatBothJobsRunTheSameMethod()
    {
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        job.setName("Nightly");
        job.setMethodName("CommonModule.Calc.Add");
        assertTrue(MetadataClonePlan.kindWarningsFor(job).isEmpty());
        job.setUse(true);
        List<String> warnings = MetadataClonePlan.kindWarningsFor(job);
        assertEquals(1, warnings.size());
        String warning = warnings.get(0);
        assertTrue(warning, warning.contains("use=true"));
        assertTrue(warning, warning.contains("CommonModule.Calc.Add"));
        assertTrue(warning, warning.contains("both"));
        assertTrue(warning, warning.contains("modify_metadata"));
    }

    @Test
    public void recorderSubordinateRegisterWarnsThatTheCloneHasNoRecorder()
    {
        InformationRegister register = MdClassFactory.eINSTANCE.createInformationRegister();
        register.setName("Prices");
        assertTrue(MetadataClonePlan.kindWarningsFor(register).isEmpty());
        register.setWriteMode(RegisterWriteMode.RECORDER_SUBORDINATE);
        List<String> warnings = MetadataClonePlan.kindWarningsFor(register);
        assertEquals(1, warnings.size());
        String warning = warnings.get(0);
        assertTrue(warning, warning.contains("RecorderSubordinate"));
        assertTrue(warning, warning.contains("registerRecords"));
        assertTrue(warning, warning.contains("Independent"));
    }

    @Test
    public void otherKindsCarryNoKindWarning()
    {
        for (EClass type : List.of(MdClassPackage.Literals.CATALOG, MdClassPackage.Literals.CONSTANT,
            MdClassPackage.Literals.ENUM, MdClassPackage.Literals.ROLE, MdClassPackage.Literals.COMMON_MODULE))
        {
            assertTrue(type.getName(),
                MetadataClonePlan.kindWarningsFor((MdObject)MdClassFactory.eINSTANCE.create(type)).isEmpty());
        }
    }

    @Test
    public void templateCommandAndOptionHaveTheirConfigurationCollections()
    {
        assertCollection(MdClassPackage.Literals.COMMON_TEMPLATE, "commonTemplates");
        assertCollection(MdClassPackage.Literals.COMMON_COMMAND, "commonCommands");
        assertCollection(MdClassPackage.Literals.FUNCTIONAL_OPTION, "functionalOptions");
    }

    @Test
    public void templateCommandAndOptionResolveByNameInBothLanguages()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        var template = MdClassFactory.eINSTANCE.createCommonTemplate();
        template.setName("PrintForm");
        template.getSynonym().put("en", "PrintLabel");
        config.getCommonTemplates().add(template);
        var command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName("Open");
        config.getCommonCommands().add(command);
        FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("\u041e\u043f\u0446\u0438\u044f");
        config.getFunctionalOptions().add(option);

        assertSame(template, MetadataClonePlan.source(config, "CommonTemplate.PrintForm"));
        assertSame(template, MetadataClonePlan.source(config, "\u041e\u0431\u0449\u0438\u0439\u041c\u0430\u043a\u0435\u0442.PrintForm"));
        assertThrows(IllegalArgumentException.class,
            () -> MetadataClonePlan.source(config, "CommonTemplate.PrintLabel"));
        assertSame(command, MetadataClonePlan.source(config, "CommonCommand.Open"));
        assertSame(command, MetadataClonePlan.source(config,
            "\u041e\u0431\u0449\u0430\u044f\u041a\u043e\u043c\u0430\u043d\u0434\u0430.Open"));
        assertSame(option, MetadataClonePlan.source(config, "FunctionalOption." + option.getName()));
        assertSame(option, MetadataClonePlan.source(config,
            "\u0424\u0443\u043d\u043a\u0446\u0438\u043e\u043d\u0430\u043b\u044c\u043d\u0430\u044f\u041e\u043f\u0446\u0438\u044f."
                + option.getName()));
    }

    /** The command module is a file (an external property), not a graph node; help pages are nodes. */
    @Test
    public void commonCommandGraphHoldsItsHelpPagesButNotItsModule()
    {
        CommonCommand command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName("Open");
        var help = McoreFactory.eINSTANCE.createHelp();
        var page = McoreFactory.eINSTANCE.createHelpPage();
        page.setLang("en");
        help.getPages().add(page);
        command.setHelp(help);
        command.setCommandModule(com._1c.g5.v8.dt.bsl.model.BslFactory.eINSTANCE.createModule());

        var graph = MetadataClonePlan.graph(command);
        assertSame(command, graph.get(""));
        assertTrue(graph.containsValue(page));
        assertTrue(graph.containsValue(help));
        assertTrue(graph.values().stream().noneMatch(node -> node instanceof com._1c.g5.v8.dt.bsl.model.Module));
    }

    /** Only an HTML template is a model; other template types are files compared byte for byte. */
    @Test
    public void spreadsheetTemplateGraphIsTheTemplateAlone()
    {
        var template = MdClassFactory.eINSTANCE.createCommonTemplate();
        template.setName("PrintForm");
        template.setTemplateType(TemplateType.SPREADSHEET_DOCUMENT);
        var graph = MetadataClonePlan.graph(template);
        assertEquals(java.util.Set.of(""), graph.keySet());
    }

    @Test
    public void commonCommandWithParameterTypesWarnsAboutFormsOnlyInTheSameProject()
    {
        CommonCommand command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName("Open");
        assertTrue(MetadataClonePlan.kindWarningsFor(command).isEmpty());

        TypeDescription types = McoreFactory.eINSTANCE.createTypeDescription();
        command.setCommandParameterType(types);
        assertTrue("A command without parameter types is placed nowhere",
            MetadataClonePlan.kindWarningsFor(command).isEmpty());

        types.getTypes().add(proxy(McorePackage.Literals.TYPE, "unresolved:/Catalog.Goods"));
        var group = MdClassFactory.eINSTANCE.createCommandGroup();
        group.setName("Tools");
        command.setGroup(group);
        List<String> warnings = MetadataClonePlan.kindWarningsFor(command);
        assertEquals(1, warnings.size());
        String warning = warnings.get(0);
        assertTrue(warning, warning.startsWith("CommonCommand.Open has commandParameterType 1 type(s)"));
        assertTrue(warning, warning.contains("group 'CommandGroup.Tools'"));
        assertTrue(warning, warning.contains("modify_metadata"));
        assertEquals(warnings, MetadataClonePlan.kindWarningsFor(command, true));
        assertTrue("Another project holds another object, not a second button next to the source",
            MetadataClonePlan.kindWarningsFor(command, false).isEmpty());

        command.setGroup(McoreFactory.eINSTANCE.createStandardCommandGroup());
        assertTrue(MetadataClonePlan.kindWarningsFor(command).get(0).contains("group '(unnamed)'"));
        command.setGroup(proxy(MdClassPackage.Literals.COMMAND_GROUP, "unresolved:/CommandGroup.Gone"));
        assertTrue(MetadataClonePlan.kindWarningsFor(command).get(0).contains("group '(unresolved)'"));
    }

    @Test
    public void functionalOptionWarnsThatTheCloneSharesTheStorageInTheSameProject()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        config.getFunctionalOptions().add(option);
        assertTrue("No storage and no content: nothing is shared", MetadataClonePlan.kindWarningsFor(option).isEmpty());

        Constant flag = MdClassFactory.eINSTANCE.createConstant();
        flag.setName("Flag");
        config.getConstants().add(flag);
        option.setLocation(flag);
        option.getContent().add(proxy(MdClassPackage.Literals.CATALOG, "unresolved:/Catalog.Goods"));
        List<String> warnings = MetadataClonePlan.kindWarningsFor(option);
        assertEquals(1, warnings.size());
        String warning = warnings.get(0);
        assertTrue(warning, warning.startsWith("FunctionalOption.Premium: the clone keeps location Constant.Flag "
            + "and 1 content item(s)"));
        assertTrue(warning, warning.contains("modify_metadata"));
        assertTrue(MetadataClonePlan.kindWarningsFor(option, false).isEmpty());

        option.setLocation(proxy(MdClassPackage.Literals.CONSTANT, "unresolved:/Constant.Gone"));
        assertTrue(MetadataClonePlan.kindWarningsFor(option).get(0).contains("location the source's storage"));
        option.setLocation(null);
        assertTrue(MetadataClonePlan.kindWarningsFor(option).get(0)
            .startsWith("FunctionalOption.Premium: the clone keeps 1 content item(s)"));
    }

    /**
     * Codex review of #1090 (round 2): what follows from the clone living next to its source applies whenever the
     * clone's project sees the source - also when the source is inherited from the base configuration.
     */
    @Test
    public void aSourceInheritedFromTheBaseKeepsTheSideBySideWarningsAndSaysWhereItIs()
    {
        String note = "The source stays in 'Main'.";
        CommonCommand command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName("Open");
        TypeDescription types = McoreFactory.eINSTANCE.createTypeDescription();
        types.getTypes().add(proxy(McorePackage.Literals.TYPE, "unresolved:/Catalog.Goods"));
        command.setCommandParameterType(types);
        FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        option.getContent().add(proxy(MdClassPackage.Literals.CATALOG, "unresolved:/Catalog.Goods"));
        ScheduledJob job = MdClassFactory.eINSTANCE.createScheduledJob();
        job.setName("Nightly");
        job.setUse(true);

        for (MdObject source : List.of(command, option))
        {
            String same = MetadataClonePlan.kindWarningsFor(source, true).get(0);
            assertEquals("The same-project text is the two-argument one", List.of(same),
                MetadataClonePlan.kindWarningsFor(source, true, null));
            assertEquals("An inherited source keeps the consequence and names its place", List.of(same + " " + note),
                MetadataClonePlan.kindWarningsFor(source, true, note));
            assertTrue("A project that does not see the source has no such consequence",
                MetadataClonePlan.kindWarningsFor(source, false, null).isEmpty());
            assertTrue("The note alone never makes the source visible",
                MetadataClonePlan.kindWarningsFor(source, false, note).isEmpty());
        }
        assertTrue(MetadataClonePlan.kindWarningsFor(command, true, note).get(0).contains("next to the source"));
        assertTrue(MetadataClonePlan.kindWarningsFor(option, true, note).get(0).contains("the same storage"));
        // A consequence that does not depend on the two living side by side is the same everywhere.
        assertEquals(MetadataClonePlan.kindWarningsFor(job), MetadataClonePlan.kindWarningsFor(job, true, note));
        assertEquals(MetadataClonePlan.kindWarningsFor(job), MetadataClonePlan.kindWarningsFor(job, false, null));
        var template = MdClassFactory.eINSTANCE.createCommonTemplate();
        template.setName("PrintForm");
        assertTrue("A template has no side-by-side consequence",
            MetadataClonePlan.kindWarningsFor(template, true, note).isEmpty());
    }

    @SuppressWarnings("unchecked")
    private static <T extends org.eclipse.emf.ecore.EObject> T proxy(EClass type, String uri)
    {
        org.eclipse.emf.ecore.EObject result = org.eclipse.emf.ecore.util.EcoreUtil.create(type);
        ((InternalEObject)result).eSetProxyURI(URI.createURI(uri));
        return (T)result;
    }

    private static List<Integer> lines(JsonArray refs)
    {
        List<Integer> result = new java.util.ArrayList<>();
        refs.forEach(ref -> result.add(ref.getAsJsonObject().get("line").getAsInt()));
        return result;
    }

    @Test
    public void commonPictureHasItsOwnCollectionAndResolvesBilingually()
    {
        assertCollection(MdClassPackage.Literals.COMMON_PICTURE, "commonPictures");
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        var picture = MdClassFactory.eINSTANCE.createCommonPicture();
        picture.setName("Logo");
        config.getCommonPictures().add(picture);
        assertSame(picture, MetadataClonePlan.source(config, "CommonPicture.Logo"));
        assertSame(picture, MetadataClonePlan.source(config, "\u041e\u0431\u0449\u0430\u044f\u041a\u0430\u0440\u0442\u0438\u043d\u043a\u0430.Logo"));
        assertSame("The picture is the object itself: no external properties to hash",
            picture, MetadataClonePlan.graph(picture).get(""));
    }

    private static void assertCollection(EClass type, String expected)
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        MdObject object = (MdObject)MdClassFactory.eINSTANCE.create(type);
        assertEquals(expected, MetadataClonePlan.collection(config, object).getName());
        assertNull(MetadataClonePlan.requestError(type.getName() + ".Source", null, false, null, null));
        assertTrue(MetadataClonePlan.SUPPORTED.contains(type.getName()));
    }
}
