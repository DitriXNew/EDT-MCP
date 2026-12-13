/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

import org.eclipse.emf.ecore.EObject;

/**
 * What a call is asked to adopt: the base object or member the FQN resolved to, and the address
 * every result of the call names it by. The two are resolved together, once, so the refusal, the
 * "already adopted" answer and the adoption's own result all carry the same name - for a subsystem
 * the canonical chain rather than the caller's spelling (issue #708).
 */
public final class AdoptionSource
{
    /**
     * The source is resolved ({@link MetadataNodeResolver#resolveAddress}) EXACTLY, as adopt always
     * resolved it - without the yo retry the vendor-support guard and modify/delete resolve with.
     */
    static final boolean YO_FALLBACK = false;

    /** The base object or member to adopt. */
    public final EObject object;

    /** The address the results name it by - see {@link #resolve}. */
    public final String fqn;

    private AdoptionSource(EObject object, String fqn)
    {
        this.object = object;
        this.fqn = fqn;
    }

    /**
     * Resolves the source a normalized FQN addresses and names it.
     *
     * <p>The source resolves through {@link MetadataNodeResolver#resolveAddress}, the dispatch
     * the vendor-support guard judges an address with: a subsystem by its chain (any depth, any
     * mix of English and Russian tokens, any letter case; a bare {@code Subsystem.<Child>} names a
     * top-level subsystem only), a form (bilingual kind token), any other top object or member.
     * The platform adopter itself adopts the missing parents of a nested subsystem first.</p>
     *
     * <p>A subsystem is named by the canonical chain {@link SubsystemUtils#lineage} reads off the
     * source itself - the English token and the STORED name of every level, which is exactly what
     * {@code list_subsystems} prints - but only when that walk up passes through the very names
     * the address resolved down by, level for level (see {@link #canonicalChain}). Anything else
     * keeps the normalized FQN: any other source, and a subsystem whose walk up does not spell its
     * address - for example one cut short (a cycle, an unresolved parent), one with fewer levels
     * than the address (a parent link that is not set, or one to a shallower subsystem) or with
     * more (a parent link on a subsystem the configuration lists at the top, or one to a deeper
     * subsystem), and one that names another subsystem at some level (a parent link to another
     * subsystem of the same depth).</p>
     *
     * @param scope the project's resolution root
     * @param normFqn the normalized FQN
     * @return the source, or {@code null} when the FQN addresses nothing
     */
    public static AdoptionSource resolve(MetadataScope scope, String normFqn)
    {
        MdObject object = MetadataNodeResolver.resolveAddress(scope, normFqn, YO_FALLBACK);
        if (object == null)
        {
            return null;
        }
        String chain = object instanceof Subsystem ? canonicalChain((Subsystem)object, normFqn) : null;
        return new AdoptionSource(HostKind.current() == HostKind.HEADLESS
            ? MetadataNodeResolver.detachedIdentity(object) : object, chain != null ? chain : normFqn);
    }

    /**
     * The canonical chain of a subsystem source, read off its own parents by
     * {@link SubsystemUtils#lineage} - or {@code null} when that walk does not spell the address
     * the source was resolved by. The address resolved DOWN from a top-level subsystem, one name
     * per level, along each parent's {@code subsystems} list; the walk reads the levels back UP,
     * along the {@code parentSubsystem} back-references, and in a broken model the two can part.
     * So the chain is used only when it passes through the very names the descent walked, level
     * for level ({@link SubsystemUtils.Lineage#spells}). Counting the levels is not enough: a
     * back-reference to another subsystem of the same depth ({@code Sales} lists {@code Stray},
     * whose parent link is {@code Planning}) keeps the count and spells
     * {@code Subsystem.Planning.Subsystem.Stray} - the address of a different {@code Stray}, or of
     * none. The same check refuses a walk with fewer levels than the address (an unset parent
     * link - the source's own makes it read as top-level - or a link to a shallower subsystem), a
     * walk with more (a parent link on a subsystem the configuration lists at the top, or a link
     * to a deeper subsystem), and a walk cut short by an unresolved parent or a cycle (it names
     * nothing).
     *
     * @param source the resolved subsystem
     * @param normFqn the normalized chain FQN it was resolved by
     * @return the canonical chain FQN, or {@code null} to keep {@code normFqn}
     */
    private static String canonicalChain(Subsystem source, String normFqn)
    {
        String[] levels = SubsystemUtils.parseSubsystemPath(normFqn);
        SubsystemUtils.Lineage lineage = SubsystemUtils.lineage(source);
        return levels != null && lineage.spells(levels) ? lineage.chainFqn() : null;
    }
}
