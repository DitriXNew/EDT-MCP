/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.impl;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.resources.IResource;
import org.eclipse.core.resources.IResourceRuleFactory;
import org.eclipse.core.resources.IWorkspace;
import org.eclipse.core.runtime.CoreException;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.core.runtime.IStatus;
import org.eclipse.core.runtime.NullProgressMonitor;
import org.eclipse.core.runtime.Path;
import org.eclipse.core.runtime.Status;
import org.eclipse.core.runtime.jobs.ISchedulingRule;
import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.metadata.write.AttributeDelete;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteFiles;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormAttributeRegistration;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormDeleteResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormFolderJob;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormFolderRemoval;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberDelete;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormPresenceCheck;
import com._1c.g5.v8.bm.core.IBmEngine;
import com._1c.g5.v8.bm.core.IBmNamespace;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmGlobalEditingContext;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.bm.integration.IBmTask;
import com._1c.g5.v8.dt.dcs.model.settings.DataCompositionSettings;
import com._1c.g5.v8.dt.dcs.model.settings.DcsFactory;
import com._1c.g5.v8.dt.form.model.AbstractDataPath;
import com._1c.g5.v8.dt.form.model.AbstractFormAttribute;
import com._1c.g5.v8.dt.form.model.DataItem;
import com._1c.g5.v8.dt.form.model.DataPath;
import com._1c.g5.v8.dt.form.model.Decoration;
import com._1c.g5.v8.dt.form.model.DynamicListExtInfo;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormAttribute;
import com._1c.g5.v8.dt.form.model.FormAttributeAdditionalColumns;
import com._1c.g5.v8.dt.form.model.FormAttributeColumn;
import com._1c.g5.v8.dt.form.model.FormChoiceParameterLink;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormField;
import com._1c.g5.v8.dt.form.model.FormGroup;
import com._1c.g5.v8.dt.form.model.FormItem;
import com._1c.g5.v8.dt.form.model.FormItemContainer;
import com._1c.g5.v8.dt.form.model.InputFieldExtInfo;
import com._1c.g5.v8.dt.form.model.PropertyInfo;
import com._1c.g5.v8.dt.form.model.Table;
import com._1c.g5.v8.dt.form.service.attribute.FormAttributeManagementService;
import com._1c.g5.v8.dt.form.service.datasourceinfo.IDataSourceInfoAssociationService;
import com._1c.g5.v8.dt.form.service.extension.IFormExtensionService;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com.ditrix.edt.mcp.server.EdtServices;
import com.ditrix.edt.mcp.server.utils.WriteScope;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.BuildUtils.DiskExportState;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.FormEditContextTestAccess;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormStructureReader;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.RefusalsTestAccess;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * Deleting a FORM ATTRIBUTE goes through EDT's form-attribute service (the designer's delete), which
 * also removes the items bound to it. The prediction runs EDT's OWN item collector (the private
 * {@code DeleteDataItemByPathDathPrefixCommand}, reached the way production reaches it) over a real
 * form model, with the path resolution stubbed. These tests pin what the preview predicts (items,
 * additional columns, detached extInfo objects), what the confirmed delete reports from OBSERVATION,
 * that a delete whose scope changed since the consent is refused, that a failed delete commits nothing
 * through the write boundary, the refusal when the service is unavailable, and that a non-attribute
 * member never consults the service.
 */
public class DeleteMetadataFormAttributeTest
{
    private static final String FQN = "Catalog.Catalog.Form.ItemForm.Attribute.Object"; //$NON-NLS-1$

    private static final FormFactory F = FormFactory.eINSTANCE;

    // ---- fixture: the shape of TestConfiguration's Catalog.Catalog.Form.ItemForm ------------------

