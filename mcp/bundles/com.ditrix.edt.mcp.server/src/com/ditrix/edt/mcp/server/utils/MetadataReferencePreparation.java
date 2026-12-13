// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier.*;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.PropertyInfo;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Prepares changes to single and multiple reference targets. */
public final class MetadataReferencePreparation
{
    private MetadataReferencePreparation() { }

    /**
     * Validates a single-valued {@code REFERENCE} property (resolving and type-checking its FQN target)
     * and, on success, appends the prepared reference change to {@code out}. Returns a JSON error on
     * failure, or {@code null} on success. Read-only: it only builds and queues the change (no model
     * mutation). {@code owner} is the element the property is being set on (e.g. the DataProcessor a
     * {@code defaultForm} is set on) - passed to {@link MetadataReferenceLookupPreparation#resolveReferenceTarget} so a bare short form
     * Name (no dots) can resolve against the owner's OWN {@code getForms()} collection (issue #262).
     *
     * <p>A command's {@code group} additionally admits a platform STANDARD command group by its bare
     * name - see {@link #queueStandardCommandGroup} (issue #508).</p>
     */
    static String prepareReference(PrepareContext ctx, EObject owner, String name, String value,
        PropertyInfo info, List<PreparedChange> out)
    {
        // The catalogue is fetched only for a command-group reference, so no other property pays a
        // platform lookup for it.
        return prepareReferenceWith(MetadataReferenceKinds.isCommandGroupReference(info.feature)
            ? StandardCommandGroupResolver.providerFor(ctx.version) : null,
            ctx.scope, owner, name, value, info, out);
    }

    /** Resolves against the project scope and any supplied platform command-group catalogue. */
    public static String prepareReferenceWith(IEObjectProvider groupCatalogue, MetadataScope scope, // NOSONAR the parameter list is the reference path's own inputs; folding it would hide the injected catalogue
        EObject owner, String name, String value, PropertyInfo info, List<PreparedChange> out)
    {
        if (value == null || value.isEmpty())
        {
            return requireValueError(name);
        }
        if (queueStandardCommandGroup(info.feature, value, groupCatalogue, out))
        {
            return null;
        }
        MdObject targetMd = MetadataReferenceLookupPreparation.resolveReferenceTarget(scope, owner, value, info.feature);
        String shortSubsystem = targetMd == null ? MetadataReferenceLookupPreparation.namesakeRefusal(scope, info.feature, name, value) : null;
        if (shortSubsystem != null)
        {
            return shortSubsystem;
        }
        String vErr = MetadataReferenceCheckPreparation.validateReferenceTarget(name, info.feature, targetMd, value, groupCatalogue, owner);
        if (vErr != null)
        {
            return vErr;
        }
        out.add(MetadataCollectionChanges.reference(info.feature, ((IBmObject)targetMd).bmGetId()));
        return null;
    }

    /** Queues a bare platform command group name only for a command-group reference. */
    public static boolean queueStandardCommandGroup(EStructuralFeature feature, String value,
        IEObjectProvider catalogue, List<PreparedChange> out)
    {
        if (catalogue == null || value == null || value.indexOf('.') >= 0
            || !MetadataReferenceKinds.isCommandGroupReference(feature))
        {
            return false;
        }
        EObject group = StandardCommandGroupResolver.resolve(catalogue, value).group;
        if (group == null)
        {
            return false;
        }
        out.add(MetadataValueChanges.scalar(feature, group));
        return true;
    }

    /** Collects the referenced BM ids in input order so the write can re-fetch the objects. */
    public static String prepareManyReference(MetadataScope scope, String name, JsonObject prop,
        PropertyInfo info, List<PreparedChange> out)
    {
        return prepareManyReference(scope, null, name, prop, info, out);
    }

    public static String prepareManyReference(MetadataScope scope, EObject owner, String name, JsonObject prop, // NOSONAR the owner joins the existing inputs
        PropertyInfo info, List<PreparedChange> out)
    {
        JsonElement raw = prop.get(KEY_VALUE);
        if (raw == null || !raw.isJsonArray())
        {
            return ToolResult.error("'" + name + "' is a list reference: provide 'value' as an " //$NON-NLS-1$ //$NON-NLS-2$
                + "array of FQNs, e.g. [\"Catalog.Products\", \"Document.Order\"].").toJson(); //$NON-NLS-1$
        }
        List<Long> ids = new ArrayList<>();
        for (JsonElement el : raw.getAsJsonArray())
        {
            String fqn = (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
            if (fqn == null || fqn.isEmpty())
            {
                return ToolResult.error("Each entry of the '" + name + "' list must be a " //$NON-NLS-1$ //$NON-NLS-2$
                    + "non-empty FQN string.").toJson(); //$NON-NLS-1$
            }
            String error = addReference(scope, owner, name, info, fqn, ids);
            if (error != null) return error;
        }
        out.add(MetadataCollectionChanges.manyReference(info.feature, ids));
        return null;
    }

    private static String addReference(MetadataScope scope, EObject owner, String name, PropertyInfo info,
        String fqn, List<Long> ids)
    {
        MdObject t = MetadataReferenceLookupPreparation.resolveReferenceTarget(scope, null, fqn, info.feature);
        String shortSubsystem = t == null ? MetadataReferenceLookupPreparation.namesakeRefusal(scope, info.feature, name, fqn) : null;
        if (shortSubsystem != null)
        {
            return shortSubsystem;
        }
        String vErr = MetadataReferenceCheckPreparation.validateReferenceTarget(name, info.feature, t, fqn);
        if (vErr != null)
        {
            return vErr;
        }
        if (info.feature == MdClassPackage.Literals.CONFIGURATION__DEFAULT_ROLES
            && owner instanceof Configuration && ((Configuration)owner).getObjectBelonging() == ObjectBelonging.ADOPTED
            && t.getObjectBelonging() == ObjectBelonging.ADOPTED)
        {
            return ToolResult.error("'" + fqn + "' is a role adopted from the base configuration; an " //$NON-NLS-1$ //$NON-NLS-2$
                + "extension's '" + name + "' takes only the extension's own roles (EDT's editor offers " //$NON-NLS-1$ //$NON-NLS-2$
                + "only those and its check configuration-extension-default-roles reports an adopted " //$NON-NLS-1$
                + "role there). Nothing was changed.").toJson(); //$NON-NLS-1$
        }
        Long id = Long.valueOf(((IBmObject)t).bmGetId());
        if (!ids.contains(id))
        {
            ids.add(id);
        }
        return null;
    }
}
