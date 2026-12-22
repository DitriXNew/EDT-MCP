/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com._1c.g5.v8.dt.mcore.QName;
import com._1c.g5.v8.dt.xdto.model.Enumeration;
import com._1c.g5.v8.dt.xdto.model.Import;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com._1c.g5.v8.dt.xdto.model.ValueType;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/**
 * Shared READER that renders an XDTO Package's CONTENT (issue #183 stream 1) - the model behind an
 * {@code XDTOPackage}'s lazy {@code Package} content - to a Markdown section: the package's namespace /
 * form-qualification attributes, summaries of its ObjectTypes and value types, its package-global
 * properties, and its imported-package dependencies. Direct member reads page properties/enumerations.
 * Mirrors {@link DcsStructureReader}: a pure typed-API render (the xdto.model package is NOT Tycho
 * access-restricted, unlike the DCS "default settings" subtree or the form content model, so no EMF
 * reflection is needed here), wired into {@code GetMetadataDetailsTool} the same way.
 *
 * <p>Pure aside from reading the supplied {@link Package}, which the caller must still hold inside its
 * BM transaction when {@link #render} runs (the package is a transient {@code @ExternalProperty} whose
 * containing resource is only valid inside that boundary).</p>
 */
public final class XdtoStructureReader
{
    private static final String VALUE_TYPE = "ValueType"; //$NON-NLS-1$

    /** Shared Markdown table column header: a member's programmatic name. */
    private static final String COLUMN_NAME = "Name"; //$NON-NLS-1$

    /** Shared Markdown table column header: an XDTO type reference. */
    private static final String COLUMN_TYPE = "Type"; //$NON-NLS-1$

    private static final String PROPERTY_SEPARATOR = ".Property."; //$NON-NLS-1$

    private XdtoStructureReader()
    {
        // utility class
    }

    /**
     * Renders the default package page, with type summaries rather than nested collection expansion.
     *
     * @param fqn the (normalized) XDTOPackage FQN, for the heading
     * @param pkg the resolved package content (must still be inside the caller's read/rollback
     *            transaction); {@code null} renders a minimal note
     * @return the Markdown section
     */
    public static String render(String fqn, Package pkg)
    {
        return render(fqn, pkg, Pagination.DEFAULT_LIMIT, 0);
    }

    /** Detached result; no lazy XDTO objects escape the caller's rollback transaction. */
    public record MemberResult(String text, String error, String readAddress)
    {
        public MemberResult(String text, String error) { this(text, error, null); }
    }

    /** Returns a member address's owning package, preserving XML Names after its first two segments. */
    public static String memberPackageFqn(String fqn)
    {
        String normalized = MetadataTypeUtils.normalizeFqn(fqn);
        if (normalized == null) { return null; }
        String[] parts = normalized.split("\\.", 3); //$NON-NLS-1$
        return parts.length == 3 && "XDTOPackage".equals(parts[0]) && !parts[1].isBlank() //$NON-NLS-1$
            ? parts[0] + "." + parts[1] : null; //$NON-NLS-1$
    }

    /**
     * Reads one XML-named member. An exact whole ObjectType Name wins before nested Property lookup;
     * otherwise the longest existing ObjectType prefix wins. Dots are literal Name characters.
     * This read-only grammar deliberately does not broaden the metadata writers' accepted addresses.
     */
    public static MemberResult renderMember(String fqn, Package pkg, int limit, int offset)
    {
        String packageFqn = memberPackageFqn(fqn);
        if (pkg == null)
        {
            return new MemberResult(null, "Cannot read XDTO member '" + fqn //$NON-NLS-1$
                + "': package content is unavailable; retry when the project is ready."); //$NON-NLS-1$
        }
        String normalized = MetadataTypeUtils.normalizeFqn(fqn);
        String tail = packageFqn == null ? "" : normalized.substring(packageFqn.length() + 1); //$NON-NLS-1$
        String[] parts = tail.split("\\.", 2); //$NON-NLS-1$
        StringBuilder sb = new StringBuilder("\n## XDTO member: ") //$NON-NLS-1$
            .append(normalized).append("\n\n"); //$NON-NLS-1$
        if (parts.length == 2 && !parts[1].isEmpty())
        {
            String text = renderKindMember(sb, pkg, parts[0], parts[1], limit, offset);
            if (text != null) { return new MemberResult(text, null); }
        }
        return new MemberResult(null, "XDTO member not found: '" + fqn //$NON-NLS-1$
            + "'. Read package '" + packageFqn //$NON-NLS-1$
            + "' with limit/offset; use ObjectType.<Name>, ValueType.<Name>, Property.<Name>, or " //$NON-NLS-1$
            + "ObjectType.<Name>.Property.<Name>. XML Names are case-sensitive; " //$NON-NLS-1$
            + "quote a Name to disambiguate dots, e.g. ObjectType.\"A.B\"."); //$NON-NLS-1$
    }

