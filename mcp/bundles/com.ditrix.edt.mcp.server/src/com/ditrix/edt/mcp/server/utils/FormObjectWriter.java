/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.form.generator.FormType;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Attaches a metadata form and its content model to the active write transaction. */
public final class FormObjectWriter
{
    private FormObjectWriter()
    {
    }

    /**
     * The FQN a write to {@code owner}'s {@code .mdo} must force-export: the owner itself when it is a
     * top BM object, else the nearest top object containing it ({@code bmGetFqn()} is legal only on a
     * top object). Every form owner today is a top object - top-level types and the external data
     * source Table, Cube and DimensionTable alike (a DimensionTable has its own
     * {@code Cubes/C/DimensionTables/DT/DT.mdo}, which registers its forms) - so this is the owner's own
     * FQN; the climb only keeps a future contained owner from calling {@code bmGetFqn()} illegally (#1149).
     *
     * @param owner the form's owner (may be {@code null})
     * @return the top object's FQN, or {@code null} when none can be named
     */
    public static String exportFqnOf(EObject owner)
    {
        EObject current = owner;
        java.util.Set<EObject> visited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        while (current != null && visited.add(current))
        {
            if (current instanceof IBmObject && ((IBmObject)current).bmIsTop())
            {
                return ((IBmObject)current).bmGetFqn();
            }
            current = current.eContainer();
        }
        return null;
    }

    /** The owner's owned-form collection feature name (and FQN segment). */
    private static final String KEY_FORMS = "forms"; //$NON-NLS-1$

    /**
     * The form to create.
     *
     * @param name the programmatic Name of the new form (already validated)
     * @param synonyms the synonym texts keyed by resolved language CODE, or {@code null} when none
     * @param comment the comment text to set on the MD-form, or {@code null}
     * @param setAsDefault when {@code true}, registers the form as the owner's default form of its {@code type}
     * @param type the form type ({@link FormType#OBJECT} for an object form)
     */
    public record NewForm(String name, Map<String, String> synonyms, String comment, boolean setAsDefault,
        FormType type)
    {
    }

    /**
     * The model services and settings the form is built with.
     *
     * @param mdFactory the MD model-object factory (creates the BasicForm)
     * @param formFactory the FORM model-object factory (creates the content Form), may be {@code null}
     * @param fqnGenerator the top-object FQN generator (computes the content form's canonical FQN)
     * @param version the platform version (drives the designer's version-dependent form defaults)
     * @param russianAutoNames whether the configuration script variant is Russian (localizes the
     *     fallback predefined command-bar name, like the designer's default-name provider)
     */
    public record ModelContext(IModelObjectFactory mdFactory, IModelObjectFactory formFactory,
        ITopObjectFqnGenerator fqnGenerator, Version version, boolean russianAutoNames)
    {
    }

    /**
     * What the content form is seeded with.
     *
     * @param generateContent when {@code true}, seeds the content form with the main {@code Object}
     *     attribute (type {@code <Type>Object.<Name>} from the owner's produced types, main + savedData)
     *     like the designer's "New form" wizard; otherwise the content form is left empty (today's
     *     behaviour)
     * @param ownerEnglishType the owner's English-singular TYPE token (e.g. {@code Catalog} /
     *     {@code Document}) - the object-form-type GATE for the seed; the value type itself is taken from
     *     the owner's produced types, not from this token
     * @param objectFields when {@code generateContent} is on, the owner attribute names to render as
     *     bound input fields (dataPath {@code Object.<name>}): {@code null} -> the kind defaults
     *     (Document -> Number/Date, Catalog -> Code/Description, other -> none); a non-empty list ->
     *     exactly those names; an empty list -> none (only the main {@code Object} attribute). Ignored
     *     when {@code generateContent} is off.
     */
    public record ContentSeed(boolean generateContent, String ownerEnglishType, List<String> objectFields)
    {
    }

