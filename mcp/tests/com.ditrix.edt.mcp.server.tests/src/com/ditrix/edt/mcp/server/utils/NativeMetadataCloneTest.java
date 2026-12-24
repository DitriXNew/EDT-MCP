/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.emf.ecore.EcorePackage;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.md.copy.ModelObjectCopier.CopyContext;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.google.inject.Injector;

public class NativeMetadataCloneTest
{
    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void observesEveryNativeTopAttachmentIncludingSeparateForms()
    {
        Injector services = mock(Injector.class);
        when(services.getInstance(any(Class.class))).thenAnswer(call -> mock((Class)call.getArgument(0)));
        var generator = mock(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class);
        when(services.getInstance(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class)).thenReturn(generator);
        when(generator.generateStandaloneObjectFqn(any(), any())).thenReturn("Catalog.Copy");
        IBmTransaction tx = mock(IBmTransaction.class);
        NativeMetadataClone copier = new NativeMetadataClone(services, tx, mock(IBmModel.class), null,
            MdClassFactory.eINSTANCE.createCatalog(), "Copy");
        var root = mock(com._1c.g5.v8.bm.core.IBmObject.class, withSettings().extraInterfaces(MdObject.class));
        when(root.eClass()).thenReturn(MdClassPackage.Literals.CATALOG);
        when(root.bmIsTop()).thenReturn(true);
        when(root.bmGetFqn()).thenReturn("Catalog.Copy");
        when(((MdObject)root).getName()).thenReturn("Copy");
        copier.attachModelObject(root, true);
        for (String name : java.util.List.of("ItemForm", "ListForm"))
        {
            var owner = MdClassFactory.eINSTANCE.createCatalogForm();
            owner.setName(name);
            var form = mock(com._1c.g5.v8.bm.core.IBmObject.class);
            String fqn = "Catalog.Copy.Form." + name + ".Form";
            when(form.bmIsTop()).thenReturn(true);
            when(form.bmGetFqn()).thenReturn(fqn);
            when(generator.generateExternalPropertyFqn(owner, MdClassPackage.Literals.BASIC_FORM__FORM)).thenReturn(fqn);
            copier.attachExternalProperty(form, owner, MdClassPackage.Literals.BASIC_FORM__FORM);
            verify(tx).attachTopObject(form, fqn);
        }
        var indexes = mock(com._1c.g5.v8.bm.core.IBmObject.class);
        when(indexes.bmIsTop()).thenReturn(true);
        when(indexes.bmGetFqn()).thenReturn("Catalog.Copy.AdditionalIndexes");
        var owner = MdClassFactory.eINSTANCE.createCatalog();
        var reference = (org.eclipse.emf.ecore.EReference)owner.eClass().getEStructuralFeature("additionalIndexes");
        when(generator.generateExternalPropertyFqn(owner, reference)).thenReturn("Catalog.Copy.AdditionalIndexes");
        copier.attachExternalProperty(indexes, owner, reference);
        assertEquals(java.util.Set.of("Catalog.Copy", "Catalog.Copy.Form.ItemForm.Form",
            "Catalog.Copy.Form.ListForm.Form", "Catalog.Copy.AdditionalIndexes"), copier.attachedTopFqns());
        verify(tx).attachTopObject(root, "Catalog.Copy");
        verify(tx).attachTopObject(indexes, "Catalog.Copy.AdditionalIndexes");
        var contained = mock(com._1c.g5.v8.bm.core.IBmObject.class);
        when(contained.bmIsTop()).thenReturn(true);
        copier.attachModelObject(contained, false);
        verify(contained, never()).bmGetFqn();
        assertEquals("Unattached containment must not be added to the export roots", 4, copier.attachedTopFqns().size());
    }

    private static final String SOURCE_SHEET =
        "Report.\u041e\u0442\u0447\u0435\u0442.Form.\u0424\u043e\u0440\u043c\u0430\u041e\u0442\u0447\u0435\u0442\u0430"
            + ".Form.Attributes.\u0420\u0435\u0437\u0443\u043b\u044c\u0442\u0430\u0442.ExtInfo.SpreadsheetData";

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static NativeMetadataClone proxyCopier(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator generator)
    {
        Injector services = mock(Injector.class);
        when(services.getInstance(any(Class.class))).thenAnswer(call -> mock((Class)call.getArgument(0)));
        when(services.getInstance(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class)).thenReturn(generator);
        IBmModel model = mock(IBmModel.class, RETURNS_DEEP_STUBS);
        when(model.getEngine().getId()).thenReturn("ExtB");
        return new NativeMetadataClone(services, mock(IBmTransaction.class), model, null,
            MdClassFactory.eINSTANCE.createReport(), null);
    }