    /** Renders the member {@code name} of the address kind {@code kind}; {@code null} when there is none. */
    private static String renderKindMember(StringBuilder sb, Package pkg, String kind, String name, int limit,
        int offset)
    {
        if (XdtoWriter.KIND_OBJECT_TYPE.equalsIgnoreCase(kind))
        {
            return renderObjectTypeMember(sb, pkg, name, limit, offset);
        }
        if (VALUE_TYPE.equalsIgnoreCase(kind))
        {
            ValueType type = findNamed(pkg.getTypes(), unquoteName(name), ValueType::getName);
            if (type != null)
            {
                List<Enumeration> values = page(sb, type.getEnumerations(), limit, offset);
                renderValueType(sb, type, values);
                return sb.toString();
            }
            return null;
        }
        if ("Property".equalsIgnoreCase(kind)) //$NON-NLS-1$
        {
            Property property = findNamed(pkg.getProperties(), unquoteName(name), Property::getName);
            if (property != null)
            {
                renderPropertyTable(sb, List.of(property));
                return sb.toString();
            }
        }
        return null;
    }

    /** Renders an ObjectType member: a whole type, else a property of the longest type prefix; or {@code null}. */
    private static String renderObjectTypeMember(StringBuilder sb, Package pkg, String name, int limit, int offset)
    {
        if (name.startsWith("\"")) //$NON-NLS-1$
        {
            String quoted = renderQuotedObjectMember(sb, pkg, name, limit, offset);
            if (quoted != null) { return quoted; }
        }
        ObjectType type = findNamed(pkg.getObjects(), name, ObjectType::getName);
        if (type != null)
        {
            List<Property> properties = page(sb, type.getProperties(), limit, offset);
            renderObjectType(sb, type, properties);
            return sb.toString();
        }
        ObjectType owner = longestOwnerPrefix(pkg.getObjects(), name);
        if (owner != null)
        {
            String propertyName = name.substring(owner.getName().length() + PROPERTY_SEPARATOR.length());
            Property property = findNamed(owner.getProperties(), unquoteName(propertyName), Property::getName);
            if (property != null)
            {
                renderPropertyTable(sb, List.of(property));
                return sb.toString();
            }
        }
        return null;
    }

    /** The ObjectType whose Name followed by {@code .Property.} is the longest prefix of {@code name}, or null. */
    private static ObjectType longestOwnerPrefix(List<ObjectType> objects, String name)
    {
        ObjectType owner = null;
        for (ObjectType candidate : objects)
        {
            String candidateName = candidate.getName();
            if (candidateName != null && name.startsWith(candidateName)
                && name.regionMatches(true, candidateName.length(), PROPERTY_SEPARATOR,
                    0, PROPERTY_SEPARATOR.length())
                && (owner == null || candidate.getName().length() > owner.getName().length()))
            {
                owner = candidate;
            }
        }
        return owner;
    }

    /** XML Names cannot contain quotes, so quoted Names need no escape grammar. */
    private static String unquoteName(String name)
    {
        return name.length() > 2 && name.startsWith("\"") && name.endsWith("\"") //$NON-NLS-1$ //$NON-NLS-2$
            ? name.substring(1, name.length() - 1) : name;
    }

    private static String renderQuotedObjectMember(StringBuilder sb, Package pkg, String name, int limit, int offset)
    {
        int closing = name.indexOf('"', 1);
        if (closing <= 1) { return null; }
        ObjectType type = findNamed(pkg.getObjects(), name.substring(1, closing), ObjectType::getName);
        if (type == null) { return null; }
        String tail = name.substring(closing + 1);
        if (tail.isEmpty())
        {
            renderObjectType(sb, type, page(sb, type.getProperties(), limit, offset));
            return sb.toString();
        }
        if (tail.regionMatches(true, 0, PROPERTY_SEPARATOR, 0, PROPERTY_SEPARATOR.length()))
        {
            String propertyName = unquoteName(tail.substring(PROPERTY_SEPARATOR.length()));
            Property property = findNamed(type.getProperties(), propertyName, Property::getName);
            if (property != null)
            {
                renderPropertyTable(sb, List.of(property));
                return sb.toString();
            }
        }
        return null;
    }

