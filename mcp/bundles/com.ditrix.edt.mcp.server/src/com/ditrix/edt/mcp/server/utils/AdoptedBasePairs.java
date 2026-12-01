// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ObjectBelonging;

/**
 * Compares the adopted top-level objects of an extension with the objects of a base configuration.
 * <p>
 * EDT looks the base counterpart of an adopted object up by its name (FQN) in the CURRENT base
 * configuration, and the {@code extendedConfigurationObject} link is a UUID that the platform compares with the
 * base object's UUID. The report therefore classifies each adopted object by the name lookup first and by the
 * UUID link second. It runs as two sequential, non-nested read transactions (the extension model, then the base
 * model) and only plain data leaves a transaction.
 */
public final class AdoptedBasePairs
{
    /** The most rows a report carries. */
    public static final int ROW_CAP = 50;

    /** The FQN of the configuration root, which an extension always adopts. */
    public static final String ROOT_FQN = "Configuration"; //$NON-NLS-1$

    /** How an adopted object relates to the base configuration. */
    public enum Pair
    {
        /** The base has a same-named object and the link equals its UUID. */
        LINKED("linked"), //$NON-NLS-1$
        /** The base has a same-named object and the adopted one carries no link. */
        MATCHED_BY_NAME("matchedByName"), //$NON-NLS-1$
        /** The base has a same-named object but the link points at another UUID. */
        UUID_DIFFERS("uuidDiffers"), //$NON-NLS-1$
        /** The base has no same-named object. */
        MISSING("missing"); //$NON-NLS-1$

        private final String label;

        Pair(String label)
        {
            this.label = label;
        }

        /** The value reported to the client. */
        public String label()
        {
            return label;
        }
    }

    /**
     * An adopted object read from the extension model.
     *
     * @param fqn canonical English FQN ({@code Type.Name}) or {@link #ROOT_FQN}
     * @param link the {@code extendedConfigurationObject} UUID, or null
     */
    public record AdoptedRef(String fqn, UUID link)
    {
    }

    /**
     * The adopted objects of an extension.
     *
     * @param refs the adopted objects, the root first
     * @param keepMappingByIds the root's {@code keepMappingToExtendedConfigurationObjectsByIDs}
     */
    public record Snapshot(List<AdoptedRef> refs, boolean keepMappingByIds)
    {
        public Snapshot
        {
            refs = List.copyOf(refs);
        }
    }

    /** One reported row: an adopted object whose pair is missing or has another UUID. */
    public record Row(String fqn, Pair pair)
    {
    }

    /**
     * The comparison result.
     *
     * @param rows the objects with a {@link Pair#MISSING} or {@link Pair#UUID_DIFFERS} pair, at most
     *            {@link #ROW_CAP}, in snapshot order
     * @param truncated whether more such objects exist than {@code rows} holds
     */
    public record Report(int total, int linked, int matchedByName, int uuidDiffers, int missing, List<Row> rows,
        boolean truncated, boolean keepMappingByIds)
    {
        public Report
        {
            rows = List.copyOf(rows);
        }
    }

    private AdoptedBasePairs()
    {
    }

    /**
     * Reads the adopted objects of an extension configuration. Must run inside a transaction of the extension's
     * model; keeps no model object.
     */
    public static Snapshot snapshotAdopted(Configuration extension)
    {
        List<AdoptedRef> refs = new ArrayList<>();
        refs.add(new AdoptedRef(ROOT_FQN, extension.getExtendedConfigurationObject()));
        for (String type : MetadataTypeUtils.getAllEnglishSingularNames())
        {
            List<? extends MdObject> objects = MetadataTypeUtils.getObjects(extension, type);
            if (objects == null)
            {
                continue;
            }
            for (MdObject object : objects)
            {
                if (object != null && object.getObjectBelonging() == ObjectBelonging.ADOPTED
                    && object.getName() != null)
                {
                    refs.add(new AdoptedRef(type + '.' + object.getName(), object.getExtendedConfigurationObject()));
                }
            }
        }
        return new Snapshot(refs, extension.isKeepMappingToExtendedConfigurationObjectsByIDs());
    }

