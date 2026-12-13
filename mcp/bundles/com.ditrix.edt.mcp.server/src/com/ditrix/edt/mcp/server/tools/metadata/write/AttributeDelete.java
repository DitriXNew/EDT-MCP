/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.collectRemovedMembers;
import static com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.collectRemovedObjects;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IFile;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.util.EcoreUtil;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.form.model.FormChoiceParameterLink;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.DetachedFileState;
import com.ditrix.edt.mcp.server.tools.metadata.write.DeleteMetadataService.FormAttributeDeleter;
import com.ditrix.edt.mcp.server.tools.metadata.write.FormMemberPreview.FormDeletePreview;
import com.ditrix.edt.mcp.server.utils.EdtAccess;
import com.ditrix.edt.mcp.server.utils.FormAttributeDeletion;
import com.ditrix.edt.mcp.server.utils.FormRootExtInfo;
import com.ditrix.edt.mcp.server.utils.FormElementWriter;
import com.ditrix.edt.mcp.server.utils.FormValidationException;
import com.ditrix.edt.mcp.server.utils.PersistedContents;

/** Plans and applies form attribute deletion, including bindings and detached files. */
public final class AttributeDelete
{
    private AttributeDelete()
    {
    }

    /** The production deleter: EDT's designer delete, items bound to the attribute included. */
    static FormAttributeDeleter platformFormAttributeDeleter()
    {
        EdtAccess.Editors activator = EdtAccess.editors();
        FormAttributeDeletion deletion = activator == null ? null : activator.getFormAttributeDeletion();
        if (deletion == null)
        {
            return null;
        }
        return new FormAttributeDeleter()
        {
            @Override
            public FormAttributeDeletion.Plan plan(EObject formModel, EObject attribute)
            {
                return deletion.plan(formModel, attribute);
            }

            @Override
            public void delete(IBmTransaction tx, EObject attribute)
            {
                deletion.delete(tx, attribute);
            }
        };
    }

    /**
     * Fills the attribute half of a form-member preview from EDT's own prediction ({@code plan}): the
     * items its collector removes plus every named member inside them, the additional columns a
     * column's delete drops, and the extInfo object it detaches with the file the confirmed delete
     * removes - each list capped at
     * {@link #FormDeleteResult.MAX_LISTED_BOUND_ITEMS}, the counts exact - and the {@link FormDeletePreview#scope} a
     * confirmed delete is checked against.
     *
     * @param formModel the tx-bound content form
     * @param attribute the attribute or column being deleted
     * @param deleter EDT's delete (or a test fake)
     * @param data receives the findings
     */
    public static void readAttributeDeletePreview(EObject formModel, EObject attribute, FormAttributeDeleter deleter,
        FormDeletePreview data)
    {
        data.attribute = true;
        data.deleter = deleter;
        data.main = FormRootExtInfo.isMainAttribute(attribute);
        data.rootExtInfo = FormDeleteItems.rootExtInfoKind(formModel);
        FormAttributeDeletion.Plan plan = deleter.plan(formModel, attribute);
        data.itemsKept = plan.itemsKept;
        data.unresolved = plan.unresolved;
        Set<EObject> roots = Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        roots.addAll(plan.bound);
        previewBoundItems(plan, roots, data);
        Map<FormAttributeDeletion.Detached, IFile> files = filesOf(plan, deleter);
        for (FormAttributeDeletion.Detached detached : plan.detached)
        {
            Map<String, Object> entry = FormDeleteItems.detachedEntry(detached);
            IFile file = files.get(detached);
            if (file != null)
            {
                entry.put(FormDeleteResult.KEY_FILE, fileLabelOf(file));
                entry.put(FormFolderRemoval.KEY_DELETED_FROM_DISK, Boolean.TRUE);
            }
            data.detachedObjects.add(entry);
        }
        // Which kept-field choice links EDT's cleaner drops hangs on its element-path resolution: disclosed, not predicted.
        for (EObject member : PersistedContents.descendants(formModel))
        {
            if (member instanceof FormChoiceParameterLink && !hasAncestorIn(member, roots))
            {
                data.keptChoiceLinks = true;
                break;
            }
        }
        data.scope = FormDeletionScope.scopeOf(formModel, attribute, plan, files);
    }

