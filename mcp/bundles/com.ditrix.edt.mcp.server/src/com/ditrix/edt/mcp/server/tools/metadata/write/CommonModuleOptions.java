/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import java.util.Map;

import com._1c.g5.v8.dt.metadata.mdclass.ReturnValuesReuse;
import com.ditrix.edt.mcp.server.protocol.JsonUtils;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.CommonModuleFlags;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.CommonModuleFlags.FlagSet;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.CommonModuleKind;

/** Validates creation options before building the flags applied to a common module. */
final class CommonModuleOptions
{
    private CommonModuleOptions() {}

    static CommonModuleFlags resolve(Map<String, String> params)
    {
        CommonModuleKind kind =
            resolveKind(JsonUtils.extractStringArgument(params, CreateMetadataService.KEY_COMMON_MODULE_KIND));

        boolean serverCall = JsonUtils.extractBooleanArgument(params, "serverCall", false); //$NON-NLS-1$
        boolean privileged = JsonUtils.extractBooleanArgument(params, "privileged", false); //$NON-NLS-1$
        ReturnValuesReuse reuse = parseReuse(JsonUtils.extractStringArgument(params, "returnValuesReuse")); //$NON-NLS-1$

        // ServerCall kind is shorthand for the Server kind + the server-call flag.
        if (kind == CommonModuleKind.SERVER_CALL)
        {
            serverCall = true;
        }

        validateModifiers(kind, serverCall, privileged, reuse);

        boolean cached = reuse == ReturnValuesReuse.DURING_SESSION;
        return toCanonicalFlags(kind, serverCall, privileged, cached);
    }

