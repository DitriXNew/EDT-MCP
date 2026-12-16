/** Copyright (c) 2026 DitriX */
package com.ditrix.edt.mcp.server.utils;

import java.util.function.Supplier;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupportProvider;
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
import com._1c.g5.wiring.ServiceAccess;

/** Form-attribute spreadsheet identity, native BM loading and external-property attachment. */
public final class SpreadsheetContentTarget
{
    private static final String ATTRIBUTE_2 = "Attribute '"; //$NON-NLS-1$

    private SpreadsheetContentTarget() { }

    /** Only this detached identity crosses preparation / read / write transaction boundaries. */
    public record Identity(long formId, FormElementWriter.FormMemberRef member, String fqn) { }

    /** Transaction-local content plus the identity to export after commit. */
    public record WriteTarget(SpreadsheetDocument document, String exportFqn) { }

    public static Identity resolve(MetadataScope scope, String fqn)
    {
        if (FormAddress.isNestedForm(MetadataTypeUtils.normalizeFqn(fqn)))
            throw Refusals.argument(FormAddress.notSupportedYet("template_content"));
        var member = FormMemberAddress.parse(fqn);
        if (member == null || member.isAttributeColumn() || member.isItemLevel()
            || FormKindTokens.kindForToken(member.kindToken) != FormElementWriter.Kind.ATTRIBUTE)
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
        EObject found = FormMemberLookup.findFormAttribute(contentForm, target.member.name);
        if (!(found instanceof FormAttribute attribute) || found.eIsProxy())
            throw Refusals.argument(ATTRIBUTE_2 + target.fqn
                + "' was not found; use get_metadata_details to find its programmatic Name."); //$NON-NLS-1$
        var type = attribute.getValueType();
        if (type == null || type.getTypes().size() != 1
            || !"SpreadsheetDocument".equals(McoreUtil.getTypeName(type.getTypes().get(0))) //$NON-NLS-1$
            || !(attribute.getExtInfo() instanceof SpreadsheetDocumentExtInfo info) || info.eIsProxy())
            throw Refusals.argument(ATTRIBUTE_2 + target.fqn
                + "' must have the single SpreadsheetDocument type and its ext-info; " //$NON-NLS-1$
                + "use modify_metadata with properties.valueType to select SpreadsheetDocument."); //$NON-NLS-1$
        if (write && attribute.getAdopted() != null)
            throw Refusals.argument(ATTRIBUTE_2 + target.fqn
                + "' is inherited from a base form; create a local SpreadsheetDocument attribute " //$NON-NLS-1$
                + "in this extension before editing its content."); //$NON-NLS-1$
        return info;
    }

    /** Resolve in the caller's BM boundary; an absent external property stays absent on reads. */
    public static SpreadsheetDocument document(SpreadsheetDocumentExtInfo info, IBmTransaction tx,
        IDtProject project, ITopObjectFqnGenerator names, String fqn)
    {
        return document(info, tx, names, fqn, () -> spreadsheetFile(info, project, fqn));
    }

    static SpreadsheetDocument document(SpreadsheetDocumentExtInfo info, IBmTransaction tx,
        ITopObjectFqnGenerator names, String fqn, Supplier<IFile> fileLookup)
    {
        EObject content = info.getSpreadsheetData();
        if (content != null && !content.eIsProxy()) return requireDocument(content, fqn);

        // FormImplicitRefInferrer installs an EObject proxy even when SpreadsheetData does not exist.
        // Resolve by EDT's generated identity before distinguishing absence from a failed import.
        String contentFqn = contentFqn(info, names, fqn);
        if (content != null)
        {
            var uri = ((InternalEObject)content).eProxyURI();
            if (uri == null || uri.fragment() == null || !BmUriUtil.isTopObjectUri(uri)
                || !contentFqn.equals(BmUriUtil.extractTopObjectFqn(uri))
                || info.bmGetEngine() != null
                    && !info.bmGetEngine().getId().equals(BmUriUtil.extractNamespace(uri)))
                throw Refusals.state("SpreadsheetData of '" + fqn //$NON-NLS-1$
                    + "' has an unexpected resource reference; reload its project with clean_project and retry."); //$NON-NLS-1$
        }
        EObject registered = tx.getTopObjectByFqn(contentFqn);
        if (registered != null) return requireDocument(registered, fqn);
        IFile file = fileLookup.get();
        if (file == null)
            throw Refusals.state("Cannot locate SpreadsheetData of '" + fqn //$NON-NLS-1$
                + "'; wait for project initialization, then use clean_project and retry."); //$NON-NLS-1$
        // A file not imported into BM must never be replaced with an empty spreadsheet.
        var location = file.getLocation();
        if (file.exists() || location != null && location.toFile().exists())
            throw Refusals.state("SpreadsheetData resource '" + file.getFullPath() + "' of '" + fqn //$NON-NLS-1$ //$NON-NLS-2$
                + "' exists but could not be loaded; use get_project_errors to diagnose its import, " //$NON-NLS-1$
                + "fix the resource, then reload with clean_project and retry."); //$NON-NLS-1$
        if (location == null)
            throw Refusals.state("Cannot verify absence of SpreadsheetData of '" + fqn //$NON-NLS-1$
                + "'; use a loaded local project, then reload with clean_project and retry."); //$NON-NLS-1$
        return null;
    }

