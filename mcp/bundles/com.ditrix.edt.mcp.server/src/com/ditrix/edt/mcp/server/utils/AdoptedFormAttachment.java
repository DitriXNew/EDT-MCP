/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.eclipse.emf.common.util.EList;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.form.model.Form;
import com._1c.g5.v8.dt.metadata.mdclass.AbstractForm;
import com._1c.g5.v8.dt.metadata.mdclass.BasicForm;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;

/** Recovery of the native adopter's skipped containment insertion, inside its write transaction. */
public final class AdoptedFormAttachment
{
    private AdoptedFormAttachment()
    {
    }

    /** Completes only a proven cross-namespace false positive in the BM containment contains check. */
    public static EObject complete(IBmTransaction tx, BasicForm source, EObject allocation,
        ITopObjectFqnGenerator generator)
    {
        return complete(tx, source, allocation, generator, reason -> { });
    }

    /** Reports exactly one decline token; all callbacks and model access stay inside the caller's write. */
    public static EObject complete(IBmTransaction tx, BasicForm source, EObject allocation,
        ITopObjectFqnGenerator generator, Consumer<String> declined)
    {
        MdObject owner = AdoptedFormLookup.findOwner(tx, source);
        EObject baseOwner = source.eContainer();
        EStructuralFeature feature = source.eContainingFeature();
        String refusal = attachmentRefusal(tx, source, allocation, owner, baseOwner, feature);
        if (refusal != null)
        {
            return decline(declined, refusal);
        }
        Object contents = owner.eGet(feature);
        if (!(contents instanceof EList<?>))
        {
            return decline(declined, "formsNotEList"); //$NON-NLS-1$
        }
        @SuppressWarnings("unchecked")
        EList<EObject> forms = (EList<EObject>)contents;
        refusal = formsRefusal(source, allocation, forms);
        if (refusal != null)
        {
            return decline(declined, refusal);
        }
        return completeWithContent(tx, source, allocation, generator, declined, forms);
    }

    /** Why the owner, source and allocation do not prove a skipped insertion, or {@code null} when they do. */
    private static String attachmentRefusal(IBmTransaction tx, BasicForm source, EObject allocation, MdObject owner,
        EObject baseOwner, EStructuralFeature feature)
    {
        if (owner == null)
        {
            return "ownerUnavailable"; //$NON-NLS-1$
        }
        if (!(baseOwner instanceof IBmObject))
        {
            return "sourceOwnerNotBm"; //$NON-NLS-1$
        }
        String refusal = allocationRefusal(source, allocation);
        if (refusal != null)
        {
            return refusal;
        }
        if (!(feature instanceof EReference) || !((EReference)feature).isContainment() || !feature.isMany())
        {
            return "sourceFeatureNotContainment"; //$NON-NLS-1$
        }
        IBmObject originalOwner = (IBmObject)baseOwner;
        if (originalOwner.bmGetId() == IBmObject.BM_NULL_ID
            || originalOwner.bmGetNamespace() == null || originalOwner.bmGetNamespace() == tx.getNamespace()
            || originalOwner.bmGetId() != ((IBmObject)owner).bmGetId())
        {
            return "ownerIdsOrNamespacesDoNotCollide"; //$NON-NLS-1$
        }
        return null;
    }

    /** Why the allocation is not the detached adopted copy of the source, or {@code null} when it is. */
    private static String allocationRefusal(BasicForm source, EObject allocation)
    {
        if (!(allocation instanceof BasicForm) || !(allocation instanceof IBmObject))
        {
            return "allocationNotForm"; //$NON-NLS-1$
        }
        if (allocation.eContainer() != null || ((IBmObject)allocation).bmGetId() != IBmObject.BM_NULL_ID)
        {
            return "allocationAlreadyAttached"; //$NON-NLS-1$
        }
        if (allocation.eIsProxy() || allocation.eClass() != source.eClass())
        {
            return "allocationTypeOrProxy"; //$NON-NLS-1$
        }
        if (!ExtensionServices.isAdopted(allocation))
        {
            return "allocationNotAdopted"; //$NON-NLS-1$
        }
        if (!originMatches(source, (MdObject)allocation))
        {
            return "allocationOriginMismatch"; //$NON-NLS-1$
        }
        return null;
    }

