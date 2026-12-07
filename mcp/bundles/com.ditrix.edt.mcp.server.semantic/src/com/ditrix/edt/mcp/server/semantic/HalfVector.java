// SPDX-License-Identifier: AGPL-3.0-or-later
package com.ditrix.edt.mcp.server.semantic;

final class HalfVector {
    private HalfVector() { }

    static byte[] encode(float[] vector) {
        byte[] bytes = new byte[vector.length * 2];
        for (int i = 0; i < vector.length; i++) {
            int bits = Float.floatToIntBits(vector[i]);
            int sign = (bits >>> 16) & 0x8000;
            int magnitude = bits & 0x7fffffff;
            int half;
            if (magnitude < 0x33000000) { half = 0; }
            else if (magnitude < 0x38800000) {
                int shift = 126 - (magnitude >>> 23);
                int mantissa = (magnitude & 0x7fffff) | 0x800000;
                half = (mantissa + (1 << (shift - 1)) - 1 + ((mantissa >>> shift) & 1)) >>> shift;
            } else {
                half = (magnitude + 0xfff + ((magnitude >>> 13) & 1) - 0x38000000) >>> 13;
            }
            half |= sign;
            bytes[2*i] = (byte)(half >>> 8);
            bytes[2*i+1] = (byte)half;
        }
        return bytes;
    }

    static float component(byte[] bytes, int offset) {
        int h = (bytes[offset] & 255) << 8 | bytes[offset+1] & 255;
        int exponent = (h >>> 10) & 31;
        int mantissa = h & 1023;
        int sign = (h & 0x8000) << 16;
        if (exponent == 0) {
            float f = mantissa * 0x1p-24f;
            return sign == 0 ? f : -f;
        }
        return Float.intBitsToFloat(sign | ((exponent == 31 ? 255 : exponent + 112) << 23) | mantissa << 13);
    }

    static float[] decode(byte[] bytes) {
        float[] result = new float[bytes.length / 2];
        for (int i = 0; i < result.length; i++) { result[i] = component(bytes, i * 2); }
        return result;
    }
}
