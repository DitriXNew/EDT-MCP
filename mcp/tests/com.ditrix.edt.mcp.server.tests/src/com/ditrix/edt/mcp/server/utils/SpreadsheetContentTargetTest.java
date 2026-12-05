/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.InternalEObject;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.form.model.FormFactory;
import com._1c.g5.v8.dt.form.model.FormPackage;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.metadata.mdclass.CommonForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.moxel.MoxelFactory;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;

public class SpreadsheetContentTargetTest
{
    private static final String FQN = "CommonForm.Форма.Attribute.Таблица"; //$NON-NLS-1$

    private static SpreadsheetContentTarget.Identity target()
    {
        return new SpreadsheetContentTarget.Identity(17L, FormElementWriter.parse(FQN), FQN);
    }

    private static com._1c.g5.v8.dt.form.model.Form form()
    {
        var form = FormFactory.eINSTANCE.createForm();
        var attr = FormFactory.eINSTANCE.createFormAttribute();
        attr.setName("Таблица"); //$NON-NLS-1$
        var td = McoreFactory.eINSTANCE.createTypeDescription();
        var type = McoreFactory.eINSTANCE.createType();
        type.setName("SpreadsheetDocument"); //$NON-NLS-1$
        td.getTypes().add(type);
        attr.setValueType(td);
        attr.setExtInfo(FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo());
        form.getAttributes().add(attr);
        return form;
    }

    @Test
    public void commonAndOwnedIdentitiesResolveBilingualKindsAndProgrammaticNames()
    {
        var config = MdClassFactory.eINSTANCE.createConfiguration();
        CommonForm common = mock(CommonForm.class,
            withSettings().extraInterfaces(IBmObject.class, InternalEObject.class));
        when(common.getName()).thenReturn("Форма"); //$NON-NLS-1$
        when(((IBmObject)common).bmGetId()).thenReturn(17L);
        config.getCommonForms().add(common);
        var owner = MdClassFactory.eINSTANCE.createCatalog();
        owner.setName("Товары"); //$NON-NLS-1$
        var owned = mock(com._1c.g5.v8.dt.metadata.mdclass.CatalogForm.class,
            withSettings().extraInterfaces(IBmObject.class, InternalEObject.class));
        when(owned.getName()).thenReturn("Форма"); //$NON-NLS-1$
        when(((IBmObject)owned).bmGetId()).thenReturn(18L);
        owner.getForms().add(owned);
        config.getCatalogs().add(owner);
        var scope = MetadataScope.ofConfiguration(config);
        for (String fqn : new String[] {FQN, "ОбщаяФорма.Форма.Реквизит.Таблица"}) //$NON-NLS-1$
            assertEquals(17L, SpreadsheetContentTarget.resolve(scope, fqn).formId());
        for (String fqn : new String[] {"Catalog.Товары.Form.Форма.Attribute.Таблица", //$NON-NLS-1$
            "Справочник.Товары.Форма.Форма.Реквизит.Таблица"}) //$NON-NLS-1$
            assertEquals(18L, SpreadsheetContentTarget.resolve(scope, fqn).formId());
        assertThrows(IllegalArgumentException.class,
            () -> SpreadsheetContentTarget.resolve(scope, "CommonForm.Synonym.Attribute.Таблица")); //$NON-NLS-1$
        for (String bad : new String[] {"CommonForm.Форма.Field.Таблица", //$NON-NLS-1$
            FQN + ".Column.X", "Catalog.Товары.Template.X", "CommonForm.Missing.Attribute.A"}) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            assertThrows(bad, IllegalArgumentException.class, () -> SpreadsheetContentTarget.resolve(scope, bad));
    }

    @Test
    public void missingReadDoesNotCreateOrChangeAdoptedContent()
    {
        var form = form();
        form.getAttributes().get(0).setAdopted(true);
        var before = org.eclipse.emf.ecore.util.EcoreUtil.copy(form);
        var info = SpreadsheetContentTarget.attribute(form, target(), false);
        assertNull(SpreadsheetContentTarget.document(info, mock(IBmTransaction.class), names(info), FQN,
            SpreadsheetContentTargetTest::absentFile));
        assertTrue(org.eclipse.emf.ecore.util.EcoreUtil.equals(before, form));
        assertThrows(IllegalArgumentException.class, () -> SpreadsheetContentTarget.attribute(form, target(), true));
    }