    private static org.eclipse.emf.ecore.EObject plainProxy(org.eclipse.emf.common.util.URI uri)
    {
        var proxy = (org.eclipse.emf.ecore.InternalEObject)org.eclipse.emf.ecore.EcoreFactory.eINSTANCE.createEObject();
        proxy.eSetProxyURI(uri);
        return proxy;
    }

    /**
     * #1395: EDT's form loader points a SpreadsheetDocument attribute's spreadsheetData at its own content with a
     * plain EObject proxy, which EDT's copier keeps verbatim; the copy must name its own content instead.
     */
    @Test
    public void aSpreadsheetDataProxyNamesTheCopysOwnContent()
    {
        var generator = mock(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class);
        var sourceInfo = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var targetInfo = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var feature = com._1c.g5.v8.dt.form.model.FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA;
        String targetSheet = SOURCE_SHEET.replace("Report.\u041e\u0442\u0447\u0435\u0442.",
            "Report.\u041a\u043e\u043f\u0438\u044f.");
        when(generator.generateExternalPropertyFqn(sourceInfo, feature)).thenReturn(SOURCE_SHEET);
        when(generator.generateExternalPropertyFqn(targetInfo, feature)).thenReturn(targetSheet);
        var copier = proxyCopier(generator);
        copier.namespaceOf = object -> "ExtA";

        var copied = copier.createProxy(null, sourceInfo,
            plainProxy(com._1c.g5.v8.bm.core.BmUriUtil.createTopBmObjectUri("ExtA", SOURCE_SHEET)), null,
            targetInfo, feature, new CopyContext());

        assertTrue(copied.eIsProxy());
        assertEquals(com._1c.g5.v8.bm.core.BmUriUtil.createTopBmObjectUri("ExtB", targetSheet),
            ((org.eclipse.emf.ecore.InternalEObject)copied).eProxyURI());
    }

    /** Only the owner's own content is remapped: a proxy to anything else keeps the address EDT gave it. */
    @Test
    public void aProxyToAnotherAddressKeepsTheAddressEdtGaveIt()
    {
        var generator = mock(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class);
        var sourceInfo = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var targetInfo = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var feature = com._1c.g5.v8.dt.form.model.FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA;
        when(generator.generateExternalPropertyFqn(sourceInfo, feature)).thenReturn(SOURCE_SHEET);
        when(generator.generateExternalPropertyFqn(targetInfo, feature)).thenReturn("Report.Copy.Other");
        var copier = proxyCopier(generator);
        copier.namespaceOf = object -> "ExtA";
        var elsewhere = com._1c.g5.v8.bm.core.BmUriUtil.createTopBmObjectUri("ExtA", "CommonTemplate.Shared");

        var copied = copier.createProxy(null, sourceInfo, plainProxy(elsewhere), null, targetInfo, feature,
            new CopyContext());

        assertEquals(elsewhere, ((org.eclipse.emf.ecore.InternalEObject)copied).eProxyURI());
    }

    /** #1395: the folders a write creates are recorded before it runs, outermost first, so a rollback removes them. */
    @Test
    public void theFoldersAWriteCreatesAreRecordedOutermostFirst()
    {
        IFolder existing = mock(IFolder.class);
        when(existing.exists()).thenReturn(true);
        IFolder report = mock(IFolder.class);
        when(report.getParent()).thenReturn(existing);
        when(report.getProjectRelativePath()).thenReturn(new Path("src/Reports/\u041a\u043e\u043f\u0438\u044f"));
        IFolder templates = mock(IFolder.class);
        when(templates.getParent()).thenReturn(report);
        when(templates.getProjectRelativePath()).thenReturn(
            new Path("src/Reports/\u041a\u043e\u043f\u0438\u044f/Templates"));
        IFile target = mock(IFile.class);
        when(target.getParent()).thenReturn(templates);
        when(target.getProjectRelativePath()).thenReturn(
            new Path("src/Reports/\u041a\u043e\u043f\u0438\u044f/Templates/Template.mxlx"));
        IFile source = mock(IFile.class);

        var copier = setCopier(MdClassFactory.eINSTANCE.createReport(), "\u041a\u043e\u043f\u0438\u044f",
            PrefixRename.NONE);
        copier.copyResource(source, target);

        assertEquals(List.of("src/Reports/\u041a\u043e\u043f\u0438\u044f",
            "src/Reports/\u041a\u043e\u043f\u0438\u044f/Templates"), copier.createdFolders());
        assertEquals(List.of("src/Reports/\u041a\u043e\u043f\u0438\u044f/Templates/Template.mxlx"),
            copier.writtenFiles());
    }

    private static final String LIST_FORM = "Document.%s.Form.ListForm.Form";

