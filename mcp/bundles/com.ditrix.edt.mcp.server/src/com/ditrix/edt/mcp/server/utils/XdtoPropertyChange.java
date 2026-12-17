/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.XdtoPropertyConstraints.validateEffectiveBounds;
import static com.ditrix.edt.mcp.server.utils.XdtoPropertyConstraints.validateEffectiveFixed;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.boolProp;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.firstUnknownKey;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.intProp;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.setOf;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.stringProp;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.toMap;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.unassignableError;
import static com.ditrix.edt.mcp.server.utils.XdtoWriter.resolveQName;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com._1c.g5.v8.dt.mcore.QName;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.XdtoValues.MapResult;
import com.ditrix.edt.mcp.server.utils.XdtoWriter.QNameResult;
import com.ditrix.edt.mcp.server.utils.XdtoWriter.Result;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/** Stages a single property edit. The model is touched only after all checks succeed. */
final class XdtoPropertyChange
{
    private static final String LOWER_BOUND = "lowerBound"; //$NON-NLS-1$
    private static final String UPPER_BOUND = "upperBound"; //$NON-NLS-1$
    private static final String NILLABLE_KEY = "nillable"; //$NON-NLS-1$
    private static final String FIXED_KEY = "fixed"; //$NON-NLS-1$
    private static final String DEFAULT = "default"; //$NON-NLS-1$

    /**
     * Property assignable property names. {@code ref} (a reference to a GLOBAL PROPERTY - a different
     * XDTO concept from a {@code type} reference to a type) is DELIBERATELY excluded for v1 (codex review
     * residual #3 / finding #5): rejected explicitly by {@link #applyPropertyProperties} with a
     * "not yet supported" error rather than silently accepted half-broken (unusable on create since
     * {@code type} alone satisfies the required-attribute check but a caller meaning to use {@code ref}
     * would get no type; and unchecked-target on modify - no verification the referenced global property
     * even exists). A future increment can reintroduce it with real target-existence validation.
     */
    private static final Set<String> PROPERTY_PROPS =
        setOf("type", LOWER_BOUND, UPPER_BOUND, NILLABLE_KEY, FIXED_KEY, DEFAULT); //$NON-NLS-1$

    private final Map<String, JsonElement> values;
    private QName typeQName;
    private Integer lowerBound;
    private Integer upperBound;
    private Boolean nillable;
    private Boolean fixed;
    private String defaultValue;

    private XdtoPropertyChange(Map<String, JsonElement> values)
    {
        this.values = values;
    }

    static Result applyPropertyProperties(Property property, Package pkg, List<JsonObject> properties,
        boolean requireType)
    {
        MapResult mapResult = toMap(properties);
        if (mapResult.error != null)
        {
            return Result.failed(mapResult.error);
        }
        XdtoPropertyChange change = new XdtoPropertyChange(mapResult.values);
        Result error = change.resolveType(pkg, requireType);
        if (error == null) error = change.parseBounds();
        if (error == null) error = change.parseFlags();
        if (error == null) error = change.validate(property, pkg);
        return error == null ? change.apply(property) : error;
    }

    private Result resolveType(Package pkg, boolean requireType)
    {
        if (values.containsKey("ref")) //$NON-NLS-1$
        {
            return Result.failed(ToolResult.error("Property 'ref' (a global-property reference) is not " //$NON-NLS-1$
                + "yet supported; set a 'type' instead (a built-in XSD type name, the name of an " //$NON-NLS-1$
                + "ObjectType already in the same package, or the explicit object form " //$NON-NLS-1$
                + "{nsUri, name}).").toJson()); //$NON-NLS-1$
        }
        String unknown = firstUnknownKey(values.keySet(), PROPERTY_PROPS);
        if (unknown != null)
        {
            return Result.failed(unassignableError(unknown, "an XDTO Property", PROPERTY_PROPS)); //$NON-NLS-1$
        }
        if (requireType && !values.containsKey("type")) //$NON-NLS-1$
        {
            return Result.failed(ToolResult.error("Property 'type' is required: {name:'type', value:'string'} " //$NON-NLS-1$
                + "(a built-in XSD type) or {name:'type', value:{nsUri:'...', name:'...'}}, or the name " //$NON-NLS-1$
                + "of an ObjectType already in the same package (a same-package reference).").toJson()); //$NON-NLS-1$
        }

        // Resolve 'type' up front (before any mutation), so a bad spec leaves the Property untouched.
        if (values.containsKey("type")) //$NON-NLS-1$
        {
            QNameResult r = resolveQName(values.get("type"), pkg, "'type'"); //$NON-NLS-1$ //$NON-NLS-2$
            if (r.error != null)
            {
                return Result.failed(r.error);
            }
            typeQName = r.qname;
        }
        return null;
    }