    /**
     * Creates a managed form OBJECT on {@code owner} inside an active BM write transaction: the
     * MD-form ({@link BasicForm}, added to the owner's {@code forms} collection) AND an empty,
     * renderable content {@code Form}, linked both ways, with the content form registered as a BM top
     * object under the canonical external-property FQN. Mirrors the EDT "New form" wizard.
     * <p>
     * The content form is built by the FORM model factory ({@code formFactory}, the same
     * {@code FormObjectFactory} the wizard uses) so it gets the predefined {@code autoCommandBar} the
     * WYSIWYG layout generator requires - without it {@code HippoGenerator.readElement} ->
     * {@code findHGClass(null)} throws and the form never renders. As a guard against the factory not
     * resolving in this environment (or a future change), the render-critical {@code autoCommandBar}
     * and the standard form-level flags are also applied explicitly here. A non-null {@code generator}
     * creates the content through the wizard generator instead, keeping the shared BM attachment/export path.
     * <p>
     * The content form is attached under {@code ITopObjectFqnGenerator.generateExternalPropertyFqn(
     * mdForm, BASIC_FORM__FORM)} - the SAME FQN EDT's own form infrastructure uses - so the BM
     * namespace assigns it a store and later look-ups resolve; any other FQN leaves it store-less and
     * access fails with "No store … assigned to namespace".
     *
     * @param tx the active BM write transaction
     * @param owner the owner metadata object, re-fetched inside {@code tx}
     * @param form the form to create
     * @param model the model services and settings
     * @param seed what the content form is seeded with
     * @param generator the wizard content generator, or {@code null} for the factory-built content
     * @return the content form's own top-object FQN (serialized to {@code Form.form}), for force-export
     */
    public static String createForm(IBmTransaction tx, MdObject owner, NewForm form, ModelContext model,
        ContentSeed seed, BiFunction<MdObject, BasicForm, EObject> generator)
    {
        String formName = form.name();
        IModelObjectFactory mdFactory = model.mdFactory();
        Version version = model.version();
        boolean russianAutoNames = model.russianAutoNames();
        boolean generateContent = seed.generateContent();
        String ownerEnglishType = seed.ownerEnglishType();
        FormType formType = form.type();
        BasicForm mdForm = createMdForm(owner, formName, form.synonyms(), form.comment(), mdFactory, version);

        List<String> resolvedFields = resolveAndValidateFields(owner, ownerEnglishType, seed.objectFields(),
            russianAutoNames, generateContent);

        // (2) The content form, built by the FORM factory so it gets EDT's default structure
        // (autoCommandBar, command interface, form flags). Falls back to a manual minimal-but-
        // renderable build if the factory is unavailable. When generateContent, the form is seeded with
        // the main Object attribute (type <ownerEnglishType>Object.<ownerName>) like the designer, plus
        // a bound input field per resolved object field (dataPath Object.<name>).
        FormModelAccess.addToList(owner, KEY_FORMS, mdForm);
        EObject content = generator == null
            ? FormContentWriter.createContentForm(model.formFactory(), owner, version, russianAutoNames,
                generateContent, ownerEnglishType, resolvedFields)
            : generator.apply(owner, mdForm);

        // (3) Link MD-form <-> content form (both directions, by feature - no typed form API).
        mdForm.eSet(MdClassPackage.Literals.BASIC_FORM__FORM, content);
        FormModelAccess.setSingleReference(content, FEATURE_MD_FORM, mdForm);

        // (5) Register the content form as a BM top object under the canonical external-property FQN.
        String contentFqn = model.fqnGenerator().generateExternalPropertyFqn(mdForm,
            MdClassPackage.Literals.BASIC_FORM__FORM);
        if (contentFqn == null || contentFqn.isEmpty())
        {
            throw new IllegalStateException("Could not generate the content-form FQN for: " + formName); //$NON-NLS-1$
        }
        tx.attachTopObject((IBmObject)content, contentFqn);

        // (6) Fill default references / usePurposes as the wizard does.
        mdFactory.fillDefaultReferences(mdForm);

        // (6a) Re-assert the autoCommandBar's id=-1 sentinel as the LAST writer. createContentForm
        // already set it, but the BM integration above (attachTopObject + fillDefaultReferences)
        // resets the bar's id back to the model default (0). A 0-id predefined command bar serializes
        // WITHOUT an <id> element and EDT flags the form with form-invalid-item-id; re-applying it here
        // makes the bar match a designer-built form (<id>-1</id>). See issue #189.
        FormContentWriter.enforceAutoCommandBarIdSentinel(content);

        // (7) Optionally set as the owner's default object form.
        if (form.setAsDefault())
        {
            if (formType == FormType.OBJECT)
            {
                FormDefaultSetter.setDefaultObjectForm(owner, mdForm);
            }
            else
            {
                FormGenerationSupport.setDefault(owner, mdForm, formType);
            }
        }
        return contentFqn;
    }

