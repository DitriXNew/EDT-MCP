/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import static com.ditrix.edt.mcp.server.utils.XdtoMembers.findLocalType;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.setOf;
import static com.ditrix.edt.mcp.server.utils.XdtoValues.stringMember;

import java.util.Set;

import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.QName;
import com._1c.g5.v8.dt.xdto.model.Import;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Type;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.XdtoWriter.QNameResult;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

final class XdtoQNameResolver
{
    private static final String NS_URI = "nsUri"; //$NON-NLS-1$

    private XdtoQNameResolver() { }

    /** The standard XML Schema namespace, used for the primitive-type-name QName shorthand. */
    private static final String XSD_NS = "http://www.w3.org/2001/XMLSchema"; //$NON-NLS-1$

    /**
     * The full set of XSD built-in datatype local names (19 primitives + 25 derived) accepted for the
     * bare-STRING {@code type}/{@code ref} shorthand. Case-SENSITIVE (matches XSD's own canonical
     * casing, e.g. {@code "dateTime"} not {@code "datetime"}) - a name outside this set is rejected
     * rather than silently becoming an invalid {@code xs:<typo>} reference.
     */
    private static final Set<String> XSD_BUILTIN_TYPES = setOf(
        // primitives
        "string", "boolean", "decimal", "float", "double", "duration", "dateTime", "time", "date", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$ //$NON-NLS-9$
        "gYearMonth", "gYear", "gMonthDay", "gDay", "gMonth", "hexBinary", "base64Binary", "anyURI", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        "QName", "NOTATION", //$NON-NLS-1$ //$NON-NLS-2$
        // derived
        "normalizedString", "token", "language", "NMTOKEN", "NMTOKENS", "Name", "NCName", "ID", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        "IDREF", "IDREFS", "ENTITY", "ENTITIES", "integer", "nonPositiveInteger", "negativeInteger", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        "long", "int", "short", "byte", "nonNegativeInteger", "unsignedLong", "unsignedInt", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        "unsignedShort", "unsignedByte", "positiveInteger", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        // the two XSD/EDT root ur-types (codex review residual #2/finding #4: a valid shorthand, not a typo)
        "anySimpleType", "anyType"); //$NON-NLS-1$ //$NON-NLS-2$

    static QNameResult resolveQName(JsonElement spec, Package pkg, String fieldLabel)
    {
        if (spec == null || spec.isJsonNull())
        {
            return QNameResult.failed(ToolResult.error(fieldLabel + " must not be null.").toJson()); //$NON-NLS-1$
        }
        if (spec.isJsonPrimitive() && spec.getAsJsonPrimitive().isString())
        {
            return resolveQNameShorthand(spec.getAsString().trim(), pkg, fieldLabel);
        }
        if (spec.isJsonObject())
        {
            return resolveQNameObjectForm(spec.getAsJsonObject(), pkg, fieldLabel);
        }
        return QNameResult.failed(ToolResult.error(fieldLabel + " must be a string (the EXACT name of an " //$NON-NLS-1$
            + "ObjectType already in the same package, or a built-in XSD type name) or an object " //$NON-NLS-1$
            + "{nsUri, name}.").toJson()); //$NON-NLS-1$
    }