    /** Why the stored forms do not show a false containment, or {@code null} when they do. */
    private static String formsRefusal(BasicForm source, EObject allocation, EList<EObject> forms)
    {
        if (forms.isEmpty() || !forms.contains(source))
        {
            return "notFalseContainment"; //$NON-NLS-1$
        }
        for (EObject candidate : forms)
        {
            // Iterate rather than contains: BM's containment fast path omits the namespace check.
            if (candidate == source || candidate == allocation || candidate instanceof MdObject
                && (sameName((MdObject)source, (MdObject)candidate)
                    || source.getUuid() != null
                        && source.getUuid().equals(((MdObject)candidate).getExtendedConfigurationObject())))
            {
                return "duplicateForm(" + label(candidate) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        return null;
    }

    /** The allocation's form content as found inside the write. */
    private record ContentLookup(EObject content, String expectedFqn, IBmObject registered, boolean linked)
    {
    }

    /** Finds the content, then attaches the allocation and moves that content under it. */
    private static EObject completeWithContent(IBmTransaction tx, BasicForm source, EObject allocation,
        ITopObjectFqnGenerator generator, Consumer<String> declined, EList<EObject> forms)
    {
        ContentLookup lookup = lookupContent(tx, source, allocation, generator);
        if (lookup == null)
        {
            return decline(declined, "ambiguousLinkedContent"); //$NON-NLS-1$
        }
        EObject content = lookup.content();
        String expectedFqn = lookup.expectedFqn();
        String contentState = contentState(tx, content == null ? "missingContent" : "contentNotPrimary", //$NON-NLS-1$ //$NON-NLS-2$
            expectedFqn, lookup.registered(), content);
        if (content == null && source.getForm() != null)
        {
            return decline(declined, contentState);
        }
        List<IBmObject> external = new ArrayList<>();
        String oldFqn = null;
        if (content != null)
        {
            String refusal = contentRefusal(tx, content, contentState);
            if (refusal != null)
            {
                return decline(declined, refusal);
            }
            oldFqn = BmObjectAddress.topFqnOrNull((IBmObject)content);
            refusal = contentFqnRefusal(oldFqn, expectedFqn, lookup.linked());
            if (refusal != null)
            {
                return decline(declined, refusal);
            }
            external = primaryObjectsUnder(tx, oldFqn);
            if (!external.contains(content))
            {
                return decline(declined, "contentMissingFromTopObjects(" + oldFqn + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            }
        }
        // Keep EDT's allocation, origin link, form and BaseForm; only finish the missed addChild.
        BasicForm attached = attach(tx, source, allocation, forms);
        if (oldFqn != null)
        {
            String newFqn = generator.generateExternalPropertyFqn(attached, MdClassPackage.Literals.BASIC_FORM__FORM);
            moveExternal(tx, external, oldFqn, newFqn, attached);
            ((BasicForm)attached).setForm((AbstractForm)content);
        }
        return attached;
    }

    /** The allocation's content: registered at its expected FQN, else the one form linked to it; null if ambiguous. */
    private static ContentLookup lookupContent(IBmTransaction tx, BasicForm source, EObject allocation,
        ITopObjectFqnGenerator generator)
    {
        BasicForm copy = (BasicForm)allocation;
        EObject content = copy.getForm();
        boolean expectsContent = content != null || source.getForm() != null;
        String expectedFqn = generator == null || !expectsContent ? null
            : generator.generateExternalPropertyFqn(allocation, MdClassPackage.Literals.BASIC_FORM__FORM);
        // BasicForm.form is transient; the native copier registers its external top object synchronously.
        IBmObject registered = expectedFqn == null ? null : tx.getTopObjectByFqn(expectedFqn);
        if (isPrimaryForm(tx, registered))
        {
            content = registered;
        }
        boolean linkedContent = false;
        if (!(content instanceof IBmObject) || !BmObjectOwnership.isPrimary(tx, (IBmObject)content))
        {
            // FormExtender sets mdForm to its allocation, even when that allocation was not inserted.
            List<IBmObject> linked = formsLinkedTo(tx, allocation);
            if (linked.size() > 1)
            {
                return null;
            }
            if (!linked.isEmpty())
            {
                content = linked.get(0);
                linkedContent = true;
            }
        }
        return new ContentLookup(content, expectedFqn, registered, linkedContent);
    }

    /** Whether the object is a live form content owned by this transaction's namespace. */
    private static boolean isPrimaryForm(IBmTransaction tx, IBmObject object)
    {
        return object instanceof AbstractForm && !object.eIsProxy() && BmObjectOwnership.isPrimary(tx, object);
    }

    /** The primary forms whose mdForm is the allocation, in top-object order; stops at the second one. */
    private static List<IBmObject> formsLinkedTo(IBmTransaction tx, EObject allocation)
    {
        List<IBmObject> linked = new ArrayList<>();
        Iterator<IBmObject> objects = tx.getTopObjectIterator();
        while (linked.size() < 2 && objects.hasNext())
        {
            IBmObject candidate = objects.next();
            if (isPrimaryForm(tx, candidate)
                && ((AbstractForm)candidate).getMdForm() == allocation
                && (!(candidate instanceof Form) || ((Form)candidate).getExtensionForm() == null))
            {
                linked.add(candidate);
            }
        }
        return linked;
    }

    /** Why the found content cannot be moved, or {@code null} when it is a primary live form. */
    private static String contentRefusal(IBmTransaction tx, EObject content, String contentState)
    {
        if (!(content instanceof AbstractForm) || !(content instanceof IBmObject) || content.eIsProxy())
        {
            return "contentTypeOrProxy(" + label(content) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (!BmObjectOwnership.isPrimary(tx, (IBmObject)content))
        {
            return contentState;
        }
        return null;
    }

    /** Why the content's FQN does not prove it belongs to the allocation, or {@code null} when it does. */
    private static String contentFqnRefusal(String oldFqn, String expectedFqn, boolean linkedContent)
    {
        if (oldFqn == null || expectedFqn == null || !linkedContent && !oldFqn.equals(expectedFqn))
        {
            return "contentFqnMismatch(old=" + oldFqn + ", expected=" + expectedFqn + ")"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        return null;
    }

    /** The primary top objects at the FQN or under it, in top-object order. */
    private static List<IBmObject> primaryObjectsUnder(IBmTransaction tx, String oldFqn)
    {
        List<IBmObject> external = new ArrayList<>();
        Iterator<IBmObject> objects = tx.getTopObjectIterator();
        while (objects.hasNext())
        {
            IBmObject object = objects.next();
            String fqn = object.bmGetFqn();
            if (BmObjectOwnership.isPrimary(tx, object) && fqn != null && (fqn.equals(oldFqn) || fqn.startsWith(oldFqn + "."))) //$NON-NLS-1$
            {
                external.add(object);
            }
        }
        return external;
    }

    /** Moves the content's top objects from the old FQN to the attached form's one and links them to it. */
    private static void moveExternal(IBmTransaction tx, List<IBmObject> external, String oldFqn, String newFqn,
        BasicForm attached)
    {
        for (IBmObject object : external)
        {
            String fqn = newFqn + object.bmGetFqn().substring(oldFqn.length());
            IBmObject collision = tx.getTopObjectByFqn(fqn);
            if (collision != null && collision.bmGetId() != object.bmGetId())
            {
                throw new IllegalStateException("Adopted form content already exists at " + fqn); //$NON-NLS-1$
            }
            tx.updateTopObjectFqn(object, fqn);
            if (object instanceof AbstractForm)
            {
                ((AbstractForm)object).setMdForm((BasicForm)attached);
            }
        }
    }

    private static BasicForm attach(IBmTransaction tx, BasicForm source, EObject allocation, EList<EObject> forms)
    {
        forms.add(allocation);
        MdObject attached = AdoptedFormLookup.find(tx, source);
        if (!(attached instanceof BasicForm))
        {
            throw new IllegalStateException("EDT did not attach its form allocation to the stored owner"); //$NON-NLS-1$
        }
        return (BasicForm)attached;
    }

    private static String contentState(IBmTransaction tx, String reason, String expectedFqn,
        EObject registered, EObject content)
    {
        return reason + "(expectedFqn=" + expectedFqn + ", registered=" + observed(() -> label(registered)) //$NON-NLS-1$ //$NON-NLS-2$
            + ", content=" + observed(() -> label(content)) + ", namespace=" + observed(() -> namespace(content)) //$NON-NLS-1$ //$NON-NLS-2$
            + ", store=" + observed(() -> content instanceof IBmObject //$NON-NLS-1$
                && tx.getPlatformTransaction().getContainingDataStore((IBmObject)content) != null
                    ? tx.getPlatformTransaction().getContainingDataStore((IBmObject)content).getName() : null) + ")"; //$NON-NLS-1$
    }

    private static EObject decline(Consumer<String> declined, String reason)
    {
        declined.accept(reason);
        return null;
    }

    /** Captures plain diagnostic text while all observed objects are still inside the transaction. */
    public static String describe(IBmTransaction tx, EObject source, EObject allocation)
    {
        StringBuilder text = new StringBuilder();
        appendCopy(text, source, allocation);
        BasicForm form = source instanceof BasicForm ? (BasicForm)source : null;
        text.append(", baseOwner=").append(observed(() -> label(form == null ? null : form.eContainer()))); //$NON-NLS-1$
        try
        {
            MdObject owner = form == null ? null : AdoptedFormLookup.findOwner(tx, form);
            text.append(", ownerFound=").append(owner != null).append(", owner=").append(observed(() -> label(owner))); //$NON-NLS-1$ //$NON-NLS-2$
            text.append(", baseNamespace=").append(observed(() -> form == null ? null : namespace(form.eContainer()))) //$NON-NLS-1$
                .append(", ownerNamespace=").append(observed(() -> namespace(owner))); //$NON-NLS-1$
            Object contents = owner == null ? null : owner.eGet(form.eContainingFeature());
            text.append(", formsCount=").append(contents instanceof List<?> ? ((List<?>)contents).size() : 0); //$NON-NLS-1$
            text.append(", containsSource=").append(contents instanceof List<?> && ((List<?>)contents).contains(source)); //$NON-NLS-1$
            text.append(", candidates=["); //$NON-NLS-1$
            if (contents instanceof List<?>)
            {
                appendCandidates(text, tx, form, (List<?>)contents);
            }
            text.append(']');
        }
        catch (RuntimeException e)
        {
            text.append(", ownerState=unreadable(").append(e.getClass().getSimpleName()).append(')'); //$NON-NLS-1$
        }
        return text.toString();
    }

    /** Appends the source, the copy and where the copy is contained. */
    private static void appendCopy(StringBuilder text, EObject source, EObject allocation)
    {
        text.append("source=").append(observed(() -> label(source))) //$NON-NLS-1$
            .append(", copy=").append(observed(() -> label(allocation))) //$NON-NLS-1$
            .append(", container=").append(observed(() -> label(allocation == null ? null : allocation.eContainer()))) //$NON-NLS-1$
            .append(", feature=").append(observed(() -> allocation == null || allocation.eContainingFeature() == null //$NON-NLS-1$
                ? null : allocation.eContainingFeature().getName()));
    }

    /** Appends the first eight stored forms with what decides whether each is a duplicate. */
    private static void appendCandidates(StringBuilder text, IBmTransaction tx, BasicForm form, List<?> forms)
    {
        for (int i = 0; i < Math.min(8, forms.size()); i++)
        {
            EObject candidate = forms.get(i) instanceof EObject ? (EObject)forms.get(i) : null;
            if (i > 0)
            {
                text.append("; "); //$NON-NLS-1$
            }
            text.append(observed(() -> label(candidate))).append("{adopted=") //$NON-NLS-1$
                .append(observed(() -> ExtensionServices.isAdopted(candidate))).append(",primary=") //$NON-NLS-1$
                .append(observed(() -> candidate instanceof IBmObject && BmObjectOwnership.isPrimary(tx, (IBmObject)candidate)))
                .append(",originUuidMatch=").append(observed(() -> candidate instanceof MdObject && form.getUuid() != null //$NON-NLS-1$
                    && form.getUuid().equals(((MdObject)candidate).getExtendedConfigurationObject()))).append('}');
        }
        if (forms.size() > 8)
        {
            text.append("; ..."); //$NON-NLS-1$
        }
    }

    private static String observed(Supplier<?> read)
    {
        try
        {
            return String.valueOf(read.get());
        }
        catch (RuntimeException e)
        {
            return "unreadable(" + e.getClass().getSimpleName() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    private static String namespace(EObject object)
    {
        return object instanceof IBmObject && ((IBmObject)object).bmGetNamespace() != null
            ? ((IBmObject)object).bmGetNamespace().getName() : null;
    }

    private static String label(EObject object)
    {
        if (object == null)
        {
            return "null"; //$NON-NLS-1$
        }
        return object.getClass().getSimpleName() + ":" + (object instanceof MdObject ? ((MdObject)object).getName() : "") //$NON-NLS-1$ //$NON-NLS-2$
            + "#" + (object instanceof IBmObject ? ((IBmObject)object).bmGetId() : "no-bm-id"); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static boolean originMatches(MdObject source, MdObject copy)
    {
        UUID link = copy.getExtendedConfigurationObject();
        return link != null ? link.equals(source.getUuid()) : sameName(source, copy);
    }

    private static boolean sameName(MdObject source, MdObject copy)
    {
        return source.getName() != null && source.getName().equalsIgnoreCase(copy.getName());
    }
}
