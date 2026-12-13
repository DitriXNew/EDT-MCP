/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.FormElementWriter.ExtInfoRequirement;
import static com.ditrix.edt.mcp.server.utils.FormModelNames.*;

import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

/** Updates extension objects and carries forward compatible settings and handlers. */
public final class FormItemPairing
{
    private FormItemPairing()
    {
    }

    /**
     * Brings a table's ext-info in line with its data-path pairing. An unreadable path preserves the
     * node; a readable pairing replaces or clears it exactly as the platform does.
     *
     * @param formModel the editable content form owning {@code table}
     * @param table the table whose data path has just been built
     * @return the EClass name of the ext-info now on the table, or {@code null} when it carries none
     */
    public static String syncTableExtInfo(EObject formModel, EObject table)
    {
        EStructuralFeature extInfoFeature = table.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(extInfoFeature instanceof EReference) || extInfoFeature.isMany())
        {
            return null;
        }
        EObject current = FormModelAccess.singleReference(table, FEATURE_EXT_INFO);
        ExtInfoRequirement requirement = FormPairingRules.extInfoRequirement(formModel, table);
        if (!requirement.readable())
        {
            return current == null ? null : current.eClass().getName();
        }
        String classifier = requirement.classifier();
        return applyTablePairing(formModel, table, extInfoFeature, current, classifier);
    }

    private static String applyTablePairing(EObject formModel, EObject table, EStructuralFeature extInfoFeature,
        EObject current, String classifier)
    {
        if (classifier == null)
        {
            if (current != null)
            {
                table.eSet(extInfoFeature, null);
            }
            return null;
        }
        if (current != null && classifier.equals(current.eClass().getName()))
        {
            return classifier;
        }
        EObject created = replaceExtInfoClassifier(formModel, table, extInfoFeature, classifier);
        return created == null ? null : created.eClass().getName();
    }

    /**
     * Brings a form ITEM's {@code <extInfo>} in line with the {@code type} it now carries - the item
     * twin of {@link FormAttributeExtInfo#syncAttributeExtInfo}, mirroring the platform's
     * {@code ExtInfoManagementService.setExtInfo(item, type, version)}. A {@code type} is a
     * CLASSIFIER, not a cosmetic flag: a Picture decoration needs a {@code PictureDecorationExtInfo}, a
     * CheckBoxField a {@code CheckBoxFieldExtInfo}. Leaving the previous type's ext-info behind is the
     * silent inconsistency this closes - the item read back as its new type while its nested holder
     * still described the old one, and every extInfo property then resolved against the wrong EClass.
     *
     * <p>Three outcomes, exactly as the platform has them: the paired class is CREATED when the slot is
     * empty, REPLACED when a live instance is of another class, and CLEARED when the new type pairs
     * with none (a ContextMenu / AutoCommandBar / Navigator / RowActionsPanel /
     * SelectedItemsActionsPanel group). Unlike {@link #ensureExtInfo} - which never clobbers, because
     * its callers only mean to reach INTO the holder - this one is authoritative about the class,
     * because the type just changed.</p>
     *
     * <p>A kind change CARRIES THE OLD NODE'S DATA OVER, exactly as the form ROOT twin
     * {@link FormRootExtInfo#syncFormExtInfo} does and as the platform's {@code copyDataOfSameFeatures} does:
     * every concrete {@code ExtInfo} is an {@code EventHandlerContainer}, so the events an item's
     * ext-info type publishes bind INSIDE that node ({@code createHandler} puts them there), and a
     * bare replacement would destroy every one of them - including the ones the new kind still
     * publishes. Only a type that pairs with NO node has nowhere to carry them to; those are named
     * back through {@code lostHandlers} rather than disappearing silently (issue #601).</p>
     *
     * <p>This method never DROPS a subscription. Deciding which events the item no longer publishes
     * is {@link FormHandlerCleanup#dropUnpublishedItemHandlers}, run ONCE on the kind the whole batch leaves - applied
     * per change, {@code [type=LabelField, type=InputField]} would drop, at the intermediate kind,
     * the very subscriptions the final kind publishes.</p>
     *
     * @param formModel the editable content form (owns the form EPackage the classifier comes from)
     * @param item the form item whose {@code type} has just been set, re-fetched inside the tx
     * @param lostHandlers collects the bindings that went with a node this change could not carry
     *            over, as {@code "Event (Procedure)"}; may be {@code null}
     * @return the EClass name of the ext-info now on the item, or {@code null} when it carries none
     */
    public static String syncItemExtInfo(EObject formModel, EObject item,
        List<String> lostHandlers)
    {
        return syncItemExtInfo(formModel, item, lostHandlers, null);
    }

    /**
     * {@link #syncItemExtInfo(EObject, EObject, List)} that also reports the size defaults it had to
     * set. A field ext-info EDT validates as "greater than zero" (an HTML / spreadsheet / chart ...
     * field) is created bare by the factory, so its sizes are raised to what EDT's own
     * {@code FormObjectFactory} sets ({@link FormFieldExtInfoDefaults}); a value carried over from the
     * old node is kept.
     *
     * @param initializedDefaults collects {@code feature=value} for every default set; may be {@code null}
     */
    public static String syncItemExtInfo(EObject formModel, EObject item,
        List<String> lostHandlers, List<String> initializedDefaults)
    {
        EStructuralFeature feature = item.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(feature instanceof EReference) || feature.isMany())
        {
            return null;
        }
        String classifier = FormItemExtInfo.extInfoClassifierNameFor(item);
        EObject current = FormModelAccess.singleReference(item, FEATURE_EXT_INFO);
        if (classifier == null)
        {
            return unpairedItem(item, current, feature, lostHandlers);
        }
        if (current != null && classifier.equals(current.eClass().getName()))
        {
            // The node did not change, so neither did anything bound inside it.
            return classifier;
        }
        EObject created = replaceExtInfoClassifier(formModel, item, feature, classifier);
        if (created == null)
        {
            // The pairing could not be created, so the slot was cleared: the old node is gone and
            // there is nothing to carry its bindings into.
            FormHandlerCleanup.collectBoundHandlers(current, lostHandlers);
            return null;
        }
        // A CHANGE of kind is not a reason to lose what the old node held - above all the event
        // handlers bound inside it. The same call syncFormExtInfo makes for the form root.
        initialize(current, created, initializedDefaults);
        return created.eClass().getName();
    }

    private static String unpairedItem(EObject item, EObject current, EStructuralFeature feature, List<String> lostHandlers)
    {
        // A kind with no type-driven pairing (a Table) must keep what it has; a TYPE that pairs
        // with none must lose it. Only the latter has a type literal to have decided that.
        if (current != null && FormEnumValues.enumLiteralOf(item, FEATURE_TYPE) != null)
        {
            FormHandlerCleanup.collectBoundHandlers(current, lostHandlers);
            item.eSet(feature, null);
            return null;
        }
        return current == null ? null : current.eClass().getName();
    }

    /**
     * Swaps {@code element}'s {@code extInfo} to a fresh instance of {@code classifier}, and never
     * leaves the PREVIOUS type's holder behind.
     *
     * <p>{@link FormItemExtInfo#setExtInfoClassifier} is best-effort: on a platform version whose form EPackage does
     * not know the classifier it does nothing at all. Reading the slot back after it would then answer
     * the STALE ext-info - the one describing the type the element no longer has - and the caller would
     * report that class as if it were the new pairing, persisting a value-type/ext-info mismatch under
     * a success. So the result is VERIFIED against the requested classifier, and a slot that could not
     * be re-created is CLEARED: no ext-info is what the platform itself produces for a pairing it
     * cannot make, and it is the only answer here that does not lie.</p>
     *
     * @param formModel the editable content form (owns the form EPackage the classifier comes from)
     * @param element the form member whose ext-info is being re-paired
     * @param extInfoFeature the member's resolved single-valued {@code extInfo} reference
     * @param classifier the concrete ext-info EClass name the new type pairs with (never {@code null})
     * @return the fresh ext-info of {@code classifier}, or {@code null} when it could not be created
     */
    static EObject replaceExtInfoClassifier(EObject formModel, EObject element,
        EStructuralFeature extInfoFeature, String classifier)
    {
        FormItemExtInfo.setExtInfoClassifier(formModel, element, classifier);
        EObject created = FormModelAccess.singleReference(element, FEATURE_EXT_INFO);
        if (created != null && classifier.equals(created.eClass().getName()))
        {
            return created;
        }
        if (created != null)
        {
            element.eSet(extInfoFeature, null);
        }
        return null;
    }

    /**
     * Ensures the form {@code element} carries its concrete {@code extInfo} EObject and returns it,
     * creating one only when the slot is empty. IDEMPOTENT: an existing extInfo is REUSED verbatim (a
     * 2nd call returns the SAME instance, its already-set layout properties are never reset) - the
     * resolve-then-create path never runs over a populated slot, so it cannot clobber an existing
     * extInfo. Returns {@code null} when the element has no {@code extInfo} feature (a no-op, e.g. an
     * mdclass object) or the concrete extInfo class cannot be resolved / instantiated (kept
     * unattended-safe).
     *
     * <p>Fully reflective: the concrete extInfo EClass is resolved via {@link FormItemExtInfo#resolveExtInfoEClass}
     * on the element's own EPackage and instantiated through that package's factory - no
     * {@code com._1c.g5.v8.dt.form.model} import, no {@code IModelObjectFactory} / Guice. The
     * {@code formModel} identifies the owning content form (bounding {@code element} to a single form
     * context, and kept for symmetry with the other form-write helpers).</p>
     *
     * @param formModel the editable content form owning {@code element}
     * @param element the form element whose extInfo is ensured
     * @return the element's (existing or freshly created) extInfo EObject, or {@code null}
     */
    public static EObject ensureExtInfo(EObject formModel, EObject element) // NOSONAR formModel bounds the element to a content-form context and keeps the write-helper signature symmetry
    {
        return ensureExtInfo(formModel, element, null);
    }

    /**
     * {@link #ensureExtInfo(EObject, EObject)} that also reports the size defaults a freshly created
     * ext-info was given ({@link FormFieldExtInfoDefaults}, issue #1050): a field typed
     * {@code HTMLDocumentField} whose slot is empty or holds a stale class would otherwise get a bare
     * node with width = height = 0, and writing only one of the two leaves the other at zero. A value
     * the caller writes afterwards overrides the default. An existing, matching ext-info is reused
     * untouched.
     *
     * @param initializedDefaults collects {@code feature=value} for every default set; may be {@code null}
     */
    public static EObject ensureExtInfo(EObject formModel, EObject element, // NOSONAR formModel bounds the element to a content-form context and keeps the write-helper signature symmetry
        List<String> initializedDefaults)
    {
        EStructuralFeature feature = element.eClass().getEStructuralFeature(FEATURE_EXT_INFO);
        if (!(feature instanceof EReference) || feature.isMany())
        {
            return null;
        }
        EObject existing = FormModelAccess.singleReference(element, FEATURE_EXT_INFO);
        // resolveExtInfoEClass is type-authoritative: for a form group whose `type` was changed it
        // returns the NEW type's extInfo class (not the stale live instance's), so a matching extInfo is
        // REUSED verbatim (never clobbered) while a STALE one (class != the type-derived class) is
        // recreated below - closing the #235-review gap where a separate `type` change left the old-type
        // extInfo in place for the next call to reuse.
        EClass extInfoClass = FormItemExtInfo.resolveExtInfoEClass(element);
        if (existing != null
            && (extInfoClass == null || existing.eClass().getName().equals(extInfoClass.getName())))
        {
            return existing;
        }
        if (extInfoClass == null || extInfoClass.isAbstract() || extInfoClass.getEPackage() == null)
        {
            return existing; // stale/empty but no better class resolvable - keep what is there (may be null)
        }
        EObject created = extInfoClass.getEPackage().getEFactoryInstance().create(extInfoClass);
        element.eSet(feature, created); // fills an empty slot or replaces a stale (type-mismatched) holder
        // What the stale holder already set (a positive size above all) is carried over BEFORE the
        // defaults, exactly as syncItemExtInfo does, so only the still-missing values are defaulted.
        initialize(existing, created, initializedDefaults);
        return created;
    }

    private static void initialize(EObject existing, EObject created, List<String> initializedDefaults)
    {
        FormAttributeExtInfo.copySameFeatures(existing, created);
        List<String> defaults = FormFieldExtInfoDefaults.apply(created);
        if (initializedDefaults != null)
        {
            initializedDefaults.addAll(defaults);
        }
    }
}