    /**
     * The bare-STRING shorthand branch of {@link #resolveQName}: an exact same-package ObjectType name,
     * else a whitelisted XSD built-in, else a rejection (never a silently-invented namespace).
     */
    private static QNameResult resolveQNameShorthand(String token, Package pkg, String fieldLabel)
    {
        if (token.isEmpty())
        {
            return QNameResult.failed(ToolResult.error(fieldLabel + " must be a non-empty string or an " //$NON-NLS-1$
                + "object {nsUri, name}.").toJson()); //$NON-NLS-1$
        }
        Type sameName = findLocalType(pkg, token);
        if (sameName != null)
        {
            QName qname = McoreFactory.eINSTANCE.createQName();
            qname.setNsUri(pkg.getNsUri());
            qname.setName(sameName.getName());
            return QNameResult.of(qname);
        }
        if (XSD_BUILTIN_TYPES.contains(token))
        {
            QName qname = McoreFactory.eINSTANCE.createQName();
            qname.setNsUri(XSD_NS);
            qname.setName(token);
            return QNameResult.of(qname);
        }
        return QNameResult.failed(ToolResult.error(fieldLabel + " '" + token + "' is neither the EXACT " //$NON-NLS-1$ //$NON-NLS-2$
            + "(case-sensitive) name of an ObjectType already in the same package nor a built-in XSD " //$NON-NLS-1$
            + "type (e.g. 'string', 'boolean', 'decimal', 'dateTime', 'date', 'int'). Use the exact " //$NON-NLS-1$
            + "ObjectType name, a built-in XSD type name, or the explicit object form {nsUri, name} for " //$NON-NLS-1$
            + "a cross-namespace reference.").toJson()); //$NON-NLS-1$
    }

    /** The {@code {nsUri, name}} object-form branch of {@link #resolveQName}, with the Import reachability check. */
    private static QNameResult resolveQNameObjectForm(JsonObject obj, Package pkg, String fieldLabel)
    {
        String name = stringMember(obj, "name"); //$NON-NLS-1$
        if (name == null || name.isEmpty())
        {
            return QNameResult.failed(ToolResult.error(fieldLabel + " object form needs a non-empty " //$NON-NLS-1$
                + "'name', e.g. {nsUri:'http://www.w3.org/2001/XMLSchema', name:'string'}.").toJson()); //$NON-NLS-1$
        }
        String nsUri = stringMember(obj, NS_URI);
        if (nsUri == null && obj.has(NS_URI) && !obj.get(NS_URI).isJsonNull())
        {
            // A PRESENT but non-string nsUri is malformed input - treating it like an omitted one
            // would silently default to the XSD namespace and persist a different reference than
            // the caller supplied.
            return QNameResult.failed(ToolResult.error(fieldLabel
                + " 'nsUri' must be a string when present.").toJson()); //$NON-NLS-1$
        }
        String resolvedNsUri = nsUri != null && !nsUri.isEmpty() ? nsUri : XSD_NS;
        String importError = validateNamespaceReachable(resolvedNsUri, pkg, fieldLabel);
        if (importError != null)
        {
            return QNameResult.failed(importError);
        }
        return resolveName(pkg, fieldLabel, resolvedNsUri, name);
    }