    private static Form itemForm(String main)
    {
        Form form = F.createForm();
        form.getAttributes().add(attribute(main, true));
        form.getAttributes().add(attribute("Other", false)); //$NON-NLS-1$
        Decoration decoration = F.createDecoration();
        decoration.setName("Decoration1"); //$NON-NLS-1$
        form.getItems().add(decoration);
        form.getItems().add(field("Code", main, "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        form.getItems().add(field("Description", main, "Description")); //$NON-NLS-1$ //$NON-NLS-2$
        form.getItems().add(field("Attribute", main, "Attribute")); //$NON-NLS-1$ //$NON-NLS-2$
        form.getItems().add(field("OtherField", "Other")); //$NON-NLS-1$ //$NON-NLS-2$
        // A sibling whose FIRST segment merely starts with the attribute's name: segment-wise, not textual.
        form.getItems().add(field("Lookalike", main + "X")); //$NON-NLS-1$ //$NON-NLS-2$
        form.setExtInfo(F.createCatalogFormExtInfo());
        return form;
    }

    /** A collection attribute 'Rows' shown by a table that also holds an unbound decoration and a foreign field. */
    private static Form tableForm()
    {
        Form form = F.createForm();
        FormAttribute rows = attribute("Rows", false); //$NON-NLS-1$
        FormAttributeColumn price = F.createFormAttributeColumn();
        price.setName("Price"); //$NON-NLS-1$
        rows.getColumns().add(price);
        form.getAttributes().add(rows);
        form.getAttributes().add(attribute("Other", false)); //$NON-NLS-1$
        Table table = F.createTable();
        table.setName("RowsTable"); //$NON-NLS-1$
        table.setDataPath(path("Rows")); //$NON-NLS-1$
        table.getItems().add(field("RowsPrice", "Rows", "Price")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        Decoration hint = F.createDecoration();
        hint.setName("RowsHint"); //$NON-NLS-1$
        table.getItems().add(hint);
        table.getItems().add(field("OtherInTable", "Other")); //$NON-NLS-1$ //$NON-NLS-2$
        form.getItems().add(table);
        form.getItems().add(field("OtherField", "Other")); //$NON-NLS-1$ //$NON-NLS-2$
        return form;
    }

    private static FormAttribute attribute(String name, boolean main)
    {
        FormAttribute attribute = F.createFormAttribute();
        attribute.setName(name);
        attribute.setMain(main);
        return attribute;
    }

    private static FormField field(String name, String... path)
    {
        FormField field = F.createFormField();
        field.setName(name);
        field.setDataPath(path(path));
        return field;
    }

    private static DataPath path(String... segments)
    {
        DataPath path = F.createDataPath();
        for (String segment : segments)
        {
            path.getSegments().add(segment);
        }
        return path;
    }

    private static FormAttribute named(Form form, String name)
    {
        for (FormAttribute attribute : form.getAttributes())
        {
            if (name.equals(attribute.getName()))
            {
                return attribute;
            }
        }
        throw new AssertionError("no attribute " + name); //$NON-NLS-1$
    }

    private static FormItem item(FormItemContainer container, String name)
    {
        for (FormItem item : container.getItems())
        {
            if (name.equals(item.getName()))
            {
                return item;
            }
        }
        return null;
    }

    private static List<Object> names(List<Map<String, Object>> entries)
    {
        List<Object> names = new ArrayList<>();
        for (Map<String, Object> entry : entries)
        {
            names.add(entry.get("name")); //$NON-NLS-1$
        }
        return names;
    }

    private static List<Object> namesFlagged(List<Map<String, Object>> entries, String flag)
    {
        List<Object> names = new ArrayList<>();
        for (Map<String, Object> entry : entries)
        {
            if (Boolean.TRUE.equals(entry.get(flag)))
            {
                names.add(entry.get("name")); //$NON-NLS-1$
            }
        }
        return names;
    }

    // ---- EDT's prediction, with the path resolution stubbed -------------------------------------

    /** The path an attribute or column resolves to: {@code [Name]} or {@code [Owner, Name]}. */
    private static AbstractDataPath attributePath(AbstractFormAttribute attribute)
    {
        EObject owner = attribute.eContainer();
        return owner instanceof FormAttribute
            ? path(((FormAttribute)owner).getName(), attribute.getName()) : path(attribute.getName());
    }

    private static PropertyInfo info(AbstractDataPath dataPath)
    {
        PropertyInfo info = mock(PropertyInfo.class);
        when(info.getDataPath(any())).thenReturn(dataPath);
        return info;
    }

    /** EDT's own deletion over stubbed services; paths in {@code unresolved} do not resolve. */
    private static FormAttributeDeletion edt(Set<String> unresolved, IFormExtensionService extensions)
    {
        IDataSourceInfoAssociationService associations = mock(IDataSourceInfoAssociationService.class);
        when(associations.findPropertyInfo(any(Form.class), any(AbstractFormAttribute.class)))
            .thenAnswer(inv -> info(attributePath(inv.getArgument(1))));
        when(associations.findPropertyInfo(any(Form.class), any(AbstractDataPath.class))).thenAnswer(inv ->
        {
            AbstractDataPath path = inv.getArgument(1);
            return unresolved.contains(String.join(".", path.getSegments())) ? null : info(path); //$NON-NLS-1$
        });
        try
        {
            return new FormAttributeDeletion(mock(FormAttributeManagementService.class), associations,
                extensions, EdtServices.deleteItemCollectorConstructor());
        }
        catch (ReflectiveOperationException e)
        {
            throw new AssertionError("EDT's item collector must be reachable", e); //$NON-NLS-1$
        }
    }

    private static FormAttributeDeletion edt()
    {
        return edt(Set.of(), mock(IFormExtensionService.class));
    }

    /** A deleter whose prediction is EDT's and whose delete is the given emulation. */
    private static DeleteMetadataTool.FormAttributeDeleter deleter(FormAttributeDeletion edt,
        BiConsumer<IBmTransaction, EObject> delete)
    {
        return new DeleteMetadataTool.FormAttributeDeleter()
        {
            @Override
            public FormAttributeDeletion.Plan plan(EObject formModel, EObject attribute)
            {
                return edt.plan(formModel, attribute);
            }

            @Override
            public void delete(IBmTransaction tx, EObject attribute)
            {
                delete.accept(tx, attribute);
            }
        };
    }

    private static FormMemberPreview.FormDeletePreview preview(Form form, EObject attribute,
        FormAttributeDeletion edt)
    {
        return preview(form, attribute, deleter(edt, (tx, a) -> { }));
    }

    private static FormMemberPreview.FormDeletePreview preview(Form form, EObject attribute,
        DeleteMetadataTool.FormAttributeDeleter deleter)
    {
        FormMemberPreview.FormDeletePreview data = new FormMemberPreview.FormDeletePreview();
        data.found = true;
        data.type = attribute.eClass().getName();
        AttributeDelete.readAttributeDeletePreview(form, attribute, deleter, data);
        return data;
    }

    private static FormMemberPreview.FormDeletePreview preview(Form form, EObject attribute)
    {
        return preview(form, attribute, edt());
    }

    private static String previewToken(String fqn, FormMemberPreview.FormDeletePreview data)
    {
        JsonObject result = JsonParser.parseString(FormDeleteResult.formDeletePreviewResult(fqn,
            FormMemberAddress.parse(fqn), false, data)).getAsJsonObject();
        return result.get("contentHash").getAsString(); //$NON-NLS-1$
    }

    private static String confirmWithHash(Form form, String fqn, String expectedHash,
        AtomicInteger consents, AtomicInteger writes)
    {
        FormAttribute target = named(form, FormMemberAddress.parse(fqn).name);
        FormAttributeDeletion prediction = edt();
        DeleteMetadataTool.FormAttributeDeleter platform = deleter(prediction, (tx, a) ->
        {
            writes.incrementAndGet();
            for (EObject bound : prediction.plan(form, a).bound)
            {
                EcoreUtil.remove(bound);
            }
            EcoreUtil.remove(a);
        });
        FormMemberPreview.FormDeletePreview current = preview(form, target, platform);
        DeleteMetadataTool tool = new DeleteMetadataTool((name, consent) ->
        {
            consents.incrementAndGet();
            return DestructiveConsentGate.ConsentDecision.ALLOW;
        });
        return new FormMemberDelete(tool).gateFormMemberDelete(fqn, FormMemberAddress.parse(fqn), false, current, expectedHash, () ->
        {
            AttributeDelete.deleteAttributeInTx(form, target, null, platform, fqn, current.scope);
            return "deleted"; //$NON-NLS-1$
        });
    }

    @Test
    public void testMatchingPreviewHashDeletesTheAttributeAndBoundItems()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        String hash = previewToken(FQN, preview(form, named(form, "Object"))); //$NON-NLS-1$
        AtomicInteger consents = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        assertEquals("deleted", confirmWithHash(form, FQN, " \"" + hash.toUpperCase(java.util.Locale.ROOT) //$NON-NLS-1$ //$NON-NLS-2$
            + "\" ", consents, writes)); //$NON-NLS-1$
        assertEquals(1, consents.get());
        assertEquals(1, writes.get());
        assertTrue(form.getAttributes().stream().noneMatch(a -> "Object".equals(a.getName()))); //$NON-NLS-1$
        assertNull(item(form, "Code")); //$NON-NLS-1$
        assertNotNull(item(form, "OtherField")); //$NON-NLS-1$
    }

    @Test
    public void testOldPreviewHashRefusesBeforeConsentAndWritesWhenTableGrows()
    {
        Form form = tableForm();
        String fqn = "Catalog.Catalog.Form.ItemForm.Attribute.Rows"; //$NON-NLS-1$
        String hash = previewToken(fqn, preview(form, named(form, "Rows"))); //$NON-NLS-1$
        ((Table)item(form, "RowsTable")).getItems().add(field("Late", "Rows", "Price")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        Form before = EcoreUtil.copy(form);
        AtomicInteger consents = new AtomicInteger();
        AtomicInteger writes = new AtomicInteger();
        String answer = confirmWithHash(form, fqn, hash, consents, writes);
        assertFalse("a stale hash must refuse before the write callback", "deleted".equals(answer)); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject result = JsonParser.parseString(answer).getAsJsonObject();
        assertFalse(result.get("success").getAsBoolean()); //$NON-NLS-1$
        String error = result.get("error").getAsString(); //$NON-NLS-1$
        for (String part : List.of(fqn, "The form changed since the preview", "Nothing was changed", //$NON-NLS-1$ //$NON-NLS-2$
            "confirm=false", "contentHash", "expectedHash")) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        {
            assertTrue(error, error.contains(part));
        }
        assertEquals("no consent, even if ALLOW would reuse session consent", 0, consents.get()); //$NON-NLS-1$
        assertEquals("no write or export can start", 0, writes.get()); //$NON-NLS-1$
        assertTrue("the entire model is unchanged", EcoreUtil.equals(before, form)); //$NON-NLS-1$
    }

    @Test
    public void testHashCoversMembersBeyondThePreviewListLimit()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        for (int i = 0; i < 60; i++)
        {
            form.getItems().add(field("Bound" + i, "Object")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        var before = preview(form, named(form, "Object")); //$NON-NLS-1$
        String hash = previewToken(FQN, before);
        assertEquals(ContentHash.of(before.scopeSignature(FQN)), hash);
        form.getItems().add(field("BeyondLimit", "Object")); //$NON-NLS-1$ //$NON-NLS-2$
        var after = preview(form, named(form, "Object")); //$NON-NLS-1$
        assertEquals(before.boundItems, after.boundItems);
        assertFalse(hash.equals(previewToken(FQN, after)));
        AtomicInteger writes = new AtomicInteger();
        confirmWithHash(form, FQN, hash, new AtomicInteger(), writes);
        assertEquals(0, writes.get());
    }

    @Test
    public void testUnrelatedFormEditDoesNotInvalidateTheScopeHash()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        String hash = previewToken(FQN, preview(form, named(form, "Object"))); //$NON-NLS-1$
        form.getItems().add(field("Unrelated", "Other")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("deleted", confirmWithHash(form, FQN, hash, new AtomicInteger(), new AtomicInteger())); //$NON-NLS-1$
        assertNotNull(item(form, "Unrelated")); //$NON-NLS-1$
    }

    @Test
    public void testOmittedHashUsesTheCurrentScope()
    {
        for (String hash : new String[] {null, "", " "}) //$NON-NLS-1$ //$NON-NLS-2$
        {
            Form form = itemForm("Object"); //$NON-NLS-1$
            assertEquals("deleted", confirmWithHash(form, FQN, hash, new AtomicInteger(), new AtomicInteger())); //$NON-NLS-1$
            assertTrue(form.getAttributes().stream().noneMatch(a -> "Object".equals(a.getName()))); //$NON-NLS-1$
        }
    }

    @Test
    public void testHashIsBoundToTheTargetFormAddress()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        var data = preview(form, named(form, "Object")); //$NON-NLS-1$
        String hash = previewToken("Catalog.Other.Form.ItemForm.Attribute.Object", data); //$NON-NLS-1$
        AtomicInteger writes = new AtomicInteger();
        confirmWithHash(form, FQN, hash, new AtomicInteger(), writes);
        assertEquals(0, writes.get());
        assertNotNull(named(form, "Object")); //$NON-NLS-1$
    }

    // ---- the preview ---------------------------------------------------------------------------

    @Test
    public void testPreviewListsTheItemsEdtRemovesWithTheMainAttribute()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        FormMemberPreview.FormDeletePreview data = preview(form, named(form, "Object")); //$NON-NLS-1$

        assertTrue(data.attribute);
        assertTrue("the fixture attribute is the form's main one", data.main); //$NON-NLS-1$
        assertEquals("CatalogFormExtInfo", data.rootExtInfo); //$NON-NLS-1$
        assertEquals("exactly the three Object.* fields, not OtherField, Lookalike or the decoration", //$NON-NLS-1$
            List.of("Code", "Description", "Attribute"), names(data.boundItems)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(3, data.boundItemCount);
        assertEquals(0, data.containedCount);
        assertEquals("Object.Code", data.boundItems.get(0).get("dataPath")); //$NON-NLS-1$ //$NON-NLS-2$
        String sentence = data.boundItemsSentence();
        assertTrue(sentence, sentence.contains("3 item(s) bound to it (Code, Description, Attribute).")); //$NON-NLS-1$
        assertTrue(sentence, sentence.contains("EDT may also clear the data path of items whose path stops resolving")); //$NON-NLS-1$
        assertEquals(3, data.removedAlongCount());
        String note = data.mainAttributeNote(false);
        assertTrue(note, note.contains("MAIN attribute")); //$NON-NLS-1$
        assertTrue(note, note.contains("CatalogFormExtInfo")); //$NON-NLS-1$
        assertTrue(note, note.contains("orphan-form-ext-info")); //$NON-NLS-1$
    }

    @Test
    public void testPreviewResolvesARussianAttributeByItsOwnName()
    {
        // The data path's head is the attribute's programmatic Name, which is never translated: a
        // Russian-named main attribute binds its fields as '<Name>.<Field>' exactly as an English one.
        Form form = itemForm("Объект"); //$NON-NLS-1$
        FormMemberPreview.FormDeletePreview data = preview(form, named(form, "Объект")); //$NON-NLS-1$
        assertEquals(List.of("Code", "Description", "Attribute"), names(data.boundItems)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testPreviewOfANonMainAttributeCarriesNoMainNote()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        FormMemberPreview.FormDeletePreview data = preview(form, named(form, "Other")); //$NON-NLS-1$
        assertFalse(data.main);
        assertEquals(List.of("OtherField"), names(data.boundItems)); //$NON-NLS-1$
        assertEquals("", data.mainAttributeNote(false)); //$NON-NLS-1$
    }

    @Test
    public void testPreviewOfAColumnListsOnlyItsOwnBindings()
    {
        Form form = tableForm();
        FormAttributeColumn price = named(form, "Rows").getColumns().get(0); //$NON-NLS-1$
        FormMemberPreview.FormDeletePreview data = preview(form, price);
        assertEquals("a column takes the field bound to IT, not the table or its siblings", //$NON-NLS-1$
            List.of("RowsPrice"), names(data.boundItems)); //$NON-NLS-1$
    }

    @Test
    public void testPreviewDisclosesEverythingInsideARemovedTable()
    {
        // EDT removes a bound table WITH its whole containment subtree: an unbound decoration and a
        // field bound to another attribute go too, and the consent must say so (review P1).
        Form form = tableForm();
        FormMemberPreview.FormDeletePreview data = preview(form, named(form, "Rows")); //$NON-NLS-1$
        assertEquals(List.of("RowsTable", "RowsPrice", "RowsHint", "OtherInTable"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            names(data.boundItems));
        assertEquals("the table and its bound column field are EDT's own picks", 2, data.boundItemCount); //$NON-NLS-1$
        assertEquals(List.of("RowsHint", "OtherInTable"), namesFlagged(data.boundItems, "contained")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(2, data.containedCount);
        assertEquals("Other", data.boundItems.get(3).get("dataPath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(data.boundItemsSentence(),
            data.boundItemsSentence().contains("the 2 member(s) inside them (RowsHint, OtherInTable)")); //$NON-NLS-1$
        assertFalse("a field outside the table stays", names(data.boundItems).contains("OtherField")); //$NON-NLS-1$ //$NON-NLS-2$

        List<ConsentPreview> asked = new ArrayList<>();
        new FormMemberDelete(new DeleteMetadataTool((name, preview) ->
        {
            asked.add(preview);
            return DestructiveConsentGate.ConsentDecision.REJECT;
        })).gateFormMemberDelete("Catalog.Catalog.Form.ItemForm.Attribute.Rows", //$NON-NLS-1$
            FormMemberAddress.parse("Catalog.Catalog.Form.ItemForm.Attribute.Rows"), false, data, null, () -> "{}"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the attribute + its own members + 2 picked + 2 contained", //$NON-NLS-1$
            1 + data.descendants.size() + 4, asked.get(0).getTotalCount());
        assertTrue(asked.get(0).getSubtitle(), asked.get(0).getSubtitle().contains("2 member(s) inside them")); //$NON-NLS-1$
    }

    @Test
    public void testAnUnresolvedPathIsNeitherRemovedNorPredictedAsCleared()
    {
        // EDT's collector resolves each path first, so one that does not resolve is not removed. Whether
        // EDT's cleaner then unbinds it is its own decision (element paths included) - the preview does
        // not guess it, it says the confirmed response reports it (review P2).
        Form form = itemForm("Object"); //$NON-NLS-1$
        form.getItems().add(field("Stale", "Object", "Missing")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        FormMemberPreview.FormDeletePreview data = preview(form, named(form, "Object"), //$NON-NLS-1$
            edt(Set.of("Object.Missing"), mock(IFormExtensionService.class))); //$NON-NLS-1$
        assertEquals(List.of("Code", "Description", "Attribute"), names(data.boundItems)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(3, data.removedAlongCount());
        String sentence = data.boundItemsSentence();
        assertFalse(sentence, sentence.contains("Stale")); //$NON-NLS-1$
        assertTrue(sentence, sentence.contains("the confirmed response lists them")); //$NON-NLS-1$
    }

    @Test
    public void testPreviewCountIsExactWhenTheListIsCut()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        int extra = FormDeleteResult.MAX_LISTED_BOUND_ITEMS + 5;
        for (int i = 0; i < extra; i++)
        {
            form.getItems().add(field("F" + i, "Object", "A" + i)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        FormMemberPreview.FormDeletePreview data = preview(form, named(form, "Object")); //$NON-NLS-1$
        assertEquals(FormDeleteResult.MAX_LISTED_BOUND_ITEMS, data.boundItems.size());
        assertEquals(3 + extra, data.boundItemCount);
        assertTrue(data.boundItemsSentence(), data.boundItemsSentence()
            .contains("the first " + FormDeleteResult.MAX_LISTED_BOUND_ITEMS + " listed")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testExtensionAdoptedAttributeKeepsItsBoundItems()
    {
        // EDT removes the bound items in an extension form only for the extension's OWN attribute.
        IFormExtensionService extensions = mock(IFormExtensionService.class);
        when(extensions.isExtensionAdopted(any())).thenReturn(true);
        when(extensions.isPureExtensionObject(any(), any())).thenReturn(false);
        Form form = itemForm("Object"); //$NON-NLS-1$
        FormMemberPreview.FormDeletePreview data = preview(form, named(form, "Object"), //$NON-NLS-1$
            edt(Set.of(), extensions));
        assertTrue(data.itemsKept);
        assertTrue("no bound item is promised for removal", data.boundItems.isEmpty()); //$NON-NLS-1$
        String sentence = data.boundItemsSentence();
        assertTrue(sentence, sentence.contains("adopted from the base form")); //$NON-NLS-1$
        assertFalse("EDT's cleaner does not run on an adopted attribute", sentence.contains("may also clear")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("an adopted delete is authorized as such", data.scope.contains("(bound items kept)")); //$NON-NLS-1$ //$NON-NLS-2$

        when(extensions.isPureExtensionObject(any(), any())).thenReturn(true);
        FormMemberPreview.FormDeletePreview own = preview(form, named(form, "Other"), edt(Set.of(), extensions)); //$NON-NLS-1$
        assertFalse("the extension's own attribute takes its items", own.itemsKept); //$NON-NLS-1$
        assertEquals(List.of("OtherField"), names(own.boundItems)); //$NON-NLS-1$
    }

    // ---- the confirmed delete: the service route, observed ---------------------------------------

    @Test
    public void testConfirmedDeleteReportsWhatItObserved()
    {
        Form form = tableForm();
        FormAttribute rows = named(form, "Rows"); //$NON-NLS-1$
        FormItem table = item(form, "RowsTable"); //$NON-NLS-1$
        FormField stale = field("Stale", "Rows", "Gone"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        form.getItems().add(stale);
        List<EObject> calls = new ArrayList<>();
        // Emulates EDT: the table goes with its subtree, the stale field is unbound, the attribute goes.
        DeleteMetadataTool.FormAttributeDeleter platform = deleter(edt(), (tx, attribute) ->
        {
            calls.add(attribute);
            EcoreUtil.remove(table);
            ((DataItem)stale).setDataPath(null);
            EcoreUtil.remove(attribute);
        });

        AttributeDelete.AttributeDeleteOutcome outcome =
            AttributeDelete.deleteAttributeInTx(form, rows, null, platform, FQN, preview(form, rows).scope);

        assertEquals("the service is called exactly once, with the attribute", List.of(rows), calls); //$NON-NLS-1$
        assertEquals(List.of("Price"), names(outcome.columns)); //$NON-NLS-1$
        assertEquals(List.of("RowsTable", "RowsPrice", "RowsHint", "OtherInTable"), names(outcome.removed)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals("everything inside the removed table is flagged contained", //$NON-NLS-1$
            List.of("RowsPrice", "RowsHint", "OtherInTable"), namesFlagged(outcome.removed, "contained")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        assertEquals(List.of("Stale"), names(outcome.unbound)); //$NON-NLS-1$
        assertEquals("Rows.Gone", outcome.unbound.get(0).get("dataPath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("an item outside the table survives unreported", //$NON-NLS-1$
            names(outcome.entries()).contains("OtherField")); //$NON-NLS-1$
        String message = outcome.describe();
        assertTrue(message, message.contains("1 member(s) removed (RowsTable) with the 3 member(s) inside them")); //$NON-NLS-1$
        assertTrue(message, message.contains("1 item(s) kept with their data path cleared (Stale)")); //$NON-NLS-1$
    }

    @Test
    public void testConfirmedMainAttributeDeleteKeepsTheRootExtInfo()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        List<String> scope = preview(form, named(form, "Object")).scope; //$NON-NLS-1$
        AttributeDelete.AttributeDeleteOutcome outcome = AttributeDelete.deleteAttributeInTx(form,
            named(form, "Object"), null, deleter(edt(), (tx, a) -> //$NON-NLS-1$
            {
                EcoreUtil.remove(item(form, "Code")); //$NON-NLS-1$
                EcoreUtil.remove(a);
            }), FQN, scope);
        assertNotNull("the root extInfo is untouched, as in the designer", form.getExtInfo()); //$NON-NLS-1$
        String message = outcome.describe();
        assertTrue(message, message.contains("was the form's MAIN attribute")); //$NON-NLS-1$
        assertTrue(message, message.contains("orphan-form-ext-info")); //$NON-NLS-1$
    }

    // ---- the write boundary: a failed delete commits nothing (review P2) -----------------------

    /** An IBmModel whose write task runs on a working COPY and commits it only when the task returns. */
    private static IBmModel transactional(AtomicReference<Form> committed, AtomicReference<Form> working,
        long mdFormId)
    {
        return transactional(committed, working, mdFormId, new ArrayList<>());
    }

    /** {@link #transactional}, through both the model and its global context, logging which ran into {@code channels}. */
    private static IBmModel transactional(AtomicReference<Form> committed, AtomicReference<Form> working,
        long mdFormId, List<String> channels)
    {
        IBmModel model = mock(IBmModel.class);
        IBmGlobalEditingContext global = mock(IBmGlobalEditingContext.class);
        when(model.getGlobalContext()).thenReturn(global);
        java.util.function.Function<String, org.mockito.stubbing.Answer<Object>> boundary = channel -> inv ->
        {
            channels.add(channel);
            IBmTask<?> task = inv.getArgument(0);
            Form copy = EcoreUtil.copy(committed.get());
            working.set(copy);
            CatalogForm md = MdClassFactory.eINSTANCE.createCatalogForm();
            md.setForm(copy);
            IBmTransaction tx = mock(IBmTransaction.class);
            when(tx.getObjectById(mdFormId)).thenReturn((com._1c.g5.v8.bm.core.IBmObject)md);
            Object result = task.execute(tx, null);
            committed.set(copy);
            return result;
        };
        when(model.execute(any())).thenAnswer(boundary.apply("model")); //$NON-NLS-1$
        when(global.execute(any())).thenAnswer(boundary.apply("global")); //$NON-NLS-1$
        return model;
    }

    /** Runs the confirmed delete through the emulated write boundary; it must fail. */
    private static void assertConfirmFails(List<String> authorizedScope,
        BiConsumer<IBmTransaction, EObject> delete, AtomicReference<Form> committed,
        AtomicReference<Form> working, IProject project)
    {
        FormElementWriter.FormEditContext fctx = FormEditContextTestAccess.of(project,
            transactional(committed, working, 7L), MdClassFactory.eINSTANCE.createCatalogForm(), 7L);
        try
        {
            new FormMemberDelete(new DeleteMetadataTool((name, preview) -> DestructiveConsentGate.ConsentDecision.ALLOW))
                .performFormDelete(fctx, FQN, FormMemberAddress.parse(FQN), false, null, deleter(edt(), delete),
                    authorizedScope);
            fail("a failed attribute delete must not report success"); //$NON-NLS-1$
        }
        catch (RuntimeException expected)
        {
            // the refusal / the service's own failure, escaping the write boundary
        }
    }

    private static void assertNothingCommitted(BiConsumer<IBmTransaction, EObject> delete)
    {
        Form live = itemForm("Object"); //$NON-NLS-1$
        AtomicReference<Form> committed = new AtomicReference<>(live);
        AtomicReference<Form> working = new AtomicReference<>();
        IProject project = mock(IProject.class);
        assertConfirmFails(preview(live, named(live, "Object")).scope, delete, committed, working, project); //$NON-NLS-1$
        assertNotSame("the delete ran on the transaction's working copy", live, working.get()); //$NON-NLS-1$
        assertNull("... and really removed the field there", item(working.get(), "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        assertSame("the failed write must not have committed its working copy", live, committed.get()); //$NON-NLS-1$
        assertNotNull("the removed field survives", item(live, "Code")); //$NON-NLS-1$ //$NON-NLS-2$
        assertNotNull("the attribute survives", named(live, "Object")); //$NON-NLS-1$
        verifyNoMoreInteractions(project); // no write scope recorded, no export submitted
    }

    @Test
    public void testADeleteThatLeavesTheAttributeCommitsNothing()
    {
        assertNothingCommitted((tx, attribute) ->
            EcoreUtil.remove(item((Form)attribute.eContainer(), "Code"))); //$NON-NLS-1$
    }

    @Test
    public void testADeleteThatThrowsCommitsNothing()
    {
        assertNothingCommitted((tx, attribute) ->
        {
            EcoreUtil.remove(item((Form)attribute.eContainer(), "Code")); //$NON-NLS-1$
            throw new IllegalStateException("EDT failed half-way"); //$NON-NLS-1$
        });
    }

    @Test
    public void testTheEmulatedBoundaryCommitsWhatReturns()
    {
        // The control for the two above: the same boundary DOES commit work that returns, so their
        // "nothing committed" is the rollback of a throwing task, not an emulation that never commits.
        Form live = itemForm("Object"); //$NON-NLS-1$
        AtomicReference<Form> committed = new AtomicReference<>(live);
        AtomicReference<Form> working = new AtomicReference<>();
        IBmModel model = transactional(committed, working, 7L);
        BmTransactions.write(model, "t", (tx, pm) -> //$NON-NLS-1$
        {
            CatalogForm md = (CatalogForm)tx.getObjectById(7L);
            EcoreUtil.remove(item((Form)md.getForm(), "Code")); //$NON-NLS-1$
            return null;
        });
        assertSame(working.get(), committed.get());
        assertNull(item(committed.get(), "Code")); //$NON-NLS-1$
    }

    // ---- additional columns and extInfo objects EDT's delete also takes (review P1 / P2) ----------

    /** 'Rows' with a collection column 'Sub' and additional columns authored under several table paths. */
    private static Form nestedColumnForm()
    {
        Form form = tableForm();
        FormAttribute rows = named(form, "Rows"); //$NON-NLS-1$
        FormAttributeColumn sub = F.createFormAttributeColumn();
        sub.setName("Sub"); //$NON-NLS-1$
        rows.getColumns().add(sub);
        rows.getAdditionalColumns().add(additional(path("Rows", "Sub"), "SubExtra1", "SubExtra2")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        rows.getAdditionalColumns().add(additional(path("Rows", "Sub", "Deep"), "DeepExtra")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        // Segment-wise, not textual: 'Rows.Subway' is not under 'Rows.Sub'.
        rows.getAdditionalColumns().add(additional(path("Rows", "Subway"), "KeptExtra")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return form;
    }

    private static FormAttributeAdditionalColumns additional(DataPath tablePath, String... columns)
    {
        FormAttributeAdditionalColumns entry = F.createFormAttributeAdditionalColumns();
        entry.setTablePath(tablePath);
        for (String name : columns)
        {
            FormAttributeColumn column = F.createFormAttributeColumn();
            column.setName(name);
            entry.getColumns().add(column);
        }
        return entry;
    }

    private static FormAttributeColumn column(Form form, String name)
    {
        for (FormAttributeColumn column : named(form, "Rows").getColumns()) //$NON-NLS-1$
        {
            if (name.equals(column.getName()))
            {
                return column;
            }
        }
        throw new AssertionError("no column " + name); //$NON-NLS-1$
    }

    @Test
    public void testAColumnDeleteDisclosesTheAdditionalColumnsUnderItsPath()
    {
        // FormAttributeService.removeAllColumnsOfAttribute(column, true) drops the owner's additional
        // columns whose table path starts with the column's - siblings of the target, so neither its
        // own walk nor the item collector shows them.
        Form form = nestedColumnForm();
        FormAttributeColumn sub = column(form, "Sub"); //$NON-NLS-1$
        FormMemberPreview.FormDeletePreview data = preview(form, sub);
        assertEquals(List.of("SubExtra1", "SubExtra2", "DeepExtra"), names(data.additionalColumns)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("Rows.Sub", data.additionalColumns.get(0).get("tablePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Rows.Sub.Deep", data.additionalColumns.get(2).get("tablePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(3, data.additionalColumnCount);
        assertEquals(3, data.removedAlongCount());
        String sentence = data.boundItemsSentence();
        assertTrue(sentence, sentence.contains(
            "It also drops the 3 additional column(s) under its path (SubExtra1, SubExtra2, DeepExtra).")); //$NON-NLS-1$

        List<ConsentPreview> asked = new ArrayList<>();
        new FormMemberDelete(new DeleteMetadataTool((name, preview) ->
        {
            asked.add(preview);
            return DestructiveConsentGate.ConsentDecision.REJECT;
        })).gateFormMemberDelete("Catalog.Catalog.Form.ItemForm.Attribute.Rows", //$NON-NLS-1$
            FormMemberAddress.parse("Catalog.Catalog.Form.ItemForm.Attribute.Rows"), false, data, null, () -> "{}"); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the column + the 3 additional columns", 1 + data.descendants.size() + 3, //$NON-NLS-1$
            asked.get(0).getTotalCount());
        assertTrue(asked.get(0).getSubtitle(), asked.get(0).getSubtitle().contains("3 additional column(s)")); //$NON-NLS-1$

        // EDT's delete, emulated: the entries under Rows.Sub go, then the column.
        FormAttribute rows = named(form, "Rows"); //$NON-NLS-1$
        AttributeDelete.AttributeDeleteOutcome outcome = AttributeDelete.deleteAttributeInTx(form, sub, null,
            deleter(edt(), (tx, column) ->
            {
                rows.getAdditionalColumns().removeIf(entry -> "Sub".equals(entry.getTablePath().getSegments().get(1))); //$NON-NLS-1$
                EcoreUtil.remove(column);
            }), FQN, data.scope);
        assertEquals(List.of("SubExtra1", "SubExtra2", "DeepExtra"), names(outcome.removed)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals("their named owner (Rows) stays, so they are removed, not contained", //$NON-NLS-1$
            List.of(), namesFlagged(outcome.removed, "contained")); //$NON-NLS-1$
        assertEquals("Rows.Sub", outcome.removed.get(0).get("tablePath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(outcome.describe(), outcome.describe().contains("3 member(s) removed (SubExtra1, SubExtra2, DeepExtra)")); //$NON-NLS-1$
    }

    /** The main item form plus a dynamic-list attribute 'List' whose settings are the given object. */
    private static Form listForm(DataCompositionSettings settings)
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        FormAttribute list = attribute("List", false); //$NON-NLS-1$
        DynamicListExtInfo extInfo = F.createDynamicListExtInfo();
        extInfo.setListSettings(settings);
        list.setExtInfo(extInfo);
        form.getAttributes().add(list);
        form.getItems().add(field("ListField", "List")); //$NON-NLS-1$ //$NON-NLS-2$
        return form;
    }

    @Test
    public void testADynamicListDeleteDisclosesAndReportsItsDetachedSettings()
    {
        // ExtInfoManagementService.detachExtInfoObjectFromTransaction detaches the list settings: a
        // separate BM top object, outside the form's containment walk.
        Form form = listForm(DcsFactory.eINSTANCE.createDataCompositionSettings());
        FormAttribute list = named(form, "List"); //$NON-NLS-1$
        FormMemberPreview.FormDeletePreview data = preview(form, list);
        assertEquals(List.of("ListField"), names(data.boundItems)); //$NON-NLS-1$
        assertEquals(1, data.detachedObjects.size());
        Map<String, Object> entry = data.detachedObjects.get(0);
        assertEquals("listSettings", entry.get("name")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("DataCompositionSettings", entry.get("type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("DynamicListExtInfo", entry.get("extInfo")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(Boolean.TRUE, entry.get("detached")); //$NON-NLS-1$
        assertEquals("the bound field + the detached settings", 2, data.removedAlongCount()); //$NON-NLS-1$
        assertTrue(data.boundItemsSentence(), data.boundItemsSentence().contains(
            "It also detaches DynamicListExtInfo.listSettings (DataCompositionSettings), stored as a separate object")); //$NON-NLS-1$
        assertTrue(data.scope.toString(), data.scope.stream()
            .anyMatch(identity -> identity.endsWith("DynamicListExtInfo.listSettings[]:DataCompositionSettings"))); //$NON-NLS-1$

        AttributeDelete.AttributeDeleteOutcome outcome = AttributeDelete.deleteAttributeInTx(form, list, null,
            deleter(edt(), (tx, attribute) ->
            {
                EcoreUtil.remove(item(form, "ListField")); //$NON-NLS-1$
                EcoreUtil.remove(attribute);
            }), FQN, data.scope);
        // Never attached to a BM namespace here - the state detaching leaves an object in.
        assertEquals(List.of("listSettings"), names(outcome.detached)); //$NON-NLS-1$
        assertTrue(names(outcome.entries()).contains("listSettings")); //$NON-NLS-1$
        assertTrue(outcome.describe(), outcome.describe()
            .contains("detached DynamicListExtInfo.listSettings (DataCompositionSettings).")); //$NON-NLS-1$
    }

    @Test
    public void testAnExtInfoObjectEdtLeftAttachedIsReported()
    {
        DataCompositionSettings settings = mock(DataCompositionSettings.class,
            withSettings().extraInterfaces(IBmObject.class));
        when(settings.eClass()).thenReturn(DcsFactory.eINSTANCE.createDataCompositionSettings().eClass());
        when(((IBmObject)settings).bmGetNamespace()).thenReturn(mock(IBmNamespace.class));
        Form form = listForm(settings);
        FormAttribute list = named(form, "List"); //$NON-NLS-1$
        AttributeDelete.AttributeDeleteOutcome outcome = AttributeDelete.deleteAttributeInTx(form, list, null,
            deleter(edt(), (tx, attribute) -> EcoreUtil.remove(attribute)), FQN, preview(form, list).scope);
        assertTrue(outcome.detached.isEmpty());
        assertEquals(List.of("listSettings"), names(outcome.leftAttached)); //$NON-NLS-1$
        assertTrue(outcome.describe(), outcome.describe()
            .contains("EDT left DynamicListExtInfo.listSettings (DataCompositionSettings) in the model")); //$NON-NLS-1$
    }

    // ---- the detached object's file: named on the entry, observed after the export ---------------

    private static final String SETTINGS_FILE =
        "src/Catalogs/Catalog/Forms/ItemForm/Attributes/List/ExtInfo/ListSettings.dcss"; //$NON-NLS-1$

    /** A confirmed dynamic-list delete whose settings EDT stores in {@code file} (null: unresolved). */
    private static AttributeDelete.AttributeDeleteOutcome listDelete(IFile file)
    {
        Form form = listForm(DcsFactory.eINSTANCE.createDataCompositionSettings());
        FormAttribute list = named(form, "List"); //$NON-NLS-1$
        FormAttributeDeletion edt = edt();
        DeleteMetadataTool.FormAttributeDeleter platform = new DeleteMetadataTool.FormAttributeDeleter()
        {
            @Override
            public FormAttributeDeletion.Plan plan(EObject formModel, EObject attribute)
            {
                return edt.plan(formModel, attribute);
            }

            @Override
            public void delete(IBmTransaction tx, EObject attribute)
            {
                EcoreUtil.remove(attribute);
            }

            @Override
            public IFile fileOf(EObject topObject)
            {
                return file;
            }
        };
        return AttributeDelete.deleteAttributeInTx(form, list, null, platform, FQN, preview(form, list, platform).scope);
    }

    private static IFile settingsFile()
    {
        IFile file = mock(IFile.class);
        when(file.getProjectRelativePath()).thenReturn(new Path(SETTINGS_FILE));
        return file;
    }

    @Test
    public void testTheDetachedFileIsNamedForTheObservation()
    {
        AttributeDelete.AttributeDeleteOutcome outcome = listDelete(settingsFile());
        outcome.recordDetachedFiles();
        Map<String, Object> entry = outcome.detached.get(0);
        assertEquals(SETTINGS_FILE, entry.get("file")); //$NON-NLS-1$
        assertFalse("observed only after the export barrier", entry.containsKey("fileRemoval")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(outcome.describe(), outcome.describe().contains(SETTINGS_FILE));
    }

    @Test
    public void testAnUnresolvedFileIsUnverifiedAndPartial()
    {
        AttributeDelete.AttributeDeleteOutcome outcome = listDelete(null);
        outcome.recordDetachedFiles();
        assertEquals("UNVERIFIED", outcome.detached.get(0).get("fileRemoval")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(outcome.describe(), outcome.describe().contains(
            "The file of DynamicListExtInfo.listSettings could not be resolved, so its removal is not confirmed")); //$NON-NLS-1$

        JsonObject answered = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.DRAINED, Map.of())
            .drive(listDeleteResult(null, true))).getAsJsonObject();
        assertEquals("UNVERIFIED", detachedItem(answered).get("fileRemoval").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertPartial(answered, "could not be resolved"); //$NON-NLS-1$
    }

    // ---- the detached file: EDT's export deletes it; the response reports what is on disk after ---

    private static final String LIST_FQN = "Catalog.Catalog.Form.ItemForm.Attribute.List"; //$NON-NLS-1$

    private static final String FORM_FILE = "src/Catalogs/Catalog/Forms/ItemForm/Form.form"; //$NON-NLS-1$

    private static final String BASE_FORM_FILE = "src/Catalogs/Catalog/Forms/ItemForm/BaseForm/Form.form"; //$NON-NLS-1$

    private static final String FORM_WITHOUT_LIST = "<form:Form xmlns:form='http://g5.1c.ru/v8/dt/form'>" //$NON-NLS-1$
        + "<attributes><name>Object</name></attributes></form:Form>"; //$NON-NLS-1$

    private static final String FORM_WITH_LIST = "<form:Form xmlns:form='http://g5.1c.ru/v8/dt/form'>" //$NON-NLS-1$
        + "<attributes><name>Object</name></attributes><attributes><name>List</name></attributes></form:Form>"; //$NON-NLS-1$

    private static byte[] bytes(String xml)
    {
        return xml.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** The confirmed dynamic-list delete's response, as execute returns it before the barrier. */
    private static String listDeleteResult(IFile settingsFile, boolean persisted)
    {
        return listDeleteResult(settingsFile, persisted, false);
    }

    /** ... optionally in an adopted form whose base-form copy is stored in {@link #BASE_FORM_FILE}. */
    private static String listDeleteResult(IFile settingsFile, boolean persisted, boolean adopted)
    {
        return listDeleteResult(settingsFile, persisted, adopted, true, fileAt(BASE_FORM_FILE));
    }

    /** {@code withBase}: the form has a base copy; {@code adopted}: EDT reports 'List' adopted from it. */
    private static String listDeleteResult(IFile settingsFile, boolean persisted, boolean adopted, boolean withBase,
        IFile baseFile)
    {
        DataCompositionSettings settings = DcsFactory.eINSTANCE.createDataCompositionSettings();
        Form form = listForm(settings);
        Form base = adopted || withBase ? F.createForm() : null;
        form.setBaseForm(base);
        FormAttribute list = named(form, "List"); //$NON-NLS-1$
        IFile formFile = fileAt(FORM_FILE);
        IFormExtensionService extensions = mock(IFormExtensionService.class);
        when(extensions.isExtensionAdopted(any())).thenReturn(adopted);
        DeleteMetadataTool.FormAttributeDeleter platform = filedDeleter(object -> object == settings ? settingsFile
            : object == form ? formFile : object == base ? baseFile : null, new ArrayList<>(),
            edt(Set.of(), extensions));
        AttributeDelete.AttributeDeleteOutcome outcome = AttributeDelete.deleteAttributeInTx(form, list,
            null, platform, LIST_FQN, preview(form, list, platform).scope);
        return FormDeleteResult.formDeleteResult(LIST_FQN, FormMemberAddress.parse(LIST_FQN), false,
            "FormAttribute", outcome, persisted); //$NON-NLS-1$
    }

    private static JsonObject detachedItem(JsonObject result)
    {
        for (JsonElement item : result.getAsJsonArray("items")) //$NON-NLS-1$
        {
            if (item.getAsJsonObject().has("detached")) //$NON-NLS-1$
            {
                return item.getAsJsonObject();
            }
        }
        throw new AssertionError("no detached item in " + result); //$NON-NLS-1$
    }

    /**
     * Drives the real barrier; the disk answers from {@code disk} (absent path: unobservable) and the
     * form reads from {@code forms} (absent path: unreadable), by default a Form.form without 'List'.
     */
    private static final class DiskTool extends DeleteMetadataTool
    {
        private final List<String> order;
        private final DiskExportState answer;
        private final Map<String, Boolean> disk;
        private final Map<String, byte[]> forms;

        DiskTool(List<String> order, DiskExportState answer, Map<String, Boolean> disk)
        {
            this(order, answer, disk, Map.of(FORM_FILE, bytes(FORM_WITHOUT_LIST)));
        }

        DiskTool(List<String> order, DiskExportState answer, Map<String, Boolean> disk, Map<String, byte[]> forms)
        {
            super((name, preview) -> DestructiveConsentGate.ConsentDecision.ALLOW);
            this.order = order;
            this.answer = answer;
            this.disk = disk;
            this.forms = forms;
            deleteFiles = new DeleteFiles()
            {
                @Override
                public byte[] formBytes(String projectName, String path)
                {
                    assertEquals("TestConfiguration", projectName); //$NON-NLS-1$
                    DiskTool.this.order.add("read " + path); //$NON-NLS-1$
                    return DiskTool.this.forms.get(path);
                }

                @Override
                public Boolean fileOnDisk(String projectName, String path)
                {
                    assertEquals("TestConfiguration", projectName); //$NON-NLS-1$
                    DiskTool.this.order.add("observed " + path); //$NON-NLS-1$
                    return DiskTool.this.disk.get(path);
                }
            };
        }

        String drive(String result)
        {
            WriteScope scope = new WriteScope();
            scope.wrote("TestConfiguration"); //$NON-NLS-1$
            return awaitDiskExport(Map.of("projectName", "TestConfiguration"), result, scope); //$NON-NLS-1$ //$NON-NLS-2$
        }

        @Override
        protected IExportEnvironment exportEnvironment()
        {
            return (projectName, timeoutMs) ->
            {
                order.add("drained"); //$NON-NLS-1$
                return answer;
            };
        }
    }

    /** A partial result: persisted=false, the success clause withdrawn, the lag stated. */
    private static void assertPartial(JsonObject answered, String lag)
    {
        assertFalse(answered.toString(), answered.get("persisted").getAsBoolean()); //$NON-NLS-1$
        String message = answered.get("message").getAsString(); //$NON-NLS-1$
        assertFalse(message, message.contains("persisted to disk")); //$NON-NLS-1$
        assertTrue(message, message.contains(lag));
    }

    @Test
    public void testAFileGoneAfterTheDrainIsReportedRemoved()
    {
        List<String> order = new ArrayList<>();
        String raw = listDeleteResult(settingsFile(), true);
        JsonObject executed = JsonParser.parseString(raw).getAsJsonObject();
        assertFalse("nothing is observed before the barrier", detachedItem(executed).has("fileRemoval")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("[\"" + FORM_FILE + "\"]", //$NON-NLS-1$ //$NON-NLS-2$
            executed.getAsJsonObject("formCheck").get("files").toString()); //$NON-NLS-1$ //$NON-NLS-2$
        JsonObject answered = JsonParser.parseString(new DiskTool(order, DiskExportState.DRAINED,
            Map.of(SETTINGS_FILE, Boolean.FALSE)).drive(raw)).getAsJsonObject();
        assertEquals("observed after the drain", //$NON-NLS-1$
            List.of("drained", "observed " + SETTINGS_FILE, "read " + FORM_FILE), order); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse("the internal form check never reaches the caller", answered.has("formCheck")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("REMOVED", detachedItem(answered).get("fileRemoval").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a file seen gone leaves the success intact", answered.has("persisted")); //$NON-NLS-1$ //$NON-NLS-2$
        String message = answered.get("message").getAsString(); //$NON-NLS-1$
        assertTrue(message, message.contains(" and persisted to disk.")); //$NON-NLS-1$
        assertTrue(message, message.contains("Its file " + SETTINGS_FILE + " is not on disk after EDT's export.")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAFormStillDeclaringTheAttributeMakesTheResultPartial()
    {
        // EDT deleted the detached file but its separate Form.form write failed: an inconsistent disk.
        JsonObject answered = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.DRAINED,
            Map.of(SETTINGS_FILE, Boolean.FALSE), Map.of(FORM_FILE, bytes(FORM_WITH_LIST)))
                .drive(listDeleteResult(settingsFile(), true))).getAsJsonObject();
        assertEquals("the file keeps its own state", "REMOVED", //$NON-NLS-1$ //$NON-NLS-2$
            detachedItem(answered).get("fileRemoval").getAsString()); //$NON-NLS-1$
        assertPartial(answered, "Form.form " + FORM_FILE //$NON-NLS-1$
            + " still declares the deleted attribute after EDT's export; EDT may have failed to write it"); //$NON-NLS-1$
        assertFalse(answered.has("formCheck")); //$NON-NLS-1$
    }

    @Test
    public void testAnAdoptedFormChecksItsBaseFormCopyToo()
    {
        // EDT's delete of an adopted attribute also edits the base-form copy, a separate top object.
        String raw = listDeleteResult(settingsFile(), true, true);
        assertEquals("[\"" + FORM_FILE + "\",\"" + BASE_FORM_FILE + "\"]", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            JsonParser.parseString(raw).getAsJsonObject().getAsJsonObject("formCheck").get("files").toString()); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject stale = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.DRAINED,
            Map.of(SETTINGS_FILE, Boolean.FALSE),
            Map.of(FORM_FILE, bytes(FORM_WITHOUT_LIST), BASE_FORM_FILE, bytes(FORM_WITH_LIST))).drive(raw))
                .getAsJsonObject();
        assertPartial(stale, "Form.form " + BASE_FORM_FILE + " still declares the deleted attribute"); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(stale.toString(), stale.get("message").getAsString() //$NON-NLS-1$
            .contains("Form.form " + FORM_FILE + " still declares")); //$NON-NLS-1$ //$NON-NLS-2$

        JsonObject clean = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.DRAINED,
            Map.of(SETTINGS_FILE, Boolean.FALSE),
            Map.of(FORM_FILE, bytes(FORM_WITHOUT_LIST), BASE_FORM_FILE, bytes(FORM_WITHOUT_LIST))).drive(raw))
                .getAsJsonObject();
        assertFalse("both files rewritten: the success stays intact", clean.has("persisted")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testTheBaseFormCopyIsCheckedOnlyForAnAdoptedAttribute()
    {
        // An extension's OWN attribute: EDT's delete leaves the base copy alone, so it is not read.
        String own = listDeleteResult(settingsFile(), true, false, true, fileAt(BASE_FORM_FILE));
        assertEquals("[\"" + FORM_FILE + "\"]", //$NON-NLS-1$ //$NON-NLS-2$
            JsonParser.parseString(own).getAsJsonObject().getAsJsonObject("formCheck").get("files").toString()); //$NON-NLS-1$ //$NON-NLS-2$

        // An adopted attribute whose base copy does not resolve: unverifiable, never silently skipped.
        String unresolved = listDeleteResult(settingsFile(), true, true, true, null);
        JsonObject answered = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.DRAINED,
            Map.of(SETTINGS_FILE, Boolean.FALSE), Map.of(FORM_FILE, bytes(FORM_WITHOUT_LIST))).drive(unresolved))
                .getAsJsonObject();
        assertPartial(answered, "The base form's Form.form could not be resolved"); //$NON-NLS-1$
    }

    @Test
    public void testAnUnreadableFormMakesTheResultPartial()
    {
        for (Map<String, byte[]> forms : List.of(Map.<String, byte[]>of(),
            Map.of(FORM_FILE, bytes("<form:Form"))))  //$NON-NLS-1$
        {
            JsonObject answered = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.DRAINED,
                Map.of(SETTINGS_FILE, Boolean.FALSE), forms).drive(listDeleteResult(settingsFile(), true)))
                    .getAsJsonObject();
            assertEquals("REMOVED", detachedItem(answered).get("fileRemoval").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
            assertPartial(answered, "Form.form " + FORM_FILE + " could not be read after EDT's export"); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    @Test
    public void testTheFormCheckNamesTheColumnAndReadsIt() throws Exception
    {
        AttributeDelete.AttributeDeleteOutcome outcome = new AttributeDelete.AttributeDeleteOutcome();
        outcome.formFiles.add(fileAt(FORM_FILE));
        Map<String, Object> check = outcome.formCheck(
            FormMemberAddress.parse("Catalog.Catalog.Form.ItemForm.Attribute.Rows.Column.Sub")); //$NON-NLS-1$
        assertEquals(Map.of("files", List.of(FORM_FILE), "attribute", "Rows", "column", "Sub"), check); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$

        byte[] form = bytes("<form:Form xmlns:form='http://g5.1c.ru/v8/dt/form'><items><name>List</name></items>" //$NON-NLS-1$
            + "<attributes><name>Rows</name><columns><name>Sub</name></columns></attributes></form:Form>"); //$NON-NLS-1$
        assertEquals(DeleteMetadataTool.RegistrationState.PRESENT,
            FormAttributeRegistration.formAttributeState(form, "Rows", "Sub")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(DeleteMetadataTool.RegistrationState.ABSENT,
            FormAttributeRegistration.formAttributeState(form, "Rows", "Other")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("an item of the same name is not an attribute", DeleteMetadataTool.RegistrationState.ABSENT, //$NON-NLS-1$
            FormAttributeRegistration.formAttributeState(form, "List", null)); //$NON-NLS-1$
        assertEquals(DeleteMetadataTool.RegistrationState.UNVERIFIABLE,
            FormAttributeRegistration.formAttributeState(null, "Rows", null)); //$NON-NLS-1$
    }

    @Test
    public void testAFileStillPresentAfterTheDrainMakesTheResultPartial()
    {
        JsonObject answered = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.DRAINED,
            Map.of(SETTINGS_FILE, Boolean.TRUE)).drive(listDeleteResult(settingsFile(), true))).getAsJsonObject();
        assertEquals("STILL_PRESENT", detachedItem(answered).get("fileRemoval").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertPartial(answered, "Its file " + SETTINGS_FILE + " is still on disk after EDT's export finished"); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(answered.toString(), answered.get("message").getAsString().contains("not on disk")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAnUnobservedDrainStillReportsWhatTheDiskHolds()
    {
        JsonObject present = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.UNOBSERVABLE,
            Map.of(SETTINGS_FILE, Boolean.TRUE)).drive(listDeleteResult(settingsFile(), true))).getAsJsonObject();
        assertEquals("STILL_PRESENT", detachedItem(present).get("fileRemoval").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertPartial(present, "EDT's export was not observed to finish"); //$NON-NLS-1$

        JsonObject gone = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.UNOBSERVABLE,
            Map.of(SETTINGS_FILE, Boolean.FALSE)).drive(listDeleteResult(settingsFile(), true))).getAsJsonObject();
        assertEquals("REMOVED", detachedItem(gone).get("fileRemoval").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        // A gone file proves EDT deleted it, not that the form write finished: still partial.
        assertPartial(gone, "Its file " + SETTINGS_FILE //$NON-NLS-1$
            + " is not on disk, but EDT's export was not observed to finish"); //$NON-NLS-1$
    }

    @Test
    public void testAFileThatCannotBeCheckedIsUnverified()
    {
        JsonObject answered = JsonParser.parseString(new DiskTool(new ArrayList<>(), DiskExportState.DRAINED,
            Map.of()).drive(listDeleteResult(settingsFile(), true))).getAsJsonObject();
        assertEquals("UNVERIFIED", detachedItem(answered).get("fileRemoval").getAsString()); //$NON-NLS-1$ //$NON-NLS-2$
        assertPartial(answered, "Its file " + SETTINGS_FILE + " could not be checked on disk"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testAFailedSubmissionCarriesPersistedFalse()
    {
        JsonObject attribute = JsonParser.parseString(listDeleteResult(settingsFile(), false)).getAsJsonObject();
        assertFalse(attribute.toString(), attribute.get("persisted").getAsBoolean()); //$NON-NLS-1$
        assertFalse(attribute.get("message").getAsString().contains("persisted to disk")); //$NON-NLS-1$ //$NON-NLS-2$

        String fieldFqn = "Catalog.Catalog.Form.ItemForm.Field.Code"; //$NON-NLS-1$
        JsonObject field = JsonParser.parseString(FormDeleteResult.formDeleteResult(fieldFqn,
            FormMemberAddress.parse(fieldFqn), false, "FormField", null, false)).getAsJsonObject(); //$NON-NLS-1$
        assertFalse(field.toString(), field.get("persisted").getAsBoolean()); //$NON-NLS-1$

        JsonObject persisted = JsonParser.parseString(FormDeleteResult.formDeleteResult(fieldFqn,
            FormMemberAddress.parse(fieldFqn), false, "FormField", null, true)).getAsJsonObject(); //$NON-NLS-1$
        assertFalse("a persisted delete keeps the existing shape", persisted.has("persisted")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ---- which write path a form-member delete commits through -----------------------------------

    /**
     * Runs a confirmed form-member delete through the emulated boundaries and answers which one
     * committed. A test form is not attached to a BM namespace, so naming its FQN for the export
     * throws once the work has run - after the channel is recorded.
     */
    private static List<String> channelsOf(String fqn, DeleteMetadataTool.FormAttributeDeleter deleter,
        List<String> scope, AtomicReference<Form> working)
    {
        List<String> channels = new ArrayList<>();
        FormElementWriter.FormEditContext fctx = FormEditContextTestAccess.of(mock(IProject.class),
            transactional(new AtomicReference<>(itemForm("Object")), working, 7L, channels), //$NON-NLS-1$
            MdClassFactory.eINSTANCE.createCatalogForm(), 7L);
        try
        {
            new FormMemberDelete(new DeleteMetadataTool((name, preview) -> DestructiveConsentGate.ConsentDecision.ALLOW))
                .performFormDelete(fctx, fqn, FormMemberAddress.parse(fqn), false, null, deleter, scope);
        }
        catch (RuntimeException expected)
        {
            // the unattached test form has no FQN to export
        }
        return channels;
    }

    @Test
    public void testAnAttributeDeleteCommitsThroughTheGlobalContext()
    {
        Form previewed = itemForm("Object"); //$NON-NLS-1$
        AtomicReference<Form> working = new AtomicReference<>();
        List<String> channels = channelsOf(FQN, deleter(edt(), (tx, attribute) -> EcoreUtil.remove(attribute)),
            preview(previewed, named(previewed, "Object")).scope, working); //$NON-NLS-1$
        assertEquals(List.of("global"), channels); //$NON-NLS-1$
        assertTrue("EDT's delete ran there", working.get().getAttributes().stream() //$NON-NLS-1$
            .noneMatch(a -> "Object".equals(a.getName()))); //$NON-NLS-1$
    }

    @Test
    public void testAnotherMemberKeepsTheModelWritePath()
    {
        AtomicReference<Form> working = new AtomicReference<>();
        List<String> channels = channelsOf("Catalog.Catalog.Form.ItemForm.Field.Code", null, null, working); //$NON-NLS-1$
        assertEquals(List.of("model"), channels); //$NON-NLS-1$
        assertNull("the field was removed there", item(working.get(), "Code")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    @Test
    public void testRemoveResourceAnswersOnlyWhatItSaw() throws CoreException
    {
        IResource missing = mock(IResource.class);
        when(missing.exists()).thenReturn(false);
        assertEquals(FormFolderRemoval.ResourceCleanup.NOT_FOUND, FormFolderRemoval.removeResource(missing));
        verify(missing, never()).delete(anyBoolean(), any());

        IResource present = mock(IResource.class);
        when(present.exists()).thenReturn(true);
        assertEquals(FormFolderRemoval.ResourceCleanup.REMOVED, FormFolderRemoval.removeResource(present));
        verify(present).delete(eq(true), any());

        IResource locked = mock(IResource.class);
        when(locked.exists()).thenReturn(true);
        doThrow(new CoreException(new Status(IStatus.ERROR, "test", "locked"))).when(locked).delete(anyBoolean(), any()); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(FormFolderRemoval.ResourceCleanup.FAILED, FormFolderRemoval.removeResource(locked));
    }

    // ---- a deleted form's resource folder: removed by a workspace job, reported before the barrier ---
    //
    // performFormObjectDelete runs on the UI thread inside a job worker's syncExec, where the workbench
    // can grant that runnable the workspace lock and run other threads' syncExecs while it waits; a
    // workspace delete there was caught with another operation ending under it ("Illegal attempt to
    // modify an immutable tree", #763). It now only schedules a workspace job; awaitDiskExport waits
    // for that job outside SWT/BM work, before the export barrier, and states what the disk shows.
    // The bounded post-delete worker must retain the original caller's no-join policy under a rule.

    private static final String GONE_FOLDER = "src/Catalogs/Catalog/Forms/Gone"; //$NON-NLS-1$

    private static final FormFolderRemoval.FolderRemoval GONE_REMOVAL =
        new FormFolderRemoval.FolderRemoval("delete_metadata form folder test", "Catalog.Catalog", "Gone"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    private static final String GONE_MESSAGE = "Deleted form 'Gone' from Catalog.Catalog and persisted to disk."; //$NON-NLS-1$

    /** What performFormObjectDelete answers for a form whose folder removal it scheduled. */
    private static String formDeleteResult(FormFolderRemoval.FolderRemoval removal)
    {
        JsonObject result = new JsonObject();
        result.addProperty("success", true); //$NON-NLS-1$
        result.addProperty("action", "executed"); //$NON-NLS-1$ //$NON-NLS-2$
        result.addProperty("fqn", "Catalog.Catalog.Form.Gone"); //$NON-NLS-1$ //$NON-NLS-2$
        result.addProperty("message", GONE_MESSAGE); //$NON-NLS-1$
        result.addProperty(FormFolderRemoval.KEY_FORM_FOLDER, GONE_FOLDER);
        if (removal != null)
        {
            result.add(FormFolderRemoval.KEY_FORM_FOLDER_REMOVAL, removal.toJson());
        }
        return result.toString();
    }

    /** A cleanup whose await records itself and answers {@code outcome}; start is the UI half, unused here. */
    private static DeleteMetadataTool.FormFolderCleanup awaiting(List<String> order,
        FormFolderRemoval.ResourceCleanup outcome)
    {
        return awaiting(order, outcome, true, () -> { });
    }

    private static DeleteMetadataTool.FormFolderCleanup awaiting(List<String> order,
        FormFolderRemoval.ResourceCleanup outcome, boolean expectedMayJoin, Runnable beforeAnswer)
    {
        return new DeleteMetadataTool.FormFolderCleanup()
        {
            @Override
            public FormFolderRemoval.FolderRemoval start(IProject project, String folderRel, String ownerFqn,
                String formName)
            {
                throw new AssertionError("the barrier never schedules the removal"); //$NON-NLS-1$
            }

            @Override
            public FormFolderRemoval.ResourceCleanup await(String projectName, String folderRel,
                FormFolderRemoval.FolderRemoval removal, boolean mayJoin)
            {
                assertEquals("TestConfiguration", projectName); //$NON-NLS-1$
                assertNull("cleanup is awaited outside workspace scheduling rules", //$NON-NLS-1$
                    Job.getJobManager().currentRule());
                assertEquals("the original caller's rule controls joining", expectedMayJoin, mayJoin); //$NON-NLS-1$
                beforeAnswer.run();
                order.add("await " + folderRel + " " //$NON-NLS-1$ //$NON-NLS-2$
                    + (removal == null ? "nothing" : removal.family + "@" + removal.ownerFqn + "/" + removal.formName)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                return outcome;
            }
        };
    }

    private static final String GONE_AWAITED = "await " + GONE_FOLDER + " " + GONE_REMOVAL.family + "@Catalog.Catalog/Gone"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    @Test
    public void testTheFolderRemovalIsReportedBeforeTheBarrier() throws Exception
    {
        JsonObject answered = awaitFolderBeforeBarrier(DiskExportState.DRAINED, false);

        assertEquals(GONE_MESSAGE + " The form resource folder was removed from disk.", //$NON-NLS-1$
            answered.get("message").getAsString()); //$NON-NLS-1$
    }

    @Test
    public void testTheFolderRemovalIsAwaitedEvenWhenTheBarrierRefuses() throws Exception
    {
        // A still-pending export makes the barrier answer with a refusal and skip the post-barrier step.
        JsonObject answered = awaitFolderBeforeBarrier(DiskExportState.PENDING, false);
        assertFalse(answered.toString(), answered.get("success").getAsBoolean()); //$NON-NLS-1$
    }

    @Test
    public void testTheCallersRulePreventsJoiningInThePostDeleteWorker() throws Exception
    {
        awaitFolderBeforeBarrier(DiskExportState.DRAINED, true);
    }

    @Test
    public void testTheCallersRulePreventsJoiningEvenWhenTheBarrierRefuses() throws Exception
    {
        awaitFolderBeforeBarrier(DiskExportState.PENDING, true);
    }

    /** Both barrier outcomes wait for cleanup; a caller's rule must not be lost at the worker hand-off. */
    private static JsonObject awaitFolderBeforeBarrier(DiskExportState export, boolean callerHasRule) throws Exception
    {
        List<String> order = new CopyOnWriteArrayList<>();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DiskTool tool = new DiskTool(order, export, Map.of());
        tool.withFormFolderCleanup(awaiting(order, FormFolderRemoval.ResourceCleanup.REMOVED, !callerHasRule, () ->
        {
            entered.countDown();
            try
            {
                assertTrue("cleanup released", release.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }));
        ISchedulingRule rule = folderRule();
        CompletableFuture<String> call = CompletableFuture.supplyAsync(() ->
        {
            if (callerHasRule) Job.getJobManager().beginRule(rule, null);
            try
            {
                String result = tool.drive(formDeleteResult(GONE_REMOVAL));
                order.add("returned"); //$NON-NLS-1$
                return result;
            }
            finally
            {
                if (callerHasRule) Job.getJobManager().endRule(rule);
            }
        });
        try
        {
            assertTrue("folder cleanup entered", entered.await(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            assertFalse("the caller waits for the folder report", call.isDone()); //$NON-NLS-1$
            assertTrue("the barrier cannot run while cleanup is pending: " + order, order.isEmpty()); //$NON-NLS-1$
        }
        finally
        {
            release.countDown();
            call.get(5, TimeUnit.SECONDS);
        }
        JsonObject answered = JsonParser.parseString(call.get()).getAsJsonObject();
        assertEquals(List.of(GONE_AWAITED, "drained", "returned"), order); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("the internal members never reach the caller: " + answered, //$NON-NLS-1$
            answered.has(FormFolderRemoval.KEY_FORM_FOLDER)
                || answered.has(FormFolderRemoval.KEY_FORM_FOLDER_REMOVAL));
        return answered;
    }

    @Test
    public void testAFolderThatWasNotThereIsAwaitedWithNoJob()
    {
        List<String> order = new ArrayList<>();
        String answered = FormFolderRemoval.reportFormFolderRemoval("TestConfiguration", formDeleteResult(null), //$NON-NLS-1$
            awaiting(order, FormFolderRemoval.ResourceCleanup.NOT_FOUND));

        assertEquals(List.of("await " + GONE_FOLDER + " nothing"), order); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(answered, answered.contains("The form resource folder was not found on disk")); //$NON-NLS-1$
    }

    @Test
    public void testEveryOutcomeIsStatedAsSuch()
    {
        Map<FormFolderRemoval.ResourceCleanup, String> said = Map.of(
            FormFolderRemoval.ResourceCleanup.FAILED, "could not be removed", //$NON-NLS-1$
            FormFolderRemoval.ResourceCleanup.KEPT, "was kept: a form of the same name was created again", //$NON-NLS-1$
            FormFolderRemoval.ResourceCleanup.SCHEDULED, "is still being removed in the background"); //$NON-NLS-1$
        for (Map.Entry<FormFolderRemoval.ResourceCleanup, String> entry : said.entrySet())
        {
            String answered = FormFolderRemoval.reportFormFolderRemoval("TestConfiguration", //$NON-NLS-1$
                formDeleteResult(GONE_REMOVAL), awaiting(new ArrayList<>(), entry.getKey()));
            assertTrue(entry.getKey() + ": " + answered, answered.contains(entry.getValue())); //$NON-NLS-1$
        }
    }

    @Test
    public void testAResultWithoutAFolderIsReturnedUnchanged()
    {
        String other = "{\"success\":true,\"action\":\"executed\",\"message\":\"Deleted.\"}"; //$NON-NLS-1$
        DeleteMetadataTool.FormFolderCleanup none = awaiting(new ArrayList<>(), null);
        assertSame(other, FormFolderRemoval.reportFormFolderRemoval("P", other, none)); //$NON-NLS-1$
        assertNull(FormFolderRemoval.reportFormFolderRemoval("P", null, none)); //$NON-NLS-1$
    }

    @Test
    public void testAMalformedFolderMemberIsAFailureNotAGuess()
    {
        JsonObject result = JsonParser.parseString(formDeleteResult(GONE_REMOVAL)).getAsJsonObject();
        result.add(FormFolderRemoval.KEY_FORM_FOLDER, new JsonObject());
        List<String> order = new ArrayList<>();
        String answered = FormFolderRemoval.reportFormFolderRemoval("P", result.toString(), //$NON-NLS-1$
            awaiting(order, null));
        assertTrue("no path, nothing awaited: " + order, order.isEmpty()); //$NON-NLS-1$
        assertFalse(answered, answered.contains(FormFolderRemoval.KEY_FORM_FOLDER));
        assertTrue(answered, answered.contains("could not be removed")); //$NON-NLS-1$
    }

    @Test
    public void testAMalformedRemovalMemberIsReadAsNoRemoval()
    {
        assertNull(FormFolderRemoval.FolderRemoval.fromJson(null));
        assertNull(FormFolderRemoval.FolderRemoval.fromJson(new JsonObject()));
        JsonObject nameless = GONE_REMOVAL.toJson();
        nameless.add("formName", new JsonObject()); //$NON-NLS-1$
        assertNull(FormFolderRemoval.FolderRemoval.fromJson(nameless));
        FormFolderRemoval.FolderRemoval back = FormFolderRemoval.FolderRemoval.fromJson(GONE_REMOVAL.toJson());
        assertEquals(GONE_REMOVAL.family, back.family);
        assertEquals(GONE_REMOVAL.ownerFqn, back.ownerFqn);
        assertEquals(GONE_REMOVAL.formName, back.formName);
        FormFolderRemoval.FolderRemoval ownerless = FormFolderRemoval.FolderRemoval.fromJson(
            new FormFolderRemoval.FolderRemoval("f", null, "Gone").toJson()); //$NON-NLS-1$ //$NON-NLS-2$
        assertNull("an owner that could not be named travels as such", ownerless.ownerFqn); //$NON-NLS-1$
    }

    @Test
    public void testTheOutcomeIsReadFromTheDiskAndTheModel()
    {
        FormPresenceCheck.FormPresence present = FormPresenceCheck.FormPresence.PRESENT;
        FormPresenceCheck.FormPresence absent = FormPresenceCheck.FormPresence.ABSENT;
        FormPresenceCheck.FormPresence unknown = FormPresenceCheck.FormPresence.UNKNOWN;
        // outcome(removal, folderExists, running, presence now)
        assertEquals(FormFolderRemoval.ResourceCleanup.REMOVED,
            FormFolderJob.outcome(GONE_REMOVAL, false, false, absent));
        assertEquals("gone even while the job is reported running", FormFolderRemoval.ResourceCleanup.REMOVED, //$NON-NLS-1$
            FormFolderJob.outcome(GONE_REMOVAL, false, true, unknown));
        assertEquals(FormFolderRemoval.ResourceCleanup.NOT_FOUND,
            FormFolderJob.outcome(null, false, false, unknown));
        assertEquals(FormFolderRemoval.ResourceCleanup.SCHEDULED,
            FormFolderJob.outcome(GONE_REMOVAL, true, true, unknown));
        assertEquals("a form of that name is in the model again", FormFolderRemoval.ResourceCleanup.KEPT, //$NON-NLS-1$
            FormFolderJob.outcome(GONE_REMOVAL, true, false, present));
        assertEquals("still there with no form behind it", FormFolderRemoval.ResourceCleanup.FAILED, //$NON-NLS-1$
            FormFolderJob.outcome(GONE_REMOVAL, true, false, absent));
        assertEquals("still there and the model could not say whose", FormFolderRemoval.ResourceCleanup.FAILED, //$NON-NLS-1$
            FormFolderJob.outcome(GONE_REMOVAL, true, false, unknown));
        assertEquals("there now, though nothing was there to remove", FormFolderRemoval.ResourceCleanup.FAILED, //$NON-NLS-1$
            FormFolderJob.outcome(null, true, false, present));
    }

    @Test
    public void testOnlyAFormOfExactlyThatNameOwnsTheFolder()
    {
        com._1c.g5.v8.dt.metadata.mdclass.Catalog owner = MdClassFactory.eINSTANCE.createCatalog();
        owner.setName("Catalog"); //$NON-NLS-1$
        com._1c.g5.v8.dt.metadata.mdclass.CatalogForm form = MdClassFactory.eINSTANCE.createCatalogForm();
        form.setName("Gone"); //$NON-NLS-1$
        owner.getForms().add(form);

        assertEquals(FormPresenceCheck.FormPresence.PRESENT, FormPresenceCheck.presenceOf(owner, "Gone")); //$NON-NLS-1$
        assertEquals("a name that differs only in case keeps the folder: the same directory on Windows", //$NON-NLS-1$
            FormPresenceCheck.FormPresence.PRESENT, FormPresenceCheck.presenceOf(owner, "GONE")); //$NON-NLS-1$
        assertEquals(FormPresenceCheck.FormPresence.ABSENT, FormPresenceCheck.presenceOf(owner, "Other")); //$NON-NLS-1$
        assertEquals("no owner under that FQN any more", FormPresenceCheck.FormPresence.ABSENT, //$NON-NLS-1$
            FormPresenceCheck.presenceOf(null, "Gone")); //$NON-NLS-1$
    }

    @Test
    public void testNoFolderOnDiskSchedulesNothing()
    {
        IFolder folder = mock(IFolder.class);
        when(folder.exists()).thenReturn(false);
        IProject project = mock(IProject.class);
        when(project.getFolder(any(org.eclipse.core.runtime.IPath.class))).thenReturn(folder);

        assertNull(new FormFolderJob((p, owner, name) -> FormPresenceCheck.FormPresence.ABSENT,
            (attempt, elapsedMs) -> FormFolderJob.RetryPolicy.STOP)
            .start(project, GONE_FOLDER, "Catalog.Catalog", "Gone")); //$NON-NLS-1$ //$NON-NLS-2$
        verify(folder, never()).getWorkspace();
    }

    private static ISchedulingRule folderRule()
    {
        return new ISchedulingRule()
        {
            @Override
            public boolean contains(ISchedulingRule other)
            {
                return other == this;
            }

            @Override
            public boolean isConflicting(ISchedulingRule other)
            {
                return other == this;
            }
        };
    }

    /** A folder whose delete records its thread. */
    private static IFolder removableFolder(AtomicReference<Thread> deleter) throws CoreException
    {
        ISchedulingRule rule = folderRule();
        IResourceRuleFactory rules = mock(IResourceRuleFactory.class);
        IWorkspace workspace = mock(IWorkspace.class);
        when(workspace.getRuleFactory()).thenReturn(rules);
        IFolder folder = mock(IFolder.class);
        when(folder.exists()).thenReturn(true);
        when(folder.getWorkspace()).thenReturn(workspace);
        when(folder.getFullPath()).thenReturn(new Path("/TestConfiguration/" + GONE_FOLDER)); //$NON-NLS-1$
        when(rules.deleteRule(folder)).thenReturn(rule);
        doAnswer(invocation ->
        {
            deleter.set(Thread.currentThread());
            return null;
        }).when(folder).delete(anyBoolean(), any());
        return folder;
    }

    @Test
    public void testTheWorkerDoesNotJoinARemovalBlockedByTheCallersRule() throws Exception
    {
        ISchedulingRule rule = folderRule();
        AtomicBoolean removed = new AtomicBoolean();
        Job removal = new Job("test caller-rule folder removal") //$NON-NLS-1$
        {
            @Override
            protected IStatus run(IProgressMonitor monitor)
            {
                removed.set(true);
                return Status.OK_STATUS;
            }

            @Override
            public boolean belongsTo(Object family)
            {
                return GONE_REMOVAL.family.equals(family);
            }
        };
        removal.setRule(rule);
        CompletableFuture<Boolean> worker = null;
        Job.getJobManager().beginRule(rule, null);
        try
        {
            removal.schedule();
            worker = CompletableFuture.supplyAsync(() ->
            {
                assertNull(Job.getJobManager().currentRule());
                return FormFolderJob.awaitRemoval(GONE_REMOVAL, false);
            });
            assertTrue("a removal blocked by the caller remains scheduled", worker.get(5, TimeUnit.SECONDS)); //$NON-NLS-1$
            assertFalse("the caller's rule blocks the removal", removed.get()); //$NON-NLS-1$
        }
        finally
        {
            Job.getJobManager().endRule(rule);
            assertTrue("the removal finishes once the caller releases its rule", //$NON-NLS-1$
                removal.join(5_000L, new NullProgressMonitor()));
            if (worker != null) worker.get(5, TimeUnit.SECONDS);
        }
        assertTrue(removed.get());
    }

    /** The test's retry policy: {@link #TEST_ATTEMPTS} reads in all, 1 ms apart. */
    private static final int TEST_ATTEMPTS = 5;

    private static final FormFolderJob.RetryPolicy FAST_RETRY =
        (attempt, elapsedMs) -> attempt < TEST_ATTEMPTS ? 1L : FormFolderJob.RetryPolicy.STOP;

    private static FormFolderRemoval.FolderRemoval startAndFinish(IFolder folder,
        FormPresenceCheck.FormPresenceReader presence) throws InterruptedException
    {
        return startAndFinish(folder, presence, "Catalog.Catalog"); //$NON-NLS-1$
    }

    private static FormFolderRemoval.FolderRemoval startAndFinish(IFolder folder,
        FormPresenceCheck.FormPresenceReader presence, String ownerFqn) throws InterruptedException
    {
        IProject project = mock(IProject.class);
        when(project.getFolder(any(org.eclipse.core.runtime.IPath.class))).thenReturn(folder);
        FormFolderRemoval.FolderRemoval removal = new FormFolderJob(presence, FAST_RETRY)
            .start(project, GONE_FOLDER, ownerFqn, "Gone"); //$NON-NLS-1$
        assertNotNull("an existing folder gets a removal job", removal); //$NON-NLS-1$
        long deadline = System.currentTimeMillis() + 30_000L;
        while (Job.getJobManager().find(removal.family).length > 0 && System.currentTimeMillis() < deadline)
        {
            Thread.sleep(20L);
        }
        assertEquals("the removal job and its retries are done", 0, Job.getJobManager().find(removal.family).length); //$NON-NLS-1$
        return removal;
    }

    @Test
    public void testTheFolderIsRemovedByAWorkspaceJobNotByTheCaller() throws Exception
    {
        // The UI half only schedules: the delete itself runs on a job worker, under the folder's rule.
        AtomicReference<Thread> deleter = new AtomicReference<>();
        IFolder folder = removableFolder(deleter);
        List<String> asked = new ArrayList<>();

        FormFolderRemoval.FolderRemoval removal = startAndFinish(folder, (project, owner, name) ->
        {
            asked.add(owner + "/" + name); //$NON-NLS-1$
            return FormPresenceCheck.FormPresence.ABSENT;
        });

        assertEquals("the model is asked about the path's owner and form", List.of("Catalog.Catalog/Gone"), asked); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Catalog.Catalog", removal.ownerFqn); //$NON-NLS-1$
        verify(folder).delete(eq(true), any());
        assertNotNull(deleter.get());
        assertNotSame("the folder is not removed on the scheduling thread", Thread.currentThread(), deleter.get()); //$NON-NLS-1$
    }

    @Test
    public void testAFolderOfAFormCreatedAgainIsKept() throws Exception
    {
        // A create_metadata of a form at the same path ran first: the model holds that form again.
        AtomicReference<Thread> deleter = new AtomicReference<>();
        IFolder folder = removableFolder(deleter);

        startAndFinish(folder, (project, owner, name) -> FormPresenceCheck.FormPresence.PRESENT);

        verify(folder, never()).delete(anyBoolean(), any());
    }

    @Test
    public void testAModelThatCannotBeReadIsAskedAgainAndNeverDeletesOnAGuess() throws Exception
    {
        AtomicReference<Thread> deleter = new AtomicReference<>();
        IFolder folder = removableFolder(deleter);
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();

        startAndFinish(folder, (project, owner, name) ->
        {
            reads.incrementAndGet();
            return FormPresenceCheck.FormPresence.UNKNOWN;
        });

        assertEquals(TEST_ATTEMPTS, reads.get());
        verify(folder, never()).delete(anyBoolean(), any());
    }

    @Test
    public void testAnOwnerThatCouldNotBeNamedIsNotAskedAgain() throws Exception
    {
        // Not a transient state: no read will ever name it, so the folder is kept at once.
        AtomicReference<Thread> deleter = new AtomicReference<>();
        IFolder folder = removableFolder(deleter);
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();

        startAndFinish(folder, (project, owner, name) ->
        {
            reads.incrementAndGet();
            return FormPresenceCheck.FormPresence.UNKNOWN;
        }, null);

        assertEquals(1, reads.get());
        verify(folder, never()).delete(anyBoolean(), any());
    }

    @Test
    public void testTheProductionRetryKeepsGoingAndOnlyStopsAtTheGiveUpTime()
    {
        // No fixed number of tries: EDT does not bound its own re-registration window.
        assertEquals(2_000L, FormFolderJob.productionRetry(1, 0L));
        assertEquals(4_000L, FormFolderJob.productionRetry(2, 3_000L));
        assertEquals(8_000L, FormFolderJob.productionRetry(3, 9_000L));
        assertEquals("the pause is capped at a minute", 60_000L, //$NON-NLS-1$
            FormFolderJob.productionRetry(40, 20L * 60_000L));
        assertEquals(FormFolderJob.RetryPolicy.STOP,
            FormFolderJob.productionRetry(41, 30L * 60_000L));
    }

    @Test
    public void testAModelReadAtTheSecondAttemptStillRemovesTheFolder() throws Exception
    {
        AtomicReference<Thread> deleter = new AtomicReference<>();
        IFolder folder = removableFolder(deleter);
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();

        startAndFinish(folder, (project, owner, name) -> reads.incrementAndGet() == 1
            ? FormPresenceCheck.FormPresence.UNKNOWN : FormPresenceCheck.FormPresence.ABSENT);

        assertEquals(2, reads.get());
        verify(folder).delete(eq(true), any());
    }

    @Test
    public void testAReadThatDoesNotAnswerInTimeIsUnknownNotAWait()
    {
        // BmTransactions.read waits as long as another BM operation holds the model; the removal job
        // reads under the folder's delete rule, and the caller on the MCP call's thread.
        FormPresenceCheck.FormPresenceReader slow = FormPresenceCheck.bounded((project, owner, name) ->
        {
            try
            {
                Thread.sleep(5_000L);
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return FormPresenceCheck.FormPresence.ABSENT;
        }, 100L);
        long started = System.currentTimeMillis();

        assertEquals(FormPresenceCheck.FormPresence.UNKNOWN, slow.read(namedProject("SlowRead"), "Catalog.Catalog", "Gone")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertTrue("the caller is freed at the bound", System.currentTimeMillis() - started < 4_000L); //$NON-NLS-1$
    }

    /** A project mock with its own name: reads in flight are keyed by it, so tests must not share one. */
    private static IProject namedProject(String name)
    {
        IProject project = mock(IProject.class);
        when(project.getName()).thenReturn(name);
        return project;
    }

    @Test
    public void testAHungReadIsWaitedOnAgainNeverStartedTwice() throws Exception
    {
        // The read takes no monitor, so a hung one keeps its worker; asking again must not add another.
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger started = new java.util.concurrent.atomic.AtomicInteger();
        FormPresenceCheck.FormPresenceReader hung = FormPresenceCheck.bounded((project, owner, name) ->
        {
            started.incrementAndGet();
            try
            {
                release.await();
            }
            catch (InterruptedException e)
            {
                Thread.currentThread().interrupt();
            }
            return FormPresenceCheck.FormPresence.ABSENT;
        }, 100L);
        IProject project = namedProject("HungRead"); //$NON-NLS-1$

        assertEquals(FormPresenceCheck.FormPresence.UNKNOWN, hung.read(project, "Catalog.Catalog", "Gone")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(FormPresenceCheck.FormPresence.UNKNOWN, hung.read(project, "Catalog.Catalog", "Gone")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("the second ask waited on the first read and started none of its own", 1, started.get()); //$NON-NLS-1$

        release.countDown();
        long deadline = System.currentTimeMillis() + 10_000L;
        FormPresenceCheck.FormPresence after = FormPresenceCheck.FormPresence.UNKNOWN;
        while (after != FormPresenceCheck.FormPresence.ABSENT && System.currentTimeMillis() < deadline)
        {
            after = hung.read(project, "Catalog.Catalog", "Gone"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertEquals("once the read is back, its answer is the model's", FormPresenceCheck.FormPresence.ABSENT, after); //$NON-NLS-1$
    }

    @Test
    public void testAnAskDoesNotTakeTheAnswerOfAReadStartedBeforeIt() throws Exception
    {
        // A form created while an earlier read was out is missing from that read: its ABSENT must not
        // decide the removal. The ask waits for it, then reads again.
        java.util.concurrent.CountDownLatch firstStarted = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        FormPresenceCheck.FormPresenceReader model = FormPresenceCheck.bounded((project, owner, name) ->
        {
            if (reads.incrementAndGet() == 1)
            {
                firstStarted.countDown();
                try
                {
                    release.await();
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                }
                return FormPresenceCheck.FormPresence.ABSENT; // the model before the form came back
            }
            return FormPresenceCheck.FormPresence.PRESENT; // the model now
        }, 10_000L);
        IProject project = namedProject("StaleRead"); //$NON-NLS-1$
        java.util.concurrent.CompletableFuture<FormPresenceCheck.FormPresence> first =
            java.util.concurrent.CompletableFuture.supplyAsync(() -> model.read(project, "Catalog.Catalog", "Gone")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(firstStarted.await(10L, java.util.concurrent.TimeUnit.SECONDS));

        java.util.concurrent.CompletableFuture<FormPresenceCheck.FormPresence> second =
            java.util.concurrent.CompletableFuture.supplyAsync(() -> model.read(project, "Catalog.Catalog", "Gone")); //$NON-NLS-1$ //$NON-NLS-2$
        Thread.sleep(200L);
        assertEquals("nothing new is started while the earlier read is out", 1, reads.get()); //$NON-NLS-1$
        release.countDown();

        assertEquals(FormPresenceCheck.FormPresence.ABSENT, first.get(10L, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("the later ask answers from its own read", FormPresenceCheck.FormPresence.PRESENT, //$NON-NLS-1$
            second.get(10L, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(2, reads.get());
    }

    @Test
    public void testABoundedReadPassesOnWhatTheModelSaysAndAFailureIsUnknown()
    {
        assertEquals(FormPresenceCheck.FormPresence.ABSENT, FormPresenceCheck.bounded(
            (project, owner, name) -> FormPresenceCheck.FormPresence.ABSENT, 5_000L)
            .read(namedProject("PlainRead"), "Catalog.Catalog", "Gone")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertEquals(FormPresenceCheck.FormPresence.UNKNOWN, FormPresenceCheck.bounded(
            (project, owner, name) -> { throw new IllegalStateException("model gone"); }, 5_000L) //$NON-NLS-1$
            .read(namedProject("FailedRead"), "Catalog.Catalog", "Gone")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }

    @Test
    public void testAnOwnerThatCouldNotBeNamedIsUnknownNotAbsent()
    {
        assertEquals(FormPresenceCheck.FormPresence.UNKNOWN,
            FormPresenceCheck.formPresenceInModel(mock(IProject.class), null, "Gone")); //$NON-NLS-1$
    }

    // ---- consent vs write scope: the form changed between preview and confirm (review P1) --------

    private static String refusalOf(Form form, EObject attribute, List<String> authorized, List<EObject> calls)
    {
        try
        {
            AttributeDelete.deleteAttributeInTx(form, attribute, null, deleter(edt(), (tx, a) -> calls.add(a)),
                FQN, authorized);
            fail("a delete wider or narrower than the consent must be refused"); //$NON-NLS-1$
            return null;
        }
        catch (FormValidationException e)
        {
            return e.json();
        }
    }

    @Test
    public void testAnItemBoundAfterThePreviewIsRefusedBeforeTheDelete()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        FormAttribute object = named(form, "Object"); //$NON-NLS-1$
        List<String> authorized = preview(form, object).scope;
        form.getItems().add(field("Late", "Object", "Late")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        List<EObject> calls = new ArrayList<>();
        String json = refusalOf(form, object, authorized, calls);
        assertTrue(json, json.contains("\"success\":false")); //$NON-NLS-1$
        assertTrue(json, json.contains("The form changed since the preview")); //$NON-NLS-1$
        assertTrue(json, json.contains("would now also remove 1 member(s) the confirmation did not cover (Late)")); //$NON-NLS-1$
        assertTrue(json, json.contains("Nothing was changed")); //$NON-NLS-1$
        assertTrue(json, json.contains("confirm=false")); //$NON-NLS-1$
        assertTrue("EDT's delete never ran", calls.isEmpty()); //$NON-NLS-1$
        assertNotNull(item(form, "Late")); //$NON-NLS-1$
        assertNotNull(item(form, "Code")); //$NON-NLS-1$
    }

    @Test
    public void testAMemberAddedInsideARemovedTableIsRefused()
    {
        Form form = tableForm();
        FormAttribute rows = named(form, "Rows"); //$NON-NLS-1$
        List<String> authorized = preview(form, rows).scope;
        Decoration late = F.createDecoration();
        late.setName("LateHint"); //$NON-NLS-1$
        ((Table)item(form, "RowsTable")).getItems().add(late); //$NON-NLS-1$
        List<EObject> calls = new ArrayList<>();
        String json = refusalOf(form, rows, authorized, calls);
        assertTrue(json, json.contains("also remove 1 member(s) the confirmation did not cover (LateHint)")); //$NON-NLS-1$
        assertTrue(calls.isEmpty());
    }

    @Test
    public void testAMemberGoneSinceThePreviewIsRefusedToo()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        FormAttribute object = named(form, "Object"); //$NON-NLS-1$
        List<String> authorized = preview(form, object).scope;
        EcoreUtil.remove(item(form, "Description")); //$NON-NLS-1$
        String json = refusalOf(form, object, authorized, new ArrayList<>());
        assertTrue(json, json.contains("no longer remove 1 member(s) it did cover (Description)")); //$NON-NLS-1$
    }

    @Test
    public void testADuplicateSiblingAddedAfterThePreviewIsRefused()
    {
        // Same name, same type, same place: only the COUNT tells the two scopes apart.
        Form form = tableForm();
        FormAttribute rows = named(form, "Rows"); //$NON-NLS-1$
        List<String> authorized = preview(form, rows).scope;
        Decoration twin = F.createDecoration();
        twin.setName("RowsHint"); //$NON-NLS-1$
        ((Table)item(form, "RowsTable")).getItems().add(twin); //$NON-NLS-1$
        List<EObject> calls = new ArrayList<>();
        String json = refusalOf(form, rows, authorized, calls);
        assertTrue(json, json.contains("also remove 1 member(s) the confirmation did not cover (RowsHint)")); //$NON-NLS-1$
        assertTrue(calls.isEmpty());
    }

    @Test
    public void testReorderedAdditionalColumnsKeepTheirScope()
    {
        // An additional-column entry is identified by its table path, not by its list position.
        Form form = nestedColumnForm();
        FormAttributeColumn sub = column(form, "Sub"); //$NON-NLS-1$
        List<String> authorized = preview(form, sub).scope;
        assertTrue(authorized.toString(),
            authorized.stream().anyMatch(identity -> identity.contains("additionalColumns[Rows.Sub]/"))); //$NON-NLS-1$
        named(form, "Rows").getAdditionalColumns().move(0, 2); // 'Rows.Subway' (kept) moves to the front //$NON-NLS-1$
        List<EObject> calls = new ArrayList<>();
        AttributeDelete.deleteAttributeInTx(form, sub, null, deleter(edt(), (tx, column) ->
        {
            calls.add(column);
            EcoreUtil.remove(column);
        }), FQN, authorized);
        assertEquals("the reorder does not change what the delete takes", List.of(sub), calls); //$NON-NLS-1$
    }

    @Test
    public void testAScopeLargerThanTheWalkBoundIsRefused()
    {
        // A cut walk cannot authorize anything: preview and confirm both refuse.
        Form form = tableForm();
        FormAttribute rows = named(form, "Rows"); //$NON-NLS-1$
        for (int i = 0; i <= FormStructureReader.MAX_NODES; i++)
        {
            FormAttributeColumn column = F.createFormAttributeColumn();
            column.setName("C" + i); //$NON-NLS-1$
            rows.getColumns().add(column);
        }
        String expected = "its removal scope is larger than " + FormStructureReader.MAX_NODES + " members"; //$NON-NLS-1$ //$NON-NLS-2$
        try
        {
            preview(form, rows);
            fail("the preview must refuse a scope it could not walk to the end"); //$NON-NLS-1$
        }
        catch (FormValidationException e)
        {
            assertTrue(e.json(), e.json().contains(expected));
        }
        List<EObject> calls = new ArrayList<>();
        String json = refusalOf(form, rows, List.of(), calls);
        assertTrue(json, json.contains(expected));
        assertTrue("EDT's delete never ran", calls.isEmpty()); //$NON-NLS-1$
    }

    @Test
    public void testAnUnchangedFormPassesTheScopeCheck()
    {
        // The control: identities are names, not object references, so a preview taken in another
        // transaction (here: on an equal copy) authorizes the same delete.
        Form form = itemForm("Object"); //$NON-NLS-1$
        Form previewed = itemForm("Object"); //$NON-NLS-1$
        List<String> authorized = preview(previewed, named(previewed, "Object")).scope; //$NON-NLS-1$
        List<EObject> calls = new ArrayList<>();
        AttributeDelete.deleteAttributeInTx(form, named(form, "Object"), null, deleter(edt(), (tx, a) -> //$NON-NLS-1$
        {
            calls.add(a);
            EcoreUtil.remove(a);
        }), FQN, authorized);
        assertEquals(1, calls.size());
    }

    @Test
    public void testAScopeChangeCommitsNothingThroughTheWriteBoundary()
    {
        Form live = itemForm("Object"); //$NON-NLS-1$
        Form previewed = itemForm("Object"); //$NON-NLS-1$
        List<String> authorized = preview(previewed, named(previewed, "Object")).scope; //$NON-NLS-1$
        live.getItems().add(field("Late", "Object", "Late")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        AtomicReference<Form> committed = new AtomicReference<>(live);
        AtomicReference<Form> working = new AtomicReference<>();
        IProject project = mock(IProject.class);
        AtomicInteger deletes = new AtomicInteger();
        assertConfirmFails(authorized, (tx, a) -> deletes.incrementAndGet(), committed, working, project);
        assertEquals("EDT's delete never ran", 0, deletes.get()); //$NON-NLS-1$
        assertSame("nothing was committed", live, committed.get()); //$NON-NLS-1$
        verifyNoMoreInteractions(project);
    }

    // ---- the detached object's file in the preview and the scope (review P2) ----------------------

    /** A deleter whose prediction is EDT's, whose delete removes the attribute and whose files come from {@code files}. */
    private static DeleteMetadataTool.FormAttributeDeleter filedDeleter(java.util.function.Function<EObject, IFile> files,
        List<EObject> calls)
    {
        return filedDeleter(files, calls, edt());
    }

    private static DeleteMetadataTool.FormAttributeDeleter filedDeleter(java.util.function.Function<EObject, IFile> files,
        List<EObject> calls, FormAttributeDeletion edt)
    {
        return new DeleteMetadataTool.FormAttributeDeleter()
        {
            @Override
            public FormAttributeDeletion.Plan plan(EObject formModel, EObject attribute)
            {
                return edt.plan(formModel, attribute);
            }

            @Override
            public void delete(IBmTransaction tx, EObject attribute)
            {
                calls.add(attribute);
                EcoreUtil.remove(attribute);
            }

            @Override
            public IFile fileOf(EObject topObject)
            {
                return files.apply(topObject);
            }
        };
    }

    private static IFile fileAt(String path)
    {
        IFile file = mock(IFile.class);
        when(file.getProjectRelativePath()).thenReturn(new Path(path));
        return file;
    }

    @Test
    public void testThePreviewNamesTheDetachedFileAndItsScopeHoldsIt()
    {
        DataCompositionSettings settings = DcsFactory.eINSTANCE.createDataCompositionSettings();
        Form form = listForm(settings);
        FormAttribute list = named(form, "List"); //$NON-NLS-1$
        IFile file = settingsFile();
        FormMemberPreview.FormDeletePreview data = preview(form, list,
            filedDeleter(object -> object == settings ? file : null, new ArrayList<>()));

        Map<String, Object> entry = data.detachedObjects.get(0);
        assertEquals(SETTINGS_FILE, entry.get("file")); //$NON-NLS-1$
        assertEquals(Boolean.TRUE, entry.get("deletedFromDisk")); //$NON-NLS-1$
        String sentence = data.boundItemsSentence();
        assertTrue(sentence, sentence.contains("Its file " + SETTINGS_FILE + " is deleted from disk by EDT's export.")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the global-context commit's editor side effect is disclosed", sentence.contains( //$NON-NLS-1$
            "An open editor of this form with unsaved changes has them all saved with the delete, not only its changes to this form, and loses its undo history.")); //$NON-NLS-1$
        assertTrue(data.scope.toString(), data.scope.stream().anyMatch(identity -> identity.endsWith(
            "DynamicListExtInfo.listSettings[" + SETTINGS_FILE + "]:DataCompositionSettings"))); //$NON-NLS-1$ //$NON-NLS-2$

        List<ConsentPreview> asked = new ArrayList<>();
        new FormMemberDelete(new DeleteMetadataTool((name, preview) ->
        {
            asked.add(preview);
            return DestructiveConsentGate.ConsentDecision.REJECT;
        })).gateFormMemberDelete(FQN, FormMemberAddress.parse(FQN), false, data, null, () -> "{}"); //$NON-NLS-1$
        assertTrue(asked.get(0).getSubtitle(), asked.get(0).getSubtitle().contains(SETTINGS_FILE));
        assertTrue(asked.get(0).getSubtitle(), asked.get(0).getSubtitle().contains("An open editor of this form")); //$NON-NLS-1$
    }

    @Test
    public void testAnUnresolvedDetachedFileIsDisclosedAsSuch()
    {
        Form form = listForm(DcsFactory.eINSTANCE.createDataCompositionSettings());
        FormMemberPreview.FormDeletePreview data = preview(form, named(form, "List"), //$NON-NLS-1$
            filedDeleter(object -> null, new ArrayList<>()));
        Map<String, Object> entry = data.detachedObjects.get(0);
        assertFalse(entry.containsKey("file")); //$NON-NLS-1$
        assertFalse(entry.containsKey("deletedFromDisk")); //$NON-NLS-1$
        assertTrue(data.boundItemsSentence(), data.boundItemsSentence().contains(
            "The file of DynamicListExtInfo.listSettings could not be resolved, so its removal cannot be confirmed")); //$NON-NLS-1$
    }

    @Test
    public void testASwappedDetachedObjectIsRefusedAndTheDisclosedFileIsTheOneNamed()
    {
        DataCompositionSettings settings = DcsFactory.eINSTANCE.createDataCompositionSettings();
        Form form = listForm(settings);
        FormAttribute list = named(form, "List"); //$NON-NLS-1$
        IFile file = settingsFile();
        IFile other = fileAt("src/CommonTemplates/Other/Template.dcss"); //$NON-NLS-1$
        List<EObject> calls = new ArrayList<>();
        DeleteMetadataTool.FormAttributeDeleter platform =
            filedDeleter(object -> object == settings ? file : other, calls);
        List<String> authorized = preview(form, list, platform).scope;

        // The extInfo now references another object, stored elsewhere.
        ((DynamicListExtInfo)list.getExtInfo()).setListSettings(DcsFactory.eINSTANCE.createDataCompositionSettings());
        try
        {
            AttributeDelete.deleteAttributeInTx(form, list, null, platform, FQN, authorized);
            fail("a swapped detached object must be refused"); //$NON-NLS-1$
        }
        catch (FormValidationException e)
        {
            assertTrue(e.json(), e.json().contains("The form changed since the preview")); //$NON-NLS-1$
            assertTrue(e.json(), e.json().contains("src/CommonTemplates/Other/Template.dcss")); //$NON-NLS-1$
            assertTrue(e.json(), e.json().contains(SETTINGS_FILE));
        }
        assertTrue("EDT's delete never ran", calls.isEmpty()); //$NON-NLS-1$

        // Back to the disclosed object: the delete runs and names exactly the disclosed file.
        ((DynamicListExtInfo)list.getExtInfo()).setListSettings(settings);
        AttributeDelete.AttributeDeleteOutcome outcome =
            AttributeDelete.deleteAttributeInTx(form, list, null, platform, FQN, authorized);
        outcome.recordDetachedFiles();
        assertEquals(List.of(file), outcome.detachedFiles);
        assertEquals(SETTINGS_FILE, outcome.detached.get(0).get("file")); //$NON-NLS-1$
    }

    /** Settings that are an attached BM object with the given id. */
    private static DataCompositionSettings attachedSettings(long id)
    {
        DataCompositionSettings settings = mock(DataCompositionSettings.class,
            withSettings().extraInterfaces(IBmObject.class));
        when(settings.eClass()).thenReturn(DcsFactory.eINSTANCE.createDataCompositionSettings().eClass());
        when(((IBmObject)settings).bmGetEngine()).thenReturn(mock(IBmEngine.class));
        when(((IBmObject)settings).bmGetId()).thenReturn(id);
        return settings;
    }

    @Test
    public void testWithoutAFileTheScopeKeysTheDetachedObjectByItsBmId()
    {
        Form form = listForm(attachedSettings(41L));
        FormAttribute list = named(form, "List"); //$NON-NLS-1$
        List<EObject> calls = new ArrayList<>();
        DeleteMetadataTool.FormAttributeDeleter platform = filedDeleter(object -> null, calls);
        List<String> authorized = preview(form, list, platform).scope;
        assertTrue(authorized.toString(), authorized.stream()
            .anyMatch(identity -> identity.endsWith("DynamicListExtInfo.listSettings[id=41]:DataCompositionSettings"))); //$NON-NLS-1$

        // Another BM object at the same feature, on an equal form (identities are names, not references).
        Form swapped = listForm(attachedSettings(42L));
        try
        {
            AttributeDelete.deleteAttributeInTx(swapped, named(swapped, "List"), null, platform, FQN, authorized); //$NON-NLS-1$
            fail("another BM object at the same feature must be refused"); //$NON-NLS-1$
        }
        catch (FormValidationException e)
        {
            assertTrue(e.json(), e.json().contains("The form changed since the preview")); //$NON-NLS-1$
            assertTrue("the refusal names the feature, not the raw id", //$NON-NLS-1$
                e.json().contains("(DynamicListExtInfo.listSettings)")); //$NON-NLS-1$
        }
        assertTrue(calls.isEmpty());
    }

    @Test
    public void testASwapToAnotherObjectAtTheSameFileIsRefused()
    {
        // A replaced object is stored at the same derived path: only its BM id tells the two apart.
        IFile file = settingsFile();
        List<EObject> calls = new ArrayList<>();
        DeleteMetadataTool.FormAttributeDeleter platform = filedDeleter(object -> file, calls);
        Form form = listForm(attachedSettings(41L));
        FormMemberPreview.FormDeletePreview data = preview(form, named(form, "List"), platform); //$NON-NLS-1$
        assertEquals(SETTINGS_FILE, data.detachedObjects.get(0).get("file")); //$NON-NLS-1$
        assertTrue(data.scope.toString(), data.scope.stream().anyMatch(identity -> identity.endsWith(
            "DynamicListExtInfo.listSettings[" + SETTINGS_FILE + " id=41]:DataCompositionSettings"))); //$NON-NLS-1$ //$NON-NLS-2$

        Form swapped = listForm(attachedSettings(42L));
        try
        {
            AttributeDelete.deleteAttributeInTx(swapped, named(swapped, "List"), null, platform, FQN, data.scope); //$NON-NLS-1$
            fail("another object at the same file must be refused"); //$NON-NLS-1$
        }
        catch (FormValidationException e)
        {
            assertTrue(e.json(), e.json().contains("The form changed since the preview")); //$NON-NLS-1$
            assertTrue("the refusal names the file", e.json().contains("(" + SETTINGS_FILE + ")")); //$NON-NLS-1$ //$NON-NLS-2$
            assertFalse("... without the raw id", e.json().contains("id=4")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        assertTrue("EDT's delete never ran", calls.isEmpty()); //$NON-NLS-1$
        assertNotNull("the attribute survives", named(swapped, "List")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    // ---- choice-parameter links EDT's cleaner drops from kept fields (review P2) ------------------

    private static FormChoiceParameterLink link(String name, String... path)
    {
        FormChoiceParameterLink link = F.createFormChoiceParameterLink();
        link.setName(name);
        link.setDatapath(path(path));
        return link;
    }

    /** Gives {@code field} an input extInfo holding {@code links}. */
    private static InputFieldExtInfo withLinks(FormItem field, FormChoiceParameterLink... links)
    {
        InputFieldExtInfo extInfo = F.createInputFieldExtInfo();
        for (FormChoiceParameterLink link : links)
        {
            extInfo.getChoiceParameterLinks().add(link);
        }
        ((FormField)field).setExtInfo(extInfo);
        return extInfo;
    }

    @Test
    public void testThePreviewDisclosesThatKeptFieldsMayLoseChoiceLinks()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        FormAttribute other = named(form, "Other"); //$NON-NLS-1$
        String noLinks = preview(form, other).boundItemsSentence();
        assertFalse("no link in the form, nothing to disclose", noLinks.contains("choice-parameter")); //$NON-NLS-1$ //$NON-NLS-2$

        // A link on the field the delete REMOVES goes with that field: still nothing to disclose.
        withLinks(item(form, "OtherField"), link("Filter.Owner", "Object")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        assertFalse(preview(form, other).boundItemsSentence().contains("choice-parameter")); //$NON-NLS-1$

        // A kept field (bound to Object) whose link points into the deleted attribute, and one elsewhere.
        withLinks(item(form, "Code"), link("Filter.Owner", "Other"), link("Filter.Kind", "Object", "Kind")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        FormMemberPreview.FormDeletePreview data = preview(form, other);
        String sentence = data.boundItemsSentence();
        assertTrue(sentence, sentence.contains("and drop the choice-parameter links of kept fields whose path " //$NON-NLS-1$
            + "points into the attribute or stops resolving - the confirmed response lists them.")); //$NON-NLS-1$
        assertEquals("the removed field + its own link; a kept field's links are disclosed, not counted", //$NON-NLS-1$
            2, data.removedAlongCount());
        assertEquals(List.of("OtherField", "Filter.Owner"), names(data.boundItems)); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals(List.of("Filter.Owner"), namesFlagged(data.boundItems, "contained")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(data.scope.toString(), data.scope.stream().anyMatch(identity ->
            identity.contains("items[OtherField]/") && identity.contains("choiceParameterLinks[Filter.Owner]"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("no kept field's link enters the scope", //$NON-NLS-1$
            data.scope.stream().anyMatch(identity -> identity.contains("items[Code]"))); //$NON-NLS-1$

        List<ConsentPreview> asked = new ArrayList<>();
        new FormMemberDelete(new DeleteMetadataTool((name, preview) ->
        {
            asked.add(preview);
            return DestructiveConsentGate.ConsentDecision.REJECT;
        })).gateFormMemberDelete(FQN, FormMemberAddress.parse(FQN), false, data, null, () -> "{}"); //$NON-NLS-1$
        assertTrue(asked.get(0).getSubtitle(), asked.get(0).getSubtitle().contains("choice-parameter links of kept fields")); //$NON-NLS-1$
    }

    @Test
    public void testTheConfirmedDeleteReportsTheChoiceLinksEdtDropped()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        FormAttribute other = named(form, "Other"); //$NON-NLS-1$
        withLinks(item(form, "OtherField"), link("Filter.Gone", "Object")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        InputFieldExtInfo code = withLinks(item(form, "Code"), //$NON-NLS-1$
            link("Filter.Owner", "Other"), link("Filter.Kind", "Object", "Kind")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        List<String> authorized = preview(form, other).scope;

        // Added after the preview: not part of the scope, so the delete runs and the drop is observed.
        InputFieldExtInfo description = withLinks(item(form, "Description"), link("Filter.Late", "Other", "Ref")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        // Emulates EDT: the bound field goes, the cleaner drops the links into 'Other' from the kept fields.
        AttributeDelete.AttributeDeleteOutcome outcome = AttributeDelete.deleteAttributeInTx(form, other, null,
            deleter(edt(), (tx, attribute) ->
            {
                EcoreUtil.remove(item(form, "OtherField")); //$NON-NLS-1$
                code.getChoiceParameterLinks().remove(0);
                description.getChoiceParameterLinks().clear();
                EcoreUtil.remove(attribute);
            }), FQN, authorized);

        assertEquals(List.of("Filter.Owner", "Filter.Late"), names(outcome.droppedLinks)); //$NON-NLS-1$ //$NON-NLS-2$
        Map<String, Object> dropped = outcome.droppedLinks.get(0);
        assertEquals("FormChoiceParameterLink", dropped.get("type")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Code", dropped.get("field")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Other", dropped.get("dataPath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Description", outcome.droppedLinks.get(1).get("field")); //$NON-NLS-1$ //$NON-NLS-2$
        assertEquals("Other.Ref", outcome.droppedLinks.get(1).get("dataPath")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse("a link EDT kept is not reported", names(outcome.entries()).contains("Filter.Kind")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the removed field's link went with it", //$NON-NLS-1$
            namesFlagged(outcome.removed, "contained").contains("Filter.Gone")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(names(outcome.droppedLinks).contains("Filter.Gone")); //$NON-NLS-1$
        assertTrue(names(outcome.entries()).containsAll(List.of("Filter.Owner", "Filter.Late"))); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue(outcome.unbound.isEmpty());
        String message = outcome.describe();
        assertTrue(message, message.contains(
            "2 choice-parameter link(s) dropped from kept fields (Filter.Owner, Filter.Late)")); //$NON-NLS-1$
    }

    @Test
    public void testALinkBelongsToTheFieldHoldingItEvenAnUnnamedOne()
    {
        Form form = itemForm("Object"); //$NON-NLS-1$
        FormAttribute other = named(form, "Other"); //$NON-NLS-1$
        // The removed field sits unnamed in a named group the delete keeps.
        FormItem removedField = item(form, "OtherField"); //$NON-NLS-1$
        FormGroup group = F.createFormGroup();
        group.setName("Group"); //$NON-NLS-1$
        form.getItems().add(group);
        group.getItems().add(removedField);
        withLinks(removedField, link("Filter.Gone", "Object")); //$NON-NLS-1$ //$NON-NLS-2$
        removedField.setName(null);
        // The kept field is unnamed and loses its link to the cleaner.
        FormItem keptField = item(form, "Description"); //$NON-NLS-1$
        InputFieldExtInfo kept = withLinks(keptField, link("Filter.Late", "Other")); //$NON-NLS-1$ //$NON-NLS-2$
        keptField.setName(null);
        List<String> authorized = preview(form, other).scope;

        AttributeDelete.AttributeDeleteOutcome outcome = AttributeDelete.deleteAttributeInTx(form, other, null,
            deleter(edt(), (tx, attribute) ->
            {
                EcoreUtil.remove(removedField);
                kept.getChoiceParameterLinks().clear();
                EcoreUtil.remove(attribute);
            }), FQN, authorized);

        assertEquals(List.of("Filter.Late"), names(outcome.droppedLinks)); //$NON-NLS-1$
        assertFalse("an unnamed field has no name to report", outcome.droppedLinks.get(0).containsKey("field")); //$NON-NLS-1$ //$NON-NLS-2$
        assertTrue("the removed field's link went with it, not dropped from its group", //$NON-NLS-1$
            namesFlagged(outcome.removed, "contained").contains("Filter.Gone")); //$NON-NLS-1$ //$NON-NLS-2$
        assertFalse(names(outcome.removed).contains("Filter.Late")); //$NON-NLS-1$
    }

    // ---- the service seam ----------------------------------------------------------------------

    @Test
    public void testAnUnavailableServiceRefusesInsteadOfFallingBack()
    {
        DeleteMetadataTool tool = new DeleteMetadataTool((name, preview) -> DestructiveConsentGate.ConsentDecision.ALLOW);
        tool.withFormAttributeDeleters(() -> null);
        List<IStatus> logged = new ArrayList<>();
        RefusalsTestAccess.setSink(logged::add);
        try
        {
            try
            {
                new FormMemberDelete(tool).requireAttributeDeleter(FQN);
                fail("an unavailable service must refuse, never fall back to an own predictor or EcoreUtil.remove"); //$NON-NLS-1$
            }
            catch (FormValidationException e)
            {
                assertTrue(e.json(), e.json().contains("\"success\":false")); //$NON-NLS-1$
                assertTrue(e.json(), e.json().contains("is unavailable, so nothing was changed")); //$NON-NLS-1$
                assertTrue(e.json(), e.json().contains(FQN));
            }
            FormMemberPreview.FormDeletePreview attribute = new FormMemberPreview.FormDeletePreview();
            attribute.attribute = true;
            try
            {
                new FormMemberDelete(tool).attributeDeleterFor(attribute, FQN);
                fail("the confirm path refuses the same way"); //$NON-NLS-1$
            }
            catch (FormValidationException e)
            {
                assertTrue(e.json(), e.json().contains("is unavailable")); //$NON-NLS-1$
            }
        }
        finally
        {
            RefusalsTestAccess.setSink(null);
        }
        // An expected refusal, not a failure: no ERROR (the injection failure behind it is logged where caught).
        assertEquals(2, logged.size());
        for (IStatus status : logged)
        {
            assertEquals(status.getMessage(), IStatus.INFO, status.getSeverity());
            assertNull(status.getException());
            assertTrue(status.getMessage(), status.getMessage().contains("form-attribute delete is unavailable")); //$NON-NLS-1$
        }
    }

    @Test
    public void testANonAttributeMemberNeverConsultsTheService()
    {
        AtomicInteger asked = new AtomicInteger();
        DeleteMetadataTool tool = new DeleteMetadataTool((name, preview) -> DestructiveConsentGate.ConsentDecision.ALLOW);
        tool.withFormAttributeDeleters(() ->
        {
            asked.incrementAndGet();
            return null;
        });
        FormMemberPreview.FormDeletePreview field = new FormMemberPreview.FormDeletePreview();
        field.found = true;
        field.type = "FormField"; //$NON-NLS-1$
        assertNull(new FormMemberDelete(tool).attributeDeleterFor(field, "Catalog.Catalog.Form.ItemForm.Field.Code")); //$NON-NLS-1$
        assertEquals("an item / command / handler delete keeps its own path", 0, asked.get()); //$NON-NLS-1$
        assertEquals("", field.boundItemsSentence()); //$NON-NLS-1$
    }
}
