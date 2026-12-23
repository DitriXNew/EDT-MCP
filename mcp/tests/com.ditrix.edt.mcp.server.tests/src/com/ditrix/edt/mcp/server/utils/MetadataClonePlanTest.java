/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EClass;
import org.junit.Test;
import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResourceVisitor;
import org.eclipse.core.runtime.Path;

import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com._1c.g5.v8.dt.rights.model.ObjectRights;
import com._1c.g5.v8.dt.rights.model.ObjectRight;
import com._1c.g5.v8.dt.rights.model.Right;
import com._1c.g5.v8.dt.rights.model.RightValue;
import com._1c.g5.v8.dt.rights.model.RightsFactory;
import com._1c.g5.v8.dt.rights.model.RoleDescription;
import com.google.gson.JsonArray;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;

public class MetadataClonePlanTest
{
    @Test
    public void sameProjectCloneReservesBothRefSpellingsInEitherScriptVariant() throws Exception
    {
        for (ScriptVariant script : ScriptVariant.VALUES)
        {
            var fixture = new MetadataCloneFilesFixture();
            fixture.config.setScriptVariant(script);
            var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
            fixture.source.getAttributes().add(attribute);
            for (String newName : java.util.Arrays.asList(null, "Copy"))
            {
                attribute.setName("LinkB");
                MetadataClonePlan.capture(fixture.origin(), newName, List.of(), false);
                for (String reserved : List.of("Ref", "Ссылка", "rEf", "сСыЛкА"))
                {
                    attribute.setName(reserved);
                    var failure = assertThrows(MetadataClonePlan.Refusal.class, () -> MetadataClonePlan.capture(
                        fixture.origin(), newName, List.of(), false));
                    assertTrue(failure.getMessage(), failure.getMessage().contains(reserved));
                }
            }
        }
    }

    @Test
    public void sameProjectCloneChecksUnchangedFieldsBeforeReadingFiles() throws Exception
    {
        var fixture = new MetadataCloneFilesFixture();
        fixture.config.setScriptVariant(ScriptVariant.ENGLISH);
        var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Code");
        fixture.source.getAttributes().add(attribute);
        for (String newName : java.util.Arrays.asList(null, "Copy"))
        {
            var failure = assertThrows(MetadataClonePlan.Refusal.class, () -> MetadataClonePlan.capture(
                fixture.origin(), newName, List.of(), false));
            assertTrue(failure.getMessage(), failure.getMessage().contains("Code"));
        }
        verify(fixture.fs, never()).getFile(fixture.source);
    }