    @Test
    public void localAttributeInAdoptedFormRemainsWritable()
    {
        var form = form();
        form.setAdopted(true);
        assertNotNull(SpreadsheetContentTarget.attribute(form, target(), true));
    }

    @Test
    public void disappearanceRetypingCompositeAndMissingExtInfoAreRefused()
    {
        var tx = mock(IBmTransaction.class);
        assertThrows(IllegalArgumentException.class, () -> SpreadsheetContentTarget.formInTransaction(tx, target()));
        var form = form();
        var attribute = form.getAttributes().get(0);
        var info = attribute.getExtInfo();
        attribute.setExtInfo(null);
        assertThrows(IllegalArgumentException.class, () -> SpreadsheetContentTarget.attribute(form, target(), true));
        attribute.setExtInfo(info);
        var type = attribute.getValueType().getTypes().get(0);
        attribute.getValueType().getTypes().clear();
        assertThrows(IllegalArgumentException.class, () -> SpreadsheetContentTarget.attribute(form, target(), true));
        attribute.getValueType().getTypes().add(type);
        var other = McoreFactory.eINSTANCE.createType();
        other.setName("String"); //$NON-NLS-1$
        attribute.getValueType().getTypes().add(other);
        assertThrows(IllegalArgumentException.class, () -> SpreadsheetContentTarget.attribute(form, target(), true));
        form.getAttributes().clear();
        assertThrows(IllegalArgumentException.class, () -> SpreadsheetContentTarget.attribute(form, target(), false));
    }

    @Test
    public void unresolvedResourceIsNeverOverwritten()
    {
        var info = FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var proxy = absentProxy();
        info.setSpreadsheetData(proxy);
        var tx = mock(IBmTransaction.class);
        var file = mock(IFile.class);
        when(file.exists()).thenReturn(true);
        var error = assertThrows(IllegalStateException.class, () -> SpreadsheetContentTarget.create(info, tx,
            mock(IDtProject.class), names(info), FQN, p -> { throw new AssertionError(); }, () -> file));
        assertTrue(error.getMessage(), error.getMessage().contains("get_project_errors")); //$NON-NLS-1$
        assertTrue(error.getMessage(), error.getMessage().contains(FQN));
        assertSame(proxy, info.getSpreadsheetData());
        verify(tx, never()).attachTopObject(any(), anyString());
    }

    @Test
    public void nativeCreationAttachesExactlyOnceUnderExternalPropertyFqn()
    {
        var info = FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var tx = mock(IBmTransaction.class);
        var names = mock(ITopObjectFqnGenerator.class);
        var project = mock(IDtProject.class);
        var document = registeredDocument();
        when(names.generateExternalPropertyFqn(info,
            FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA)).thenReturn("Sheet.resource"); //$NON-NLS-1$
        assertSame(document, SpreadsheetContentTarget.create(info, tx, project, names, FQN, p -> document,
            SpreadsheetContentTargetTest::absentFile).document());
        assertSame(document, info.getSpreadsheetData());
        assertSame(document, SpreadsheetContentTarget.create(info, tx, project, names, FQN,
            p -> { throw new AssertionError("must not recreate"); }, () -> null).document()); //$NON-NLS-1$
        verify(tx, times(1)).attachTopObject((IBmObject)document, "Sheet.resource"); //$NON-NLS-1$
        verify(document, never()).setTemplateMode(anyBoolean());
    }

    @Test
    public void freshContentIsLinkedBeforeFqnGenerationAndAttachWithoutReadingItsBmFqn()
    {
        var info = spy(FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo());
        var tx = mock(IBmTransaction.class);
        var names = names(info);
        var document = mock(SpreadsheetDocument.class,
            withSettings().extraInterfaces(IBmObject.class, InternalEObject.class));
        when(((IBmObject)document).bmGetId()).thenReturn(19L);
        when(((IBmObject)document).bmIsTop()).thenReturn(true);
        when(((IBmObject)document).bmGetFqn()).thenThrow(new AssertionError("not committed yet")); //$NON-NLS-1$
        doAnswer(call -> {
            assertSame(document, info.getSpreadsheetData());
            return null;
        }).when(tx).attachTopObject((IBmObject)document, "Sheet.resource"); //$NON-NLS-1$

        var created = SpreadsheetContentTarget.create(info, tx, mock(IDtProject.class), names, FQN,
            p -> document, SpreadsheetContentTargetTest::absentFile);
        assertSame(document, created.document());
        assertEquals("Sheet.resource", created.exportFqn()); //$NON-NLS-1$
        var order = inOrder(info, names, tx);
        // The absence probe has its own FQN lookup before the new document exists.
        order.verify(names).generateExternalPropertyFqn(info,
            FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA);
        order.verify(info).setSpreadsheetData(document);
        order.verify(names).generateExternalPropertyFqn(info,
            FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA);
        order.verify(tx).attachTopObject((IBmObject)document, created.exportFqn());
        verify((IBmObject)document, never()).bmGetFqn();
    }

