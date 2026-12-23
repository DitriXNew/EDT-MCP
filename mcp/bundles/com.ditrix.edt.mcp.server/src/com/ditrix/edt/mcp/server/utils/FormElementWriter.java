/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormTableBindingRules.TableBinding;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/**
 * Transaction boundary and shared types for the editable form content model ({@code com._1c.g5.v8.dt.form.model.Form}, a
 * separate top object reached from a {@code BasicForm} mdo via {@code getForm()}).
 *
 * <p>Form elements are constructed reflectively (by feature / classifier name); nested platform
 * paths are validated through EDT's typed data-tree service. Form-MEMBER editing (adding a form attribute,
 * command or visual item, binding event handlers, moving items) resolves everything on the editable
 * form instance's own EPackage; form-OBJECT creation ({@link FormObjectWriter#createForm}) resolves the form
 * EPackage from the global EMF package registry by its nsURI ({@code http://g5.1c.ru/v8/dt/form} -
 * the mdclass {@code BasicForm.form} reference is typed by the mdclass-own {@code AbstractForm}
 * base, so the mdclass metamodel deliberately does NOT lead into the form package) and builds the
 * renderable content form with EDT's default structure through that package's factory.</p>
 *
 * <p>Resolve addresses with {@link FormMemberAddress} and look up existing members with
 * {@link FormMemberLookup}. Mutations such as {@link FormMemberCreation#createMember} run on
 * the re-fetched content inside a BM write transaction. The shared scaffold ({@link #resolveForEdit},
 * {@link #writeEditableForm} and {@link #readEditableForm}) handles resolution, transactions and
 * export.</p>
 */
public final class FormElementWriter
{
    /** A supported form-element kind, resolved from a (bilingual) FQN kind token. */
    public enum Kind { ATTRIBUTE, COMMAND, GROUP, DECORATION, FIELD, BUTTON, TABLE, COLUMN,
        PARAMETER }

    /** A parsed form-member FQN: the form path (for {@code resolveMdForm}) + the leaf kind/name. */
    public static final class FormMemberRef
    {
        /** The owning form path, normalized to the {@code Type.Object.forms.FormName} /
         * {@code CommonForm.Name} shape that {@code FormStructureReader.resolveMdForm} expects. */
        public final String formPath;
        /** The raw element kind token (English or Russian); resolve via {@link FormKindTokens#kindForToken}. */
        public final String kindToken;
        /** The element's programmatic name (for a handler FQN, the EVENT name). */
        public final String name;
        /** For an ITEM-LEVEL handler FQN, the owning item's kind token; {@code null} for a form-level
         * member or handler. */
        public final String itemKindToken;
        /** For an ITEM-LEVEL handler FQN, the owning item's name; {@code null} otherwise. */
        public final String itemName;
        /**
         * For an attribute-COLUMN FQN ({@code ...Attribute.Table.Column.Name}), the owning form
         * attribute's name; {@code null} for every other shape. Deliberately NOT folded into
         * {@code itemName}: {@link #isItemLevel()} means "an event handler on a form item" to half a
         * dozen call sites, and a column is not that (issue #295).
         */
        public final String ownerAttributeName;
        /**
         * The table segments of an additional-column address - every segment between {@code Column} and
         * the column name, as the caller spelled them ({@code [Goods]} for {@code ...Column.Goods.Extra},
         * {@code [Sub, Deep]} for {@code ...Column.Sub.Deep.Extra}); {@code null} for every other shape.
         */
        public final List<String> tablePathSegments;

        /**
         * How many trailing FQN segments {@link FormMemberAddress#parse} consumed for this member - 2 for a form-level
         * member or handler, 4 for an item-level handler or direct column, 5 or more for an additional column. Carried rather
         * than re-derived: a caller that needs the OWNING FORM cuts this many segments off the
         * address, and re-deriving it from a boolean got the column shape wrong (it is not
         * item-level, yet its tail is 4), which scoped a marker filter to the ATTRIBUTE instead of
         * the form and answered a false all-clear (issue #295 review). Set where the shape is
         * actually decided, so a shape added later cannot forget to declare its length.
         */
        public final int tailSegments;

        /**
         * The owner of an attribute-COLUMN address: the form attribute's name and, for an additional column,
         * its table segments ({@code null} for a collection column).
         */
        record ColumnOwner(String attributeName, List<String> tablePathSegments)
        {
        }