    private static SpreadsheetDocument requireDocument(EObject content, String fqn)
    {
        if (!content.eIsProxy() && content instanceof SpreadsheetDocument document) return document;
        throw Refusals.state("SpreadsheetData of '" + fqn //$NON-NLS-1$
            + "' is not a loaded SpreadsheetDocument; use get_project_errors, " //$NON-NLS-1$
            + "then reload the project with clean_project and retry."); //$NON-NLS-1$
    }

    private static IFile spreadsheetFile(SpreadsheetDocumentExtInfo info, IDtProject project, String fqn)
    {
        var provider = ServiceAccess.get(IProjectFileSystemSupportProvider.class);
        var files = project == null || provider == null ? null : provider.getProjectFileSystemSupport(project);
        if (files == null)
            throw Refusals.state("Cannot locate SpreadsheetData of '" + fqn //$NON-NLS-1$
                + "': EDT file-system services are unavailable; wait for project initialization and retry."); //$NON-NLS-1$
        return files.getFile(info, FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA);
    }

    private static String contentFqn(SpreadsheetDocumentExtInfo info, ITopObjectFqnGenerator names, String fqn)
    {
        String contentFqn = names == null ? null : names.generateExternalPropertyFqn(info,
            FormPackage.Literals.SPREADSHEET_DOCUMENT_EXT_INFO__SPREADSHEET_DATA);
        if (contentFqn == null || contentFqn.isBlank())
            throw Refusals.state("Cannot generate SpreadsheetData FQN for '" + fqn //$NON-NLS-1$
                + "'; wait for EDT initialization and retry."); //$NON-NLS-1$
        return contentFqn;
    }

    public static WriteTarget create(SpreadsheetDocumentExtInfo info, IBmTransaction tx,
        IDtProject project, ITopObjectFqnGenerator names, String fqn)
    {
        return create(info, tx, project, names, fqn, SheetFactory::createInteractiveSpreadsheetDocument,
            () -> spreadsheetFile(info, project, fqn));
    }

    static WriteTarget create(SpreadsheetDocumentExtInfo info, IBmTransaction tx,
        IDtProject project, ITopObjectFqnGenerator names, String fqn,
        java.util.function.Function<IDtProject, SpreadsheetDocument> factory, Supplier<IFile> fileLookup)
    {
        SpreadsheetDocument existing = document(info, tx, names, fqn, fileLookup);
        if (existing != null) return new WriteTarget(existing, exportFqn(existing, fqn));
        if (project == null || names == null)
            throw Refusals.state("Cannot create SpreadsheetData for '" + fqn //$NON-NLS-1$
                + "': project/FQN services are unavailable; wait for EDT initialization and retry."); //$NON-NLS-1$
        // Same as OpenMoxelEditorByLinkComponent: interactive document, no templateMode override.
        SpreadsheetDocument document = factory.apply(project);
        // External properties require reference -> generated FQN -> attach, as in DcsSchemaContent.
        info.setSpreadsheetData(document);
        String contentFqn = contentFqn(info, names, fqn);
        tx.attachTopObject((IBmObject)document, contentFqn);
        // A freshly attached object's bmGetFqn() may assert before commit; carry the generated FQN.
        return new WriteTarget(document, contentFqn);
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
