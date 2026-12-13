/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;

import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.naming.ITopObjectFqnGenerator;
import com._1c.g5.v8.dt.mcore.QName;
import com._1c.g5.v8.dt.metadata.mdclass.XDTOPackage;
import com._1c.g5.v8.dt.xdto.model.ObjectType;
import com._1c.g5.v8.dt.xdto.model.Package;
import com._1c.g5.v8.dt.xdto.model.Property;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * Authors the MEMBERS (ObjectTypes and Properties) of an XDTO Package (issue #183 stream 1) - the
 * {@link Package} model behind an {@code XDTOPackage}'s lazy {@code @ExternalProperty} content, reached
 * by the caller inside a BM boundary from {@code XDTOPackage.getPackage()} (the same transient
 * {@code @ExternalProperty} shape {@link DcsWriter} authors for a report's Data Composition Schema and
 * {@code SpreadsheetTemplateWriter} authors for a template's spreadsheet content).
 *
 * <p>Unlike {@link DcsWriter} (a bulk JSON spec applied wholesale to a schema), an XDTO Package's
 * CONTENTS are addressed one member at a time, by a 1C full-name FQN - the SAME per-member addressing
 * {@code create_metadata} / {@code modify_metadata} / {@code delete_metadata} already use for a
 * mdclass member (an Attribute, a TabularSection, ...). Because an XDTO {@link ObjectType} / {@link
 * Property} is NOT an {@code MdObject} (they live in the wholly separate, PUBLIC (not
 * access-restricted) {@code com._1c.g5.v8.dt.xdto.model} package), {@link MetadataNodeResolver} cannot
 * see them, so this class provides its own small FQN grammar ({@link #parseMemberRef}) mirroring the
 * {@code Type.Name.Kind.Name(.Kind.Name)*} shape:</p>
 *
 * <ul>
 * <li>{@code XDTOPackage.<Package>.ObjectType.<Name>} - an ObjectType in the package
 * ({@link Kind#OBJECT_TYPE});</li>
 * <li>{@code XDTOPackage.<Package>.Property.<Name>} - a PACKAGE-GLOBAL property ({@code Package.getProperties()},
 * {@link Kind#PACKAGE_PROPERTY});</li>
 * <li>{@code XDTOPackage.<Package>.ObjectType.<Type>.Property.<Name>} - a property nested in an
 * ObjectType ({@code ObjectType.getProperties()}, {@link Kind#OBJECT_TYPE_PROPERTY}).</li>
 * </ul>
 *
 * <p>Every mutator here uses the TYPED xdto.model API directly ({@code XdtoFactory.eINSTANCE}, typed
 * getters/setters) - never a reflective {@code eSet} - because, unlike the DCS "default settings" subtree
 * or the form content model, the xdto.model package is NOT Tycho access-restricted (see the Property /
 * ObjectType / Package javadoc - all public API), so there is no reason to fall back to reflection.</p>
 *
 * <p>A Property's {@code type} is an mcore {@link QName} (a {@code {nsUri, name}} pair). {@link #resolveQName}
 * accepts either the explicit object form {@code {nsUri, name}} (its {@code nsUri} must be the XSD
 * namespace, the package's own namespace, or a namespace reachable via a {@code Package.getDependencies()}
 * {@link com._1c.g5.v8.dt.xdto.model.Import}) or a shorthand STRING: an EXACT (case-sensitive) name match against an ObjectType
 * already in the SAME package resolves to a same-package reference ({@code nsUri} = the package's own
 * {@code nsUri}); any other string must be a whitelisted XSD built-in datatype name
 * ({@link XdtoQNameResolver#XSD_BUILTIN_TYPES}, under {@code http://www.w3.org/2001/XMLSchema}) - a bare string matching
 * neither is REJECTED (never silently turned into an invalid {@code xs:<typo>} reference). {@code ref}
 * (a reference to a GLOBAL PROPERTY - a different XDTO concept) is NOT supported for v1 - see
 * {@link XdtoPropertyChange#PROPERTY_PROPS}'s javadoc.</p>
 *
 * <p>Does NOT open a transaction and does NOT force-export - the caller ({@code CreateMetadataTool} /
 * {@code ModifyMetadataTool} / {@code DeleteMetadataTool}) reaches the {@link Package} inside its own BM
 * write boundary (materializing + {@code attachTopObject}-ing it exactly like a DCS schema / a
 * spreadsheet template) and drains it to the sibling {@code .xdto} after this returns.</p>
 */
public final class XdtoWriter
{
    /** Canonical English singular type token for the XDTOPackage top object (mirrors CreateMetadataTool). */
    private static final String TYPE_XDTO_PACKAGE = "XDTOPackage"; //$NON-NLS-1$

    /** FQN kind token addressing an ObjectType member. */
    private static final String KIND_OBJECT_TYPE = "ObjectType"; //$NON-NLS-1$

    /** FQN kind token addressing a Property member (package-global or nested in an ObjectType). */
    private static final String KIND_PROPERTY = "Property"; //$NON-NLS-1$

    private XdtoWriter()
    {
        // Utility class
    }

    // ==================== FQN member addressing ====================

    /** The kind of XDTO member an {@link MemberRef} addresses. */
    public enum Kind
    {
        /** {@code XDTOPackage.<Package>.ObjectType.<Name>}. */
        OBJECT_TYPE,
        /** {@code XDTOPackage.<Package>.Property.<Name>} (package-global). */
        PACKAGE_PROPERTY,
        /** {@code XDTOPackage.<Package>.ObjectType.<Type>.Property.<Name>}. */
        OBJECT_TYPE_PROPERTY
    }

    /**
     * A parsed XDTO member FQN: the owning package's own (2-part) FQN, the addressed ObjectType /
     * Property names (whichever apply to {@link #kind}), and the {@link Kind}.
     */
    public static final class MemberRef
    {
        /** Normalized 2-part FQN of the owning XDTOPackage, e.g. {@code "XDTOPackage.MyPackage"}. */
        public final String packageFqn;
        /** The ObjectType name; non-{@code null} for {@link Kind#OBJECT_TYPE} / {@link Kind#OBJECT_TYPE_PROPERTY}. */
        public final String objectTypeName;
        /** The Property name; non-{@code null} for {@link Kind#PACKAGE_PROPERTY} / {@link Kind#OBJECT_TYPE_PROPERTY}. */
        public final String propertyName;
        public final Kind kind;

        MemberRef(String packageFqn, String objectTypeName, String propertyName, Kind kind)
        {
            this.packageFqn = packageFqn;
            this.objectTypeName = objectTypeName;
            this.propertyName = propertyName;
            this.kind = kind;
        }

        /** The addressed member's own name (the trailing FQN segment), for messages / result payloads. */
        public String memberName()
        {
            return kind == Kind.OBJECT_TYPE ? objectTypeName : propertyName;
        }
    }

    /**
     * Parses an XDTO member FQN (already normalized by {@link MetadataTypeUtils#normalizeFqn}) into a
     * {@link MemberRef}, or {@code null} when {@code normFqn} does not address an XDTO member (a
     * top-level {@code XDTOPackage.<Name>} FQN, or any non-XDTOPackage FQN) - the caller then falls
     * through to the generic mdclass path, mirroring {@code FormMemberAddress.parse}'s null-means-not-mine
     * contract.
     *
     * @param normFqn the normalized FQN
     * @return the parsed member reference, or {@code null} when not an XDTO member FQN
     */
    public static MemberRef parseMemberRef(String normFqn)
    {
        if (normFqn == null || normFqn.isEmpty())
        {
            return null;
        }
        String[] parts = normFqn.split("\\."); //$NON-NLS-1$
        if (parts.length != 4 && parts.length != 6)
        {
            return null;
        }
        String type = MetadataTypeUtils.toEnglishSingular(parts[0]);
        if (!TYPE_XDTO_PACKAGE.equals(type))
        {
            return null;
        }
        String packageFqn = TYPE_XDTO_PACKAGE + "." + parts[1]; //$NON-NLS-1$
        if (parts.length == 4)
        {
            return directMember(packageFqn, parts);
        }
        // parts.length == 6: XDTOPackage.<Package>.ObjectType.<Type>.Property.<Name>
        if (!KIND_OBJECT_TYPE.equalsIgnoreCase(parts[2]) || !KIND_PROPERTY.equalsIgnoreCase(parts[4]))
        {
            return null;
        }
        return new MemberRef(packageFqn, parts[3], parts[5], Kind.OBJECT_TYPE_PROPERTY);
    }

    private static MemberRef directMember(String packageFqn, String[] parts)
    {
        if (KIND_OBJECT_TYPE.equalsIgnoreCase(parts[2]))
        {
            return new MemberRef(packageFqn, parts[3], null, Kind.OBJECT_TYPE);
        }
        if (KIND_PROPERTY.equalsIgnoreCase(parts[2]))
        {
            return new MemberRef(packageFqn, null, parts[3], Kind.PACKAGE_PROPERTY);
        }
        return null;
    }

    // ==================== persistence (materialize the @ExternalProperty content) ====================
    //
    // XDTOPackage.getPackage() is a transient @ExternalProperty - the SAME lazy-external-property shape
    // BasicTemplate.getTemplate() is for a moxel template / a report's DCS (#245 / #241). Unlike those,
    // ALL THREE write tools (create/modify/delete_metadata) need to reach an XDTO Package's content - the
    // DCS content, by contrast, is reached from exactly one call site (ModifyMetadataTool's `dcs`
    // payload branch). So the materialize + attachTopObject step is centralized HERE (not duplicated
    // three times per tool) rather than copied into ModifyMetadataTool's private
    // resolveSpreadsheetContent/resolveDcsContent pair, which stay untouched (those still each have only
    // ONE caller).

    /**
     * The outcome of {@link #resolvePackageContent}: exactly one of ({@link #content} + {@link #contentFqn})
     * / {@link #error} is non-null/non-empty. {@link #contentFqn} is ALWAYS the content's own canonical
     * top-object FQN when {@link #content} is non-null - ALWAYS derived from the OWNER via
     * {@link ITopObjectFqnGenerator#generateExternalPropertyFqn}, NEVER read via {@code bmGetFqn()} on the
     * content object itself (see {@link #resolvePackageContent}'s javadoc for why) - so callers building
     * the dual force-export list must use THIS field, never call {@code bmGetFqn()} on {@link #content}
     * themselves.
     */
    public static final class ContentResolution
    {
        public final Package content;
        /** The content's own canonical top-object FQN; non-empty whenever {@link #content} is non-null. */
        public final String contentFqn;
        public final String error;

        private ContentResolution(Package content, String contentFqn, String error)
        {
            this.content = content;
            this.contentFqn = contentFqn;
            this.error = error;
        }

        static ContentResolution of(Package content, String contentFqn)
        {
            return new ContentResolution(content, contentFqn, null);
        }

        static ContentResolution failed(String error)
        {
            return new ContentResolution(null, null, error);
        }
    }

    /**
     * Resolves the {@link Package} content of an in-transaction {@link XDTOPackage}, materializing an
     * empty one when the package has none usable yet. Mirrors {@code ModifyMetadataTool}'s
     * {@code resolveDcsContent} / {@code resolveSpreadsheetContent}: a fresh/never-authored XDTOPackage
     * has NO usable content (either {@code getPackage() == null} or a non-attached placeholder), so a
     * fresh {@link Package} is built via {@link com._1c.g5.v8.dt.xdto.model.XdtoFactory#createPackage()} and ATTACHED as a BM top
     * object under its generated external-property FQN - else committing the write fails "Failed to
     * persist reference value" (the #245 lesson). An EXISTING, already-attached content is reused as-is.
     * MUST run inside the write boundary ({@code tx.attachTopObject}, {@code bmIsTop()} are only legal
     * there).
     *
     * <p>The owning {@code XDTOPackage}'s own {@code namespace} (mdclass) property is the SINGLE SOURCE
     * OF TRUTH for the target namespace: the content {@link Package}'s {@code nsUri} is RE-SYNCED to it on
     * every resolution whenever the two differ (not merely when the content's own {@code nsUri} is
     * missing) - never left {@code null} - so a same-package QName shorthand ({@link #resolveQName},
     * {@code qname.setNsUri(pkg.getNsUri())}) never writes a broken {@code null}-namespace reference and
     * the serialized {@code .xdto} always declares the CURRENT target namespace. This matters because
     * {@code create_metadata XDTOPackage.<Name>} eagerly materializes the content at package-create time
     * (seeded with the namespace as it stood THEN); a later {@code modify_metadata} of the mdclass
     * {@code namespace} updates only the owner, so without this re-sync the content's {@code targetNamespace}
     * would go stale and members would be authored under the OLD namespace. Running on BOTH paths (fresh
     * and already-attached) also covers an XML-imported / adopted package whose owner namespace was cleared
     * or changed after the content was first authored. A metadata package with NO namespace set at all
     * (should not happen for a {@code create_metadata}-made package, which always defaults one, but is
     * possible for an XML-imported / adopted one) is rejected up front rather than silently materializing
     * or reusing a nsUri-less package.</p>
     *
     * <p><b>The content FQN is ALWAYS derived from the OWNER via the generator, NEVER read via
     * {@code bmGetFqn()} on the content object itself</b> (three live-stand findings, post-review, fixed
     * the wrong way twice before landing here - see the trail below):</p>
     * <ul>
     * <li>Calling {@code bmGetFqn()} on a {@link Package} THIS SAME transaction just
     * {@code attachTopObject}-ed throws {@code BmAssertionException} - {@code bmIsTop()} is already
     * {@code true} right after attach, but the object is not yet "settled" enough for a
     * {@code bmGetFqn()} read within the SAME transaction.</li>
     * <li>{@code create_metadata XDTOPackage.<Name>} already auto-materializes an EMPTY content on the
     * TOP-object create - so the very FIRST member write already sees an EXISTING, {@code bmIsTop()==true}
     * content, and calling {@code bmGetFqn()} on THAT ("existing path is safe, it was settled by a prior
     * committed tx" - WRONG) throws the SAME assertion: {@code bmIsTop()} and
     * "attached-enough-for-{@code bmGetFqn()}" are DIFFERENT states, and a {@code getPackage()}-returned
     * content can satisfy the former while still failing the latter, regardless of which transaction
     * attached it.</li>
     * <li>Fixing the above by hoisting ONE {@code generateExternalPropertyFqn} call before the
     * existing-vs-fresh branch ("it is a pure function of the OWNER, order doesn't matter") was ALSO
     * wrong in practice: it made the FRESH branch call the generator BEFORE {@code txPkg.setPackage(pkg)} -
     * unlike every proven-working sibling ({@code ModifyMetadataTool.resolveDcsContent} /
     * {@code resolveSpreadsheetContent} / {@code FormElementWriter}'s content-form attach), which ALL
     * generate the external-property FQN AFTER the owner's reference already points at the fresh content,
     * THEN {@code attachTopObject}. With the generator called before the reference was set, an EXISTING
     * (real, platform-loaded) package persisted correctly on live re-test, but a BRAND-NEW package's first
     * member never made it to disk - and every subsequent create silently re-materialized ANOTHER fresh,
     * empty {@link Package}, discarding the previous one: {@code attachTopObject} "succeeded" (no
     * exception, the reference reads back fine within the model) but did not durably register the object
     * as a force-exportable top object under that FQN. The fix restores the EXACT proven order per branch:
     * point the reference at the target content FIRST, THEN generate its FQN, THEN (fresh only)
     * attach.</li>
     * </ul>
     * <p>{@code bmGetFqn()} is never called on the content in this class - do not reintroduce it.</p>
     *
     * @param txPkg the XDTOPackage re-fetched inside the write transaction
     * @param tx the active write transaction
     * @param fqnGenerator the external-property FQN generator
     * @return the resolution - check {@link ContentResolution#error} first
     */
    public static ContentResolution resolvePackageContent(XDTOPackage txPkg, IBmTransaction tx,
        ITopObjectFqnGenerator fqnGenerator)
    {
        return XdtoPackageContent.resolvePackageContent(txPkg, tx, fqnGenerator);
    }

    /**
     * Rewrites STALE SELF-REFERENCES only, walking the SAME recursive surface as
     * {@link #rewriteNamespaceReferences} (properties incl. anonymous nested {@code typeDefs} trees,
     * baseType / itemType / union member / enumeration QNames at every depth). A QName whose
     * {@code nsUri} equals {@code staleNs} is moved to {@code ownNs} ONLY when its local name matches
     * (exactly) a symbol of THIS content in the QName's OWN symbol space: a {@code type}-position
     * QName against the local ObjectTypes/ValueTypes, a {@code ref} QName against the PACKAGE-GLOBAL
     * properties. That disambiguation keeps a GENUINE reference into another package (whose namespace
     * happens to equal the stale value, e.g. a rename-collision) untouched for the broader cascade
     * rewrite to handle. Imports are deliberately NOT touched (importing one's own namespace is
     * meaningless - an import of the stale value is a remote reference by construction).
     *
     * @return {@code true} when at least one QName was rewritten
     */
    public static boolean rewriteStaleSelfReferences(Package content, String staleNs, String ownNs)
    {
        return XdtoSelfReferences.rewriteStaleSelfReferences(content, staleNs, ownNs);
    }

    // ==================== namespace cascade (maintainer request) ====================
    //
    // modify_metadata's own xdtoNamespaceChange handling (ModifyMetadataTool#applyGenericPropertyChanges)
    // re-syncs the CHANGED package's own content nsUri to its new namespace - but every OTHER package of
    // the same configuration that either imports the OLD namespace, or references one of the changed
    // package's types via a QName carrying the OLD nsUri, is left dangling (the maintainer's exact
    // complaint: renaming one package's namespace silently breaks a DIFFERENT, unrelated package, not
    // this one). rewriteNamespaceReferences is the PURE per-package rewrite; the caller
    // (ModifyMetadataTool) enumerates every OTHER XDTOPackage of the configuration,
    // materializes each one's content via resolvePackageContent, and applies this to it.

    /**
     * Rewrites every reference to {@code oldNs} found in {@code content} to {@code newNs}: an
     * {@link com._1c.g5.v8.dt.xdto.model.Import} in {@code content.getDependencies()} whose {@code namespace} equals {@code oldNs};
     * a {@link Property}'s {@code type} / {@code ref} QName - both PACKAGE-GLOBAL
     * ({@code content.getProperties()}) and NESTED in every {@link ObjectType}
     * ({@code content.getObjects()}) - whose {@code nsUri} equals {@code oldNs}; an {@link ObjectType}'s
     * or a {@link com._1c.g5.v8.dt.xdto.model.ValueType}'s own {@code baseType} QName (both extend {@link com._1c.g5.v8.dt.xdto.model.Type}, which is where
     * {@code baseType} actually lives); a {@link com._1c.g5.v8.dt.xdto.model.ValueType}'s {@code itemType} (list) and
     * {@code getMemeberTypes()} (union - the EDT API's own spelling) QNames and each of its
     * {@link com._1c.g5.v8.dt.xdto.model.Enumeration}'s {@code type} QNames; and the WHOLE anonymous nested {@code typeDefs}
     * tree (a Property's single nested Type and a ValueType's list of them) - nested definitions
     * recursively carry the same QName surface, so the walk covers every depth.
     *
     * <p>Pure - mutates {@code content} in place and returns whether anything changed; does not touch BM,
     * does not force-export (the caller decides what to do with a {@code true} result).</p>
     *
     * @param content the OTHER package's content to rewrite (never the changed package's own content -
     *            that one is re-synced by {@link #resolvePackageContent} already)
     * @param oldNs the namespace being replaced
     * @param newNs the namespace to replace it with
     * @return {@code true} when at least one reference was rewritten (the caller must force-export this
     *         package), {@code false} when nothing matched {@code oldNs} (nothing to export)
     */
    public static boolean rewriteNamespaceReferences(Package content, String oldNs, String newNs)
    {
        return newNs != null && XdtoNamespaceReferences.walkNamespaceReferences(content, oldNs, newNs);
    }

    /**
     * Whether {@code content} holds any reference {@link #rewriteNamespaceReferences} would rewrite -
     * the same walk, read-only, so a caller can judge a package before changing anything.
     *
     * @param content the package content to inspect
     * @param ns the namespace to look for
     * @return {@code true} when an import or a QName carries {@code ns}
     */
    public static boolean referencesNamespace(Package content, String ns)
    {
        return XdtoNamespaceReferences.walkNamespaceReferences(content, ns, null);
    }

    // ==================== apply (typed attribute writes) ====================

    /**
     * The outcome of applying property/attribute changes to one XDTO member: either an actionable
     * {@link com.ditrix.edt.mcp.server.protocol.ToolResult#error} JSON string in {@link #error} (an unassignable name / a malformed
     * QName / a required 'type' missing on create) or the list of attribute names actually applied.
     */
    public static final class Result
    {
        /** Non-null when the change was rejected (nothing was mutated): a ready ToolResult.error. */
        public final String error;
        /** Names of the attributes actually set, in input order. */
        public final List<String> applied;

        private Result(String error, List<String> applied)
        {
            this.error = error;
            this.applied = applied;
        }

        static Result failed(String error)
        {
            return new Result(error, List.of());
        }

        static Result ok(List<String> applied)
        {
            return new Result(null, applied);
        }

        public boolean hasError()
        {
            return error != null;
        }
    }

    /**
     * Applies the ObjectType boolean flags ({@code open} / {@code abstract} / {@code mixed} /
     * {@code ordered} / {@code sequenced}) found in {@code properties} ({@code [{name, value}]}, the same
     * shape {@code modify_metadata} / {@code create_metadata} already use). Every entry is VALIDATED
     * (name must be assignable, value must be a boolean) before ANY mutation, so a bad entry leaves
     * {@code type} untouched.
     *
     * @param type the ObjectType to mutate (may be a freshly created, still-unattached instance)
     * @param properties the raw {@code [{name, value}]} entries
     * @return the result - check {@link Result#hasError()} first
     */
    public static Result applyObjectTypeProperties(ObjectType type, List<JsonObject> properties)
    {
        return XdtoObjectFlags.applyObjectTypeProperties(type, properties);
    }

    /**
     * Applies the Property attributes ({@code type} - a {@link QName} spec - plus the optional
     * {@code lowerBound} / {@code upperBound} / {@code nillable} / {@code fixed} / {@code default}) found
     * in {@code properties}. Every entry is VALIDATED (name assignable, a {@code type} QName spec
     * well-formed, a numeric/boolean shape correct) before ANY mutation. {@code type} is a created-once
     * REQUIRED attribute when {@code requireType} is {@code true} (a fresh Property needs a type; a
     * modify of an existing Property does not have to touch it).
     *
     * <p>{@code ref} (a reference to a GLOBAL PROPERTY) is NOT supported for v1 - a {@code ref} entry is
     * rejected with an actionable "not yet supported" error, not silently dropped, pointing the caller at
     * {@code type} (see {@link XdtoPropertyChange#PROPERTY_PROPS}'s javadoc for why).</p>
     *
     * @param property the Property to mutate (may be freshly created, still-unattached)
     * @param pkg the owning Package (for the same-package ObjectType-name QName shorthand)
     * @param properties the raw {@code [{name, value}]} entries
     * @param requireType {@code true} to require a {@code type} entry (a Property CREATE)
     * @return the result - check {@link Result#hasError()} first
     */
    public static Result applyPropertyProperties(Property property, Package pkg, List<JsonObject> properties,
        boolean requireType)
    {
        return XdtoPropertyChange.applyPropertyProperties(property, pkg, properties, requireType);
    }

    // ==================== QName resolution ====================

    /** The outcome of {@link #resolveQName}: exactly one of {@link #qname} / {@link #error} is non-null. */
    public static final class QNameResult
    {
        public final QName qname;
        public final String error;

        private QNameResult(QName qname, String error)
        {
            this.qname = qname;
            this.error = error;
        }

        static QNameResult of(QName qname)
        {
            return new QNameResult(qname, null);
        }

        static QNameResult failed(String error)
        {
            return new QNameResult(null, error);
        }
    }

    /**
     * Resolves a {@code type} / {@code ref} JSON spec into an mcore {@link QName}: a JSON STRING is
     * resolved as a same-package {@link ObjectType} name (EXACT, case-sensitive match against one
     * already in {@code pkg} - the resulting QName's {@code nsUri} is the package's own {@code nsUri}) or,
     * failing that, as an XSD built-in datatype name ({@link XdtoQNameResolver#XSD_BUILTIN_TYPES}, under
     * {@code http://www.w3.org/2001/XMLSchema}) - ANY OTHER bare string is REJECTED (not silently turned
     * into an invalid {@code xs:<typo>} reference), pointing the caller at the explicit object form. A
     * JSON OBJECT {@code {nsUri, name}} is that explicit form (a non-empty {@code name} is required;
     * {@code nsUri} defaults to the XSD namespace when omitted) - a NON-XSD, non-same-package
     * {@code nsUri} must be reachable via a matching {@code Package.getDependencies()} Import, else it is
     * rejected as an unimported (invalid) namespace reference.
     *
     * @param spec the raw JSON value of the {@code type}/{@code ref} entry
     * @param pkg the owning Package (for the same-package ObjectType-name shorthand and the Import
     *            reachability check); may be {@code null} (the same-package shorthand and the Import
     *            check then both no-op)
     * @param fieldLabel the quoted field name, for an actionable error (e.g. {@code "'type'"})
     * @return the resolution - check {@link QNameResult#error} first
     */
    public static QNameResult resolveQName(JsonElement spec, Package pkg, String fieldLabel)
    {
        return XdtoQNameResolver.resolveQName(spec, pkg, fieldLabel);
    }
}
