/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Arrays;
import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;

/**
 * Judges the TYPE and KIND tokens of an address by the metamodel alone, without reading a project: what is refused
 * here names nothing in any configuration. Whether an object exists is not asked.
 */
public final class MetadataAddressKinds
{
    /** A kind token at {@code index} of the address segments that {@code owner} has no members of. */
    public record ForeignKind(EClass owner, int index)
    {
    }

    private MetadataAddressKinds()
    {
        // Utility class
    }

    /**
     * The first member kind on a {@code Type.Name(.Kind.Name)*} path that its owner's type does not have. The owner
     * is followed step by step, so {@code Field} is a kind of an external table and not of a tabular section.
     *
     * @param parts the address segments, the type token recognized
     * @return the kind, its owner {@code null} when the type is not modelled; or {@code null} when every kind is known
     */
    public static ForeignKind firstForeignKind(String[] parts)
    {
        EClass owner = MdClassPackage.eINSTANCE.getEClassifier(MetadataTypeUtils.toEnglishSingular(parts[0]))
            instanceof EClass type ? type : null;
        for (int i = 2; i < parts.length; i += 2)
        {
            EReference members = MetadataNodeResolver.childFeature(owner, parts[i]);
            if (members == null || !members.isMany())
            {
                return new ForeignKind(owner, i);
            }
            owner = members.getEReferenceType();
        }
        return null;
    }

    /**
     * Why no configuration can hold the address: an unknown object type, or a member kind its owner's type does not
     * have. The address families with a grammar of their own (forms and their members, subsystem chains) are asked
     * through that grammar; XDTO members, predefined items and command interfaces are left to their tools.
     *
     * @param fqn the address as sent
     * @return the refusal text, or {@code null} when some configuration could hold the address
     */
    public static String refusal(String fqn)
    {
        String norm = MetadataTypeUtils.normalizeFqn(fqn);
        if (norm == null || CommandInterfaceAddress.hasCommandInterfaceTail(norm))
        {
            return null;
        }
        String unknownType = MetadataTypeUtils.unknownTypeTokenReason(norm);
        if (unknownType != null)
        {
            return unknownType + '.';
        }
        String malformedChain = SubsystemUtils.malformedChainError(norm);
        if (malformedChain != null)
        {
            return malformedChain;
        }
        FormElementWriter.FormMemberRef formMember = FormMemberAddress.parse(norm);
        if (formMember != null)
        {
            return FormMemberAddress.addressesKnownKinds(formMember) ? FormAttributeUsage.columnAddressingError(formMember)
                : FormMemberAddress.unsupportedKind(formMember, norm);
        }
        return SubsystemUtils.nestedChain(norm) != null || FormMemberAddress.parseFormPath(norm) != null
            || XdtoWriter.parseMemberRef(norm) != null || PredefinedWriter.parseRef(norm) != null
            ? null : foreignMemberKind(norm);
    }

    private static String foreignMemberKind(String norm)
    {
        String[] parts = norm.split("\\."); //$NON-NLS-1$
        ForeignKind foreign = parts.length < 4 || MetadataTypeUtils.resolve(parts[0]) == null ? null
            : firstForeignKind(parts);
        return foreign == null || foreign.owner() == null ? null
            : foreignKindRefusal(foreign.owner(), String.join(".", Arrays.copyOf(parts, foreign.index())), //$NON-NLS-1$
                parts[foreign.index() - 1], parts[foreign.index()]);
    }

    /**
     * The refusal of a member kind its owner does not have, naming the kinds it has.
     *
     * @param owner the owner's type
     * @param ownerFqn the owner's address
     * @param ownerName the owner's name
     * @param kindToken the refused kind token
     * @return the refusal text
     */
    public static String foreignKindRefusal(EClass owner, String ownerFqn, String ownerName, String kindToken)
    {
        List<String> kinds = MetadataNodeResolver.childKindsOfType(owner);
        return "'" + owner.getName() + " '" + ownerName //$NON-NLS-1$ //$NON-NLS-2$
            + "' has no '" + kindToken + "' members. It accepts: " //$NON-NLS-1$ //$NON-NLS-2$
            + (kinds.isEmpty() ? "no member kinds at all" : String.join(", ", kinds)) //$NON-NLS-1$ //$NON-NLS-2$
            + ". A form is addressed separately as '" + ownerFqn + ".Form.<Name>'; see " //$NON-NLS-1$ //$NON-NLS-2$
            + "get_metadata_details for what this object already has."; //$NON-NLS-1$
    }
}
