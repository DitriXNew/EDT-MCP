/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.protocol;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.sun.net.httpserver.HttpExchange;

/** Bind a fresh health challenge to a role and listener before releasing a bearer token. */
public final class EndpointProof
{
    public static final String CHALLENGE = "X-EDT-Challenge";
    public static final String PROOF = "X-EDT-Proof";

    private EndpointProof() {}

    public static String challenge()
    {
        return UUID.randomUUID().toString();
    }

    public static void answer(HttpExchange exchange, String token, boolean proxy)
    {
        String nonce = exchange.getRequestHeaders().getFirst(CHALLENGE);
        if (nonce != null && nonce.matches("[0-9a-f-]{36}") && token != null && !token.isEmpty())
        {
            exchange.getResponseHeaders().set(PROOF,
                sign(token, proxy, exchange.getLocalAddress().getPort(), nonce));
        }
    }

    public static boolean matches(String token, boolean proxy, int port, String nonce, String proof)
    {
        return proof != null && MessageDigest.isEqual(sign(token, proxy, port, nonce)
            .getBytes(StandardCharsets.US_ASCII), proof.getBytes(StandardCharsets.US_ASCII));
    }

    private static String sign(String token, boolean proxy, int port, String nonce)
    {
        try
        {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String message = "edt-mcp-health-v1/" + (proxy ? "proxy/" : "edt/") + port + "/" + nonce;
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.US_ASCII)));
        }
        catch (GeneralSecurityException e)
        {
            throw new IllegalStateException("Cannot authenticate endpoint", e);
        }
    }
}
