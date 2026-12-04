/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.core.platform.IDtProject;
import com._1c.g5.v8.dt.form.model.FormAttribute;
import com._1c.g5.v8.dt.form.model.FormPackage;
import com._1c.g5.v8.dt.form.model.SpreadsheetDocumentExtInfo;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.moxel.SpreadsheetDocument;
import com._1c.g5.v8.dt.moxel.sheet.SheetFactory;

/** Form-attribute spreadsheet identity and native external-property attachment, without file IO. */
public final class SpreadsheetContentTarget
{
    private SpreadsheetContentTarget() { }

    /** Only this detached identity crosses preparation / read / write transaction boundaries. */
    public record Identity(long formId, FormElementWriter.FormMemberRef member, String fqn) { }

    public static Identity resolve(MetadataScope scope, String fqn)
    {
        var member = FormElementWriter.parse(fqn);
        if (member == null || member.isAttributeColumn() || member.isItemLevel()
            || FormElementWriter.kindForToken(member.kindToken) != FormElementWriter.Kind.ATTRIBUTE)
            throw Refusals.argument("'" + fqn + "' must address a top-level form Attribute: " //$NON-NLS-1$ //$NON-NLS-2$
                + "CommonForm.Name.Attribute.Name or Type.Owner.Form.Name.Attribute.Name."); //$NON-NLS-1$
        String hint = scope.addressingHint(fqn);
        if (!hint.isEmpty()) throw Refusals.argument("'" + fqn + "' cannot be addressed." + hint); //$NON-NLS-1$ //$NON-NLS-2$
        MdObject form = FormStructureReader.resolveMdForm(scope, member.formPath);
        if (!(form instanceof BasicForm) || form.eIsProxy() || !(form instanceof IBmObject bm)
            || bm.bmGetId() == IBmObject.BM_NULL_ID)
            throw Refusals.argument("Form '" + member.formPath //$NON-NLS-1$
                + "' is not loaded; use get_metadata_objects to find its programmatic Name and retry."); //$NON-NLS-1$
        return new Identity(bm.bmGetId(), member, MetadataTypeUtils.toCanonicalEnglishFqn(fqn));
    }

    public static MdObject formInTransaction(IBmTransaction tx, Identity target)
    {
        Object current = tx.getObjectById(target.formId);
        if (!(current instanceof BasicForm) || !(current instanceof MdObject form) || form.eIsProxy())
            throw Refusals.argument("Form of '" + target.fqn //$NON-NLS-1$
                + "' disappeared; re-read its FQN with get_metadata_objects and retry."); //$NON-NLS-1$
        return form;
    }

    public static EObject contentForm(MdObject form, String fqn)
    {
        EObject content = FormElementWriter.getEditableForm(form);
        if (content == null || content.eIsProxy())
            throw Refusals.argument("Form content of '" + fqn //$NON-NLS-1$
                + "' is unavailable; open the managed form in EDT and retry."); //$NON-NLS-1$
        return content;
    }

    public static SpreadsheetDocumentExtInfo attribute(EObject contentForm, Identity target, boolean write)
    {
        EObject found = FormElementWriter.findFormAttribute(contentForm, target.member.name);
        if (!(found instanceof FormAttribute attribute) || found.eIsProxy())
            throw Refusals.argument("Attribute '" + target.fqn //$NON-NLS-1$
                + "' was not found; use get_metadata_details to find its programmatic Name."); //$NON-NLS-1$
        var type = attribute.getValueType();
        if (type == null || type.getTypes().size() != 1
            || !"SpreadsheetDocument".equals(McoreUtil.getTypeName(type.getTypes().get(0))) //$NON-NLS-1$
            || !(attribute.getExtInfo() instanceof SpreadsheetDocumentExtInfo info) || info.eIsProxy())
            throw Refusals.argument("Attribute '" + target.fqn //$NON-NLS-1$
                + "' must have the single SpreadsheetDocument type and its ext-info; " //$NON-NLS-1$
                + "use modify_metadata with properties.valueType to select SpreadsheetDocument."); //$NON-NLS-1$
        if (write && attribute.getAdopted() != null)
            throw Refusals.argument("Attribute '" + target.fqn //$NON-NLS-1$
                + "' is inherited from a base form; create a local SpreadsheetDocument attribute " //$NON-NLS-1$
                + "in this extension before editing its content."); //$NON-NLS-1$
        return info;
    }

    /** A missing resource stays absent on reads. A proxy is never replaced with an empty document. */
    public static SpreadsheetDocument document(SpreadsheetDocumentExtInfo info, String fqn)
    {
        EObject content = info.getSpreadsheetData();
        if (content == null) return null;
        if (content.eIsProxy() || !(content instanceof SpreadsheetDocument document))
            throw Refusals.argument("SpreadsheetData of '" + fqn //$NON-NLS-1$
                + "' could not be loaded; open the attribute's spreadsheet in EDT and retry."); //$NON-NLS-1$
        return document;
    }

    public static SpreadsheetDocument create(SpreadsheetDocumentExtInfo info, IBmTransaction tx,
        IDtProject project, ITopObjectFqnGenerator names, String fqn)
    {
        return create(info, tx, project, names, fqn, SheetFactory::createInteractiveSpreadsheetDocument);
    }

    static SpreadsheetDocument create(SpreadsheetDocumentExtInfo info, IBmTransaction tx,
        IDtProject project, ITopObjectFqnGenerator names, String fqn,
        java.util.function.Function<IDtProject, SpreadsheetDocument> factory)
    {
        SpreadsheetDocument existing = document(info, fqn);
        if (existing != null) return existing;
        if (project == null || names == null)
            throw Refusals.state("Cannot create SpreadsheetData for '" + fqn //$NON-NLS-1$
                + "': project/FQN services are unavailable; wait for EDT initialization and retry."); //$NON-NLS-1$
        String contentFqn = names.generateExternalPropertyFqn(info,
            FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA);
        if (contentFqn == null || contentFqn.isBlank())
            throw Refusals.state("Cannot generate SpreadsheetData FQN for '" + fqn //$NON-NLS-1$
                + "'; wait for EDT initialization and retry."); //$NON-NLS-1$
        // Same as OpenMoxelEditorByLinkComponent: interactive document, no templateMode override.
        SpreadsheetDocument document = factory.apply(project);
        tx.attachTopObject((IBmObject)document, contentFqn);
        info.setSpreadsheetData(document);
        return document;
    }

    /** Every resource must have its own export identity before the transaction commits. */
    public static String exportFqn(EObject object, String fqn)
    {
        if (object instanceof IBmObject bm && bm.bmGetId() != IBmObject.BM_NULL_ID && bm.bmIsTop()
            && bm.bmGetFqn() != null && !bm.bmGetFqn().isBlank()) return bm.bmGetFqn();
        throw Refusals.state("Cannot resolve the content resource to export for '" + fqn //$NON-NLS-1$
            + "'; open the form in EDT and retry."); //$NON-NLS-1$
    }
}