    private static <T> T findNamed(List<T> items, String name, Function<T, String> getName)
    {
        return items.stream().filter(item -> java.util.Objects.equals(name, getName.apply(item)))
            .findFirst().orElse(null);
    }

    /** Pages top-level members in object-type, global-property, value-type order; imports stay visible. */
    public static String render(String fqn, Package pkg, int limit, int offset)
    {
        StringBuilder sb = new StringBuilder("\n## XDTO content: ").append(fqn) //$NON-NLS-1$
            .append("\n\n"); //$NON-NLS-1$
        if (pkg == null)
        {
            return sb.append("_(no package content)_\n").toString(); //$NON-NLS-1$
        }
        List<Object> members = new ArrayList<>();
        members.addAll(pkg.getObjects());
        members.addAll(pkg.getProperties());
        members.addAll(pkg.getTypes());
        List<Object> selected = page(sb, members, limit, offset);
        renderPackageAttributes(sb, pkg);
        renderObjectTypeSummaries(sb, fqn, selected.stream().filter(ObjectType.class::isInstance)
            .map(ObjectType.class::cast).toList());
        renderPackageProperties(sb, selected.stream().filter(Property.class::isInstance)
            .map(Property.class::cast).toList());
        renderValueTypeSummaries(sb, fqn, selected.stream().filter(ValueType.class::isInstance)
            .map(ValueType.class::cast).toList());
        renderDependencies(sb, pkg);
        return sb.toString();
    }

    /** Exact follow-up for the first selected member; computed while the lazy package is still valid. */
    public static String firstMemberAddress(String fqn, Package pkg, int offset)
    {
        if (pkg == null) { return null; }
        int index = Math.max(0, offset);
        if (index < pkg.getObjects().size())
        {
            return memberAddress(fqn, XdtoWriter.KIND_OBJECT_TYPE, pkg.getObjects().get(index).getName());
        }
        index -= pkg.getObjects().size();
        if (index < pkg.getProperties().size())
        {
            return memberAddress(fqn, "Property", pkg.getProperties().get(index).getName()); //$NON-NLS-1$
        }
        index -= pkg.getProperties().size();
        return index < pkg.getTypes().size()
            ? memberAddress(fqn, VALUE_TYPE, pkg.getTypes().get(index).getName()) : null;
    }