    /** A form group whose command source or commands are computed nodes, copied into {@code context}. */
    private static final class FormCopy
    {
        final com._1c.g5.v8.dt.form.model.Form source = form();
        final com._1c.g5.v8.dt.form.model.Form copy = form();
        final java.util.Map<org.eclipse.emf.ecore.EObject, String> paths = new java.util.IdentityHashMap<>();
        final CopyContext context = new CopyContext();
        final NativeMetadataClone copier = proxyCopier(
            mock(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class));

        FormCopy()
        {
            paths.put(source, String.format(LIST_FORM, "Order") + "#/");
            paths.put(copy, String.format(LIST_FORM, "Copy") + "#/");
            context.addCopy(source, copy);
            copier.addressOf = node -> org.eclipse.emf.common.util.URI.createURI(node.eIsProxy()
                ? ((org.eclipse.emf.ecore.InternalEObject)node).eProxyURI().toString() : "bm://P/" + paths.get(node));
        }

        private static com._1c.g5.v8.dt.form.model.Form form()
        {
            return com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createForm();
        }

        void copyReference(org.eclipse.emf.ecore.EObject from, org.eclipse.emf.ecore.EObject to,
            org.eclipse.emf.ecore.EReference reference)
        {
            context.addCopy(from, to);
            copier.copyReference(from, reference, to, reference, context, true, true);
        }

        static String address(Object node)
        {
            return ((org.eclipse.emf.ecore.InternalEObject)node).eProxyURI().toString();
        }
    }

    /** #1600: EDT computes the form's global command panel and never copies it; the clone names its own one. */
    @Test
    public void aGroupNamesTheGlobalCommandPanelOfItsOwnForm()
    {
        var forms = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE;
        var feature = com._1c.g5.v8.dt.form.model.FormPackage.Literals.BUTTON_GROUP_EXT_INFO__COMMAND_SOURCE;
        FormCopy pair = new FormCopy();
        var panel = forms.createFormCommandPanelGlobalCommandSource();
        pair.source.setCommandPanelGlobalCommandSource(panel);
        pair.paths.put(panel, String.format(LIST_FORM, "Order") + "#/commandPanelGlobalCommandSource");
        var from = forms.createButtonGroupExtInfo();
        var to = forms.createButtonGroupExtInfo();
        from.setCommandSource(panel);

        pair.copyReference(from, to, feature);

        assertEquals("bm://P/Document.Copy.Form.ListForm.Form#/commandPanelGlobalCommandSource",
            FormCopy.address(to.eGet(feature, false)));

        // The form itself is copied: EDT already points the copy at its own form.
        from.setCommandSource(pair.source);
        pair.copyReference(from, to, feature);
        assertSame(pair.copy, to.eGet(feature, false));
    }

    /** The standard commands of a form are computed too: one named by a button, several excluded ones in order. */
    @Test
    public void standardCommandsAreNamedInTheOwnForm()
    {
        var forms = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE;
        FormCopy pair = new FormCopy();
        for (String name : List.of("Close", "Help"))
        {
            var command = forms.createFormStandardCommand();
            command.setName(name);
            pair.source.getCommands().add(command);
            pair.paths.put(command, String.format(LIST_FORM, "Order") + "#/commands:" + name);
        }
        var from = forms.createButton();
        var to = forms.createButton();
        from.setCommandName(pair.source.getCommands().get(0));
        pair.source.getExcludedCommands().addAll(pair.source.getCommands());

        pair.copyReference(from, to, com._1c.g5.v8.dt.form.model.FormPackage.Literals.BUTTON__COMMAND_NAME);
        pair.copyReference(pair.source, pair.copy,
            com._1c.g5.v8.dt.form.model.FormPackage.Literals.FORM_STANDARD_COMMAND_SOURCE__EXCLUDED_COMMANDS);

        assertEquals("bm://P/Document.Copy.Form.ListForm.Form#/commands:Close", FormCopy.address(
            to.eGet(com._1c.g5.v8.dt.form.model.FormPackage.Literals.BUTTON__COMMAND_NAME, false)));
        var excluded = (org.eclipse.emf.ecore.util.InternalEList<?>)pair.copy.eGet(
            com._1c.g5.v8.dt.form.model.FormPackage.Literals.FORM_STANDARD_COMMAND_SOURCE__EXCLUDED_COMMANDS, false);
        assertEquals(List.of("bm://P/Document.Copy.Form.ListForm.Form#/commands:Close",
            "bm://P/Document.Copy.Form.ListForm.Form#/commands:Help"),
            excluded.basicList().stream().map(FormCopy::address).toList());
    }

