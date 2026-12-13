/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.math.BigDecimal;
import java.util.function.Consumer;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.NumberValue;
import com._1c.g5.v8.dt.mcore.StringValue;
import com._1c.g5.v8.dt.mcore.Value;
import com.google.gson.JsonElement;

/** Reads and writes the typed codes shared by catalogs and calculation types. */
final class PredefinedValueCode
{
    /**
     * Digit cap for a numeric code when the Catalog's {@code codeLength} is 0 (= unlimited): the
     * 1C platform's own numeric precision maximum. Keeps an "unlimited" code from smuggling in an
     * astronomically large exponent the serializer/renderer would then have to expand.
     */
    private static final int MAX_NUMERIC_CODE_DIGITS = 38;

    private PredefinedValueCode()
    {
    }

    /** Unwraps an {@code mcore.Value} code (String/Number) to plain display text, or {@code null}. */
    static String display(Value v)
    {
        if (v instanceof StringValue)
        {
            return ((StringValue)v).getValue();
        }
        if (v instanceof NumberValue)
        {
            BigDecimal bd = ((NumberValue)v).getValue();
            if (bd == null)
            {
                return null;
            }
            // Pre-existing configs may hold values with an absurd exponent (either sign) our own write
            // path would reject - render those in scientific notation instead of expanding them into a
            // potentially enormous plain string. Two explicit compares, not Math.abs
            // (abs(Integer.MIN_VALUE) overflows negative and would skip the guard).
            int scale = bd.scale();
            return scale < -MAX_NUMERIC_CODE_DIGITS || scale > MAX_NUMERIC_CODE_DIGITS
                ? bd.toString() : bd.toPlainString();
        }
        return null;
    }

    /**
     * The generalized {@code mcore.Value} code path shared by {@code Catalog} and
     * {@code ChartOfCalculationTypes} (both store a {@link Value} chosen by their {@code codeType}). The
     * BigDecimal precision/scale hardening is reused verbatim; {@code ownerKind} keeps the messages
     * owner-accurate (byte-identical to the original Catalog wording when {@code ownerKind} is
     * {@code "Catalog"}). A JSON {@code null} clears the code via {@code setter.accept(null)}.
     *
     * @param numeric whether the owner's code type is Number (else String)
     * @param codeLength the owner's code length (0 = unlimited)
     * @param ownerKind the owner's English type name (e.g. {@code Catalog}), for messages
     * @param ownerName the owner's Name, for messages
     * @param code the raw JSON code value (may be {@code null} / JSON null to clear)
     * @param setter sets the built {@link Value} (or {@code null}) on the concrete item
     * @return {@code null} on success, or a ready, actionable error message
     */
    static String apply(boolean numeric, int codeLength, String ownerKind, String ownerName,
        JsonElement code, Consumer<Value> setter)
    {
        if (code == null || code.isJsonNull())
        {
            setter.accept(null);
            return null;
        }
        if (numeric)
        {
            return applyNumericCode(codeLength, ownerKind, ownerName, code, setter);
        }
        if (!(code.isJsonPrimitive() && code.getAsJsonPrimitive().isString()))
        {
            return "'code' must be a JSON string for " + ownerKind + " '" + ownerName //$NON-NLS-1$ //$NON-NLS-2$
                + "' (codeType=String); got '" + code + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        String s = code.getAsString();
        if (codeLength > 0 && s.length() > codeLength)
        {
            return "'code' \"" + s + "\" (" + s.length() + " char(s)) exceeds " + ownerKind + " '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                + ownerName + "'s codeLength (" + codeLength + ")."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        StringValue sv = McoreFactory.eINSTANCE.createStringValue();
        sv.setValue(s);
        setter.accept(sv);
        return null;
    }

    private static String applyNumericCode(int codeLength, String ownerKind, String ownerName,
        JsonElement code, Consumer<Value> setter)
    {
        if (!(code.isJsonPrimitive() && code.getAsJsonPrimitive().isNumber()))
        {
            return "'code' must be a JSON number for " + ownerKind + " '" + ownerName //$NON-NLS-1$ //$NON-NLS-2$
                + "' (codeType=Number); got '" + code + "'."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        BigDecimal bd;
        try
        {
            bd = code.getAsBigDecimal();
        }
        catch (NumberFormatException e)
        {
            // Valid JSON, but its exponent is outside BigDecimal's int scale (e.g. 1e2147483648).
            return "'code' " + code + " is out of range; a numeric " + ownerKind + " code must be a " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "non-negative integer."; //$NON-NLS-1$
        }
        String error = validateNumericCode(bd, codeLength, ownerKind, ownerName);
        if (error != null)
        {
            return error;
        }
        NumberValue nv = McoreFactory.eINSTANCE.createNumberValue();
        // Store the value scale-NORMALIZED to a plain integer. Without this, an input like
        // 0e-1000000000 (zero with a huge positive scale - it passes the integer and digit
        // checks) would be stored as-is and later explode toPlainString() at render/serialize
        // time. Safe here: the digit cap above bounds the expansion, and the fractional check
        // guarantees setScale(0) is exact.
        nv.setValue(bd.setScale(0));
        setter.accept(nv);
        return null;
    }

    private static String validateNumericCode(BigDecimal bd, int codeLength, String ownerKind, String ownerName)
    {
        if (bd.signum() < 0)
        {
            return "'code' " + bd + " is negative; a numeric " + ownerKind + " code must be a " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + "non-negative integer."; //$NON-NLS-1$
        }
        // Digit-count math on precision/scale - NEVER materialize the integer (toBigInteger/
        // toPlainString on e.g. 1e100000000 would expand a tiny request into a gigabyte), and
        // never stripTrailingZeros() a scale<=0 value either (on 100E+2147483647 the strip
        // itself underflows the int scale and throws before any validation could run).
        long digitCount;
        if (bd.signum() == 0)
        {
            digitCount = 1;
        }
        else if (bd.scale() <= 0)
        {
            // Already an integer by construction; trailing zeros only shift between the
            // unscaled value and the exponent, so precision - scale IS the exact digit count.
            digitCount = (long)bd.precision() - bd.scale();
        }
        else
        {
            // scale > 0: stripping is safe (|scale| can only shrink toward the value's own
            // precision) and decides integer-vs-fractional.
            BigDecimal stripped = bd.stripTrailingZeros();
            if (stripped.scale() > 0)
            {
                return "'code' " + bd + " has a fractional part; a numeric " + ownerKind + " code " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "must be a non-negative integer."; //$NON-NLS-1$
            }
            digitCount = (long)stripped.precision() - stripped.scale();
        }
        long limit = codeLength > 0 ? codeLength : MAX_NUMERIC_CODE_DIGITS;
        if (digitCount > limit)
        {
            return codeLength > 0
                ? "'code' " + bd + " has " + digitCount + " digit(s), exceeding " + ownerKind + " '" //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
                    + ownerName + "'s codeLength (" + codeLength + ")." //$NON-NLS-1$ //$NON-NLS-2$
                : "'code' " + bd + " has " + digitCount + " digit(s), exceeding the platform's " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                    + "numeric precision cap (" + MAX_NUMERIC_CODE_DIGITS + ")."; //$NON-NLS-1$ //$NON-NLS-2$
        }
        return null;
    }
}