    private static String memberAddress(String fqn, String kind, String name)
    {
        return MetadataTypeUtils.normalizeFqn(fqn) + "." + kind //$NON-NLS-1$
            + ".\"" + name + "\""; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /** JSON arguments preserve dotted XML Names and disambiguate ObjectType/Property collisions. */
    public static String readArguments(String address)
    {
        JsonArray addresses = new JsonArray();
        addresses.add(address);
        JsonObject arguments = new JsonObject();
        arguments.add("objectFqns", addresses); //$NON-NLS-1$
        arguments.addProperty(McpKeys.LIMIT, Pagination.DEFAULT_LIMIT);
        arguments.addProperty("offset", 0); //$NON-NLS-1$
        return arguments.toString();
    }

    private static void renderMemberSummary(StringBuilder sb, String label, int count, String address)
    {
        sb.append("**").append(label).append(":** ").append(count) //$NON-NLS-1$ //$NON-NLS-2$
            .append(". Read with `") //$NON-NLS-1$
            .append(readArguments(address)).append("`; page with limit/offset.\n\n"); //$NON-NLS-1$
    }

    private static <T> List<T> page(StringBuilder sb, List<T> items, int limit, int offset)
    {
        int start = Math.min(Math.max(0, offset), items.size());
        int end = start + Math.min(Pagination.clampLimit(limit, Pagination.MAX_LIMIT), items.size() - start);
        sb.append("**Total:** ").append(items.size()); //$NON-NLS-1$
        sb.append(start == end && !items.isEmpty() ? " (no rows at offset " + offset + ")" //$NON-NLS-1$ //$NON-NLS-2$
            : Pagination.pageNotice(start, end - start, items.size())).append("\n\n"); //$NON-NLS-1$
        return items.subList(start, end);
    }

    // ==================== Package attributes ====================

    private static void renderPackageAttributes(StringBuilder sb, Package pkg)
    {
        sb.append("**Namespace (nsUri):** ").append(emptyIfNull(pkg.getNsUri())).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        if (pkg.isSetElementFormQualified())
        {
            sb.append("**Element form qualified:** ").append(pkg.isElementFormQualified()).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        if (pkg.isSetAttributeFormQualified())
        {
            sb.append("**Attribute form qualified:** ").append(pkg.isAttributeFormQualified()) //$NON-NLS-1$
                .append("\n\n"); //$NON-NLS-1$
        }
    }

    // ==================== Object types ====================

    private static void renderObjectTypeSummaries(StringBuilder sb, String fqn, List<ObjectType> types)
    {
        if (types.isEmpty())
        {
            return;
        }
        sb.append("### Object types\n\n"); //$NON-NLS-1$
        for (ObjectType type : types)
        {
            renderObjectType(sb, type, List.of());
            renderMemberSummary(sb, "Properties", type.getProperties().size(), //$NON-NLS-1$
                memberAddress(fqn, XdtoWriter.KIND_OBJECT_TYPE, type.getName()));
        }
    }

    private static void renderObjectType(StringBuilder sb, ObjectType type, List<Property> properties)
    {
        sb.append("#### ").append(nameOrUnnamed(type.getName())); //$NON-NLS-1$
        String flags = objectTypeFlagsSummary(type);
        if (!flags.isEmpty())
        {
            sb.append(" (").append(flags).append(')'); //$NON-NLS-1$
        }
        sb.append("\n\n"); //$NON-NLS-1$
        QName baseType = type.getBaseType();
        if (baseType != null)
        {
            sb.append("**Base type:** ").append(describeQName(baseType)).append("\n\n"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        renderPropertyTable(sb, properties);
    }

    /** Comma-joined list of the object type's SET (non-default) boolean flags. */
    private static String objectTypeFlagsSummary(ObjectType type)
    {
        List<String> flags = new java.util.ArrayList<>();
        if (type.isSetOpen())
        {
            flags.add("open=" + type.isOpen()); //$NON-NLS-1$
        }
        if (type.isSetAbstract())
        {
            flags.add("abstract=" + type.isAbstract()); //$NON-NLS-1$
        }
        if (type.isSetMixed())
        {
            flags.add("mixed=" + type.isMixed()); //$NON-NLS-1$
        }
        if (type.isSetOrdered())
        {
            flags.add("ordered=" + type.isOrdered()); //$NON-NLS-1$
        }
        if (type.isSetSequenced())
        {
            flags.add("sequenced=" + type.isSequenced()); //$NON-NLS-1$
        }
        return String.join(", ", flags); //$NON-NLS-1$
    }

    // ==================== Properties (shared: object-owned and package-global) ====================

    private static void renderPackageProperties(StringBuilder sb, List<Property> properties)
    {
        if (properties.isEmpty())
        {
            return;
        }
        sb.append("### Package-global properties\n\n"); //$NON-NLS-1$
        renderPropertyTable(sb, properties);
    }

    private static void renderPropertyTable(StringBuilder sb, List<Property> properties)
    {
        if (properties.isEmpty())
        {
            return;
        }
        sb.append(MarkdownUtils.tableHeader(COLUMN_NAME, COLUMN_TYPE, "Bounds", "Nillable", "Fixed", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "Default", "Ref")); //$NON-NLS-1$ //$NON-NLS-2$
        for (Property property : properties)
        {
            sb.append(MarkdownUtils.tableRow(nameOrUnnamed(property.getName()),
                describeQName(property.getType()), boundsSummary(property), nillableSummary(property),
                fixedSummary(property), defaultSummary(property), describeQName(property.getRef())));
        }
        sb.append('\n');
    }

    /** {@code "[lower..upper]"} when either bound is explicitly SET, else {@code ""} (platform defaults). */
    private static String boundsSummary(Property property)
    {
        if (!property.isSetLowerBound() && !property.isSetUpperBound())
        {
            return ""; //$NON-NLS-1$
        }
        int lower = property.getLowerBound();
        int upper = property.getUpperBound();
        return "[" + lower + ".." + (upper < 0 ? "*" : Integer.toString(upper)) + "]"; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
    }

    private static String nillableSummary(Property property)
    {
        return property.isSetNillable() ? Boolean.toString(property.isNillable()) : ""; //$NON-NLS-1$
    }

    /** {@code "true"/"false"} when {@code fixed} is explicitly SET, else {@code ""} - mirrors {@link #nillableSummary}. */
    private static String fixedSummary(Property property)
    {
        return property.isSetFixed() ? Boolean.toString(property.isFixed()) : ""; //$NON-NLS-1$
    }

    /**
     * The property's {@code default} value: a blank cell when ABSENT ({@code null} - {@link Property}
     * has no {@code isSetDefault()} pair, {@code null} is the only absent signal), the quoted marker
     * {@code ""} for an EXPLICIT EMPTY default (a legitimate value, e.g. under {@code fixed=true} -
     * rendering it blank would make the read-back lossy), else the value itself.
     */
    private static String defaultSummary(Property property)
    {
        String value = property.getDefault();
        if (value == null)
        {
            return ""; //$NON-NLS-1$
        }
        return value.isEmpty() ? "\"\"" : value; //$NON-NLS-1$
    }

    // ==================== Value types / enumerations ====================

    private static void renderValueTypeSummaries(StringBuilder sb, String fqn, List<ValueType> types)
    {
        if (types.isEmpty())
        {
            return;
        }
        sb.append("### Value types\n\n"); //$NON-NLS-1$
        for (ValueType type : types)
        {
            renderValueType(sb, type, List.of());
            renderMemberSummary(sb, "Enumerations", type.getEnumerations().size(), //$NON-NLS-1$
                memberAddress(fqn, VALUE_TYPE, type.getName()));
        }
        sb.append('\n');
    }

    private static void renderValueType(StringBuilder sb, ValueType type, List<Enumeration> enumerations)
    {
        sb.append("- **").append(nameOrUnnamed(type.getName())).append("**"); //$NON-NLS-1$ //$NON-NLS-2$
        QName baseType = type.getBaseType();
        if (baseType != null)
        {
            sb.append(" (base: ").append(describeQName(baseType)).append(')'); //$NON-NLS-1$
        }
        sb.append('\n');
        if (!enumerations.isEmpty())
        {
            sb.append("  - Enumerations: ").append(String.join(", ", enumerations.stream() //$NON-NLS-1$ //$NON-NLS-2$
                .map(value -> emptyIfNull(value.getContent())).toList())).append('\n');
        }
    }

    // ==================== Dependencies (imports) ====================

    private static void renderDependencies(StringBuilder sb, Package pkg)
    {
        List<Import> dependencies = pkg.getDependencies();
        if (dependencies.isEmpty())
        {
            return;
        }
        sb.append("### Dependencies\n\n"); //$NON-NLS-1$
        sb.append(MarkdownUtils.tableHeader("Namespace", "Location")); //$NON-NLS-1$ //$NON-NLS-2$
        for (Import dependency : dependencies)
        {
            sb.append(MarkdownUtils.tableRow(emptyIfNull(dependency.getNamespace()),
                emptyIfNull(dependency.getLocation())));
        }
        sb.append('\n');
    }

    // ==================== shared helpers ====================

    /**
     * Describes an mcore {@link QName} as {@code "name"}, or {@code "name [nsUri]"} when the namespace
     * is present (no prefix registry is maintained here, so the raw {@code nsUri} is shown rather than a
     * synthesized prefix).
     *
     * @return the described QName, or {@code ""} when {@code qname} is {@code null}
     */
    private static String describeQName(QName qname)
    {
        if (qname == null)
        {
            return ""; //$NON-NLS-1$
        }
        String name = emptyIfNull(qname.getName());
        String nsUri = qname.getNsUri();
        return nonEmpty(nsUri) ? name + " [" + nsUri + "]" : name; //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static String nameOrUnnamed(String name)
    {
        return nonEmpty(name) ? name : "(unnamed)"; //$NON-NLS-1$
    }

    private static String emptyIfNull(String value)
    {
        return nonEmpty(value) ? value : ""; //$NON-NLS-1$
    }

    private static boolean nonEmpty(String value)
    {
        return value != null && !value.isEmpty();
    }
}
