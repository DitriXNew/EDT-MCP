/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EReference;
import org.junit.Test;

import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.metadata.mdclass.BasicTemplate;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.DataProcessor;
import com._1c.g5.v8.dt.metadata.mdclass.Language;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * create_metadata writes every {@code synonym} entry under its own language, as modify_metadata does
 * (issue #1401): an extension with 'uk' (default) and 'ru' kept only the last entry.
 */
public class CreationSynonymsTest
{
    private static final String TEMPLATE = "Накладная"; //$NON-NLS-1$

    @Test
    public void everySynonymEntryIsWrittenUnderItsOwnLanguage()
    {
        Configuration config = configuration();
        CreateMetadataService.Props props = parse(
            "{name:'templateType', value:'SpreadsheetDocument'}", //$NON-NLS-1$
            "{name:'synonym', value:'Накладная', language:'ru'}", //$NON-NLS-1$
            "{name:'synonym', value:'Накладна', language:'uk'}"); //$NON-NLS-1$
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        Map<String, String> synonyms = props.synonyms.resolve(scope::resolveSynonymLanguage);
        BasicTemplate template = createTemplate(props, synonyms);

        assertEquals("Накладная", template.getSynonym().get("ru")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Накладна", template.getSynonym().get("uk")); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject answer = answer(props, synonyms, scope);
        assertEquals("both languages are written, none is owed", 0, //$NON-NLS-1$
            answer.getAsJsonArray("localesMissing").size()); //$NON-NLS-1$
        // Several languages: one 'synonym' / 'language' pair would misdescribe the other, as in modify_metadata.
        assertFalse(answer.toString(), answer.has("language")); //$NON-NLS-1$
        assertFalse(answer.toString(), answer.has("synonym")); //$NON-NLS-1$
    }

    @Test
    public void aSingleSynonymStillEchoesItsTextAndLanguage()
    {
        Configuration config = configuration();
        CreateMetadataService.Props props = parse("{name:'synonym', value:'Накладная', language:'ru'}"); //$NON-NLS-1$
        MetadataScope scope = MetadataScope.ofConfiguration(config);

        Map<String, String> synonyms = props.synonyms.resolve(scope::resolveSynonymLanguage);
        JsonObject answer = answer(props, synonyms, scope);

        assertEquals("Накладная", answer.get("synonym").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ru", answer.get("language").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("uk", answer.getAsJsonArray("localesMissing").get(0).getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void anOmittedLanguageIsTheDefaultOneAndJoinsTheOthers()
    {
        CreateMetadataService.Props props = parse("{name:'synonym', value:'Накладна'}", //$NON-NLS-1$
            "{name:'synonym', value:'Накладная', language:'ru'}"); //$NON-NLS-1$

        Map<String, String> synonyms = props.synonyms.resolve(
            MetadataScope.ofConfiguration(configuration())::resolveSynonymLanguage);

        assertEquals(Map.of("uk", "Накладна", "ru", "Накладная"), synonyms); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    @Test
    public void anUndeclaredCodeAmongSeveralRefusesTheWholeCallNamingIt()
    {
        CreateMetadataService.Props props = parse("{name:'synonym', value:'Накладная', language:'ru'}", //$NON-NLS-1$
            "{name:'synonym', value:'Lieferschein', language:'de'}"); //$NON-NLS-1$
        try
        {
            props.synonyms.resolve(MetadataScope.ofConfiguration(configuration())::resolveSynonymLanguage);
            fail("an undeclared code must refuse the call before anything is written"); //$NON-NLS-1$
        }
        catch (IllegalArgumentException e)
        {
            assertTrue(e.getMessage(), e.getMessage().contains("Unknown language 'de'")); //$NON-NLS-1$
            assertTrue(e.getMessage(), e.getMessage().contains("uk, ru")); //$NON-NLS-1$
        }
    }

    @Test
    public void theSameLanguageTwiceKeepsTheLastAsModifyDoes()
    {
        CreateMetadataService.Props props = parse("{name:'synonym', value:'Первая', language:'ru'}", //$NON-NLS-1$
            "{name:'synonym', value:'Вторая', language:'RU'}"); //$NON-NLS-1$
        MetadataScope scope = MetadataScope.ofConfiguration(configuration());

        Map<String, String> synonyms = props.synonyms.resolve(scope::resolveSynonymLanguage);

        assertEquals(Map.of("ru", "Вторая"), synonyms); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject answer = answer(props, synonyms, scope);
        assertEquals("Вторая", answer.get("synonym").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("ru", answer.get("language").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void noSynonymWritesAndEchoesNothing()
    {
        CreateMetadataService.Props props = parse("{name:'comment', value:'x'}"); //$NON-NLS-1$
        MetadataScope scope = MetadataScope.ofConfiguration(configuration());

        Map<String, String> synonyms = props.synonyms.resolve(scope::resolveSynonymLanguage);

        assertTrue(synonyms.isEmpty());
        assertTrue(createTemplate(props, synonyms).getSynonym().isEmpty());
        JsonObject answer = answer(props, synonyms, scope);
        assertFalse(answer.has("localesMissing")); //$NON-NLS-1$
        assertFalse(answer.has("language")); //$NON-NLS-1$
    }

    @Test
    public void aSecondFormElementTitleIsRefusedNotDropped()
    {
        FormMemberProps props = new FormMemberProps();
        String error = props.parse(objects("{name:'title', value:'Накладная', language:'ru'}", //$NON-NLS-1$
            "{name:'title', value:'Накладна', language:'uk'}"), FormElementWriter.Kind.FIELD, //$NON-NLS-1$
            new MdNameNormalizer.Report(true));

        assertNotNull("a second title used to be dropped silently", error); //$NON-NLS-1$
        assertTrue(error, error.contains("one 'title'")); //$NON-NLS-1$
        assertTrue(error, error.contains("modify_metadata")); //$NON-NLS-1$
        assertNull(new FormMemberProps().parse(objects("{name:'title', value:'Накладная', language:'ru'}"), //$NON-NLS-1$
            FormElementWriter.Kind.FIELD, new MdNameNormalizer.Report(true)));
    }

    private static Configuration configuration()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        config.setName("Расширение"); //$NON-NLS-1$
        Language ukrainian = MdClassFactory.eINSTANCE.createLanguage();
        ukrainian.setName("Українська"); //$NON-NLS-1$
        ukrainian.setLanguageCode("uk"); //$NON-NLS-1$
        Language russian = MdClassFactory.eINSTANCE.createLanguage();
        russian.setName("Русский"); //$NON-NLS-1$
        russian.setLanguageCode("ru"); //$NON-NLS-1$
        config.getLanguages().add(ukrainian);
        config.getLanguages().add(russian);
        config.setDefaultLanguage(ukrainian);
        config.getSynonym().put("uk", "Розширення"); //$NON-NLS-1$ //$NON-NLS-2$
        config.getSynonym().put("ru", "Расширение"); //$NON-NLS-1$ //$NON-NLS-2$
        return config;
    }

    private static CreateMetadataService.Props parse(String... entries)
    {
        CreateMetadataService.Props props = new CreateMetadataService.Props();
        assertNull(CreationProperties.parseProperties(objects(entries), props, new MdNameNormalizer.Report(true), false));
        return props;
    }

    private static List<JsonObject> objects(String... entries)
    {
        List<JsonObject> out = new ArrayList<>();
        for (String entry : entries)
        {
            out.add(JsonParser.parseString(entry).getAsJsonObject());
        }
        return out;
    }

    private static BasicTemplate createTemplate(CreateMetadataService.Props props, Map<String, String> synonyms)
    {
        DataProcessor owner = MdClassFactory.eINSTANCE.createDataProcessor();
        owner.setName("Обработка"); //$NON-NLS-1$
        EReference feature = (EReference)owner.eClass().getEStructuralFeature("templates"); //$NON-NLS-1$
        return (BasicTemplate)MemberInitialization.createMemberChild(new MemberInitialization.MemberChildSpec(
            mock(IModelObjectFactory.class), feature.getEReferenceType(), owner, Version.LATEST, TEMPLATE, props,
            synonyms, feature, null));
    }

    private static JsonObject answer(CreateMetadataService.Props props, Map<String, String> synonyms,
        MetadataScope scope)
    {
        CreateMetadataService.SuccessInfo info = new CreateMetadataService.SuccessInfo(
            "DataProcessor.Обработка.Template." + TEMPLATE, MdClassPackage.Literals.TEMPLATE, //$NON-NLS-1$
            TEMPLATE, true, props, synonyms, CreationSynonyms.localesMissing(synonyms, scope::localesMissing),
            CreationSynonyms.localeUnused(synonyms, scope::isDeclaredButUnused), null,
            new MdNameNormalizer.Report(true));
        return JsonParser.parseString(CreationResult.success(info, null)).getAsJsonObject();
    }
}
