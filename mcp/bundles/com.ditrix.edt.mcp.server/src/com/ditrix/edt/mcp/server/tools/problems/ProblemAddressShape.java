/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.problems;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com.ditrix.edt.mcp.server.utils.FormMemberAddress;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.PredefinedWriter;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/** Checks address grammar and enumerates bounded spelling variants. */
final class ProblemAddressShape
{
    private ProblemAddressShape()
    {
    }

    /**
     * The spellings to try for one address, in order: the address itself and - only when it carries
     * the Russian letter yo - its yo-normalized twin.
     *
     * <p>Addressing is EXACT, but {@code create_metadata} normalizes yo (U+0451/U+0401) to ye
     * (U+0435/U+0415) in names by default, so a caller who re-types the original yo spelling would
     * miss the stored name. The write/delete paths get this from
     * {@link MetadataNodeResolver#resolveExistingWithYoFallback}; this filter applies the same
     * {@link MetadataNodeResolver#yoRetryFqn} retry around the WHOLE family dispatch, so the
     * families that resolver does not reach (forms, form members, Subsystem chains, Predefined
     * items) get the fallback too.</p>
     *
     * <p>The retry is applied PER NAME SEGMENT, not to the whole address: that normalization is a
     * per-name default of {@code create_metadata}, not a configuration-wide rule, so an ancestor may
     * legitimately keep its yo while a descendant was stored normalized. Rewriting every segment at
     * once resolves neither spelling in that case and reports an existing node as missing. Structural
     * tokens (the even indexes) are never touched - they are canon, not stored values.</p>
     *
     * @param normFqn the type-normalized address
     * @return the probe spellings in resolution order, the address as typed first (never {@code null})
     */
    static List<String> addressProbes(String normFqn)
    {
        String canonical = canonicalAddress(normFqn);
        if (canonical == null)
        {
            // A malformed address resolves to NOTHING: see canonicalAddress for why it must not be
            // repaired into a neighbouring node.
            return Collections.emptyList();
        }
        normFqn = canonical;

        String[] segments = normFqn.split("\\.", -1); //$NON-NLS-1$
        List<Integer> yoSegments = new ArrayList<>();
        for (int i = 0; i < segments.length; i++)
        {
            // Only NAME segments (odd indexes) are stored values; a structural token is already
            // canonical and must not be rewritten by a name-normalization rule.
            if (i % 2 == 1 && MetadataNodeResolver.yoRetryFqn(segments[i]) != null)
            {
                yoSegments.add(i);
            }
        }
        // THE GATE, and it comes BEFORE any enumeration on purpose. The input is external, so the
        // shape must be judged before a single probe is materialized: this used to build 2^n strings
        // first and let the family parse reject the shape afterwards, so ~25-30 yo-bearing segments
        // meant millions of strings and 31+ overflowed `1 << n` outright.
        //
        // A Subsystem chain is excluded because it is resolved LEVEL BY LEVEL instead (see
        // resolvedSpelling) - linear where probing spellings would be exponential.
        if (yoSegments.isEmpty() || SubsystemUtils.parseSubsystemPath(normFqn) != null
            || !enumerableAddressShape(normFqn, yoSegments.size()))
        {
            return Collections.singletonList(normFqn);
        }

        // One probe per SUBSET of the yo-bearing name segments, "as typed" first. Normalizing the
        // WHOLE address instead is wrong whenever the spellings differ per segment: with a catalog
        // stored yo-verbatim and an attribute stored yo-normalized, neither the address as typed nor
        // its fully normalized twin resolves, and an attribute that plainly exists is reported
        // missing. create_metadata's normalization is a per-name DEFAULT, not a configuration-wide
        // rule, so the spellings genuinely mix.
        return enumerateProbes(segments, yoSegments);
    }

    private static List<String> enumerateProbes(String[] segments, List<Integer> yoSegments)
    {
        List<String> probes = new ArrayList<>();
        for (int mask = 0; mask < (1 << yoSegments.size()); mask++)
        {
            String[] probe = segments.clone();
            for (int bit = 0; bit < yoSegments.size(); bit++)
            {
                if ((mask & (1 << bit)) != 0)
                {
                    int index = yoSegments.get(bit);
                    probe[index] = MetadataNodeResolver.yoRetryFqn(segments[index]);
                }
            }
            String candidate = String.join(".", probe); //$NON-NLS-1$
            if (!probes.contains(candidate))
            {
                probes.add(candidate);
            }
        }
        return probes;
    }

