/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.common.util.URI;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.metadata.mdclass.CommonPicture;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com._1c.g5.v8.dt.platform.version.Version;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Resolves the picture target used by picture-valued metadata and form features. Standard pictures
 * are resolved to platform proxies through the versioned {@link IEObjectProvider}, using the full
 * bilingual symbolic key registered by the platform loader; configuration pictures are resolved
 * through the shared bilingual {@link MetadataNodeResolver}.
 *
 * <p>The builder never mutates the project model and deliberately does not create the containing
 * {@code PictureRef}. Its {@link Result#picture} is either a safe platform proxy or the resolved live
 * CommonPicture; the caller converts the latter to a BM id and creates the PictureRef inside its write
 * transaction. No exception escapes this helper: invalid input and unavailable platform values are
 * returned as actionable {@link Result#error} messages.</p>
 */
public final class PictureValueBuilder
{
    private static final String PICTURE_VALUE = "Picture value '"; //$NON-NLS-1$

    /** Symbolic-name prefix used by EDT for a platform standard picture. */
    public static final String STANDARD_PREFIX = "StdPicture."; //$NON-NLS-1$

    /** Symbolic-name prefix used by EDT for a platform extended-standard picture. */
    public static final String EXTENDED_PREFIX = "StdExtPicture."; //$NON-NLS-1$

    /** Canonical FQN prefix of a configuration CommonPicture. */
    public static final String COMMON_PREFIX = "CommonPicture."; //$NON-NLS-1$

    /** The only member of the typed clear request {@code {clear:true}} (issue #1211). */
    public static final String CLEAR_KEY = "clear"; //$NON-NLS-1$

    /** The typed clear request as the wire spells it, for refusals and the guide. */
    public static final String CLEAR_SHAPE = "{clear:true}"; //$NON-NLS-1$

    /** A resolved picture target, or an actionable error. Exactly one field is non-null. */
    public static final class Result
    {
        /** A platform-picture proxy or the resolved live CommonPicture. */
        public final EObject picture;

        /** The actionable validation/resolution error, or {@code null} on success. */
        public final String error;

        private Result(EObject picture, String error)
        {
            this.picture = picture;
            this.error = error;
        }

        static Result ok(EObject picture)
        {
            return new Result(picture, null);
        }

        static Result error(String error)
        {
            return new Result(null, error);
        }
    }

    private PictureValueBuilder()
    {
        // utility class
    }

    /**
     * Whether {@code raw} is the typed request to remove the assigned picture: an object whose only
     * member is {@code clear} set to the boolean {@code true}. Anything else, an empty string and
     * {@code {clear:false}} included, is not a clear request (issue #1211).
     *
     * @param raw the wire value
     * @return {@code true} only for exactly {@code {clear:true}}
     */
    public static boolean isClearRequest(JsonElement raw)
    {
        if (raw == null || !raw.isJsonObject())
        {
            return false;
        }
        JsonObject request = raw.getAsJsonObject();
        if (request.size() != 1 || !request.has(CLEAR_KEY))
        {
            return false;
        }
        JsonElement flag = request.get(CLEAR_KEY);
        return flag.isJsonPrimitive() && flag.getAsJsonPrimitive().isBoolean() && flag.getAsBoolean();
    }

    /** Canonical address of a stored CommonPicture, read inside its model's read boundary. */
    static String commonPictureFqn(CommonPicture picture)
    {
        if (picture.eIsProxy())
        {
            return commonPictureFqn(((InternalEObject)picture).eProxyURI());
        }
        String name = picture.getName();
        return name == null || name.isEmpty() ? null : COMMON_PREFIX + name;
    }

    /** BM references and EDT's detached export proxies retain the configuration picture's FQN. */
    static String commonPictureFqn(URI proxyUri)
    {
        if (proxyUri != null && "unresolved".equals(proxyUri.scheme()) //$NON-NLS-1$
            && proxyUri.segmentCount() == 1 && proxyUri.fragment() == null && proxyUri.query() == null)
        {
            String fqn = proxyUri.lastSegment();
            return fqn.startsWith(COMMON_PREFIX) && fqn.length() > COMMON_PREFIX.length() ? fqn : null;
        }
        if (proxyUri != null && BmUriUtil.isBmUri(proxyUri)
            && proxyUri.path() != null && !proxyUri.path().isEmpty())
        {
            String fqn = BmUriUtil.extractTopObjectFqn(proxyUri);
            if (fqn != null && fqn.startsWith(COMMON_PREFIX) && fqn.length() > COMMON_PREFIX.length())
            {
                return fqn;
            }
        }
        return null;
    }

    /**
     * Builds a picture value for the supplied project platform version.
     *
     * @param raw the wire value ({@code StdPicture.<Name>}, {@code StdExtPicture.<Name>} or
     * {@code CommonPicture.<Name>})
     * @param scope the metadata resolution root for a CommonPicture
     * @param version the project's platform version
     * @return the resolved picture target or an actionable error
     */
    public static Result build(JsonElement raw, MetadataScope scope, Version version)
    {
        String value = strictString(raw);
        if (value == null)
        {
            return invalidForm(raw);
        }
        if (isPlatformPictureName(value))
        {
            // A missing catalogue is answered by the common error, which carries the recovery path.
            return buildWithProvider(raw, scope,
                PlatformCatalogue.providerFor(McorePackage.Literals.PICTURE, version));
        }
        return buildWithProvider(raw, scope, (IEObjectProvider)null);
    }

    /**
     * Provider-injected variant used by the unit tests and by the public version-aware entry point.
     * Package-visible so tests can exercise the provider's throw-on-unknown contract headlessly.
     */
    static Result buildWithProvider(JsonElement raw, MetadataScope scope, IEObjectProvider pictureProvider)
    {
        String value = strictString(raw);
        if (value == null)
        {
            return invalidForm(raw);
        }
        try
        {
            if (isPlatformPictureName(value))
            {
                return platformPicture(value, pictureProvider);
            }

            String normalized = MetadataTypeUtils.normalizeFqn(value);
            if (normalized != null && normalized.startsWith(COMMON_PREFIX))
            {
                MetadataNodeResolver.MetadataNode node =
                    MetadataNodeResolver.resolveExisting(scope, normalized);
                if (node == null || !(node.object instanceof CommonPicture)
                    || !isPicture(node.object))
                {
                    return Result.error(PICTURE_VALUE + value + "' was not found. Use " //$NON-NLS-1$
                        + "list_common_pictures to choose a valid 'CommonPicture.<Name>' value."); //$NON-NLS-1$
                }
                return Result.ok(node.object);
            }
            return invalidForm(raw);
        }
        catch (RuntimeException e)
        {
            return isPlatformPictureName(value) ? unresolvedStandard(value)
                : Result.error(PICTURE_VALUE + value + "' could not be built. Use " //$NON-NLS-1$
                    + "list_common_pictures to choose a valid 'CommonPicture.<Name>' value, or use " //$NON-NLS-1$
                    + "the exact 'StdPicture.<Name>' or 'StdExtPicture.<Name>' spelling for a " //$NON-NLS-1$
                    + "platform picture."); //$NON-NLS-1$
        }
    }

    /** The platform picture a {@code StdPicture.}/{@code StdExtPicture.} value names, through the provider. */
    private static Result platformPicture(String value, IEObjectProvider pictureProvider)
    {
        String prefix = value.startsWith(EXTENDED_PREFIX) ? EXTENDED_PREFIX : STANDARD_PREFIX;
        if (value.length() == prefix.length() || pictureProvider == null)
        {
            return unresolvedStandard(value);
        }
        // StdPicturesLoader registers provider entries by the FULL bilingual symbolic key,
        // including StdPicture./StdExtPicture.; a plain picture name never resolves.
        EObject platformPicture = pictureProvider.createProxy(value);
        if (!isPicture(platformPicture))
        {
            return unresolvedStandard(value);
        }
        return Result.ok(platformPicture);
    }

    private static boolean isPlatformPictureName(String value)
    {
        return value != null && (value.startsWith(STANDARD_PREFIX)
            || value.startsWith(EXTENDED_PREFIX));
    }

    private static boolean isPicture(EObject value)
    {
        return value != null && value.eClass() != null
            && McorePackage.Literals.PICTURE.isSuperTypeOf(value.eClass());
    }

    private static String strictString(JsonElement raw)
    {
        return raw != null && !raw.isJsonNull() && raw.isJsonPrimitive()
            && raw.getAsJsonPrimitive().isString() ? raw.getAsString() : null;
    }

    private static Result unresolvedStandard(String value)
    {
        return Result.error(
            PICTURE_VALUE + value + "' could not be resolved for this platform " //$NON-NLS-1$
            + "version. Use list_common_pictures for configuration pictures, or use the exact " //$NON-NLS-1$
            + "'StdPicture.<Name>' or 'StdExtPicture.<Name>' spelling for a platform picture."); //$NON-NLS-1$
    }

    private static Result invalidForm(JsonElement raw)
    {
        String value = raw == null || raw.isJsonNull() ? "null" : raw.toString(); //$NON-NLS-1$
        return Result.error(
            "Picture value " + value + " is invalid. Use 'StdPicture.<Name>' or " //$NON-NLS-1$ //$NON-NLS-2$
            + "'StdExtPicture.<Name>' for a platform picture, or 'CommonPicture.<Name>' (the type " //$NON-NLS-1$
            + "token may also be Russian) for " //$NON-NLS-1$
            + "a configuration picture; use list_common_pictures to discover configuration pictures. " //$NON-NLS-1$
            + "To remove the assigned picture, pass " + CLEAR_SHAPE + "."); //$NON-NLS-1$ //$NON-NLS-2$
    }
}