    private Result parseBounds()
    {
        if (values.containsKey(LOWER_BOUND))
        {
            lowerBound = intProp(values, LOWER_BOUND);
            if (lowerBound == null)
            {
                return Result.failed(
                    ToolResult.error("Property 'lowerBound' must be a non-negative integer.").toJson()); //$NON-NLS-1$
            }
        }
        if (values.containsKey(UPPER_BOUND))
        {
            upperBound = intProp(values, UPPER_BOUND);
            if (upperBound == null)
            {
                return Result.failed(
                    ToolResult.error("Property 'upperBound' must be an integer (-1 for unbounded).").toJson()); //$NON-NLS-1$
            }
        }
        return null;
    }

    private Result parseFlags()
    {
        if (values.containsKey(NILLABLE_KEY))
        {
            nillable = boolProp(values, NILLABLE_KEY);
            if (nillable == null)
            {
                return Result.failed(ToolResult.error("Property 'nillable' must be a boolean (true/false).") //$NON-NLS-1$
                    .toJson());
            }
        }
        if (values.containsKey(FIXED_KEY))
        {
            fixed = boolProp(values, FIXED_KEY);
            if (fixed == null)
            {
                return Result.failed(
                    ToolResult.error("Property 'fixed' must be a boolean (true/false).").toJson()); //$NON-NLS-1$
            }
        }
        if (values.containsKey(DEFAULT))
        {
            defaultValue = stringProp(values, DEFAULT);
            if (defaultValue == null)
            {
                // Present but not a string primitive (object/array/JSON null): reject like the sibling
                // properties above - silently applying would call setDefault(null) and CLEAR an existing
                // default while reporting the property as applied.
                return Result.failed(
                    ToolResult.error("Property 'default' must be a string.").toJson()); //$NON-NLS-1$
            }
        }

        return null;
    }

    private Result validate(Property property, Package pkg)
    {
        // Validate the EFFECTIVE post-change state (this call's new values layered over whatever the
        // property already carries) BEFORE any mutation - a bad combination must leave the property
        // untouched, not partially applied.
        String boundsError = validateEffectiveBounds(property, pkg, lowerBound, upperBound);
        if (boundsError != null)
        {
            return Result.failed(boundsError);
        }
        String fixedError = validateEffectiveFixed(property, values, fixed, defaultValue);
        if (fixedError != null)
        {
            return Result.failed(fixedError);
        }

        return null;
    }

    private Result apply(Property property)
    {
        List<String> applied = new ArrayList<>();
        if (typeQName != null)
        {
            property.setType(typeQName);
            // 'type' and 'ref' are mutually exclusive XDTO alternative forms - clear any pre-existing
            // 'ref' (e.g. from an XML import; this code never SETS 'ref' itself, v1 rejects it above) so
            // a freshly-typed property never ends up carrying both.
            property.setRef(null);
            applied.add("type"); //$NON-NLS-1$
        }
        if (lowerBound != null)
        {
            property.setLowerBound(lowerBound.intValue());
            applied.add(LOWER_BOUND);
        }
        if (upperBound != null)
        {
            property.setUpperBound(upperBound.intValue());
            applied.add(UPPER_BOUND);
        }
        if (nillable != null)
        {
            property.setNillable(nillable.booleanValue());
            applied.add(NILLABLE_KEY);
        }
        if (fixed != null)
        {
            property.setFixed(fixed.booleanValue());
            applied.add(FIXED_KEY);
        }
        if (values.containsKey(DEFAULT))
        {
            property.setDefault(defaultValue);
            applied.add(DEFAULT);
        }
        return Result.ok(applied);
    }
}