    /**
     * The most yo-bearing NAME segments the subset enumeration will ever expand.
     *
     * <p>Four is the deepest a real 1C address goes: {@code Type.Name.TabularSection.Name.
     * Attribute.Name} is three names, and an item-level form handler
     * ({@code Type.Name.Form.Name.Field.Name.Handler.Event}) is four. So the enumeration below is
     * bounded by 2^4 = 16 for every address the documented grammars can produce, and the bound is
     * enforced BEFORE any string is built rather than asserted in a comment.</p>
     */
    private static final int MAX_ENUMERATED_YO_SEGMENTS = 4;

    /**
     * Whether {@code normFqn} is a shape whose yo spellings may be ENUMERATED at all.
     *
     * <p>Two conditions, both checked before a single probe exists. The address must parse as one of
     * the supported grammars - garbage from the wire is rejected here instead of after 2^n strings
     * were built - and its yo-bearing name count must be within
     * {@link #MAX_ENUMERATED_YO_SEGMENTS}.</p>
     *
     * <p>When this says no, the caller probes the address AS TYPED and nothing else. That is a
     * different thing from the depth cap this replaces: that one fell back to the whole-address
     * retry, which resolves a DIFFERENT address and reported a node that exists as missing. Probing
     * only what the caller wrote can never resolve the wrong node - it just adds no spelling, for an
     * address no documented grammar can produce.</p>
     *
     * @param normFqn the type-normalized, canonical address
     * @param yoSegmentCount how many of its NAME segments carry yo
     * @return {@code true} when the subset enumeration may run
     */
    static boolean enumerableAddressShape(String normFqn, int yoSegmentCount)
    {
        return yoSegmentCount <= MAX_ENUMERATED_YO_SEGMENTS && possibleAddressShape(normFqn);
    }

    /**
     * Whether {@code fqn} could name a node in ANY configuration - a decision that needs no model.
     *
     * <p>Every grammar this filter documents is tried; a string that fits none of them addresses
     * nothing anywhere. That is KNOWLEDGE, not a gap: an empty segment, an unknown leading TYPE
     * token, an unrecognized nested KIND and an odd segment count are impossible whatever any
     * project contains, and no amount of reading a model could turn them into a hit.</p>
     *
     * <p>Each grammar is asked in its STRICT form. Several of the parsers below are deliberately
     * lenient for their own callers - they answer "close enough to report on" rather than "could
     * exist" - and a lenient answer HERE is a false gap: the address gets carried into the model as
     * if a project might hold it, and an impossible string ends up undecided instead of absent.</p>
     *
     * <p><b>This filter is SOUND but deliberately NOT COMPLETE, and the direction is not a
     * compromise.</b> Saying "possible" about something impossible costs only the WORDING of the
     * answer when no project could be read: the caller is told "could not decide" instead of "no
     * such address". Saying "impossible" about something real costs a confident "No Errors Found"
     * for an address that has problems - the false all-clear this whole filter exists to prevent.
     * So every question here errs towards possible, and gaps are left open on purpose.</p>
     *
     * <p>Concretely: the owner question below is asked of the mdclass metamodel, which answers for
     * mdclass containment only. Combinations forbidden INSIDE a form - an attribute owning an event
     * handler, a command carrying an event other than its single Action slot - are NOT ruled out
     * here. The form metamodel cannot be imported (the form layer is reflective by canon), so that
     * knowledge is not available without a model, and inventing a parallel copy of it is exactly the
     * duplicated grammar this design refuses. Those addresses stay possible and the model decides
     * them, correctly, as soon as any project can be read.</p>
     *
     *
     * <p>Single source for the shape question: the enumeration gate above asks it too, so the two
     * cannot drift into disagreeing about what a supported address looks like.</p>
     *
     * @param fqn the requested address, as the caller wrote it
     * @return {@code true} when some configuration could hold it
     */
    static boolean possibleAddressShape(String fqn)
    {
        String canonical = canonicalAddress(fqn);
        if (canonical == null)
        {
            return false;
        }
        String normFqn = MetadataTypeUtils.normalizeFqn(canonical);
        return SubsystemUtils.parseSubsystemPath(normFqn) != null
            || predefinedOwnerCanHoldItems(normFqn)
            || (FormMemberAddress.parseFormPath(normFqn) != null && formOwnerCanHoldForms(normFqn))
            // The STRICT form question, not the lenient parse: parse accepts any Kind.Name tail, so
            // asking it would call a misspelled kind a shape some configuration might hold.
            || (FormMemberAddress.addressesKnownKinds(FormMemberAddress.parse(normFqn))
                && formOwnerCanHoldForms(normFqn))
            || isMdclassChain(normFqn);
    }