    /**
     * Resolves the {@code commonModuleKind} token (defaulting to {@code Server} when blank) to
     * its {@link CommonModuleKind}. Side-effect-free.
     *
     * @throws IllegalArgumentException if the token is non-blank but unknown
     */
    private static CommonModuleKind resolveKind(String kindToken)
    {
        if (kindToken == null || kindToken.trim().isEmpty())
        {
            return CommonModuleKind.SERVER;
        }
        CommonModuleKind kind = CommonModuleKind.fromToken(kindToken.trim());
        if (kind == null)
        {
            throw new IllegalArgumentException("Unknown commonModuleKind '" + kindToken //$NON-NLS-1$
                + "'. Supported: " + CommonModuleKind.quotedList() + "."); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return kind;
    }

    /**
     * Cross-flag validation with clear, actionable messages. Rejects modifier/kind combinations
     * that have no standards-compliant (validator-accepted) flag set. Side-effect-free.
     *
     * @throws IllegalArgumentException if the requested combination is invalid
     */
    private static void validateModifiers(CommonModuleKind kind, boolean serverCall,
        boolean privileged, ReturnValuesReuse reuse)
    {
        validateServerCall(kind, serverCall);
        validatePrivileged(kind, serverCall, privileged, reuse);
        validateReuse(kind, reuse);
    }

    /**
     * Rejects {@code serverCall} on a non-server kind. Side-effect-free.
     *
     * @throws IllegalArgumentException if serverCall is set on a kind that is not server-side
     */
    private static void validateServerCall(CommonModuleKind kind, boolean serverCall)
    {
        boolean serverSideKind = kind == CommonModuleKind.SERVER
            || kind == CommonModuleKind.SERVER_CALL
            || kind == CommonModuleKind.CLIENT_SERVER;
        if (serverCall && !serverSideKind)
        {
            // Covers every non-server kind, including 'Global' (a global module is a
            // client module here and can never be a server-call target); the message
            // names the offending kind, with an extra hint for the Global case.
            throw new IllegalArgumentException("serverCall requires a server kind " //$NON-NLS-1$
                + "('Server', 'ServerCall' or 'ClientServer'); it is not valid for kind '" //$NON-NLS-1$
                + kind.token() + "'." //$NON-NLS-1$
                + (kind == CommonModuleKind.GLOBAL
                    ? " A 'Global' module is a client module and cannot be a server-call target." //$NON-NLS-1$
                    : "")); //$NON-NLS-1$
        }
    }

    /**
     * Rejects {@code privileged} unless it is the lone modifier on the {@code Server} kind.
     * Side-effect-free.
     *
     * @throws IllegalArgumentException if privileged is combined with a non-Server kind,
     *             serverCall or returnValuesReuse
     */
    private static void validatePrivileged(CommonModuleKind kind, boolean serverCall,
        boolean privileged, ReturnValuesReuse reuse)
    {
        if (!privileged)
        {
            return;
        }
        if (kind != CommonModuleKind.SERVER)
        {
            throw new IllegalArgumentException("privileged requires the 'Server' kind " //$NON-NLS-1$
                + "(a privileged server module that is not a server call); it is not valid for kind '" //$NON-NLS-1$
                + kind.token() + "'."); //$NON-NLS-1$
        }
        if (serverCall)
        {
            throw new IllegalArgumentException("privileged is not valid together with serverCall."); //$NON-NLS-1$
        }
        if (reuse != ReturnValuesReuse.DONT_USE)
        {
            throw new IllegalArgumentException("privileged is not valid together with returnValuesReuse."); //$NON-NLS-1$
        }
    }

    /**
     * Rejects a {@code returnValuesReuse} that has no validator-accepted module: only DontUse,
     * or DuringSession on a kind with a cached variant (Server, ServerCall, ClientManaged,
     * ClientOrdinary), is allowed. DuringRequest and reuse on Global/ClientServer have no
     * canonical combo. Side-effect-free.
     *
     * @throws IllegalArgumentException if the reuse/kind combination has no canonical combo
     */
    private static void validateReuse(CommonModuleKind kind, ReturnValuesReuse reuse)
    {
        if (reuse == ReturnValuesReuse.DONT_USE)
        {
            return;
        }
        if (reuse == ReturnValuesReuse.DURING_REQUEST)
        {
            throw new IllegalArgumentException("returnValuesReuse 'DuringRequest' has no " //$NON-NLS-1$
                + "standards-compliant common-module combination; use 'DuringSession' for a " //$NON-NLS-1$
                + "cached module, or 'DontUse'."); //$NON-NLS-1$
        }
        boolean reuseKind = kind == CommonModuleKind.SERVER
            || kind == CommonModuleKind.SERVER_CALL
            || kind == CommonModuleKind.CLIENT_MANAGED
            || kind == CommonModuleKind.CLIENT_ORDINARY;
        if (!reuseKind)
        {
            throw new IllegalArgumentException("returnValuesReuse 'DuringSession' is only valid " //$NON-NLS-1$
                + "for the 'Server', 'ServerCall', 'ClientManaged' or 'ClientOrdinary' kinds; " //$NON-NLS-1$
                + "it is not valid for kind '" + kind.token() + "'."); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }

    /**
     * Maps a validated {@code (kind, modifiers)} combination to its canonical,
     * validator-accepted flag set. Side-effect-free.
     *
     * <p>Flags order: clientManaged, clientOrdinary, server, serverCall, externalConnection,
     * global, privileged, reuse.
     */
    private static CommonModuleFlags toCanonicalFlags(CommonModuleKind kind, boolean serverCall,
        boolean privileged, boolean cached)
    {
        ReturnValuesReuse reuse =
            cached ? ReturnValuesReuse.DURING_SESSION : ReturnValuesReuse.DONT_USE;
        switch (kind)
        {
        case SERVER:
        case SERVER_CALL:
            return serverFlags(kind, privileged, serverCall, reuse);

        case CLIENT_MANAGED:
        case CLIENT_ORDINARY:
            // CLIENT / CLIENT_CACHED: both client flags set (the canonical client module).
            return new CommonModuleFlags(kind, new FlagSet(true, true, false, false, false, false,
                false, reuse));

        case CLIENT_SERVER:
            // CLIENT_SERVER: both client flags + server + external connection.
            return new CommonModuleFlags(kind, new FlagSet(true, true, true, false, true, false,
                false, ReturnValuesReuse.DONT_USE));

        case GLOBAL:
            // CLIENT_GLOBAL: both client flags + global.
            return new CommonModuleFlags(kind, new FlagSet(true, true, false, false, false, true,
                false, ReturnValuesReuse.DONT_USE));

        default:
            throw new IllegalArgumentException("Unsupported commonModuleKind: " + kind.token()); //$NON-NLS-1$
        }
    }

    private static CommonModuleFlags serverFlags(CommonModuleKind kind, boolean privileged,
        boolean serverCall, ReturnValuesReuse reuse)
    {
        if (privileged)
        {
            // SERVER_FULL_ACCESS: server-only, privileged.
            return new CommonModuleFlags(kind, new FlagSet(false, false, true, false, false,
                false, true, ReturnValuesReuse.DONT_USE));
        }
        if (serverCall)
        {
            // SERVER_CALL / SERVER_CALL_CACHED: server + server call, no client flags.
            return new CommonModuleFlags(kind, new FlagSet(false, false, true, true, false,
                false, false, reuse));
        }
        // SERVER / SERVER_CACHED: client ordinary + external connection + server.
        return new CommonModuleFlags(kind, new FlagSet(false, true, true, false, true, false,
            false, reuse));
    }

    private static ReturnValuesReuse parseReuse(String value)
    {
        if (value == null || value.trim().isEmpty())
        {
            return ReturnValuesReuse.DONT_USE;
        }
        String normalized = value.trim();
        if ("DontUse".equalsIgnoreCase(normalized)) //$NON-NLS-1$
        {
            return ReturnValuesReuse.DONT_USE;
        }
        if ("DuringRequest".equalsIgnoreCase(normalized)) //$NON-NLS-1$
        {
            return ReturnValuesReuse.DURING_REQUEST;
        }
        if ("DuringSession".equalsIgnoreCase(normalized)) //$NON-NLS-1$
        {
            return ReturnValuesReuse.DURING_SESSION;
        }
        throw new IllegalArgumentException("Unknown returnValuesReuse '" + value //$NON-NLS-1$
            + "'. Supported: 'DontUse', 'DuringRequest', 'DuringSession'."); //$NON-NLS-1$
    }
}