    /** A command of a table follows the copied table, whose name a set clone may have changed. */
    @Test
    public void aTableCommandFollowsTheCopiedTable()
    {
        var forms = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE;
        var feature = com._1c.g5.v8.dt.form.model.FormPackage.Literals.BUTTON__COMMAND_NAME;
        FormCopy pair = new FormCopy();
        var table = forms.createTable();
        var tableCopy = forms.createTable();
        pair.source.getItems().add(table);
        pair.copy.getItems().add(tableCopy);
        var add = forms.createFormStandardCommand();
        table.getCommands().add(add);
        pair.paths.put(table, String.format(LIST_FORM, "Order") + "#/items:Old_Rows");
        pair.paths.put(tableCopy, String.format(LIST_FORM, "Copy") + "#/items:New_Rows");
        pair.paths.put(add, String.format(LIST_FORM, "Order") + "#/items:Old_Rows/commands:Add");
        pair.context.addCopy(table, tableCopy);
        var from = forms.createButton();
        var to = forms.createButton();
        from.setCommandName(add);

        pair.copyReference(from, to, feature);

        assertEquals("bm://P/Document.Copy.Form.ListForm.Form#/items:New_Rows/commands:Add",
            FormCopy.address(to.eGet(feature, false)));
    }

    /** A target outside the copied objects, or one that EDT does copy, keeps what EDT set. */
    @Test
    public void aReferenceToAnythingElseKeepsWhatEdtSet()
    {
        var forms = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE;
        var feature = com._1c.g5.v8.dt.form.model.FormPackage.Literals.BUTTON__COMMAND_NAME;
        FormCopy pair = new FormCopy();
        var elsewhere = forms.createForm();
        var foreign = forms.createFormStandardCommand();
        elsewhere.getCommands().add(foreign);
        pair.paths.put(foreign, "Document.Other.Form.F.Form#/commands:Close");
        var own = forms.createFormCommand();
        pair.source.getFormCommands().add(own);
        pair.paths.put(own, String.format(LIST_FORM, "Order") + "#/formCommands:Own");
        var from = forms.createButton();
        var to = forms.createButton();

        from.setCommandName(foreign);
        pair.copyReference(from, to, feature);
        assertSame(foreign, to.eGet(feature, false));

        // A stored node missing from the copies is a real defect: it stays visible to the verification.
        from.setCommandName(own);
        pair.copyReference(from, to, feature);
        assertSame(own, to.eGet(feature, false));
    }

    /** The same external-property FQN in another namespace (e.g. the base configuration) is not the source's own. */
    @Test
    public void aProxyWithTheSameAddressInAnotherNamespaceKeepsItsAddress()
    {
        var generator = mock(com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator.class);
        var sourceInfo = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var targetInfo = com._1c.g5.v8.dt.form.model.FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var feature = com._1c.g5.v8.dt.form.model.FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA;
        when(generator.generateExternalPropertyFqn(sourceInfo, feature)).thenReturn(SOURCE_SHEET);
        when(generator.generateExternalPropertyFqn(targetInfo, feature)).thenReturn("Report.Copy.Sheet");
        var copier = proxyCopier(generator);
        copier.namespaceOf = object -> "ExtA";
        var base = com._1c.g5.v8.bm.core.BmUriUtil.createTopBmObjectUri("Base", SOURCE_SHEET);

        var copied = copier.createProxy(null, sourceInfo, plainProxy(base), null, targetInfo, feature,
            new CopyContext());

        assertEquals(base, ((org.eclipse.emf.ecore.InternalEObject)copied).eProxyURI());
    }

    /** #1396: the .xsd files that appear beside a WSDL during its copy are recorded; ones there before are not. */
    @Test
    public void theSchemasThatAppearDuringAWsdlCopyAreRecordedButNotOnesThatExisted() throws Exception
    {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("clone-xsd");
        try
        {
            String folder = "src/WebServices/\u041a\u043e\u043f\u0438\u044f/Ext"; //$NON-NLS-1$
            IFolder target = schemaFolder(folder, dir);
            java.nio.file.Files.writeString(dir.resolve("shared.xsd"), "old");
            var copier = setCopier(MdClassFactory.eINSTANCE.createReport(), "\u041a\u043e\u043f\u0438\u044f",
                PrefixRename.NONE);
            var before = NativeMetadataClone.schemaNames(target);

            java.nio.file.Files.writeString(dir.resolve("types.xsd"), "new");
            java.nio.file.Files.writeString(dir.resolve("readme.txt"), "not a schema");
            copier.recordNewSchemas(target, before, true);
            copier.recordNewSchemas(target, before, true);

            assertEquals(List.of(folder + "/types.xsd"), copier.writtenFiles());
            assertTrue(copier.uncertainWrites().isEmpty());
        }
        finally
        {
            deleteTree(dir);
        }
    }