    /**
     * Whether {@code normFqn} is a predefined-item address whose OWNER type can hold predefined
     * items at all. Predefined items are a containment of only a few types, and the metamodel says
     * which - so {@code Document.Invoice.Predefined.Sample} names nothing anywhere, however well it
     * parses.
     *
     * @param normFqn the type-normalized, canonical address
     * @return {@code true} when the address is a predefined reference on a type that can hold them
     */
    private static boolean predefinedOwnerCanHoldItems(String normFqn)
    {
        PredefinedWriter.PredefinedRef ref = PredefinedWriter.parseRef(normFqn);
        if (ref == null)
        {
            return false;
        }
        String ownerFqn = ref.ownerFqn();
        int dot = ownerFqn.indexOf('.');
        String ownerType = dot < 0 ? ownerFqn : ownerFqn.substring(0, dot);
        return ownerTypeCanContain(ownerType, PREDEFINED_FEATURE);
    }

    /**
     * THE owner question, asked as one thing: {@code typeToken} must name a metadata type that
     * exists at all, AND that type must really carry {@code featureName}.
     *
     * <p>Two separate pieces of model-independent knowledge, deliberately joined here because every
     * caller needs both and none needs one alone. {@link MetadataTypeUtils#typeCanContain} is
     * permissive on tokens it does not recognize - on purpose, so it can never turn a real address
     * into a false miss - which means it cannot rule out an unknown leading type. That second half
     * lived inline at two of the three call sites, in two different spellings, and was simply
     * missing at the third: {@code NoSuchType.X.Predefined.Item} passed the gate and was carried
     * into the projects, where a closed or still-indexing one made it undecided instead of absent.
     * A single entry means a fourth caller inherits both halves instead of remembering them.</p>
     *
     * @param typeToken the OWNER's metadata type token (English/Russian, singular/plural, any case)
     * @param featureName the EMF containment feature the address needs on that owner
     * @return {@code true} only when the type is known and can hold that feature
     */
    private static boolean ownerTypeCanContain(String typeToken, String featureName)
    {
        return MetadataTypeUtils.resolve(typeToken) != null
            && MetadataTypeUtils.typeCanContain(typeToken, featureName);
    }

    /** The EMF containment feature holding a type's predefined items. */
    private static final String PREDEFINED_FEATURE = "predefined"; //$NON-NLS-1$

    /** The EMF containment feature holding a type's owned forms. */
    private static final String FORMS_FEATURE = "forms"; //$NON-NLS-1$

    /**
     * Whether an OWNED-form address names an owner type that can hold forms. The form grammars look
     * at the {@code .Form.} segment and the member kind but never at the leading TYPE, so
     * {@code NoSuchType.X.Form.F} parsed cleanly.
     *
     * <p>A {@code CommonForm.Name} address has no owner to ask - the form IS the top object - so it
     * is passed through untouched.</p>
     *
     * @param normFqn the type-normalized, canonical address
     * @return {@code true} unless the leading type is modelled and provably cannot own forms
     */
    private static boolean formOwnerCanHoldForms(String normFqn)
    {
        String[] p = normFqn.split("\\.", -1); //$NON-NLS-1$
        MetadataTypeUtils.NestedKindInfo kind =
            p.length >= 4 ? MetadataTypeUtils.resolveNestedKind(p[2]) : null;
        if (kind == null || !"Form".equals(kind.getEnglish())) //$NON-NLS-1$
        {
            return true;
        }
        // An owned form needs a real owner TYPE: the form grammars never looked at the leading
        // token, so 'NoSuchType.X.Form.F' parsed cleanly.
        return ownerTypeCanContain(p[0], FORMS_FEATURE);
    }