    private static void nameForm(BasicForm mdForm, String formName, Map<String, String> synonyms, String comment)
    {
        mdForm.setName(formName);
        mdForm.setUuid(UUID.randomUUID());
        if (synonyms != null)
        {
            synonyms.forEach(mdForm.getSynonym()::put);
        }
        if (comment != null && !comment.isEmpty())
        {
            mdForm.setComment(comment);
        }
    }

    private static BasicForm createMdForm(MdObject owner, String formName, Map<String, String> synonyms,
        String comment, IModelObjectFactory mdFactory, Version version)
    {
        EStructuralFeature formsFeature = owner.eClass().getEStructuralFeature(KEY_FORMS);
        if (formsFeature == null || !(formsFeature.getEType() instanceof EClass))
        {
            throw new IllegalArgumentException("Object type '" + owner.eClass().getName() //$NON-NLS-1$
                + "' does not support forms."); //$NON-NLS-1$
        }
        if (findOwnedFormByName(owner, formsFeature, formName) != null)
        {
            throw new IllegalStateException("Form already exists: " + formName); //$NON-NLS-1$
        }
        EClass mdFormEClass = (EClass)formsFeature.getEType();

        // (1) The MD-form via the standard MD factory (wizard-equivalent).
        BasicForm mdForm = (BasicForm)mdFactory.create(mdFormEClass, version);
        if (mdForm == null)
        {
            throw new IllegalStateException("Factory returned null for form type: " + mdFormEClass.getName()); //$NON-NLS-1$
        }
        nameForm(mdForm, formName, synonyms, comment);
        return mdForm;
    }

    private static List<String> resolveAndValidateFields(MdObject owner, String ownerEnglishType,
        List<String> objectFields, boolean russianAutoNames, boolean generateContent)
    {
        // Resolve the bound object fields to render: an OMITTED (null) list falls back to the per-kind
        // designer defaults (Document -> Number/Date, Catalog -> Code/Description; other object kinds ->
        // none), an EXPLICIT list (incl. an empty one) is taken verbatim. Resolved here where the owner
        // TYPE token is known. Issue #208.
        List<String> resolvedFields = FormObjectFields.resolveObjectFields(ownerEnglishType, objectFields, russianAutoNames);

        // Validate an EXPLICIT objectFields list against the owner's bindable sub-attributes (its custom
        // attributes + standard attributes), but only when the seed actually applies (generateContent on
        // an object-form owner): an unknown name is a user error and must be ACTIONABLE rather than
        // silently turned into a field bound to Object.<bogus> with no resolvable target. An OMITTED
        // (null) list is the per-kind designer defaults (always valid standard attributes), so it is not
        // re-validated. Throwing a FormValidationException here (before any eSet on the BM-attached
        // owner / content form) rolls the transaction back with no partial mutation; the caller surfaces
        // the ready JSON verbatim. Issue #208 (round 2 review). Unattended-safe: when the owner's
        // bindable set cannot be determined (empty - e.g. an owner whose attributes have not resolved in
        // this transaction), the rejection is skipped rather than blocking, mirroring the rest of the
        // seed's best-effort, abstract-/null-guarded stance.
        if (objectFields != null && generateContent
            && MetadataTypeObjects.hasObjectFormMainAttribute(ownerEnglishType))
        {
            String fieldsError = FormObjectFields.validateObjectFields(owner, resolvedFields);
            if (fieldsError != null)
            {
                throw new FormValidationException(ToolResult.error(fieldsError).toJson());
            }
        }
        return resolvedFields;
    }