    /** #1396: a folder that cannot be listed after the copy is an uncertain write and stops a clone still running. */
    @Test
    public void aSchemaFolderThatCannotBeListedAfterTheCopyIsAnUncertainWrite() throws Exception
    {
        java.nio.file.Path dir = java.nio.file.Files.createTempDirectory("clone-xsd");
        try
        {
            String folder = "src/WebServices/Copy/Ext"; //$NON-NLS-1$
            IFolder target = schemaFolder(folder, dir);
            var before = NativeMetadataClone.schemaNames(target);
            when(target.getLocation()).thenReturn(null);
            var copier = setCopier(MdClassFactory.eINSTANCE.createReport(), "Copy", PrefixRename.NONE);

            assertThrows(IllegalStateException.class, () -> copier.recordNewSchemas(target, before, true));
            copier.recordNewSchemas(target, before, false);

            assertEquals(List.of(folder + "/*.xsd", folder + "/*.xsd"), copier.uncertainWrites());
            assertTrue(copier.writtenFiles().isEmpty());
        }
        finally
        {
            deleteTree(dir);
        }
    }

    private static IFolder schemaFolder(String folder, java.nio.file.Path dir)
    {
        IFolder target = mock(IFolder.class);
        when(target.getLocation()).thenReturn(new Path(dir.toString()));
        when(target.getProjectRelativePath()).thenReturn(new Path(folder));
        when(target.getFile(any(org.eclipse.core.runtime.IPath.class))).thenAnswer(call -> {
            IFile file = mock(IFile.class);
            when(file.getProjectRelativePath()).thenReturn(
                new Path(folder).append((org.eclipse.core.runtime.IPath)call.getArgument(0)));
            return file;
        });
        return target;
    }