    /**
     * Whether {@code normFqn} has the {@code Type.Name(.Kind.Name)*} shape with EVERY structural
     * token recognized - the generic mdclass grammar. An unrecognized token means the address
     * addresses nothing, so it never earns an enumeration.
     *
     * @param normFqn the type-normalized, canonical address
     * @return {@code true} when every structural segment is a known type / navigable nested kind
     */
    private static boolean isMdclassChain(String normFqn)
    {
        String[] parts = normFqn.split("\\.", -1); //$NON-NLS-1$
        if (parts.length < 2 || parts.length % 2 != 0
            || MetadataTypeUtils.resolve(parts[0]) == null)
        {
            return false;
        }
        EClass ownerType = (EClass)MdClassPackage.eINSTANCE.getEClassifier(
            MetadataTypeUtils.toEnglishSingular(parts[0]));
        for (int i = 2; i < parts.length; i += 2)
        {
            // Tokens alone do not establish a path: Field and Table also name form items.
            // Check the actual owner EClass at EVERY step, then follow the reference's element
            // type. This accepts EDS.Table.Field while rejecting Catalog.TabularSection.Field.
            EReference child = MetadataNodeResolver.childFeature(ownerType, parts[i]);
            if (child == null || !child.isMany())
            {
                return false;
            }
            ownerType = child.getEReferenceType();
        }
        return true;
    }

    /**
     * {@code fqn} with each segment trimmed, or {@code null} when it is not a well-formed address.
     *
     * <p>Two different kinds of sloppiness, answered differently on purpose - {@code objectFqns} is
     * the EXACT input, so it may normalize a SPELLING but must never guess an INTENT:</p>
     * <ul>
     *   <li><b>Whitespace around a segment</b> ({@code "Catalog. Products"}) is normalized. There is
     *       exactly ONE reading, nothing is being guessed, and the whole entry is already trimmed by
     *       {@code GetProjectErrorsTool.cleanedEntries} - trimming the outside but not the inside would be arbitrary.
     *       It also matters for correctness: {@code SubsystemUtils} and {@code PredefinedWriter}
     *       trim internally, so an untrimmed address could RESOLVE while the scan was scoped by the
     *       spaced spelling, which matches no marker - a clean report for a node that has
     *       problems.</li>
     *   <li><b>An EMPTY segment</b> ({@code "Catalog.Products."}, {@code ".Catalog.Products"},
     *       {@code "Catalog..Products"}, {@code "."}) is REFUSED. It has no single reading:
     *       {@code Catalog.Products.} could be the object, or a member whose name the caller failed
     *       to type. {@code MetadataNodeResolver} drops a trailing empty segment when it splits, so
     *       the address resolved to the NEIGHBOURING node {@code Catalog.Products} while the scan
     *       stayed scoped by {@code catalog.products.} - which matches neither
     *       {@code Catalog.Products} nor {@code Catalog.Products.Module}. The caller got
     *       {@code objectsResolved} next to "# No Errors Found": the false all-clear this input
     *       exists to prevent, produced by a typo.</li>
     * </ul>
     *
     * <p>Refused means it resolves to nothing and is reported in {@code objectsNotFound} - the same
     * verdict a misspelt token gets. It is deliberately NOT a call-level error: the array supports
     * partial success (one good address plus one typo returns the good one's problems AND names the
     * typo), and failing the whole call over one bad entry would throw that away.</p>
     *
     * @param fqn the requested address (already trimmed as a whole)
     * @return the segment-trimmed address, or {@code null} when any segment is empty
     */
    static String canonicalAddress(String fqn)
    {
        if (fqn == null || fqn.isEmpty())
        {
            return null;
        }
        String[] segments = fqn.split("\\.", -1); //$NON-NLS-1$
        StringBuilder canonical = new StringBuilder(fqn.length());
        for (int i = 0; i < segments.length; i++)
        {
            String segment = segments[i].trim();
            if (segment.isEmpty())
            {
                return null;
            }
            if (i > 0)
            {
                canonical.append('.');
            }
            canonical.append(segment);
        }
        return canonical.toString();
    }
}