    /**
     * Creates and attaches the content {@code Form} of a TOP-LEVEL form object (a {@code CommonForm}),
     * the standalone counterpart of what {@link #createForm} does for a form owned by an object.
     *
     * <p>A {@code CommonForm} is a {@link BasicForm}: it carries the same {@code form} reference to a
     * content {@code Form}, which is what serializes to {@code Form.form} and what every form MEMBER
     * attaches to. Created without it, the form exists only as a descriptor: its content object is
     * never a BM top object, so the first {@code create_metadata} of an attribute/field/command fails
     * with "bmGetFqn may be called on attached BM objects only", and the editor renders it empty.
     *
     * <p>Call INSIDE the create transaction, AFTER the form itself has been attached and added to the
     * configuration collection: the canonical external-property FQN is derived from the form's parent
     * chain. The caller then runs its usual {@code fillDefaultReferences} and finally
     * {@link FormContentWriter#enforceContentFormCommandBarId} — the same order {@link #createForm} uses, because the
     * BM integration resets the predefined command bar's id sentinel (issue #189).
     *
     * @param tx the open write transaction
     * @param commonForm the freshly created top-level form object
     * @param formFactory the FORM model-object factory (may be {@code null} — a minimal renderable
     *            form is then built by hand)
     * @param fqnGenerator the top-object FQN generator
     * @param version the platform version
     * @param russianAutoNames whether the configuration script variant is Russian
     * @return the content form's own FQN, to be force-exported with the owner
     */
    public static String createCommonFormContent(IBmTransaction tx, BasicForm commonForm,
        IModelObjectFactory formFactory, ITopObjectFqnGenerator fqnGenerator, Version version,
        boolean russianAutoNames)
    {
        EObject content = FormContentWriter.createContentForm(formFactory, commonForm, version, russianAutoNames);
        commonForm.eSet(MdClassPackage.Literals.BASIC_FORM__FORM, content);
        FormModelAccess.setSingleReference(content, FEATURE_MD_FORM, commonForm);
        String contentFqn = fqnGenerator.generateExternalPropertyFqn(commonForm,
            MdClassPackage.Literals.BASIC_FORM__FORM);
        if (contentFqn == null || contentFqn.isEmpty())
        {
            // Undo the reference to the content that will never be attached. The caller rolls the
            // transaction back on this exception, but a BM-attached owner pointing at an unattached
            // object fails the commit with "Failed to persist reference value" - the same trap
            // XdtoWriter hit for the XDTO package content.
            commonForm.eUnset(MdClassPackage.Literals.BASIC_FORM__FORM);
            throw new IllegalStateException("Could not generate the content-form FQN for: " //$NON-NLS-1$
                + commonForm.getName());
        }
        tx.attachTopObject((IBmObject)content, contentFqn);
        return contentFqn;
    }

    /**
     * Finds a form by Name in {@code owner}'s {@code forms} collection (case-insensitive), or
     * {@code null} when the owner holds no such form (or supports no forms at all). The public
     * duplicate probe for the form-object create path, so the tool can honor
     * {@code expectedNotExists} with the same precondition semantics as every other create.
     *
     * @param owner the owner metadata object
     * @param formName the programmatic form Name to look for
     * @return the owned MD-form, or {@code null}
     */
    public static EObject findOwnedForm(MdObject owner, String formName)
    {
        EStructuralFeature formsFeature = owner.eClass().getEStructuralFeature(KEY_FORMS);
        if (formsFeature == null)
        {
            return null;
        }
        return findOwnedFormByName(owner, formsFeature, formName);
    }

    /** Finds a form by Name in the owner's {@code forms} collection (case-insensitive), or null. */
    private static EObject findOwnedFormByName(EObject owner, EStructuralFeature formsFeature, String name)
    {
        Object value = owner.eGet(formsFeature);
        if (value instanceof EList<?>)
        {
            for (Object form : (EList<?>)value)
            {
                if (form instanceof MdObject && name.equalsIgnoreCase(((MdObject)form).getName()))
                {
                    return (EObject)form;
                }
            }
        }
        return null;
    }
}