    private static void deleteTree(java.nio.file.Path dir) throws java.io.IOException
    {
        try (var entries = java.nio.file.Files.walk(dir))
        {
            for (var entry : entries.sorted(java.util.Comparator.reverseOrder()).toList())
            {
                java.nio.file.Files.deleteIfExists(entry);
            }
        }
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void exchangePlanCopyPreservesTheInitializedThisNode()
    {
        Injector services = mock(Injector.class);
        when(services.getInstance(any(Class.class))).thenAnswer(call -> mock((Class)call.getArgument(0)));
        var source = MdClassFactory.eINSTANCE.createExchangePlan();
        UUID sourceNode = UUID.randomUUID();
        source.setThisNode(sourceNode);
        var target = MdClassFactory.eINSTANCE.createExchangePlan();
        UUID initializedNode = UUID.randomUUID();
        target.setThisNode(initializedNode);
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        var copier = new NativeMetadataClone(services, mock(IBmTransaction.class), mock(IBmModel.class),
            config, source, "Copy");
        var thisNode = MdClassPackage.Literals.EXCHANGE_PLAN__THIS_NODE;
        copier.copyAttribute(source, thisNode, target, thisNode, config,
            MdClassPackage.Literals.CONFIGURATION__EXCHANGE_PLANS, new CopyContext());
        assertEquals(initializedNode, target.getThisNode());
        assertEquals(sourceNode, source.getThisNode());
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    public void rootNameIsChosenBeforeAttachmentForEverySupportedType()
    {
        for (String type : MetadataClonePlan.SUPPORTED)
        {
            MdObject source = (MdObject)MdClassFactory.eINSTANCE.create(
                (org.eclipse.emf.ecore.EClass)MdClassPackage.eINSTANCE.getEClassifier(type));
            MdObject target = (MdObject)MdClassFactory.eINSTANCE.create(source.eClass());
            Injector services = mock(Injector.class);
            when(services.getInstance(any(Class.class))).thenAnswer(call -> mock((Class)call.getArgument(0)));
            NativeMetadataClone copier = new NativeMetadataClone(services, mock(IBmTransaction.class),
                mock(IBmModel.class), null, source, "Requested");
            assertEquals(type, "Requested", copier.generateMdCopyName(source, target,
                MdClassFactory.eINSTANCE.createConfiguration(), null, new CopyContext()));
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static NativeMetadataClone setCopier(MdObject source, String newName, PrefixRename rename)
    {
        Injector services = mock(Injector.class);
        when(services.getInstance(any(Class.class))).thenAnswer(call -> mock((Class)call.getArgument(0)));
        return new NativeMetadataClone(services, mock(IBmTransaction.class), mock(IBmModel.class), null, source,
            newName, rename);
    }

    /** #1057 part 2: EDT names every nested MdObject through generateMdCopyName, so a member follows the rename. */
    @Test
    public void aMemberNameFollowsThePrefixSwapBeforeAttachment()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("set_Root");
        var copier = setCopier(source, "tests_Root", new PrefixRename("set_", "tests_"));
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        assertEquals("The root keeps the requested name", "tests_Root", copier.generateMdCopyName(source,
            MdClassFactory.eINSTANCE.createCatalog(), config, null, new CopyContext()));
        for (String type : List.of("CatalogAttribute", "CatalogForm", "CatalogTabularSection", "CatalogCommand"))
        {
            MdObject member = (MdObject)MdClassFactory.eINSTANCE.create(
                (org.eclipse.emf.ecore.EClass)MdClassPackage.eINSTANCE.getEClassifier(type));
            member.setName("set_Part");
            MdObject target = (MdObject)MdClassFactory.eINSTANCE.create(member.eClass());
            CopyContext context = new CopyContext();
            assertEquals(type, "tests_Part", copier.generateMdCopyName(member, target, source, null, context));
        }
    }

    @Test
    public void stringAttributesFollowThePrefixSwapButNamesAndMapEntriesDoNot()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        var copier = setCopier(source, "Copy", new PrefixRename("set_", "tests_"));
        EAttribute comment = MdClassPackage.Literals.MD_OBJECT__COMMENT;
        assertTrue(NativeMetadataClone.renamesStrings(comment));
        assertFalse("The name has its own hook", NativeMetadataClone.renamesStrings(MdClassPackage.Literals.MD_OBJECT__NAME));
        assertFalse("A synonym or title is a map entry",
            NativeMetadataClone.renamesStrings(EcorePackage.Literals.ESTRING_TO_STRING_MAP_ENTRY__VALUE));
        assertFalse("Not a string", NativeMetadataClone.renamesStrings(MdClassPackage.Literals.MD_OBJECT__UUID));

        EStructuralFeature.Setting setting = mock(EStructuralFeature.Setting.class);
        copier.copyAttributeValue(source, comment, "call set_Method() and set_Other", setting);
        verify(setting).set("call tests_Method() and tests_Other");

        EStructuralFeature.Setting entry = mock(EStructuralFeature.Setting.class);
        copier.copyAttributeValue(source, EcorePackage.Literals.ESTRING_TO_STRING_MAP_ENTRY__VALUE, "set_Label", entry);
        verify(entry).set("set_Label");

        EStructuralFeature.Setting list = mock(EStructuralFeature.Setting.class);
        copier.copyAttributeValue(source, comment, List.of("set_A", "b"), list);
        verify(list).set(List.of("tests_A", "b"));
    }

    @Test
    public void withoutARenameEveryValueIsCopiedAsIs()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        var copier = setCopier(source, "Copy", PrefixRename.NONE);
        EStructuralFeature.Setting setting = mock(EStructuralFeature.Setting.class);
        copier.copyAttributeValue(source, MdClassPackage.Literals.MD_OBJECT__COMMENT, "set_Method", setting);
        verify(setting).set("set_Method");
        assertTrue(copier.rewrittenHashes().isEmpty());
        assertTrue(copier.writtenFiles().isEmpty());
    }

    @Test
    public void aBslFileIsRewrittenWithItsBomAndItsHashIsRecorded() throws Exception
    {
        byte[] bom = {(byte)0xEF, (byte)0xBB, (byte)0xBF};
        byte[] body = "// set_Note\r\nset_Module.Run();\r\n".getBytes(StandardCharsets.UTF_8);
        byte[] original = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, original, 0, bom.length);
        System.arraycopy(body, 0, original, bom.length, body.length);
        IFile source = mock(IFile.class);
        when(source.exists()).thenReturn(true);
        when(source.getProjectRelativePath()).thenReturn(new Path("Module.bsl"));
        when(source.getContents(true)).thenAnswer(call -> new ByteArrayInputStream(original));
        IFile target = mock(IFile.class);
        when(target.exists()).thenReturn(false);
        when(target.getFileExtension()).thenReturn("bsl");
        when(target.getProjectRelativePath()).thenReturn(new Path("src/CommonModules/tests_Module/Module.bsl"));
        IFolder parent = mock(IFolder.class);
        when(parent.exists()).thenReturn(true);
        when(target.getParent()).thenReturn(parent);

        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_Module",
            new PrefixRename("set_", "tests_"));
        copier.copyResource(source, target);

