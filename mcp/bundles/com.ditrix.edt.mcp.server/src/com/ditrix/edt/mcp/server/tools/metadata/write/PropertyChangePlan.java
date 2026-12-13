/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

import org.eclipse.core.resources.IProject;

import com.ditrix.edt.mcp.server.utils.MetadataTypeChanges;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.TemplateType;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter;
import com.ditrix.edt.mcp.server.utils.ConsentPreview;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.PreparedChange;
import com.ditrix.edt.mcp.server.utils.MetadataScope;

public final class PropertyChangePlan
{
    private PropertyChangePlan() { }

    /** The final templateType in a property batch, or null when it does not change this property. */
    static TemplateType requestedTemplateType(List<PreparedChange> changes)
    {
        TemplateType result = null;
        for (PreparedChange change : changes)
        {
            if (change.feature() == MdClassPackage.Literals.BASIC_TEMPLATE__TEMPLATE_TYPE)
            {
                result = (TemplateType)change.scalarValue;
            }
        }
        return result;
    }

    static List<String> adoptedNotes(AdoptedPropertyRouter.Routing routing, List<PreparedChange> changes)
    {
        List<String> notes = new ArrayList<>(routing.notes());
        for (PreparedChange change : changes)
        {
            String note = MetadataTypeChanges.routedNote(change);
            if (note != null) notes.add(note);
        }
        return notes;
    }

    /**
     * Routes the prepared batch of an object an extension ADOPTED (issues #709 / #710) and rewrites it in
     * place: a defined type's {@code type} or an event subscription's {@code source} that EDT keeps in the
     * extension block becomes the write of that block ({@link MetadataTypeChanges#typeExtension} /
     * {@link MetadataTypeChanges#extendedSource}); a change that leaves the object as it is, or a type write a
     * later one of the same call supersedes, is removed; a change EDT's {@code .mdo} writer would drop refuses
     * the whole call - see {@link AdoptedPropertyRouter}. The batch of any other object comes back untouched.
     * Package-visible: the headless tests pass a router over their own platform.
     *
     * @param normFqn the FQN the call addresses
     * @param project the project
     * @param scope its resolution root
     * @param config its configuration
     * @param version its runtime version, or {@code null}
     * @param target the object the batch is written to
     * @param changes the prepared batch, rewritten in place unless the call is refused
     * @param router the router
     * @return the routing; nothing may be written when it is refused
     */
    public static AdoptedPropertyRouter.Routing routeAdopted(String normFqn, IProject project, MetadataScope scope, // NOSONAR the call's context is passed through to the router as is
        Configuration config, Version version, MdObject target, List<PreparedChange> changes,
        Function<AdoptedPropertyRouter.Request, AdoptedPropertyRouter.Routing> router)
    {
        List<AdoptedPropertyRouter.Change> requested = new ArrayList<>();
        for (PreparedChange change : changes)
        {
            requested.add(new AdoptedPropertyRouter.Change(change.feature(), change.value(),
                change.bindingFeature()));
        }
        AdoptedPropertyRouter.Routing routing = router.apply(
            new AdoptedPropertyRouter.Request(target, normFqn, project, scope, config, version, requested));
        if (routing.isRefused())
        {
            return routing;
        }
        List<PreparedChange> routed = new ArrayList<>();
        for (int i = 0; i < changes.size(); i++)
        {
            AdoptedPropertyRouter.Decision decision = routing.decision(i);
            switch (decision.kind())
            {
                case DROP:
                    break;
                case TYPE_EXTENSION:
                    routed.add(MetadataTypeChanges.typeExtension(changes.get(i).feature(), decision.typePlan()));
                    break;
                case EXTENDED_SOURCE:
                    routed.add(MetadataTypeChanges.extendedSource(changes.get(i).feature(), decision.sourcePlan()));
                    break;
                case PLAIN:
                default:
                    routed.add(changes.get(i));
                    break;
            }
        }
        changes.clear();
        changes.addAll(routed);
        return routing;
    }

    /**
     * The locked siblings a namespace cascade would rewrite: those whose content references
     * {@code oldNamespace} and that {@code editable} does not allow changing. Read-only.
     *
     * @param siblings the other XDTO packages of the configuration
     * @param oldNamespace the namespace being replaced
     * @param contentOf a sibling's attached content, or {@code null} when it has none
     * @param editable whether a package may be changed
     * @return the FQNs of the locked referrers, in configuration order
     */
    public static List<String> lockedReferrers(List<XDTOPackage> siblings, String oldNamespace,
        Function<XDTOPackage, com._1c.g5.v8.dt.xdto.model.Package> contentOf,
        Predicate<XDTOPackage> editable)
    {
        return XdtoNamespaceWrite.lockedReferrers(siblings, oldNamespace, contentOf, editable);
    }

    /**
     * Collects the feature names of the applied changes, in order. Pure helper extracted from
     * {@link ModifyMetadataService#executeOnUiThread}.
     */
    static List<String> appliedFeatureNames(List<PreparedChange> changes)
    {
        List<String> applied = new ArrayList<>();
        for (PreparedChange change : changes)
        {
            applied.add(change.featureName());
        }
        return applied;
    }

    /**
     * The consent preview of the type changes of a batch, or {@code null} when it has none. Package-visible:
     * a test pins the wording of a routed write of an adopted object (issues #709 / #710).
     */
    public static ConsentPreview typeChangePreview(String normFqn, List<PreparedChange> changes)
    {
        List<String> retyped = new ArrayList<>();
        List<String> routedWarnings = new ArrayList<>();
        for (PreparedChange change : changes)
        {
            if (change.isTypeChange())
            {
                retyped.add(change.featureName());
                String warning = MetadataTypeChanges.routedConsentWarning(change);
                if (warning != null)
                {
                    routedWarnings.add(warning);
                }
            }
        }
        if (retyped.isEmpty())
        {
            return null;
        }
        // A routed write of an adopted object (issues #709 / #710) adds types or sources in the extension
        // block: the preview says what it adds and removes - the retype warning would be untrue for a pure
        // addition.
        return routedWarnings.size() == retyped.size()
            ? new ConsentPreview("Change adopted " + normFqn + " in the extension", //$NON-NLS-1$ //$NON-NLS-2$
                String.join(" ", routedWarnings), retyped.size(), retyped) //$NON-NLS-1$
            : new ConsentPreview(
                "Change the data type of " + normFqn, //$NON-NLS-1$
                "Retyping stored data can drop existing values on the next database update.", //$NON-NLS-1$
                retyped.size(), retyped);
    }
}