    private static SpreadsheetDocument registeredDocument()
    {
        var document = mock(SpreadsheetDocument.class,
            withSettings().extraInterfaces(IBmObject.class, InternalEObject.class));
        when(((IBmObject)document).bmGetId()).thenReturn(19L);
        when(((IBmObject)document).bmIsTop()).thenReturn(true);
        when(((IBmObject)document).bmGetFqn()).thenReturn("Sheet.resource"); //$NON-NLS-1$
        return document;
    }

    private static org.eclipse.emf.ecore.EObject absentProxy()
    {
        var proxy = EcoreFactory.eINSTANCE.createEObject();
        ((InternalEObject)proxy).eSetProxyURI(BmUriUtil.createTopBmObjectUri("test", "Sheet.resource")); //$NON-NLS-1$ //$NON-NLS-2$
        return proxy;
    }

    private static ITopObjectFqnGenerator names(com._1c.g5.v8.dt.form.model.SpreadsheetDocumentExtInfo info)
    {
        var names = mock(ITopObjectFqnGenerator.class);
        when(names.generateExternalPropertyFqn(info,
            FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA)).thenReturn("Sheet.resource"); //$NON-NLS-1$
        return names;
    }

    private static IFile absentFile()
    {
        var file = mock(IFile.class);
        var path = mock(org.eclipse.core.runtime.IPath.class);
        var diskFile = mock(java.io.File.class);
        when(file.getLocation()).thenReturn(path);
        when(path.toFile()).thenReturn(diskFile);
        return file;
    }

    @Test
    public void inferredGenericProxyIsEmptyOnlyWhenBmAndNativeFileAreAbsent()
    {
        var info = FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var proxy = absentProxy();
        info.setSpreadsheetData(proxy);
        var tx = mock(IBmTransaction.class);
        var file = absentFile();
        assertNull(SpreadsheetContentTarget.document(info, tx, names(info), FQN, () -> file));
        assertSame(proxy, info.getSpreadsheetData());
        verify(tx).getTopObjectByFqn("Sheet.resource"); //$NON-NLS-1$
        verify(tx, never()).attachTopObject(any(), anyString());
        verify(tx, never()).commit();
    }

    @Test
    public void inferredGenericProxyCanBeMaterializedOnceWithoutOpeningAnEditor()
    {
        var info = FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        info.setSpreadsheetData(absentProxy());
        var tx = mock(IBmTransaction.class);
        var names = names(info);
        var file = absentFile();
        var document = registeredDocument();
        var project = mock(IDtProject.class);
        assertSame(document, SpreadsheetContentTarget.create(info, tx, project, names, FQN,
            p -> document, () -> file).document());
        assertSame(document, SpreadsheetContentTarget.create(info, tx, project, names, FQN,
            p -> { throw new AssertionError(); }, () -> file).document());
        assertSame(document, info.getSpreadsheetData());
        verify(tx, times(1)).attachTopObject((IBmObject)document, "Sheet.resource"); //$NON-NLS-1$
        verify(document, never()).setTemplateMode(anyBoolean());
    }

