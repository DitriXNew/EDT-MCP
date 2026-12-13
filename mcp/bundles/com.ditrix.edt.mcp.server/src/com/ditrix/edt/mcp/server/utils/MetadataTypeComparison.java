/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.mcore.util.McoreUtil;

/** Compares authored type descriptions and identifies qualifier-free types. */
public final class MetadataTypeComparison
{
    private MetadataTypeComparison()
    {
    }

    /**
     * Whether {@code kindOrTypeName} names a platform type that owns NO addressable member - nothing a
     * dotted path can continue into. Answered for the spec vocabulary (a {@code kind} token) and for a
     * RESOLVED platform type name alike: the two coincide for every type this builder produces without
     * a reference, and the Russian names ARE the Russian kind aliases.
     *
     * <p>The classification is DERIVED from the maps a spec is resolved with -
     * {@link MetadataTypeAliases#platformSimpleTypeCandidates} for the no-qualifier platform types and
     * {@link MetadataTypeAliases#normalizePrimitive} for the qualified primitives - minus the collections
     * ({@link MetadataTypeAliases#isCollectionKind}), which own their {@code columns}. A kind added to the builder is
     * therefore classified here by construction, instead of being re-listed by every caller that needs
     * to know whether a path may continue: the caller-side list knew String / Number / Boolean / Date
     * and had silently fallen behind ValueStorage and UUID (issue #295 review).</p>
     *
     * <p>Not asked of the platform type system, on purpose. The query does exist
     * ({@code Type.getContextDef().allProperties()}), but the types on a form attribute are
     * {@link com._1c.g5.v8.dt.platform.IEObjectProvider} PROXIES - which is why the readers go through {@code McoreUtil}, whose
     * accessors are proxy-aware - and a raw feature read of an unresolved proxy answers "no
     * properties", which is exactly the answer that REFUSES a path. A predicate whose failure mode is
     * indistinguishable from its refusal verdict cannot be used to refuse. Reference kinds answer
     * {@code false}: their members live in the metadata, which this classification deliberately does
     * not read.</p>
     *
     * @param kindOrTypeName a spec {@code kind} token or a resolved platform type name, either language
     * @return {@code true} only for a type this builder knows to own no addressable member
     */
    public static boolean isMemberlessType(String kindOrTypeName)
    {
        if (kindOrTypeName == null || kindOrTypeName.isEmpty())
        {
            return false;
        }
        if (MetadataTypeAliases.platformSimpleTypeCandidates(kindOrTypeName).length > 0)
        {
            // ValueStorage / UUID hold one opaque value; ValueTable / ValueTree own their columns.
            return !MetadataTypeAliases.isCollectionKind(kindOrTypeName);
        }
        return MetadataTypeNames.normalizePrimitiveTypeName(kindOrTypeName) != null;
    }

    /**
     * Whether two value types describe the SAME type - used to tell a real retype from a write that
     * leaves the member's type exactly as it was (issue #599).
     *
     * <p>The two failure directions are NOT equal in cost. Answering "different" for equal types
     * costs one dialog nobody needed; answering "same" for DIFFERENT types silences a destructive
     * consent gate and loses stored data without a question. So nothing is equal by default: the
     * answer is {@code true} only for two descriptions whose every type NAMES itself and matches
     * position by position, with equal qualifiers. Everything else - an absent or non-description
     * value, an EMPTY type list (which would leave the verdict to the qualifiers alone), a type item
     * whose name cannot be read, a proxy the type-name resolver does not know - is DIFFERENT.</p>
     *
     * <p>Identity is the type NAME, which is also what the {@code .form} / {@code .mdo} file stores,
     * and {@link McoreUtil#getTypeName} answers the ENGLISH name for a resolved type and for a proxy
     * alike - so a type written in either language compares identically. The EClass is deliberately
     * not compared: the stored side is normally a lazily resolved proxy and the built side a fresh
     * one, and requiring the same class there would call every identical type different.</p>
     *
     * <p>The structural comparison itself is the platform's own {@link McoreUtil#compareTypeDescriptions}
     * - order-sensitive over the type list and exact over the string / number / date / BINARY
     * qualifiers, including "set" vs "unset" (a {@code String} written with no length is therefore
     * NOT the same as a stored {@code String(10)}). It is called only once every name on both sides
     * has been read, because it dereferences those names without a null check.</p>
     *
     * @param current the type the member carries now (anything at all; only a {@code TypeDescription}
     *            can compare equal)
     * @param next the type the batch would leave on it
     * @return {@code true} only when the two are certainly the same type
     */
    public static boolean describesSameType(Object current, Object next)
    {
        if (!(current instanceof TypeDescription) || !(next instanceof TypeDescription))
        {
            return false;
        }
        TypeDescription stored = (TypeDescription)current;
        TypeDescription built = (TypeDescription)next;
        List<TypeItem> storedTypes = stored.getTypes();
        List<TypeItem> builtTypes = built.getTypes();
        if (storedTypes.isEmpty() || storedTypes.size() != builtTypes.size())
        {
            return false;
        }
        for (int i = 0; i < storedTypes.size(); i++)
        {
            if (comparableTypeName(storedTypes.get(i)) == null
                || comparableTypeName(builtTypes.get(i)) == null)
            {
                return false;
            }
        }
        return McoreUtil.compareTypeDescriptions(stored, built);
    }

    /**
     * The name a type item can be COMPARED by, or {@code null} when it names nothing this process can
     * read - an unresolved proxy whose URI the type-name resolver does not know throws or answers
     * null there, and a type that names nothing may not compare equal to anything.
     */
    private static String comparableTypeName(TypeItem item)
    {
        if (item == null)
        {
            return null;
        }
        try
        {
            String name = McoreUtil.getTypeName(item);
            return name == null || name.isEmpty() ? null : name;
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }
}
