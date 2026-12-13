/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.TypeTarget;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result.error;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeBuilder.Result.platformError;
import static com.ditrix.edt.mcp.server.utils.MetadataTypeDispatch.TypeAppender;

import java.util.List;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Builds validated type lists and checks them against the DefinedType editor when requested. */
final class MetadataTypeAssembly
{
    private MetadataTypeAssembly()
    {
    }

    /**
     * Builds an already shape-validated spec; a missing provider is the platform's failure. For a
     * {@link TypeTarget#DEFINED_TYPE} it opens EDT's DefinedType category once and has it judge every
     * type item each spec entry built (issue #727).
     */
    static Result buildShaped(JsonElement spec, IEObjectProvider provider, Configuration config,
        MetadataScope scope, Version version, boolean isExtensionProject, TypeTarget typeTarget)
    {
        if (provider == null)
        {
            return platformError("Platform type provider is not available for this configuration version."); //$NON-NLS-1$
        }
        DefinedTypeCategory definedTypeCategory = null;
        if (typeTarget == TypeTarget.DEFINED_TYPE)
        {
            try
            {
                definedTypeCategory = DefinedTypeCategory.open(version);
            }
            catch (DefinedTypeCategory.Unavailable e)
            {
                return platformError(definedTypeCategoryUnavailable(e), e.getCause());
            }
        }

        TypeDescription td = McoreFactory.eINSTANCE.createTypeDescription();
        TypeAppender appender = new TypeAppender(td, provider, config, scope, isExtensionProject, typeTarget);
        JsonArray types = spec.getAsJsonObject().getAsJsonArray("types"); //$NON-NLS-1$
        for (int index = 0; index < types.size(); index++)
        {
            JsonObject item = types.get(index).getAsJsonObject();
            String kind = MetadataTypeQualifiers.asString(item.get("kind")).trim(); //$NON-NLS-1$
            int builtBefore = td.getTypes().size();
            Result failure = appender.append(item, kind);
            if (failure == null && definedTypeCategory != null)
            {
                failure = requireOfferedForDefinedType(definedTypeCategory, td.getTypes(), builtBefore, index,
                    kind);
            }
            if (failure != null)
            {
                return failure;
            }
        }
        return new Result(td, null, false, null);
    }

    /**
     * Has EDT's DefinedType category judge the type items one spec entry built ({@code types} from
     * {@code from} on). The first item the category does not offer refuses the whole type in the defined
     * type's own words; a category that cannot answer refuses it as the platform's failure - never a
     * pass, and never another target's rule.
     *
     * @return the failure, or {@code null} when the category offers every item
     */
    private static Result requireOfferedForDefinedType(DefinedTypeCategory category, List<TypeItem> types,
        int from, int index, String kind)
    {
        for (int i = from; i < types.size(); i++)
        {
            DefinedTypeCategory.Verdict verdict;
            try
            {
                verdict = category.judge(types.get(i));
            }
            catch (DefinedTypeCategory.Unavailable e)
            {
                return platformError(definedTypeItemUnchecked(index, kind, e), e.getCause());
            }
            if (!verdict.offered())
            {
                return error(definedTypeRefusal(index, kind, verdict.typeName()));
            }
        }
        return null;
    }

    /** How a refusal names EDT's DefinedType category. */
    private static final String DEFINED_TYPE_CATEGORY =
        "EDT's DefinedType type category '" + DefinedTypeCategory.CATEGORY_NAME + "'"; //$NON-NLS-1$ //$NON-NLS-2$

    /** The close of a refusal for a DefinedType category that could not answer. */
    private static final String DEFINED_TYPE_UNAVAILABLE_ADVICE =
        ". Nothing was written; retry, and restart EDT if it persists."; //$NON-NLS-1$

    /**
     * The refusal of a type EDT's DefinedType type editor does not offer (issue #727). It names the
     * entry, the type the category judged and the category itself - and not the stored-feature rule,
     * which a defined type does not follow.
     */
    private static String definedTypeRefusal(int index, String kind, String typeName)
    {
        String judged = typeName.equalsIgnoreCase(kind) ? "" : ", the type '" + typeName + "'"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        return "Type kind '" + kind + "' (type.types[" + index + "]" + judged //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + ") cannot be part of a defined type: EDT's DefinedType type editor does not offer it (EDT type " //$NON-NLS-1$
            + "category '" + DefinedTypeCategory.CATEGORY_NAME + "'). Remove it from the defined type's " //$NON-NLS-1$ //$NON-NLS-2$
            + "type list."; //$NON-NLS-1$
    }

    /** The refusal of a whole defined type whose category could not be opened. */
    private static String definedTypeCategoryUnavailable(DefinedTypeCategory.Unavailable reason)
    {
        return "A defined type's type list is checked against " + DEFINED_TYPE_CATEGORY //$NON-NLS-1$
            + ", which is unavailable: " + reason.getMessage() + DEFINED_TYPE_UNAVAILABLE_ADVICE; //$NON-NLS-1$
    }

    /** The refusal of a whole defined type because the category could not judge one of its entries. */
    private static String definedTypeItemUnchecked(int index, String kind, DefinedTypeCategory.Unavailable reason)
    {
        return "Type kind '" + kind + "' (type.types[" + index + "]) could not be checked against " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + DEFINED_TYPE_CATEGORY + ": " + reason.getMessage() + DEFINED_TYPE_UNAVAILABLE_ADVICE; //$NON-NLS-1$
    }
}