    @Test
    public void lazyRegisteredDocumentLoadsByNativeFqnWithoutChangingTheReference()
    {
        var info = FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var proxy = absentProxy();
        info.setSpreadsheetData(proxy);
        var tx = mock(IBmTransaction.class);
        var document = registeredDocument();
        when(tx.getTopObjectByFqn("Sheet.resource")).thenReturn((IBmObject)document); //$NON-NLS-1$
        assertSame(document, SpreadsheetContentTarget.document(info, tx, names(info), FQN,
            () -> { throw new AssertionError("BM content does not require a file probe"); })); //$NON-NLS-1$
        assertSame(proxy, info.getSpreadsheetData());
        assertSame(document, SpreadsheetContentTarget.create(info, tx, mock(IDtProject.class), names(info), FQN,
            p -> { throw new AssertionError(); }, () -> null).document());
        info.setSpreadsheetData(null);
        assertSame(document, SpreadsheetContentTarget.document(info, tx, names(info), FQN,
            () -> { throw new AssertionError(); }));
        assertNull(info.getSpreadsheetData());
        verify(tx, never()).attachTopObject(any(), anyString());
    }

    @Test
    public void unavailableLookupOrUnexpectedProxyCannotBeTreatedAsAbsence()
    {
        var info = FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        var proxy = absentProxy();
        info.setSpreadsheetData(proxy);
        var tx = mock(IBmTransaction.class);
        assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.document(info, tx, null, FQN, () -> null));
        assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.document(info, tx, names(info), FQN, () -> null));
        assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.document(info, tx, names(info), FQN, () -> mock(IFile.class)));
        ((InternalEObject)proxy).eSetProxyURI(URI.createURI("bm:/missing")); //$NON-NLS-1$
        assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.document(info, tx, names(info), FQN, () -> mock(IFile.class)));
        ((InternalEObject)proxy).eSetProxyURI(BmUriUtil.createTopBmObjectUri("test", "Other.resource")); //$NON-NLS-1$ //$NON-NLS-2$
        assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.document(info, tx, names(info), FQN, () -> mock(IFile.class)));
        assertSame(proxy, info.getSpreadsheetData());
        verify(tx, never()).attachTopObject(any(), anyString());
    }

    @Test
    public void unimportedFileIsProtectedEvenWhenWorkspaceDoesNotSeeIt()
    {
        var info = FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        info.setSpreadsheetData(absentProxy());
        var tx = mock(IBmTransaction.class);
        var file = absentFile();
        when(file.getLocation().toFile().exists()).thenReturn(true);
        assertFalse(file.exists());
        var error = assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.create(info, tx, mock(IDtProject.class), names(info), FQN,
                p -> { throw new AssertionError(); }, () -> file));
        assertTrue(error.getMessage(), error.getMessage().contains("clean_project")); //$NON-NLS-1$
        assertTrue(info.getSpreadsheetData().eIsProxy());
        verify(tx, never()).attachTopObject(any(), anyString());
    }

    @Test
    public void registeredProxyOrWrongResourceTypeCannotBeOverwritten()
    {
        var info = FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        info.setSpreadsheetData(absentProxy());
        var tx = mock(IBmTransaction.class);
        var wrong = mock(IBmObject.class);
        when(tx.getTopObjectByFqn("Sheet.resource")).thenReturn(wrong); //$NON-NLS-1$
        assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.document(info, tx, names(info), FQN, () -> mock(IFile.class)));
        when(wrong.eIsProxy()).thenReturn(true);
        assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.create(info, tx, mock(IDtProject.class), names(info), FQN,
                p -> { throw new AssertionError(); }, () -> mock(IFile.class)));
        verify(tx, never()).attachTopObject(any(), anyString());
    }

    @Test
    public void missingServicesAndExportIdentityFailBeforeAttachment()
    {
        var info = FormFactory.eINSTANCE.createSpreadsheetDocumentExtInfo();
        assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.create(info, mock(IBmTransaction.class), null, null, FQN));
        assertNull(info.getSpreadsheetData());
        assertThrows(IllegalStateException.class,
            () -> SpreadsheetContentTarget.exportFqn(MoxelFactory.eINSTANCE.createSpreadsheetDocument(), FQN));
        var resource = mock(SpreadsheetDocument.class,
            withSettings().extraInterfaces(IBmObject.class, InternalEObject.class));
        when(((IBmObject)resource).bmGetId()).thenReturn(19L);
        when(((IBmObject)resource).bmIsTop()).thenReturn(true);
        when(((IBmObject)resource).bmGetFqn()).thenReturn("Sheet.resource"); //$NON-NLS-1$
        assertEquals("Sheet.resource", SpreadsheetContentTarget.exportFqn(resource, FQN)); //$NON-NLS-1$
    }
}