    private static void previewBoundItems(FormAttributeDeletion.Plan plan, Set<EObject> roots, FormDeletePreview data)
    {
        for (EObject root : plan.bound)
        {
            if (hasAncestorIn(root, roots))
            {
                continue; // listed in the walk of the removed item that contains it
            }
            data.addRemoved(root, false);
            List<EObject> inside = new ArrayList<>();
            data.removalTruncated |= collectRemovedObjects(root, inside);
            for (EObject member : inside)
            {
                data.addRemoved(member, !roots.contains(member));
            }
        }
        for (EObject entry : plan.additionalColumns)
        {
            String tablePath = FormDeleteItems.tablePathOf(entry);
            List<EObject> inside = new ArrayList<>();
            data.removalTruncated |= collectRemovedObjects(entry, inside);
            for (EObject column : inside)
            {
                data.addAdditionalColumn(column, tablePath);
            }
        }
    }

    /** The file of each detached object, resolved once per transaction; {@code null} when unresolved. */
    private static Map<FormAttributeDeletion.Detached, IFile> filesOf(FormAttributeDeletion.Plan plan,
        FormAttributeDeleter deleter)
    {
        Map<FormAttributeDeletion.Detached, IFile> files = new java.util.IdentityHashMap<>();
        for (FormAttributeDeletion.Detached detached : plan.detached)
        {
            files.put(detached, deleter.fileOf(detached.object));
        }
        return files;
    }

    /**
     * The form files the delete writes: the content form's own and, for an adopted attribute, its base-form
     * copy - a separate top object EDT's delete also edits. Empty when the content form's is unresolved; a
     * {@code null} entry is a required base copy that did not resolve.
     */
    private static List<IFile> formFilesOf(EObject formModel, FormAttributeDeleter deleter, boolean adopted)
    {
        List<IFile> files = new ArrayList<>();
        IFile own = deleter.fileOf(formModel);
        if (own == null)
        {
            return files;
        }
        files.add(own);
        if (adopted)
        {
            Form baseForm = formModel instanceof Form ? ((Form)formModel).getBaseForm() : null;
            files.add(baseForm == null || baseForm.eIsProxy() ? null : deleter.fileOf(baseForm));
        }
        return files;
    }

    /** The project-relative path the preview, the scope and the removal report all name a file by. */
    static String fileLabelOf(IFile file)
    {
        return file.getProjectRelativePath().toString();
    }