        FormMemberRef(String formPath, String kindToken, String name, String itemKindToken,
            String itemName, int tailSegments)
        {
            this(formPath, kindToken, name, itemKindToken, itemName, null, tailSegments);
        }

        FormMemberRef(String formPath, String kindToken, String name, String itemKindToken,
            String itemName, ColumnOwner column, int tailSegments)
        {
            this.formPath = formPath;
            this.kindToken = kindToken;
            this.name = name;
            this.itemKindToken = itemKindToken;
            this.itemName = itemName;
            this.ownerAttributeName = column == null ? null : column.attributeName();
            List<String> segments = column == null ? null : column.tablePathSegments();
            this.tablePathSegments = segments == null ? null
                : Collections.unmodifiableList(new ArrayList<>(segments));
            this.tailSegments = tailSegments;
        }

        /** Whether the FQN addresses an event handler on a form ITEM (vs the form root). */
        public boolean isItemLevel()
        {
            return itemName != null;
        }

        /** Whether the FQN addresses a COLUMN of a form attribute (issue #295). */
        public boolean isAttributeColumn()
        {
            return ownerAttributeName != null;
        }

        /** Whether this column belongs to an additionalColumns entry rather than owner.columns. */
        public boolean isAdditionalColumn()
        {
            return tablePathSegments != null;
        }

        /**
         * The stored {@code tablePath} this additional-column address names: the owning attribute, then
         * every table segment ({@code Object.Goods}, {@code Rows.Sub.Deep}); empty for every other
         * shape.
         */
        public List<String> additionalTablePath()
        {
            if (tablePathSegments == null)
            {
                return Collections.emptyList();
            }
            List<String> path = new ArrayList<>();
            path.add(ownerAttributeName);
            path.addAll(tablePathSegments);
            return path;
        }
    }

    private FormElementWriter()
    {
        // utility class
    }

    /** A parsed form-OBJECT create FQN: the owner type/name + the new form's Name. */
    public static final class FormObjectRef
    {
        /** Owner metadata TYPE token, as supplied (English or Russian), e.g. {@code Catalog}. */
        public final String ownerType;
        /** Owner metadata object Name, e.g. {@code Products}. */
        public final String ownerName;
        /** Programmatic Name of the form to create, e.g. {@code ItemForm}. */
        public final String formName;
        /** The full owner address of a form owned by a NESTED external data source object; else {@code null}. */
        private final String nestedOwnerFqn;

        FormObjectRef(String ownerType, String ownerName, String formName)
        {
            this(ownerType, ownerName, formName, null);
        }

        FormObjectRef(String ownerType, String ownerName, String formName, String nestedOwnerFqn)
        {
            this.ownerType = ownerType;
            this.ownerName = ownerName;
            this.formName = formName;
            this.nestedOwnerFqn = nestedOwnerFqn;
        }

        /**
         * The owner FQN of the new form: {@code Type.Object}, or the full address of the nested external
         * data source Table / Cube / DimensionTable that owns it.
         */
        public String ownerFqn()
        {
            return nestedOwnerFqn != null ? nestedOwnerFqn : ownerType + "." + ownerName; //$NON-NLS-1$ //$NON-NLS-2$
        }

        /** Whether the owner is a nested object of an external data source (not a top-level object). */
        public boolean isNested()
        {
            return nestedOwnerFqn != null;
        }

        /** The internal form path {@code <owner>.forms.<Form>} (the owner has 2, 4 or 6 parts). */
        public String formPath()
        {
            return ownerFqn() + ".forms." + formName; //$NON-NLS-1$
        }
    }

    /**
     * Reads the editable form content model from a {@code BasicForm} mdo via {@code getForm()}
     * (reflective). Returns {@code null} if the form has no managed-form content (empty / legacy /
     * not yet built), recognized by the presence of the {@code items} feature.
     *
     * @param txMdForm the transaction-bound {@code BasicForm} EObject
     * @return the editable form content EObject, or {@code null}
     */
    public static EObject getEditableForm(EObject txMdForm)
    {
        return FormEditLookup.getEditableForm(txMdForm);
    }

    /** Work executed on the re-fetched editable content form inside a BM WRITE transaction. */
    @FunctionalInterface
    public interface FormWork
    {
        /**
         * @param formModel the transaction-bound editable content form
         * @param tx the active BM write transaction
         */
        void run(EObject formModel, IBmTransaction tx);
    }