        ArgumentCaptor<InputStream> written = ArgumentCaptor.forClass(InputStream.class);
        verify(target).create(written.capture(), eq(true), any());
        byte[] result = written.getValue().readAllBytes();
        assertArrayEquals(bom, java.util.Arrays.copyOf(result, 3));
        assertEquals("// tests_Note\r\ntests_Module.Run();\r\n",
            new String(result, 3, result.length - 3, StandardCharsets.UTF_8));
        String path = "src/CommonModules/tests_Module/Module.bsl";
        assertEquals(java.util.Map.of(path, MetadataClonePlan.bytesHash(result)), copier.rewrittenHashes());
        assertEquals(List.of(path), copier.writtenFiles());
    }

    @Test
    public void aBslFileThatIsNotUtf8StopsTheCloneInsteadOfBeingLogged() throws Exception
    {
        IFile source = mock(IFile.class);
        when(source.exists()).thenReturn(true);
        when(source.getProjectRelativePath()).thenReturn(new Path("Module.bsl"));
        when(source.getContents(true)).thenAnswer(call -> new ByteArrayInputStream(new byte[] {'a', (byte)0xFF}));
        IFile target = mock(IFile.class);
        when(target.exists()).thenReturn(false);
        when(target.getFileExtension()).thenReturn("bsl");
        when(target.getProjectRelativePath()).thenReturn(new Path("src/CommonModules/tests_M/Module.bsl"));
        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M",
            new PrefixRename("set_", "tests_"));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> copier.copyResource(source, target));
        assertTrue(failure.getMessage(), failure.getMessage().contains("Module.bsl"));
        verify(target, never()).create(any(InputStream.class), anyBoolean(), any());
        assertTrue(copier.rewrittenHashes().isEmpty());
    }

    @Test
    public void anExistingTargetStillRefusesTheCloneWithARename()
    {
        IFile target = mock(IFile.class);
        when(target.exists()).thenReturn(true);
        when(target.getProjectRelativePath()).thenReturn(new Path("src/CommonModules/tests_M/Module.bsl"));
        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M",
            new PrefixRename("set_", "tests_"));
        assertThrows(IllegalStateException.class, () -> copier.copyResource(mock(IFile.class), target));
        assertTrue(copier.writtenFiles().isEmpty());
    }

    /** A file on disk the workspace has not registered is refused too, so a rollback can never remove it. */
    @Test
    public void aTargetOnlyOnDiskIsRefusedAndNeverRecorded() throws Exception
    {
        java.nio.file.Path stray = java.nio.file.Files.createTempFile("clone-stray", ".mxlx");
        try
        {
            IFile target = mock(IFile.class);
            when(target.exists()).thenReturn(false);
            when(target.getLocation()).thenReturn(new Path(stray.toString()));
            when(target.getProjectRelativePath()).thenReturn(new Path("src/Catalogs/C/Templates/T/Template.mxlx"));
            var copier = setCopier(MdClassFactory.eINSTANCE.createReport(), "Copy", PrefixRename.NONE);

            assertThrows(IllegalStateException.class, () -> copier.copyResource(mock(IFile.class), target));
            assertTrue(copier.writtenFiles().isEmpty());
            assertTrue(copier.createdFolders().isEmpty());
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(stray);
        }
    }

    /** A folder on disk the workspace has not seen is not recorded as created, so a rollback never removes it. */
    @Test
    public void aFolderOnlyOnDiskIsNotRecordedAsCreated() throws Exception
    {
        java.nio.file.Path onDisk = java.nio.file.Files.createTempDirectory("clone-folder");
        try
        {
            IFolder unseen = mock(IFolder.class);
            when(unseen.exists()).thenReturn(false);
            when(unseen.getLocation()).thenReturn(new Path(onDisk.toString()));
            when(unseen.getProjectRelativePath()).thenReturn(new Path("src/Reports/Copy"));
            IFolder templates = mock(IFolder.class);
            when(templates.getParent()).thenReturn(unseen);
            when(templates.getProjectRelativePath()).thenReturn(new Path("src/Reports/Copy/Templates"));
            IFile target = mock(IFile.class);
            when(target.getParent()).thenReturn(templates);
            when(target.getProjectRelativePath()).thenReturn(new Path("src/Reports/Copy/Templates/Template.mxlx"));

            var copier = setCopier(MdClassFactory.eINSTANCE.createReport(), "Copy", PrefixRename.NONE);
            copier.copyResource(mock(IFile.class), target);

            assertEquals(List.of("src/Reports/Copy/Templates"), copier.createdFolders());
        }
        finally
        {
            java.nio.file.Files.deleteIfExists(onDisk);
        }
    }

    /** Review 1 point 2: one CopyContext serves every owner of a copy, and its registry is scoped by EClass. */
    @Test
    public void everyMemberGetsItsPlannedNameSoTheSharedRegistryNeverAddsASuffix()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Old_Root");
        var copier = setCopier(source, "New_Root", new PrefixRename("Old_", "New_"));
        CopyContext shared = new CopyContext();
        var firstSection = MdClassFactory.eINSTANCE.createCatalogTabularSection();
        var secondSection = MdClassFactory.eINSTANCE.createCatalogTabularSection();
        String[][] pairs = {{"Old_Amount", "New_Amount"}, {"New_Amount", "New_Amount"}, {"Plain", "Plain"},
            {"Old_Amount", "New_Amount"}};
        for (String[] pair : pairs)
        {
            var member = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
            member.setName(pair[0]);
            var target = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
            var owner = pair == pairs[1] ? secondSection : firstSection;
            assertEquals(pair[0], pair[1], copier.generateMdCopyName(member, target, owner, null, shared));
        }
    }

    @Test
    public void synonymsOfTheSourceReplaceWhatTheNativeCopyDerivedFromTheNewName()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Old_Items");
        source.getSynonym().put("ru", "Old Items");
        source.getSynonym().put("en", "Old_Items");
        var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Old_Value");
        attribute.getSynonym().put("ru", "Old Value");
        source.getAttributes().add(attribute);
        var copy = MdClassFactory.eINSTANCE.createCatalog();
        copy.setName("New_Items");
        copy.getSynonym().put("ru", "New Items");
        copy.getSynonym().put("de", "extra");
        var copiedAttribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        copiedAttribute.setName("New_Value");
        copiedAttribute.getSynonym().put("ru", "New Value");
        copy.getAttributes().add(copiedAttribute);

        assertEquals(2, NativeMetadataClone.restoreSynonyms(source, copy));
        assertEquals(new java.util.LinkedHashMap<>(source.getSynonym().map()),
            new java.util.LinkedHashMap<>(copy.getSynonym().map()));
        assertEquals(new java.util.LinkedHashMap<>(attribute.getSynonym().map()),
            new java.util.LinkedHashMap<>(copiedAttribute.getSynonym().map()));
        assertEquals("A second run has nothing to restore", 0, NativeMetadataClone.restoreSynonyms(source, copy));
    }

    private static IFile bslSource(byte[] bytes, String path) throws Exception
    {
        IFile source = mock(IFile.class);
        when(source.exists()).thenReturn(true);
        when(source.getProjectRelativePath()).thenReturn(new Path(path));
        when(source.getContents(true)).thenAnswer(call -> new ByteArrayInputStream(bytes));
        return source;
    }

    private static IFile bslTarget()
    {
        IFile target = mock(IFile.class);
        when(target.exists()).thenReturn(false);
        when(target.getFileExtension()).thenReturn("bsl");
        when(target.getProjectRelativePath()).thenReturn(new Path("src/CommonModules/tests_M/Module.bsl"));
        IFolder parent = mock(IFolder.class);
        when(parent.exists()).thenReturn(true);
        when(target.getParent()).thenReturn(parent);
        return target;
    }

    @Test
    public void aPictureMarkedAsBinaryIsNeverReadOrRewrittenEvenWithABslExtension() throws Exception
    {
        IFile source = bslSource(new byte[] {(byte)0xff}, "src/Picture.bsl");
        when(source.getContents(true)).thenThrow(new AssertionError("Binary picture read for BSL rewrite"));
        IFile target = bslTarget();
        var resource = new MetadataClonePlan.Resource("raw hash", MetadataCloneContent.BINARY);
        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M",
            new PrefixRename("set_", "tests_")).withFilePlans(java.util.Map.of("src/Picture.bsl",
                new NativeMetadataClone.FilePlan(resource, resource.hash())));
        copier.copyResource(source, target);
        verify(source, never()).getContents(true);
        verify(source).copy(target.getFullPath(), true, null);
        verify(target, never()).create(any(InputStream.class), anyBoolean(), any());
        assertTrue(copier.rewrittenHashes().isEmpty());
    }

    /** Review 1 point 7: the copier writes what the preview approved and records the approved hash. */
    @Test
    public void aModuleThatChangedAfterThePreviewIsNotWritten() throws Exception
    {
        PrefixRename rename = new PrefixRename("set_", "tests_");
        byte[] previewed = "set_A();".getBytes(StandardCharsets.UTF_8);
        byte[] changed = "set_B();".getBytes(StandardCharsets.UTF_8);
        String key = "src/CommonModules/set_M/Module.bsl";
        var plan = java.util.Map.of(key, new NativeMetadataClone.FilePlan(
            new MetadataClonePlan.Resource(MetadataClonePlan.bytesHash(previewed), MetadataCloneContent.TEXT),
            MetadataClonePlan.bytesHash(rename.rewriteUtf8(previewed))));
        IFile target = bslTarget();
        var copier = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M", rename).withFilePlans(plan);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> copier.copyResource(bslSource(changed, key), target));
        assertTrue(failure.getMessage(), failure.getMessage().contains("changed after the preview"));
        verify(target, never()).create(any(InputStream.class), anyBoolean(), any());
        assertTrue(copier.rewrittenHashes().isEmpty());

        var unplanned = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M", rename)
            .withFilePlans(java.util.Map.of());
        assertThrows(IllegalStateException.class, () -> unplanned.copyResource(bslSource(previewed, key), target));
        verify(target, never()).create(any(InputStream.class), anyBoolean(), any());

        var approved = setCopier(MdClassFactory.eINSTANCE.createCommonModule(), "tests_M", rename).withFilePlans(plan);
        approved.copyResource(bslSource(previewed, key), target);
        verify(target).create(any(InputStream.class), eq(true), any());
        assertEquals(plan.get(key).outputHash(),
            approved.rewrittenHashes().get("src/CommonModules/tests_M/Module.bsl"));
    }
}