    @Test
    public void previewIncludesTheNativeCommandModulePathAndHashesItsBytes() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        var command = MdClassFactory.eINSTANCE.createCatalogCommand();
        command.setName("CloneCommand");
        fixture.source.getCommands().add(command);
        var module = com._1c.g5.v8.dt.bsl.model.BslFactory.eINSTANCE.createModule();
        ((org.eclipse.emf.ecore.InternalEObject)module).eSetProxyURI(
            org.eclipse.emf.common.util.URI.createURI("unresolved:/Catalog.Source.Command.CloneCommand.CommandModule"));
        command.setCommandModule(module);
        var feature = MdClassPackage.Literals.BASIC_COMMAND__COMMAND_MODULE;
        assertTrue(MetadataClonePlan.external(feature));
        var file = MetadataCloneFilesFixture.file("Source/Commands/CloneCommand/CommandModule.bsl", true, "// command");
        when(fixture.fs.getFile(command, feature)).thenReturn(file);
        MetadataClonePlan preview = fixture.preview();
        assertTrue(preview.files.containsKey("Commands/CloneCommand/CommandModule.bsl"));
        assertFalse(preview.files.containsKey("Commands/CloneCommand/Module.bsl"));
        when(file.getContents(true)).thenAnswer(call -> new java.io.ByteArrayInputStream(new byte[] {1, 2, 3}));
        assertNotEquals(preview.hash(), fixture.preview().hash());
    }

    @Test
    public void incomingFilterExcludesOwnedDerivedFieldsAndSeparateFormTops()
    {
        Catalog source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Source");
        EObject derived = mock(EObject.class);
        when(derived.eContainer()).thenReturn(source);
        var ref = new com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceInfo(
            "Catalogs", "unformatted", "type", null);
        var bmDerived = mock(com._1c.g5.v8.bm.core.IBmObject.class);
        when(bmDerived.eContainer()).thenReturn(derived);
        ref.sourceObject = bmDerived;
        assertTrue(MetadataClonePlan.isOwnedReference(ref, "Catalog.Source", Map.of("", source),
            "/P/src/Catalogs/Source"));

        var formTop = mock(com._1c.g5.v8.bm.core.IBmObject.class);
        when(formTop.bmIsTop()).thenReturn(true);
        when(formTop.bmGetFqn()).thenReturn("Catalog.Source.Form.ItemForm.Form");
        ref.sourceObject = formTop;
        assertTrue(MetadataClonePlan.isOwnedReference(ref, "Catalog.Source", Map.of(), "/P/src/Catalogs/Source"));
    }

    @Test
    public void incomingFilterUsesOwnerBoundariesAndRetainsGenuineExternalOwners()
    {
        for (String owner : List.of("Catalog.Source - Fields.Parent.Type", "Catalog.Source - Fields.Ref.Type",
            "Catalog.Source.Form.ItemForm.Form - Items.Code.Data path", "Catalog.Source / Form.ItemForm",
            "Catalog.Source / Attribute.X", "Catalog.Source.TabularSection.Rows.Attribute.Item"))
        {
            var ref = new com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceInfo(
                "Metadata", owner, "type", null);
            assertTrue(owner, MetadataClonePlan.isOwnedReference(ref, "Catalog.Source", Map.of(), "/P/src/Catalogs/Source"));
        }
        for (String owner : List.of("Catalog.SourceOther - Fields.Ref.Type", "Catalog.Source2",
            "Catalog.SourceExtra.Form.F", "Role.Reader - Object.Catalog.Source", "Subsystem.Sales - Content",
            "Configuration - Catalogs", "Document.Consumer - Fields.Source.Type"))
        {
            var ref = new com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceInfo(
                "Metadata", owner, "type", null);
            assertFalse(owner, MetadataClonePlan.isOwnedReference(ref, "Catalog.Source", Map.of(), "/P/src/Catalogs/Source"));
        }
    }

    @Test
    public void incomingFilterDistinguishesAnExternalProjectsSameRelativeBslPath()
    {
        var own = new com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceInfo(
            "BSL", "Catalogs/Source/ObjectModule.bsl", 2, "/P/src/Catalogs/Source/ObjectModule.bsl");
        var external = new com.ditrix.edt.mcp.server.utils.MetadataReferenceService.ReferenceInfo(
            "BSL", "Extension/Catalogs/Source/ObjectModule.bsl", 2, "/Extension/src/Catalogs/Source/ObjectModule.bsl");
        assertTrue(MetadataClonePlan.isOwnedReference(own, "Catalog.Source", Map.of(), "/P/src/Catalogs/Source"));
        assertFalse(MetadataClonePlan.isOwnedReference(external, "Catalog.Source", Map.of(), "/P/src/Catalogs/Source"));
    }

    @Test
    public void previewWithOnlyMetadataFileIgnoresAbsentModuleProxies() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        MetadataClonePlan preview = fixture.preview();
        assertEquals(List.of("Source.mdo"), List.copyOf(preview.files.keySet()));
        assertEquals(preview.hash(), fixture.preview().hash());
        verify(fixture.objectModule, never()).getContents(true);
        verify(fixture.managerModule, never()).getContents(true);
        fixture.source.setObjectModule(null);
        fixture.source.setManagerModule(null);
        assertEquals("Absent proxies are not persisted content", preview.hash(), fixture.preview().hash());
    }

    @Test
    public void previewIncludesBothModuleFilesAndDetectsAppearanceRemovalAndByteDrift() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        String absent = fixture.preview().hash();
        when(fixture.objectModule.exists()).thenReturn(true);
        when(fixture.managerModule.exists()).thenReturn(true);
        MetadataClonePlan present = fixture.preview();
        assertEquals(3, present.files.size());
        assertTrue(present.files.containsKey("ObjectModule.bsl"));
        assertTrue(present.files.containsKey("ManagerModule.bsl"));
        assertNotEquals(absent, present.hash());
        when(fixture.objectModule.getContents(true)).thenAnswer(call ->
            new java.io.ByteArrayInputStream("// changed".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertNotEquals(present.hash(), fixture.preview().hash());
        when(fixture.objectModule.exists()).thenReturn(false);
        when(fixture.managerModule.exists()).thenReturn(false);
        assertEquals(absent, fixture.preview().hash());
    }

    @Test
    public void resolvedEmptyModulesDoNotRequireFilesButAuthoredAstDoes() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        com._1c.g5.v8.dt.bsl.model.Module module = com._1c.g5.v8.dt.bsl.model.BslFactory.eINSTANCE.createModule();
        module.setModuleType(com._1c.g5.v8.dt.bsl.model.ModuleType.OBJECT_MODULE);
        fixture.source.setObjectModule(module);
        assertEquals(1, fixture.preview().files.size());
        module.getDeclareStatements().add(com._1c.g5.v8.dt.bsl.model.BslFactory.eINSTANCE.createDeclareStatement());
        try
        {
            fixture.preview();
            fail("Authored model content without its exported file must be refused");
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("objectModule"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("Save/export"));
        }
    }

    @Test
    public void presentButUnreadableModuleIsStillRefused() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        when(fixture.managerModule.exists()).thenReturn(true);
        when(fixture.managerModule.getContents(true)).thenThrow(new org.eclipse.core.runtime.CoreException(
            org.eclipse.core.runtime.Status.error("unreadable")));
        try
        {
            fixture.preview();
            fail("An existing module cannot be silently omitted");
        }
        catch (IllegalStateException expected)
        {
            assertTrue(expected.getMessage().contains("ManagerModule.bsl"));
            assertTrue(expected.getMessage().contains("Save and refresh"));
        }
    }

    @Test
    public void absentTemplateContentAndFormModuleAreOptionalButResolvedFormContentIsNot() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        com._1c.g5.v8.dt.metadata.mdclass.Template template = MdClassFactory.eINSTANCE.createTemplate();
        template.setName("Empty");
        EObject content = org.eclipse.emf.ecore.EcoreFactory.eINSTANCE.createEObject();
        ((org.eclipse.emf.ecore.InternalEObject)content).eSetProxyURI(
            org.eclipse.emf.common.util.URI.createURI("unresolved:/Catalog.Source.Template.Empty.Template"));
        template.setTemplate(content);
        fixture.source.getTemplates().add(template);
        IFile missingTemplate = MetadataCloneFilesFixture.file("Source/Templates/Empty/Template.mxlx", false, "");
        when(fixture.fs.getFile(template,
            (org.eclipse.emf.ecore.EReference)template.eClass().getEStructuralFeature("template"))).thenReturn(missingTemplate);
        com._1c.g5.v8.dt.form.model.Form form = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        com._1c.g5.v8.dt.bsl.model.Module module = com._1c.g5.v8.dt.bsl.model.BslFactory.eINSTANCE.createModule();
        ((org.eclipse.emf.ecore.InternalEObject)module).eSetProxyURI(
            org.eclipse.emf.common.util.URI.createURI("unresolved:/Catalog.Source.Form.ItemForm.Module"));
        form.setModule(module);
        IFile missingModule = MetadataCloneFilesFixture.file("Source/Forms/ItemForm/Module.bsl", false, "");
        when(fixture.fs.getFile(form,
            (org.eclipse.emf.ecore.EReference)form.eClass().getEStructuralFeature("module"))).thenReturn(missingModule);
        assertEquals(1, fixture.preview().files.size());
        assertTrue(MetadataClonePlan.ownedResources(Map.of("form", form), fixture.fs).isEmpty());
        verify(missingTemplate, never()).getContents(true);
        verify(missingModule, never()).getContents(true);

        com._1c.g5.v8.dt.metadata.mdclass.CatalogForm metaForm = MdClassFactory.eINSTANCE.createCatalogForm();
        metaForm.setName("ItemForm");
        metaForm.setForm(form);
        fixture.source.getForms().add(metaForm);
        form.getAttributes().add(com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createFormAttribute());
        IFile missingForm = MetadataCloneFilesFixture.file("Source/Forms/ItemForm/Form.form", false, "");
        when(fixture.fs.getFile(metaForm,
            (org.eclipse.emf.ecore.EReference)metaForm.eClass().getEStructuralFeature("form")))
                .thenReturn(missingForm);
        try
        {
            fixture.preview();
            fail("Missing exported form content cannot become an optional empty resource");
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("form"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("Save/export"));
        }
    }

    /** Issue #1057: EDT reports an option named like a session parameter; other kinds may share the name. */
    @Test
    public void aFunctionalOptionCannotRepeatASessionParameterName()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.dt.metadata.mdclass.SessionParameter parameter = MdClassFactory.eINSTANCE.createSessionParameter();
        parameter.setName("Region");
        config.getSessionParameters().add(parameter);
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        config.getFunctionalOptions().add(option);

        try
        {
            MetadataClonePlan.checkName(config, option, "region");
            fail("An option named like a session parameter is an EDT error");
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            String message = expected.getMessage();
            assertTrue(message, message.contains("FunctionalOption.region"));
            assertTrue(message, message.contains("SessionParameter.region"));
            assertTrue(message, message.contains("this project"));
            assertTrue(message, message.contains("Choose another newName"));
        }
        String named = MetadataClonePlan.sessionParameterClash(config, null, option, "Region", "Main", null, false);
        assertTrue(named, named.contains("project 'Main'"));
        MetadataClonePlan.checkName(config, option, "Other");
        MetadataClonePlan.checkName(config, option, null);
        assertNull(MetadataClonePlan.sessionParameterClash(config, null, option, null, "Main", null, false));

        com._1c.g5.v8.dt.metadata.mdclass.Constant constant = MdClassFactory.eINSTANCE.createConstant();
        constant.setName("Premium");
        config.getConstants().add(constant);
        MetadataClonePlan.checkName(config, constant, "Region");
    }

    /** Codex review of #1090: a session parameter only the base configuration has is inherited by the extension. */
    @Test
    public void aFunctionalOptionCannotRepeatASessionParameterOfTheBaseConfigurationOfItsExtension()
    {
        Configuration extension = MdClassFactory.eINSTANCE.createConfiguration();
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.dt.metadata.mdclass.SessionParameter inherited = MdClassFactory.eINSTANCE.createSessionParameter();
        inherited.setName("Region");
        base.getSessionParameters().add(inherited);
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        extension.getFunctionalOptions().add(option);

        try
        {
            MetadataClonePlan.checkName(extension, option, "Region", "Ext", base, "Main");
            fail("The extension inherits SessionParameter.Region from its base");
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            String message = expected.getMessage();
            assertTrue(message, message.contains("SessionParameter.Region"));
            assertTrue(message, message.contains("'Main', the base configuration of the extension 'Ext'"));
        }
        MetadataClonePlan.checkName(extension, option, "Other", "Ext", base, "Main");
        // Without a base (a configuration project) the same name is not a clash.
        MetadataClonePlan.checkName(extension, option, "Region", "Ext", null, null);
        // The own or adopted parameter of the extension is still named by the extension.
        com._1c.g5.v8.dt.metadata.mdclass.SessionParameter own = MdClassFactory.eINSTANCE.createSessionParameter();
        own.setName("Own");
        extension.getSessionParameters().add(own);
        try
        {
            MetadataClonePlan.checkName(extension, option, "Own", "Ext", base, "Main");
            fail("The extension's own session parameter is a clash too");
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("project 'Ext'"));
        }
    }

    /**
     * Codex review of #1090 (round 2): a clone inside an extension gets an own object, and the extension inherits
     * every base object, so a name the base uses for the kind is a clash there as it is for a clone written into
     * the extension from another project. The rule is one for every kind, old and new.
     */
    @Test
    public void aCloneInsideAnExtensionCannotRepeatAnUnadoptedBaseNameOfItsKind()
    {
        for (EClass kind : List.of(MdClassPackage.Literals.COMMON_TEMPLATE, MdClassPackage.Literals.COMMON_COMMAND,
            MdClassPackage.Literals.FUNCTIONAL_OPTION, MdClassPackage.Literals.CATALOG))
        {
            String type = kind.getName();
            Configuration extension = MdClassFactory.eINSTANCE.createConfiguration();
            Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
            MdObject source = named(extension, kind, "ext_Own");
            named(base, kind, "BaseOnly");

            // An explicit name, compared case-insensitively like every other name.
            String explicit = baseRefusal(extension, source, "baseonly", base);
            assertTrue(explicit, explicit.startsWith(type + ".baseonly exists in 'Main', the base configuration of "
                + "extension 'Ext', and the extension has not adopted it"));
            assertTrue(explicit, explicit.contains("Choose another newName."));
            assertTrue(explicit, explicit.contains("adopt_metadata_object"));

            // The name EDT generates: ext_Own is taken by the source, so EDT would pick ext_Own1.
            named(base, kind, "ext_Own1");
            String generated = baseRefusal(extension, source, null, base);
            assertTrue(generated, generated.startsWith(type + ".ext_Own1, the name EDT would pick for the clone, "
                + "exists in 'Main', the base configuration of extension 'Ext'"));
            assertTrue(generated, generated.contains("Pass a newName that is unused there."));

            // A free name passes; so does the same name in a configuration project, which has no base.
            MetadataClonePlan.checkName(extension, source, "ext_Free", "Ext", base, "Main");
            MetadataClonePlan.checkName(extension, source, "BaseOnly", "Ext", null, null);
            MetadataClonePlan.checkName(extension, source, null, "Ext", null, null);
            MetadataClonePlan.checkName(extension, source, "BaseOnly");

            // A base object the extension adopted is the extension's own collection's business: it is found there.
            named(extension, kind, "BaseOnly");
            try
            {
                MetadataClonePlan.checkName(extension, source, "BaseOnly", "Ext", base, "Main");
                fail(type + ": an adopted name is taken in the extension itself");
            }
            catch (MetadataClonePlan.Refusal unexpected)
            {
                throw new AssertionError(type + ": the extension's own collection answers first", unexpected);
            }
            catch (IllegalArgumentException expected)
            {
                assertTrue(expected.getMessage(),
                    expected.getMessage().contains("newName 'BaseOnly' is already taken"));
            }
        }
    }

    /** The base is asked about the clone's kind only: another kind may carry the same name there. */
    @Test
    public void aBaseObjectOfAnotherKindDoesNotTakeTheNameOfACloneInsideAnExtension()
    {
        Configuration extension = MdClassFactory.eINSTANCE.createConfiguration();
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        MdObject command = named(extension, MdClassPackage.Literals.COMMON_COMMAND, "ext_Open");
        named(base, MdClassPackage.Literals.COMMON_TEMPLATE, "Print");
        named(base, MdClassPackage.Literals.CATALOG, "ext_Open1");
        MetadataClonePlan.checkName(extension, command, "Print", "Ext", base, "Main");
        MetadataClonePlan.checkName(extension, command, null, "Ext", base, "Main");
        assertNull(MetadataClonePlan.baseNameClash(base, command, "Print", "Ext", "Main", false, "Advice."));
        assertNull(MetadataClonePlan.baseNameClash(null, command, "Print", "Ext", null, false, "Advice."));
        // Unknown project names do not break the text.
        named(base, MdClassPackage.Literals.COMMON_COMMAND, "Print");
        String unnamed = MetadataClonePlan.baseNameClash(base, command, "Print", null, null, false, "Advice.");
        assertTrue(unnamed, unnamed.startsWith("CommonCommand.Print exists in the base configuration of extension, "
            + "and the extension has not adopted it"));
        assertTrue(unnamed, unnamed.contains(" Advice. "));
    }

    /** The preview and the write path both go through capture: the base it is given reaches the name rule. */
    @Test
    public void captureInsideAnExtensionRefusesABaseNameOfTheKindBeforeAnythingElse() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        named(base, MdClassPackage.Literals.CATALOG, "BaseOnly");
        named(base, MdClassPackage.Literals.CATALOG, "Source1");
        for (String newName : new String[] { "BaseOnly", null })
        {
            try
            {
                MetadataClonePlan.capture(fixture.origin(), newName, List.of(), false, true, base, "Main");
                fail("The base configuration has a catalog of that name: " + newName);
            }
            catch (MetadataClonePlan.Refusal expected)
            {
                assertTrue(expected.getMessage(), expected.getMessage().contains(newName == null
                    ? "Catalog.Source1, the name EDT would pick for the clone, exists in 'Main'"
                    : "Catalog.BaseOnly exists in 'Main'"));
            }
        }
        verifyZeroInteractions(fixture.fs);
        assertNotNull("A name the base does not use passes", MetadataClonePlan.capture(fixture.origin(), "Copy",
            List.of(), false, true, base, "Main"));
        assertNotNull("Without a base (a configuration project) the name is free", MetadataClonePlan.capture(
            fixture.origin(), "BaseOnly", List.of(), false));
    }

    private static String baseRefusal(Configuration extension, MdObject source, String newName, Configuration base)
    {
        try
        {
            MetadataClonePlan.checkName(extension, source, newName, "Ext", base, "Main");
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            return expected.getMessage();
        }
        throw new AssertionError(source.eClass().getName() + ": a base name of the kind must be refused: " + newName);
    }

    /** A named object of {@code kind} in the collection of {@code config} that owns the kind. */
    @SuppressWarnings("unchecked")
    private static MdObject named(Configuration config, EClass kind, String name)
    {
        MdObject object = (MdObject)MdClassFactory.eINSTANCE.create(kind);
        object.eSet(kind.getEStructuralFeature("name"), name);
        ((List<EObject>)config.eGet(MetadataClonePlan.collection(config, object))).add(object);
        return object;
    }

    /** Codex review of #1090: without newName the checks run on the name EDT generates. */
    @Test
    public void edtsGeneratedCloneNameFollowsItsAlgorithm()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption premium = MdClassFactory.eINSTANCE.createFunctionalOption();
        premium.setName("Premium");
        config.getFunctionalOptions().add(premium);
        assertEquals("Premium1", MetadataClonePlan.generatedName(config, premium));
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption taken = MdClassFactory.eINSTANCE.createFunctionalOption();
        taken.setName("PREMIUM1");
        config.getFunctionalOptions().add(taken);
        assertEquals("Taken names are compared ignoring case", "Premium2",
            MetadataClonePlan.generatedName(config, premium));
        // The digit suffix of the source name is dropped, and a free base name is used as it is.
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption numbered = MdClassFactory.eINSTANCE.createFunctionalOption();
        numbered.setName("Plan7");
        config.getFunctionalOptions().add(numbered);
        assertEquals("Plan", MetadataClonePlan.generatedName(config, numbered));
        // Only the objects of the same kind count: a constant does not occupy the name.
        com._1c.g5.v8.dt.metadata.mdclass.Constant constant = MdClassFactory.eINSTANCE.createConstant();
        constant.setName("Premium2");
        config.getConstants().add(constant);
        assertEquals("Premium2", MetadataClonePlan.generatedName(config, premium));
        assertEquals("Premium2", MetadataClonePlan.effectiveName(config, premium, null));
        assertEquals("Explicit", MetadataClonePlan.effectiveName(config, premium, "Explicit"));
    }

    /** Codex review of #1090: the generated name is the one the session-parameter rule is applied to. */
    @Test
    public void aGeneratedFunctionalOptionNameCannotRepeatASessionParameterName()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        config.getFunctionalOptions().add(option);
        com._1c.g5.v8.dt.metadata.mdclass.SessionParameter parameter = MdClassFactory.eINSTANCE.createSessionParameter();
        parameter.setName("Premium1");
        config.getSessionParameters().add(parameter);

        try
        {
            MetadataClonePlan.checkName(config, option, null, "Main", null, null);
            fail("EDT would name the clone Premium1, which is a session parameter");
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            String message = expected.getMessage();
            assertTrue(message, message.contains("FunctionalOption.Premium1, the name EDT would pick"));
            assertTrue(message, message.contains("SessionParameter.Premium1"));
            assertTrue(message, message.contains("Pass a newName"));
        }
        // An explicit newName skips the generated one.
        MetadataClonePlan.checkName(config, option, "Premium9", "Main", null, null);
        // A source of another kind never meets the rule.
        com._1c.g5.v8.dt.metadata.mdclass.Constant constant = MdClassFactory.eINSTANCE.createConstant();
        constant.setName("Premium");
        config.getConstants().add(constant);
        MetadataClonePlan.checkName(config, constant, null, "Main", null, null);
    }

    /** Codex review of #1090: the folder of EDT's generated name is checked before the native copy starts. */
    @Test
    public void theFolderOfEdtsGeneratedNameIsCheckedBeforeAnyWrite() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        IFolder occupied = mock(IFolder.class);
        when(occupied.exists()).thenReturn(true);
        when(fixture.sourceFile.getParent().getParent().getFolder(new Path("Source1"))).thenReturn(occupied);
        try
        {
            MetadataClonePlan.capture(fixture.origin(), null, List.of(), false);
            fail("EDT would name the clone Source1, whose folder exists");
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("EDT's automatic name 'Source1'"));
            assertTrue(expected.getMessage(), expected.getMessage().contains("choose an unused newName"));
        }
        assertNotNull("An explicit free name is not affected", MetadataClonePlan.capture(fixture.origin(), "Copy",
            List.of(), false));
    }

    @Test
    public void catalogHasBilingualProgrammaticResolution()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName("\u0422\u043e\u0432\u0430\u0440\u044b");
        catalog.getSynonym().put("en", "Products synonym");
        config.getCatalogs().add(catalog);
        assertSame(catalog, MetadataClonePlan.source(config, "Catalog." + catalog.getName()));
        assertSame(catalog, MetadataClonePlan.source(config, "\u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a." + catalog.getName()));
        try
        {
            MetadataClonePlan.source(config, "Catalog.Products synonym");
            fail("Synonyms are not addresses");
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage().contains("not a synonym"));
        }
    }

    @Test
    public void documentHasItsOwnCollection()
    {
        assertCollection(MdClassPackage.Literals.DOCUMENT, "documents");
    }

    @Test
    public void reportHasItsOwnCollection()
    {
        assertCollection(MdClassPackage.Literals.REPORT, "reports");
    }

    @Test
    public void dataProcessorHasItsOwnCollection()
    {
        assertCollection(MdClassPackage.Literals.DATA_PROCESSOR, "dataProcessors");
    }

    private static void assertCollection(EClass type, String expected)
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        MdObject object = (MdObject)MdClassFactory.eINSTANCE.create(type);
        assertEquals(expected, MetadataClonePlan.collection(config, object).getName());
        assertNull(MetadataClonePlan.requestError(type.getName() + ".Source", null, false, null, null));
    }

    @Test
    public void nameCollisionIsCaseInsensitive()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Catalog source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Taken");
        config.getCatalogs().add(source);
        try
        {
            MetadataClonePlan.checkName(config, source, "TAKEN");
            fail("Collision must be refused before native copy");
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage().contains("case-insensitive"));
        }
        MetadataClonePlan.checkName(config, source, "Available");
    }

    @Test
    public void validatesIdentifiersAndRequiredHash()
    {
        for (String bad : List.of("", "with space", "2Name", "A.B", "A/B"))
        {
            assertTrue(bad, MetadataClonePlan.requestError("Catalog.Source", bad, false, null, null)
                .contains("newName"));
        }
        assertNull(MetadataClonePlan.requestError("Catalog.Source", "_Valid2", false, null, null));
        assertNull(MetadataClonePlan.requestError("Catalog.Source", "\u041a\u043e\u043f\u0438\u044f", false, null, null));
        assertTrue(MetadataClonePlan.requestError("Catalog.Source", null, true, null, null).contains("expectedHash"));
    }

    @Test
    public void malformedOrUnsupportedTransfersCannotBeSilentlyDropped()
    {
        for (String json : List.of("{}", "[1]", "[{\"kind\":\"subsystem\"}]", "bad json",
            "[{\"kind\":\"eventSubscription\",\"owner\":\"EventSubscription.X\"}]",
            "[{\"kind\":\"subsystem\",\"owner\":\"Subsystem.X\",\"extra\":true}]",
            "[{\"kind\":\"subsystem\",\"owner\":\"Subsystem.X\"},{\"kind\":\"subsystem\",\"owner\":\"Subsystem.x\"}]"))
        {
            assertNotNull(json, MetadataClonePlan.requestError("Catalog.Source", null, false, null, json));
        }
        assertNull(MetadataClonePlan.requestError("Catalog.Source", null, false, null,
            "[{\"kind\":\"roleRights\",\"owner\":\"Role.Y\"}]"));
    }

    @Test
    public void literalSourceReferencesReportExactLinesInBothDialects()
    {
        String text = "// Catalogs.Source\nX = \u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a\u0438.Source;\n"
            + "Catalogs.SourceSuffix;\nOtherCatalogs.Source;\nCatalog.Source";
        JsonArray refs = MetadataClonePlan.textReferences("ObjectModule.bsl", text, "Catalog.Source");
        assertEquals(3, refs.size());
        assertEquals(1, refs.get(0).getAsJsonObject().get("line").getAsInt());
        assertEquals(2, refs.get(1).getAsJsonObject().get("line").getAsInt());
        assertEquals(5, refs.get(2).getAsJsonObject().get("line").getAsInt());
        assertEquals("ObjectModule.bsl", refs.get(0).getAsJsonObject().get("file").getAsString());
    }

    @Test
    public void binaryHashDoesNotNormalizeLineEndings()
    {
        assertNotEquals(MetadataClonePlan.bytesHash(new byte[] {13, 10}),
            MetadataClonePlan.bytesHash(new byte[] {10}));
    }

    @Test
    public void postconditionFingerprintIgnoresOnlyTheOrderOfMetadataObjects()
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        for (String name : new String[] { "Zulu", "Alpha" })
        {
            Catalog catalog = MdClassFactory.eINSTANCE.createCatalog();
            catalog.setName(name);
            org.eclipse.emf.ecore.resource.Resource resource = new org.eclipse.emf.ecore.resource.impl.ResourceImpl(
                org.eclipse.emf.common.util.URI.createURI("bm://P/Catalog." + name));
            resource.getContents().add(catalog);
            for (String attribute : new String[] { "Second", "First" })
            {
                var member = MdClassFactory.eINSTANCE.createCatalogAttribute();
                member.setName(attribute);
                catalog.getAttributes().add(member);
            }
            config.getCatalogs().add(catalog);
        }
        Catalog catalog = config.getCatalogs().get(0);
        String listed = MetadataClonePlan.postconditionFingerprint(config);
        String members = MetadataClonePlan.postconditionFingerprint(catalog);
        String ordered = MetadataClonePlan.modelFingerprint(config);

        config.getCatalogs().move(0, 1);
        catalog.getAttributes().move(0, 1);
        assertEquals("autosort moved a top object", listed, MetadataClonePlan.postconditionFingerprint(config));
        assertEquals("autosort moved a member", members, MetadataClonePlan.postconditionFingerprint(catalog));
        assertNotEquals("the preview's own hash keeps the order", ordered, MetadataClonePlan.modelFingerprint(config));

        catalog.getAttributes().get(0).setComment("changed");
        assertNotEquals("a member's content", members, MetadataClonePlan.postconditionFingerprint(catalog));
        config.getCatalogs().remove(0);
        assertNotEquals("a lost registration", listed, MetadataClonePlan.postconditionFingerprint(config));
    }

    @Test
    public void previewFingerprintTracksSourceModelFilesDestinationAndRequestedName() throws Exception
    {
        Configuration config = MdClassFactory.eINSTANCE.createConfiguration();
        Catalog source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Source");
        config.getCatalogs().add(source);
        com._1c.g5.v8.dt.metadata.mdclass.Subsystem subsystem = MdClassFactory.eINSTANCE.createSubsystem();
        subsystem.setName("Incoming");
        subsystem.getContent().add(source);
        config.getSubsystems().add(subsystem);
        com._1c.g5.v8.dt.metadata.mdclass.Role role = MdClassFactory.eINSTANCE.createRole();
        role.setName("Incoming");
        RoleDescription roleRights = RightsFactory.eINSTANCE.createRoleDescription();
        ObjectRights authored = RightsFactory.eINSTANCE.createObjectRights();
        authored.setObject(source);
        roleRights.getRights().add(authored);
        role.setRights(roleRights);
        config.getRoles().add(role);
        IProject project = mock(IProject.class);
        IBmModel model = mock(IBmModel.class);
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        IFile file = mock(IFile.class);
        IFile notes = mock(IFile.class);
        IFolder folder = mock(IFolder.class);
        IFolder collection = mock(IFolder.class);
        IFolder destination = mock(IFolder.class);
        when(fs.getFile(source)).thenReturn(file);
        when(file.exists()).thenReturn(true);
        when(file.getParent()).thenReturn(folder);
        when(file.getFullPath()).thenReturn(new Path("/P/src/Catalogs/Source/Source.mdo"));
        when(file.getProjectRelativePath()).thenReturn(new Path("src/Catalogs/Source/Source.mdo"));
        when(notes.getFullPath()).thenReturn(new Path("/P/src/Catalogs/Source/README.md"));
        when(notes.getContents(true)).thenAnswer(call -> new java.io.ByteArrayInputStream(new byte[] {1, 2}));
        when(folder.getParent()).thenReturn(collection);
        when(collection.getFolder(org.mockito.ArgumentMatchers.any(org.eclipse.core.runtime.IPath.class)))
            .thenReturn(destination);
        when(folder.getFullPath()).thenReturn(new Path("/P/src/Catalogs/Source"));
        when(folder.getProjectRelativePath()).thenReturn(new Path("src/Catalogs/Source"));
        java.util.concurrent.atomic.AtomicReference<String> bytes = new java.util.concurrent.atomic.AtomicReference<>("first");
        when(file.getContents(true)).thenAnswer(call -> new java.io.ByteArrayInputStream(
            bytes.get().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        doAnswer(call -> {
            ((IResourceVisitor)call.getArgument(0)).visit(file);
            ((IResourceVisitor)call.getArgument(0)).visit(notes);
            return null;
        }).when(folder).accept(org.mockito.ArgumentMatchers.any(IResourceVisitor.class));
        MetadataClonePlan.Origin origin = new MetadataClonePlan.Origin(project, model, config, source, fs);
        java.util.function.Function<String, String> hash = name -> MetadataClonePlan.capture(origin, name,
            List.of(), false).hash();
        assertEquals("Unowned notes must not become required native-copy resources", 1,
            MetadataClonePlan.capture(origin, "Requested", List.of(), false).files.size());
        MetadataClonePlan incoming = MetadataClonePlan.capture(origin, "Requested", List.of(), false);
        assertEquals("roleRights", incoming.incoming.get(0).getAsJsonObject().get("kind").getAsString());
        assertEquals("subsystem", incoming.incoming.get(1).getAsJsonObject().get("kind").getAsString());
        String initial = hash.apply("Requested");
        assertEquals(initial, hash.apply("Requested"));
        assertNotEquals(initial, hash.apply("AnotherName"));
        source.setComment("model changed");
        String changedModel = hash.apply("Requested");
        assertNotEquals(initial, changedModel);
        bytes.set("second");
        String changedFile = hash.apply("Requested");
        assertNotEquals(changedModel, changedFile);
        Catalog sibling = MdClassFactory.eINSTANCE.createCatalog();
        sibling.setName("DestinationChanged");
        config.getCatalogs().add(sibling);
        String changedDestination = hash.apply("Requested");
        assertNotEquals(changedFile, changedDestination);
        roleRights.setSetForNewObjects(true);
        assertNotEquals(changedDestination, hash.apply("Requested"));

        com._1c.g5.v8.dt.metadata.mdclass.Role second = MdClassFactory.eINSTANCE.createRole();
        second.setName("Another");
        config.getRoles().add(second);
        String beforeAutosort = hash.apply("Requested");
        config.getCatalogs().move(0, 1);
        config.getRoles().move(0, 1);
        assertEquals("autosort between the preview and its confirm is no drift", beforeAutosort,
            hash.apply("Requested"));
    }

    @Test
    public void roleRowIsCopiedWithDeniedValuesAndSourceIsPreserved()
    {
        EObject source = MdClassFactory.eINSTANCE.createCatalog();
        EObject clone = MdClassFactory.eINSTANCE.createCatalog();
        RoleDescription role = RightsFactory.eINSTANCE.createRoleDescription();
        ObjectRights row = RightsFactory.eINSTANCE.createObjectRights();
        row.setObject(source);
        ObjectRight right = RightsFactory.eINSTANCE.createObjectRight();
        Right read = RightsFactory.eINSTANCE.createRight();
        read.setName("Read");
        right.setRight(read);
        right.setValue(RightValue.UNSET);
        var restriction = RightsFactory.eINSTANCE.createRls();
        String query = "WHERE Ref IN (SELECT Ref FROM Catalog.Source)\n// \u0421\u043f\u0440\u0430\u0432\u043e\u0447\u043d\u0438\u043a.Source";
        restriction.setCondition(query);
        right.getRestrictionsByCondition().add(restriction);
        row.getRights().add(right);
        role.getRights().add(row);
        role.setSetForNewObjects(true);
        MetadataClonePlan.copyRightsRow(role, source, clone, Map.of("", source), Map.of("", clone));
        assertEquals(2, role.getRights().size());
        assertSame(source, row.getObject());
        ObjectRights copied = role.getRights().get(1);
        assertNotSame(row, copied);
        assertSame(clone, copied.getObject());
        assertSame(read, copied.getRights().get(0).getRight());
        assertEquals(RightValue.UNSET, copied.getRights().get(0).getValue());
        assertEquals(query, copied.getRights().get(0).getRestrictionsByCondition().get(0).getCondition());
        assertEquals(query, restriction.getCondition());
        assertTrue(role.isSetForNewObjects());
    }

    @Test
    public void rlsFieldProxyRetainsFieldPathUnderNewOwner()
    {
        org.eclipse.emf.common.util.URI original = com._1c.g5.v8.bm.core.BmUriUtil.createContainedBmObjectUri(
            "project", "Catalog.Source", "/dbViewDefs/mainView/fields.Description");
        org.eclipse.emf.common.util.URI copied = MetadataClonePlan.retargetRlsFieldUri(original,
            "Catalog.Source", "Catalog.Requested", "project");
        assertEquals("Catalog.Requested", com._1c.g5.v8.bm.core.BmUriUtil.extractTopObjectFqn(copied));
        assertEquals(original.fragment(), copied.fragment());
    }

    @Test
    public void rlsFieldOutsideSourceIsRefused()
    {
        try
        {
            MetadataClonePlan.retargetRlsFieldUri(com._1c.g5.v8.bm.core.BmUriUtil.createContainedBmObjectUri(
                "project", "Catalog.Other", "/field"), "Catalog.Source", "Catalog.Requested", "project");
            fail("A foreign RLS field cannot silently remain on the source");
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage().contains("outside the cloned source"));
        }
    }
}