    /** Read work executed on the re-fetched editable content form inside a BM READ transaction. */
    @FunctionalInterface
    public interface FormRead<T>
    {
        /**
         * @param formModel the transaction-bound editable content form
         * @param tx the active BM read transaction
         * @return the read result; only native form rename carries its rebindable target outside BM
         */
        T run(EObject formModel, IBmTransaction tx);
    }

    /** Work executed on the re-fetched MD-form ({@code BasicForm}) inside a BM WRITE transaction. */
    @FunctionalInterface
    public interface MdFormWork
    {
        /**
         * @param txMdForm the transaction-bound {@code BasicForm} mdo
         * @param tx the active BM write transaction
         */
        void run(EObject txMdForm, IBmTransaction tx);
    }

    /**
     * A resolved form-edit context: project/model services and the form's stable id. Headless
     * reads and writes re-fetch the form; only windowed callers retain the original native form.
     */
    public static final class FormEditContext
    {
        /** The workspace project owning the form. */
        public final IProject project;
        /** The project's BM model. */
        public final IBmModel bmModel;
        /** Original native form for the windowed path; headless callers carry only its id. */
        public final MdObject mdForm;
        /** The MD-form's bmId, used to re-fetch it inside the transaction. */
        final long mdFormBmId;
        /** The resolved form path (for error messages), or {@code null} for a pre-resolved form. */
        final String formPath;

        FormEditContext(IProject project, IBmModel bmModel, MdObject mdForm, long mdFormBmId,
            String formPath)
        {
            this.project = project;
            this.bmModel = bmModel;
            this.mdForm = com.ditrix.edt.mcp.server.host.HostKind.current()
                == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS ? null : mdForm;
            this.mdFormBmId = mdFormBmId;
            this.formPath = formPath;
        }

        public <T> T read(java.util.function.Function<MdObject, T> work)
        {
            return BmTransactions.read(bmModel, "Read editable form identity", (tx, monitor) -> {
                var current = tx.getObjectById(mdFormBmId);
                if (!(current instanceof MdObject form))
                    throw new FormValidationException(ToolResult.error("Form no longer exists; resolve it again.").toJson());
                return work.apply(form);
            });
        }
    }

    /**
     * Resolves the form addressed by {@code formPath} (the {@code Type.Object.forms.FormName} /
     * {@code CommonForm.Name} shape) and the BM services needed to edit it. Every failure is thrown
     * as a {@link FormValidationException} carrying the ready error JSON ({@code formNotFoundMessage}
     * for a missing form), so the caller's single catch block surfaces it verbatim.
     *
     * @param project the workspace project
     * @param config the project configuration
     * @param formPath the form path to resolve
     * @param formNotFoundMessage the user-visible message when the form does not resolve
     * @return the resolved context
     */
    public static FormEditContext resolveForEdit(IProject project, Configuration config,
        String formPath, String formNotFoundMessage)
    {
        return resolveForEdit(project, MetadataScope.ofConfiguration(config), formPath,
            formNotFoundMessage);
    }

    /**
     * The {@link #resolveForEdit(IProject, Configuration, String, String)} variant that resolves the
     * form against whichever ROOT the project has - so a form of an external data processor /
     * report is found in its own project rather than looked for in the base configuration
     * (issue #309).
     *
     * @param project the workspace project
     * @param scope the resolution root of {@code project}
     * @param formPath the form path to resolve
     * @param formNotFoundMessage the user-visible message when the form does not resolve
     * @return the resolved context
     */
    public static FormEditContext resolveForEdit(IProject project, MetadataScope scope,
        String formPath, String formNotFoundMessage)
    {
        return FormEditLookup.resolveForEdit(project, scope, formPath, formNotFoundMessage);
    }

    /** A missing form is distinct from unavailable services; captures its identity in the resolving read. */
    public static FormEditContext resolveForEditOrNull(IProject project, MetadataScope scope, String formPath)
    {
        return FormEditLookup.resolveForEditOrNull(project, scope, formPath);
    }

    /**
     * Builds a {@link FormEditContext} for an ALREADY-RESOLVED MD-form (a caller with its own
     * resolution / error wording, e.g. the owned-form delete). Throws {@link FormValidationException}
     * with the ready error JSON when the BM services are unavailable.
     *
     * @param project the workspace project
     * @param mdForm the resolved MD-form
     * @return the context
     */
    public static FormEditContext editContextFor(IProject project, MdObject mdForm)
    {
        return FormEditLookup.editContextFor(project, mdForm);
    }

