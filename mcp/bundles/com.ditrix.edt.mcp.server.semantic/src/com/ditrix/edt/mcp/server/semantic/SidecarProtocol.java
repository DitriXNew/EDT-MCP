// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.google.gson.*;
import com.ditrix.edt.mcp.server.protocol.McpKeys;

final class SidecarProtocol {
    static final int MAX_LINE = 8 * 1024 * 1024;
    static final int MAX_TEXT = 65536;
    static final int MAX_TEXTS = 1024;
    private static final Gson GSON = new Gson();

    static byte[] request(long id, String method, Map<String, ?> params) {
        return GSON.toJson(Map.of("id", id, "method", method, "params", params)).getBytes(StandardCharsets.UTF_8);
    }

    static List<List<String>> chunks(List<String> texts, int batch, java.util.function.Consumer<String> notice) {
        var result = new ArrayList<List<String>>();
        var chunk = new ArrayList<String>();
        int bytes = 256;
        for (String original : texts) {
            String text = original;
            if (text.codePointCount(0, text.length()) > MAX_TEXT) {
                text = text.substring(0, text.offsetByCodePoints(0, MAX_TEXT));
                notice.accept("Input truncated to 65536 Unicode characters");
            }
            int length = GSON.toJson(text).getBytes(StandardCharsets.UTF_8).length + 1;
            if (chunk.size() >= Math.min(batch, MAX_TEXTS) || bytes + length >= MAX_LINE) {
                result.add(List.copyOf(chunk)); chunk.clear(); bytes = 256;
            }
            chunk.add(text); bytes += length;
        }
        if (!chunk.isEmpty()) { result.add(List.copyOf(chunk)); }
        return result;
    }

    static final class RemoteError extends IOException {
        private static final long serialVersionUID = 1L;

        private final String code;
        RemoteError(String code, String message) {
            super(error(code) + (message.isEmpty() ? "" : ": " + message));
            this.code = code;
        }
        String code() { return code; }
    }

    static JsonObject response(String line, long id) throws IOException {
        try {
            var object = JsonParser.parseString(line).getAsJsonObject();
            var responseId = object.getAsJsonPrimitive("id");
            if (!responseId.isNumber() || responseId.getAsBigDecimal().compareTo(java.math.BigDecimal.valueOf(id)) != 0) {
                throw new IOException("Sidecar protocol response ID mismatch");
            }
            var ok = object.getAsJsonPrimitive("ok");
            if (!ok.isBoolean()) { throw new IOException("Invalid sidecar protocol response"); }
            if (ok.getAsBoolean()) {
                var result = object.getAsJsonObject("result");
                if (result == null) { throw new IOException("Missing sidecar result"); }
                return result;
            }
            var failure = object.getAsJsonObject("error");
            String message = failure.has(McpKeys.MESSAGE) && failure.get(McpKeys.MESSAGE).isJsonPrimitive()
                ? failure.get(McpKeys.MESSAGE).getAsString().replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").strip() : "";
            if (message.codePointCount(0, message.length()) > 300) {
                message = message.substring(0, message.offsetByCodePoints(0, 300)) + "...";
            }
            throw new RemoteError(failure.get("code").getAsString(), message);
        } catch (RuntimeException e) { throw new IOException("Invalid sidecar protocol response", e); }
    }

    static String error(String code) {
        return switch (code) {
            case "model_load_failed" -> "Sidecar model load failed; check model files, runtime and memory";
            case "invalid_config" -> "Sidecar configuration rejected; check sessions, threads and model settings";
            case "not_configured" -> "Sidecar model is not configured";
            case "tokenize_failed" -> "Sidecar could not tokenize input; check text and tokenizer";
            case "embed_failed" -> "Sidecar inference failed; check model and memory";
            case "text_too_large", "request_too_large" -> "Sidecar request exceeds protocol limits";
            case "bad_payload", "unknown_method" -> "Sidecar rejected the protocol request; check sidecar version";
            case "internal" -> "Sidecar internal error; check sidecar and EDT log";
            default -> "Unknown sidecar error code; check sidecar version";
        };
    }

    static List<float[]> decode(JsonObject result, int dimension, int count) throws IOException {
        try {
            if (result.get("dim").getAsInt() != dimension) { throw new EmbeddingProvider.DimensionMismatch(); }
            if (!"base64-f32le".equals(result.get("encoding").getAsString())) { throw new IOException("Unexpected sidecar vector encoding"); }
            var vectors = result.getAsJsonArray("vectors");
            if (vectors.size() != count) { throw new IOException("Sidecar vector count mismatch"); }
            var output = new ArrayList<float[]>();
            for (var value : vectors) {
                byte[] bytes = Base64.getDecoder().decode(value.getAsString());
                if (bytes.length != dimension * 4) { throw new EmbeddingProvider.DimensionMismatch(); }
                float[] vector = new float[dimension];
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(vector);
                double norm = EmbeddingProvider.validate(vector, dimension);
                if (Math.abs(norm - 1) > 0.001) { throw new IOException("Sidecar vector is not unit-normalized"); }
                output.add(vector);
            }
            return output;
        } catch (RuntimeException e) { throw new IOException("Invalid sidecar vector response", e); }
    }
}
