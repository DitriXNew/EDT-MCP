// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.Objects;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** Resolves a metadata reference in its owning scope, including nested subsystem paths. */
public final class MetadataReferenceLookupPreparation
{
    private MetadataReferenceLookupPreparation() { }

    /**
     * The refusal of a SHORT subsystem reference ({@code Subsystem.<Name>}) that names no top-level
     * subsystem but names nested ones: it lists their whole chains, so the caller repeats the call with a
     * full FQN instead of the name being guessed (issue #1053). The short address is never resolved to one
     * of them - same-named subsystems can live under different parents.
     *
     * @param scope the resolution root
     * @param feature the reference property; a property whose type admits no subsystem gets no hint
     * @param prop the property name
     * @param fqn the reference value as supplied by the caller, which resolved to nothing
     * @return a JSON error, or {@code null} when the value is not such a short address
     */
    static String namesakeRefusal(MetadataScope scope, EStructuralFeature feature, String prop, String fqn)
    {
        if (!(feature instanceof EReference)
            || isSubsystemHierarchyLink(feature)
            || !((EReference)feature).getEReferenceType().isSuperTypeOf(MdClassPackage.Literals.SUBSYSTEM))
        {
            return null;
        }
        String hint = SubsystemUtils.nestedNamesakesHint(scope, MetadataTypeUtils.normalizeFqn(fqn));
        if (hint.isEmpty())
        {
            return null;
        }
        return ToolResult.error(MSG_REFERENCE_TARGET + fqn + MSG_FOR_PROP + prop + "' was not found." //$NON-NLS-1$
            + hint).toJson();
    }

    public static MdObject resolveReferenceTarget(Configuration config, EObject owner, String fqn)
    {
        return resolveReferenceTarget(MetadataScope.ofConfiguration(config), owner, fqn);
    }

    public static MdObject resolveReferenceTarget(MetadataScope scope, EObject owner, String fqn)
    {
        return resolveReferenceTarget(scope, owner, fqn, null);
    }

    /**
     * Whether a property is one of a subsystem's own hierarchy links, {@code parentSubsystem} or
     * {@code subsystems}. A generic write of them keeps no inverse side in step, so they never take the
     * nested-chain address (issue #1053): they resolve and refuse exactly as before it.
     *
     * @param feature the property (may be {@code null})
     * @return {@code true} for the two hierarchy links
     */
    static boolean isSubsystemHierarchyLink(EStructuralFeature feature)
    {
        return feature == MdClassPackage.Literals.SUBSYSTEM__PARENT_SUBSYSTEM
            || feature == MdClassPackage.Literals.SUBSYSTEM__SUBSYSTEMS;
    }

    /**
     * {@link #resolveReferenceTarget(MetadataScope, EObject, String)} for the value of a given property:
     * a nested-subsystem chain is resolved for an ordinary reference ({@code FunctionalOption.content}),
     * not for the subsystem hierarchy links (see {@link #isSubsystemHierarchyLink}).
     *
     * @param scope the resolution root
     * @param owner the element the property is being set on, or {@code null}
     * @param fqn the reference value as supplied by the caller
     * @param feature the property the value is for, or {@code null} when it is not known
     * @return the resolved metadata object, or {@code null} when nothing resolves
     */
    public static MdObject resolveReferenceTarget(MetadataScope scope, EObject owner, String fqn,
        EStructuralFeature feature)
    {
        String norm = MetadataTypeUtils.normalizeFqn(fqn);
        MetadataNodeResolver.MetadataNode n = MetadataNodeResolver.resolveExisting(scope, norm);
        if (n != null)
        {
            return n.object;
        }
        // A nested subsystem is a separate BM top object its parent only refers to, so the containment
        // descent above has no step to it (issue #1053). The shared chain descent resolves it; it
        // answers nothing for an external-objects root, which holds no subsystems.
        if (scope != null && !scope.isExternalObjects() && !isSubsystemHierarchyLink(feature)
            && SubsystemUtils.nestedChain(norm) != null)
        {
            MetadataNodeResolver.MetadataNode nested =
                MetadataNodeResolver.resolveNestedSubsystem(scope, norm, true).node;
            if (nested != null)
            {
                return nested.object;
            }
        }
        return resolveFormReference(scope, owner, norm);
    }

    private static MdObject resolveFormReference(MetadataScope scope, EObject owner, String norm)
    {
        String formPath = FormMemberAddress.parseFormPath(norm);
        if (formPath != null)
        {
            MdObject form = FormStructureReader.resolveMdForm(scope, formPath);
            if (form != null)
            {
                return form;
            }
        }
        // The write path (MetadataReferencePreparation) refuses an empty or missing value before it resolves.
        if (owner instanceof MdObject && Objects.requireNonNull(norm).indexOf('.') < 0)
        {
            MdObject ownForm = FormStructureReader.findOwnedForm((MdObject)owner, norm);
            if (ownForm != null)
            {
                return ownForm;
            }
        }
        return null;
    }
}