    /**
     * Runs {@code work} against the editable content form inside ONE BM WRITE transaction, then
     * force-exports the content form's OWN top-object FQN (forms serialize to {@code Form.form}).
     * The MD-form is re-fetched by bmId inside the transaction; a missing editable content model is
     * thrown as a {@link FormValidationException} (rolling the transaction back), so an exception
     * from {@code work} (including a {@code FormValidationException} carrying a ready JSON error)
     * leaves no partial mutation.
     *
     * @param ctx the resolved context (see {@link #resolveForEdit})
     * @param taskName a short BM task name for diagnostics
     * @param work the mutation to run on the content form
     * @return whether the export persisted the change to disk
     */
    public static boolean writeEditableForm(FormEditContext ctx, String taskName, FormWork work)
    {
        return writeEditableForm(ctx, taskName, work, false);
    }

    /**
     * {@link #writeEditableForm(FormEditContext, String, FormWork)}, optionally committed through the
     * model's global editing context ({@link BmTransactions#writeInGlobalContext}) so EDT's own save
     * also deletes the files of the top objects the work detached.
     *
     * @param ctx the resolved context (see {@link #resolveForEdit})
     * @param taskName a short BM task name for diagnostics
     * @param work the mutation to run on the content form
     * @param globalContext {@code true} to commit through the global editing context
     * @return whether the export persisted the change to disk
     */
    public static boolean writeEditableForm(FormEditContext ctx, String taskName, FormWork work,
        boolean globalContext)
    {
        return FormEditTransactions.writeEditableForm(ctx, taskName, work, globalContext);
    }

    /**
     * Runs {@code work} against the editable content form inside ONE BM READ transaction (no
     * mutation, nothing exported). Scaffold failures are thrown like {@link #writeEditableForm}.
     *
     * @param ctx the resolved context (see {@link #resolveForEdit})
     * @param taskName a short BM task name for diagnostics
     * @param work the read to run on the content form
     * @param <T> the read result type
     * @return the read result
     */
    public static <T> T readEditableForm(FormEditContext ctx, String taskName, FormRead<T> work)
    {
        return FormEditTransactions.readEditableForm(ctx, taskName, work);
    }

    /**
     * Runs {@code work} against the re-fetched MD-form ({@code BasicForm}) itself inside ONE BM
     * WRITE transaction - the variant for work that mutates the MD-form / its owner rather than the
     * content form (e.g. deleting an owned form). No editable-content check is applied and nothing
     * is exported; the caller exports whichever top object(s) it dirtied.
     *
     * @param ctx the resolved context (see {@link #editContextFor})
     * @param taskName a short BM task name for diagnostics
     * @param work the mutation to run on the MD-form
     */
    public static void writeMdForm(FormEditContext ctx, String taskName, MdFormWork work)
    {
        FormEditTransactions.writeMdForm(ctx, taskName, work);
    }

    /** A validated path, containing no live data-tree object or cross-transaction model reference. */
    public static final class DataPathPlan
    {
        final String path;
        final TableBinding tableBinding;
        final String error;

        DataPathPlan(String path, TableBinding tableBinding, String error)
        {
            this.path = path;
            this.tableBinding = tableBinding;
            this.error = error;
        }

        /** @return an actionable refusal, or null when the path can be applied */
        public String error()
        {
            return error;
        }
    }

    /**
     * What ext-info an element requires: a classifier, none, or a pairing that cannot be read here.
     */
    public record ExtInfoRequirement(boolean readable, String classifier)
    {
        /** A readable pairing that requires no ext-info node. */
        public static final ExtInfoRequirement NONE = new ExtInfoRequirement(true, null);

        /** A pairing that cannot be derived from this model. */
        public static final ExtInfoRequirement UNREADABLE = new ExtInfoRequirement(false, null);

        public ExtInfoRequirement
        {
            if (!readable && classifier != null)
            {
                throw new IllegalArgumentException(
                    "An unreadable ext-info requirement cannot carry a classifier."); //$NON-NLS-1$
            }
        }

        /** A readable requirement; {@code null} means {@link #NONE}. */
        public static ExtInfoRequirement of(String classifier)
        {
            return classifier == null ? NONE : new ExtInfoRequirement(true, classifier);
        }
    }
}