    /**
     * Looks the given FQNs up in a base configuration (by name, ignoring case) and returns each found object's
     * UUID; an absent key means "no such object". Must run inside a transaction of the base model.
     */
    public static Map<String, UUID> indexBase(Configuration base, Collection<String> fqns)
    {
        Map<String, UUID> index = new LinkedHashMap<>();
        for (String fqn : fqns)
        {
            if (ROOT_FQN.equals(fqn))
            {
                index.put(fqn, base.getUuid());
                continue;
            }
            int dot = fqn.indexOf('.');
            if (dot <= 0 || dot == fqn.length() - 1)
            {
                continue;
            }
            MdObject found = MetadataTypeUtils.findObject(base, fqn.substring(0, dot), fqn.substring(dot + 1));
            if (found != null)
            {
                index.put(fqn, found.getUuid());
            }
        }
        return index;
    }

    /** The pure comparison of a snapshot with the base index of its FQNs. */
    public static Report compare(Snapshot snapshot, Map<String, UUID> baseIndex)
    {
        int linked = 0;
        int byName = 0;
        int differs = 0;
        int missing = 0;
        List<Row> rows = new ArrayList<>();
        boolean truncated = false;
        for (AdoptedRef ref : snapshot.refs())
        {
            Pair pair = classify(ref, baseIndex);
            switch (pair)
            {
            case LINKED:
                linked++;
                break;
            case MATCHED_BY_NAME:
                byName++;
                break;
            case UUID_DIFFERS:
                differs++;
                break;
            default:
                missing++;
                break;
            }
            if (pair == Pair.MISSING || pair == Pair.UUID_DIFFERS)
            {
                if (rows.size() < ROW_CAP)
                {
                    rows.add(new Row(ref.fqn(), pair));
                }
                else
                {
                    truncated = true;
                }
            }
        }
        return new Report(snapshot.refs().size(), linked, byName, differs, missing, rows, truncated,
            snapshot.keepMappingByIds());
    }

    private static Pair classify(AdoptedRef ref, Map<String, UUID> baseIndex)
    {
        if (!baseIndex.containsKey(ref.fqn()))
        {
            return Pair.MISSING;
        }
        UUID baseUuid = baseIndex.get(ref.fqn());
        if (ref.link() == null)
        {
            return Pair.MATCHED_BY_NAME;
        }
        return ref.link().equals(baseUuid) ? Pair.LINKED : Pair.UUID_DIFFERS;
    }

    /**
     * Reports the adopted objects of the extension model against the base model: two sequential read
     * transactions, never nested.
     *
     * @throws IllegalStateException when a model holds no configuration root
     */
    public static Report report(IBmModel extensionModel, IBmModel baseModel)
    {
        Snapshot snapshot = BmTransactions.read(extensionModel, "set_extension_base_project: read adopted objects", //$NON-NLS-1$
            (tx, monitor) -> {
                IBmObject root = tx.getTopObjectByFqn(ROOT_FQN);
                return root instanceof Configuration ? snapshotAdopted((Configuration)root) : null;
            });
        if (snapshot == null)
        {
            throw new IllegalStateException("the extension model holds no configuration root"); //$NON-NLS-1$
        }
        List<String> fqns = snapshot.refs().stream().map(AdoptedRef::fqn).toList();
        Map<String, UUID> index = BmTransactions.read(baseModel, "set_extension_base_project: read base objects", //$NON-NLS-1$
            (tx, monitor) -> {
                IBmObject root = tx.getTopObjectByFqn(ROOT_FQN);
                return root instanceof Configuration ? indexBase((Configuration)root, fqns) : null;
            });
        if (index == null)
        {
            throw new IllegalStateException("the base model holds no configuration root"); //$NON-NLS-1$
        }
        return compare(snapshot, index);
    }
}