    private static QNameResult resolveName(Package pkg, String fieldLabel, String resolvedNsUri, String name)
    {
        // The object form's 'name' is free-text (unlike the bare-STRING shorthand, whose same-package
        // ObjectType branch never reaches here): when the RESOLVED namespace is XSD, the name must still
        // be one of the whitelisted built-ins, or a typo like {name:'strng'} (explicit or via the
        // omitted-nsUri default) would silently persist an invalid 'xs:strng' reference (issue #183 P2 -
        // the bare-string shorthand already rejects this; the object form did not).
        if (XSD_NS.equals(resolvedNsUri) && !XSD_BUILTIN_TYPES.contains(name))
        {
            return QNameResult.failed(ToolResult.error(fieldLabel + " name '" + name + "' is not a " //$NON-NLS-1$ //$NON-NLS-2$
                + "built-in XSD type (e.g. 'string', 'boolean', 'decimal', 'dateTime', 'date', 'int'); " //$NON-NLS-1$
                + "the XSD namespace only accepts a built-in type name.").toJson()); //$NON-NLS-1$
        }
        // Same parity for the package's OWN namespace: the bare-string shorthand only resolves to an
        // ObjectType that actually exists, so the object form must not silently persist a dangling
        // same-package reference (e.g. {nsUri: <own ns>, name: 'Adress'} with no such ObjectType).
        // The persisted name is the RESOLVED ObjectType's stored name: findObjectType tolerates a yo
        // spelling variant, and serializing the raw input would dangle against the stored name.
        if (pkg != null && !XSD_NS.equals(resolvedNsUri) && resolvedNsUri.equals(pkg.getNsUri()))
        {
            Type localTarget = findLocalType(pkg, name);
            if (localTarget == null)
            {
                return QNameResult.failed(ToolResult.error(fieldLabel + " name '" + name + "' does not match " //$NON-NLS-1$ //$NON-NLS-2$
                    + "any ObjectType or value type in this package (its own namespace '" + resolvedNsUri //$NON-NLS-1$
                    + "'). Create the ObjectType first, or reference an imported / XSD type.").toJson()); //$NON-NLS-1$
            }
            name = localTarget.getName();
        }
        // An IMPORTED-namespace name is free text so far - the XSD branch has its whitelist and
        // the own-namespace branch resolves a real local type, but an imported name like
        // "123 bad" would persist an invalid XML local name.
        if (!isNcNameLite(name))
        {
            return QNameResult.failed(ToolResult.error(fieldLabel + " name " + QUOTE + name + QUOTE + " is not a " //$NON-NLS-1$ //$NON-NLS-2$
                + "valid XML type name (must start with a letter or underscore and contain only " //$NON-NLS-1$
                + "letters, digits, underscores, dots or hyphens).").toJson()); //$NON-NLS-1$
        }
        QName qname = McoreFactory.eINSTANCE.createQName();
        qname.setNsUri(resolvedNsUri);
        qname.setName(name);
        return QNameResult.of(qname);
    }

    /** XML NCName-lite: letter/underscore start; letters, digits, underscore, dot, hyphen after. */
    private static boolean isNcNameLite(String name)
    {
        if (name == null || name.isEmpty()
            || (!Character.isLetter(name.charAt(0)) && name.charAt(0) != UNDERSCORE))
        {
            return false;
        }
        for (int i = 1; i < name.length(); i++)
        {
            char c = name.charAt(i);
            if (!isNameCharacter(c))
            {
                return false;
            }
        }
        return true;
    }

    private static boolean isNameCharacter(char c)
    {
        return Character.isLetterOrDigit(c) || c == UNDERSCORE || c == DOT || c == HYPHEN;
    }

    private static final String QUOTE = String.valueOf((char)39); // apostrophe, kept out of the literal
    private static final char UNDERSCORE = 95;   // underscore
    private static final char DOT = 46;          // .
    private static final char HYPHEN = 45;       // -

    /**
     * Validates that {@code nsUri} is REACHABLE from {@code pkg}: the XSD namespace and the package's
     * OWN namespace are implicitly reachable (no Import needed); any other namespace must have a
     * matching {@link Import} in {@code pkg.getDependencies()} - an unimported namespace is an invalid
     * XDTO reference (EDT's own validator would reject it). Returns a ready JSON error, or {@code null}
     * when {@code nsUri} is reachable (or {@code pkg} is {@code null}, in which case the check no-ops -
     * the caller has no package context to check against).
     */
    private static String validateNamespaceReachable(String nsUri, Package pkg, String fieldLabel)
    {
        if (pkg == null || XSD_NS.equals(nsUri) || nsUri.equals(pkg.getNsUri()))
        {
            return null;
        }
        for (Import dependency : pkg.getDependencies())
        {
            if (nsUri.equals(dependency.getNamespace()))
            {
                return null;
            }
        }
        return ToolResult.error(fieldLabel + " namespace '" + nsUri + "' is not reachable from this XDTO " //$NON-NLS-1$ //$NON-NLS-2$
            + "package (no matching entry in its Import dependencies, and it is neither the XSD " //$NON-NLS-1$
            + "namespace nor the package's own namespace). Add an Import for it first, or use the " //$NON-NLS-1$
            + "package's own namespace / a built-in XSD type.").toJson(); //$NON-NLS-1$
    }
}
