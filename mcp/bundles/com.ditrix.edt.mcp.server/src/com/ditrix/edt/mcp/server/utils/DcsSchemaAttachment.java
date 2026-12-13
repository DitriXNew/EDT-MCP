/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.DcsSchemaContent.isWrittenSchema;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.dcs.model.schema.DataCompositionSchema;

/** BM attachment and initialization checks for external schema content. */
final class DcsSchemaAttachment
{
    private DcsSchemaAttachment() { }

    /**
     * The refusal for a template whose content is a schema that is not attached to the model and either holds
     * content or is an unresolved reference to a stored schema: the write cannot change it (it is not the stored schema) and must not replace it with an empty one
     * (that would drop what it holds), so the reader and the resolver both refuse it. An EMPTY detached schema
     * is no content and is replaced like a missing one.
     *
     * @param content a template's content, may be {@code null}
     * @param fqn the root, for the message
     * @return the refusal, or {@code null} when the content is attached, absent or an empty detached schema
     */
    static String unattachedContentRefusal(EObject content, String fqn)
    {
        // An unresolved schema reference shows no content of its own but stands for a stored schema: not empty.
        if (!(content instanceof DataCompositionSchema) || isWrittenSchema(content)
            || !content.eIsProxy() && isEmpty(content))
        {
            return null;
        }
        return "The DCS content of '" + fqn + "' is a schema that is not attached to the EDT model" //$NON-NLS-1$ //$NON-NLS-2$
            + (content.eIsProxy() ? " (an unresolved reference)" : "") //$NON-NLS-1$ //$NON-NLS-2$
            + ", so it can be neither read for a hash nor written; nothing was written. Save any unsaved edits " //$NON-NLS-1$
            + "in EDT first (clean_project discards them), then re-open or clean the project and re-run dcs " //$NON-NLS-1$
            + "action='get'."; //$NON-NLS-1$
    }

    private static boolean isEmpty(EObject content)
    {
        for (EStructuralFeature feature : content.eClass().getEAllStructuralFeatures())
        {
            if (!feature.isDerived() && !feature.isTransient() && content.eIsSet(feature))
            {
                return false;
            }
        }
        return true;
    }

    /**
     * The object's BM FQN when it is ATTACHED, or {@code null} when it is not. {@code bmGetFqn()} is
     * legal only on an attached top object and throws otherwise, and {@link IBmObject} offers no
     * attachment predicate, so the call itself is the only reliable test.
     */
    static String attachedFqnOrNull(IBmObject object)
    {
        if (!object.bmIsTop())
        {
            return null;
        }
        try
        {
            String fqn = object.bmGetFqn();
            return fqn == null || fqn.isEmpty() ? null : fqn;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }
}