    /** Whether a proper ancestor of {@code object} is in {@code roots}. */
    private static boolean hasAncestorIn(EObject object, Set<EObject> roots)
    {
        for (EObject up = object.eContainer(); up != null; up = up.eContainer())
        {
            if (roots.contains(up))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Runs EDT's attribute delete on the tx-bound model and OBSERVES what it did. First the plan is
     * recomputed here and compared with {@code authorizedScope} - a delete that would now take more
     * (or less) than the consent covered is refused before anything changes. Then every persisted
     * named member of the form (and every choice-parameter link) is snapshotted with its nearest
     * named container and its data path, and afterwards reported as removed ({@code contained} when
     * that container went too), unbound (kept, path cleared) or, for a link of a kept field, dropped
     * from it; each planned extInfo object is reported as detached or left attached. A
     * delete that left the attribute in place throws, rolling the transaction back.
     *
     * @param formModel the tx-bound content form
     * @param target the tx-bound attribute or column
     * @param tx the open write transaction
     * @param deleter the platform delete (or a test fake)
     * @param normFqn the FQN, for the refusals
     * @param authorizedScope what the consent covered ({@link FormDeletePreview#scope})
     * @return what was removed, unbound, dropped and detached
     */
    public static AttributeDeleteOutcome deleteAttributeInTx(EObject formModel, EObject target, IBmTransaction tx,
        FormAttributeDeleter deleter, String normFqn, List<String> authorizedScope)
    {
        FormAttributeDeletion.Plan plan = deleter.plan(formModel, target);
        // The files are resolved before the check, so the one removed is the one the scope disclosed.
        Map<FormAttributeDeletion.Detached, IFile> files = filesOf(plan, deleter);
        List<String> scope = FormDeletionScope.scopeOf(formModel, target, plan, files);
        if (!scope.equals(authorizedScope))
        {
            throw new FormValidationException(FormScopeChange.scopeChangedError(normFqn, authorizedScope, scope));
        }
        AttributeDeleteOutcome outcome = new AttributeDeleteOutcome();
        if (!plan.detached.isEmpty())
        {
            // Only an adopted attribute's delete also edits the base-form copy (the plan's itemsKept).
            outcome.formFiles.addAll(formFilesOf(formModel, deleter, plan.itemsKept));
        }
        outcome.main = FormRootExtInfo.isMainAttribute(target);
        outcome.rootExtInfo = FormDeleteItems.rootExtInfoKind(formModel);
        collectRemovedMembers(target, outcome.columns);
        FormDeletionSnapshot before = new FormDeletionSnapshot(formModel, target);

        deleter.delete(tx, target);

        if (EcoreUtil.isAncestor(formModel, target))
        {
            throw new FormValidationException(ToolResult.error("EDT's form-attribute delete left '" //$NON-NLS-1$
                + normFqn + "' in the form, so nothing was changed. Delete it in the EDT form editor " //$NON-NLS-1$
                + "and report the case.").toJson()); //$NON-NLS-1$
        }
        before.reportChanges(formModel, outcome);
        for (FormAttributeDeletion.Detached detached : plan.detached)
        {
            if (FormAttributeDeletion.isDetached(detached.object))
            {
                outcome.detached.add(FormDeleteItems.detachedEntry(detached));
                outcome.detachedFiles.add(files.get(detached));
            }
            else
            {
                outcome.leftAttached.add(FormDeleteItems.detachedEntry(detached));
            }
        }
        return outcome;
    }

    /** What a confirmed form-attribute delete did, observed on the model (no tx-bound EObject). */
    public static final class AttributeDeleteOutcome
    {
        public boolean main;
        public String rootExtInfo;
        public final List<Map<String, Object>> columns = new ArrayList<>();
        public final List<Map<String, Object>> removed = new ArrayList<>();
        public final List<Map<String, Object>> unbound = new ArrayList<>();
        /** The choice-parameter links EDT's cleaner dropped from kept fields ({@code field} names each). */
        public final List<Map<String, Object>> droppedLinks = new ArrayList<>();
        public final List<Map<String, Object>> detached = new ArrayList<>();
        /** The file of each {@link #detached} object, read before the detach; {@code null} when unresolved. */
        public final List<IFile> detachedFiles = new ArrayList<>();
        /** The form files the delete writes, resolved only when something is detached; empty when unresolved. */
        public final List<IFile> formFiles = new ArrayList<>();

        /** What the hook re-reads: the form files and the deleted attribute (and column). */
        public Map<String, Object> formCheck(FormElementWriter.FormMemberRef ref)
        {
            Map<String, Object> check = new java.util.LinkedHashMap<>();
            List<String> files = new ArrayList<>();
            formFiles.forEach(file -> files.add(file == null ? "" : fileLabelOf(file))); //$NON-NLS-1$
            check.put(FormDeleteResult.FORM_CHECK_FILES, files);
            boolean column = ref.ownerAttributeName != null;
            check.put(FormDeleteResult.FORM_CHECK_ATTRIBUTE, column ? ref.ownerAttributeName : ref.name);
            if (column)
            {
                check.put(FormDeleteResult.FORM_CHECK_COLUMN, ref.name);
                if (ref.isAdditionalColumn())
                {
                    check.put(FormDeleteResult.FORM_CHECK_TABLE_PATH, String.join(".", ref.additionalTablePath())); //$NON-NLS-1$
                }
            }
            return check;
        }
        public final List<Map<String, Object>> leftAttached = new ArrayList<>();
        /** The message tail for the detached objects whose file could not be resolved. */
        private final StringBuilder fileNotes = new StringBuilder();

        /**
         * Names each detached object's {@code file} on its entry for the post-barrier observation; an
         * unresolved one is {@link DetachedFileState#UNVERIFIED} at once and noted in the message.
         */
        public void recordDetachedFiles()
        {
            for (int i = 0; i < detached.size(); i++)
            {
                Map<String, Object> entry = detached.get(i);
                IFile file = detachedFiles.get(i);
                if (file == null)
                {
                    entry.put(FormDeleteResult.KEY_FILE_REMOVAL, DetachedFileState.UNVERIFIED.name());
                    fileNotes.append(" The file of ").append(entry.get(FormDeleteResult.KEY_EXT_INFO)).append('.') //$NON-NLS-1$
                        .append(entry.get("name")) //$NON-NLS-1$
                        .append(" could not be resolved, so its removal is not confirmed - check the form folder."); //$NON-NLS-1$
                    continue;
                }
                entry.put(FormDeleteResult.KEY_FILE, fileLabelOf(file));
            }
        }

        /** The response's extra items: columns, the first removed / unbound members and dropped links, detached objects. */
        public List<Map<String, Object>> entries()
        {
            List<Map<String, Object>> all = new ArrayList<>(columns);
            all.addAll(removed.subList(0, Math.min(removed.size(), FormDeleteResult.MAX_LISTED_BOUND_ITEMS)));
            all.addAll(unbound.subList(0, Math.min(unbound.size(), FormDeleteResult.MAX_LISTED_BOUND_ITEMS)));
            all.addAll(droppedLinks.subList(0, Math.min(droppedLinks.size(), FormDeleteResult.MAX_LISTED_BOUND_ITEMS)));
            all.addAll(detached);
            return all;
        }

        /** The message tail: what went with the attribute, and the main-attribute note. */
        public String describe()
        {
            List<Map<String, Object>> direct = FormDeleteItems.entriesWhere(removed, false);
            List<Map<String, Object>> inside = FormDeleteItems.entriesWhere(removed, true);
            StringBuilder sb = new StringBuilder(" Deleted through EDT's form-attribute service"); //$NON-NLS-1$
            if (!columns.isEmpty())
            {
                sb.append(", with ").append(columns.size()).append(" contained member(s)"); //$NON-NLS-1$ //$NON-NLS-2$
            }
            sb.append(": ").append(direct.size()).append(" member(s) removed").append(FormDeleteItems.namesOf(direct)); //$NON-NLS-1$ //$NON-NLS-2$
            if (!inside.isEmpty())
            {
                sb.append(" with the ").append(inside.size()).append(" member(s) inside them") //$NON-NLS-1$ //$NON-NLS-2$
                    .append(FormDeleteItems.namesOf(inside));
            }
            if (!unbound.isEmpty())
            {
                sb.append(", ").append(unbound.size()) //$NON-NLS-1$
                    .append(" item(s) kept with their data path cleared").append(FormDeleteItems.namesOf(unbound)); //$NON-NLS-1$
            }
            if (!droppedLinks.isEmpty())
            {
                sb.append(", ").append(droppedLinks.size()) //$NON-NLS-1$
                    .append(" choice-parameter link(s) dropped from kept fields").append(FormDeleteItems.namesOf(droppedLinks)); //$NON-NLS-1$
            }
            if (!detached.isEmpty())
            {
                sb.append(", detached ").append(FormDeleteItems.detachedNamesOf(detached)); //$NON-NLS-1$
            }
            sb.append('.');
            sb.append(fileNotes);
            if (!leftAttached.isEmpty())
            {
                sb.append(" EDT left ").append(FormDeleteItems.detachedNamesOf(leftAttached)) //$NON-NLS-1$
                    .append(" in the model - re-check it with get_metadata_details."); //$NON-NLS-1$
            }
            sb.append(FormDeleteItems.mainNote(main, rootExtInfo, true));
            return sb.toString();
        }
    }
}
