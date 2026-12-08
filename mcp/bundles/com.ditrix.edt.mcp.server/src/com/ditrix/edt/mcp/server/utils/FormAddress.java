/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * THE grammar of "which prefix of an FQN is a form, and who owns it" (#1149). Pure string logic: no
 * EMF, no BM, no workspace.
 *
 * <p>Three shapes exist, told apart by their position-based structure tokens (structure tokens sit at
 * even positions and Names at odd ones, so a Name can never be mistaken for a token):</p>
 * <ul>
 *   <li>{@link Shape#COMMON} - {@code CommonForm.F}: a CommonForm IS a form;</li>
 *   <li>{@link Shape#OWNED} - {@code Type.Obj.Form.F}: a form owned by a top-level object;</li>
 *   <li>{@link Shape#EDS_NESTED} - {@code ExternalDataSource.E.Table.T.Form.F},
 *       {@code ...Cube.C.Form.F} or {@code ...Cube.C.DimensionTable.DT.Form.F}: a form owned by an
 *       object nested in an external data source (owner of 4 or 6 parts).</li>
 * </ul>
 *
 * <p>Top-level behaviour is unchanged by construction: the nested branch needs a {@code Table} /
 * {@code Cube} token at position 2, which is never a form token, so every address that parses as a
 * top-level form today still gets an owner of exactly 2 parts.</p>
 */
public final class FormAddress
{
    /** The kind of owner a form address names. */
    public enum Shape
    {
        /** {@code CommonForm.F}. */
        COMMON,
        /** {@code Type.Obj.Form.F}. */
        OWNED,
        /** A form of an external data source Table / Cube / DimensionTable. */
        EDS_NESTED
    }

    private static final String EDS = "ExternalDataSource"; //$NON-NLS-1$
    private static final String TABLE = "Table"; //$NON-NLS-1$
    private static final String CUBE = "Cube"; //$NON-NLS-1$
    private static final String DIMENSION_TABLE = "DimensionTable"; //$NON-NLS-1$

    /** The shape of the owner. */
    public final Shape shape;
    /** The owner address parts ({@code [Type, Obj]} or the 4 / 6 parts of a nested owner); empty for COMMON. */
    public final List<String> ownerParts;
    /** The CommonForm type token as typed (COMMON only); else {@code null}. */
    public final String commonType;
    /** The form Name. */
    public final String formName;
    /** How many leading segments of the FQN the form address occupies (the tail starts here). */
    public final int partCount;

    private FormAddress(Shape shape, List<String> ownerParts, String commonType, String formName, int partCount)
    {
        this.shape = shape;
        this.ownerParts = Collections.unmodifiableList(ownerParts);
        this.commonType = commonType;
        this.formName = formName;
        this.partCount = partCount;
    }

    /** The owner FQN ({@code Type.Obj} or the nested owner address); {@code null} for COMMON. */
    public String ownerFqn()
    {
        return shape == Shape.COMMON ? null : String.join(".", ownerParts); //$NON-NLS-1$
    }

    /**
     * The internal form path the readers expect: {@code <owner>.forms.F} (the owner has 2, 4 or 6
     * parts) or {@code CommonForm.F}.
     */
    public String formPath()
    {
        return shape == Shape.COMMON ? commonType + "." + formName //$NON-NLS-1$
            : ownerFqn() + ".forms." + formName; //$NON-NLS-1$
    }

    /** Whether the form is owned by a metadata object (top-level or nested), not a CommonForm. */
    public boolean isOwned()
    {
        return shape != Shape.COMMON;
    }

    /** Whether the owner is a nested object of an external data source. */
    public boolean isNested()
    {
        return shape == Shape.EDS_NESTED;
    }

    /**
     * The owner prefix length of {@code p}: 6 for {@code ExternalDataSource.E.Cube.C.DimensionTable.DT},
     * 4 for {@code ExternalDataSource.E.Table.T} / {@code ...Cube.C}, otherwise 2. Decided by the
     * structure tokens at positions 0, 2 and 4 only (through the shared bilingual catalogue), never by
     * a Name.
     *
     * @param p the FQN segments
     * @return 2, 4 or 6
     */
    static int ownerLength(String[] p)
    {
        if (p.length < 4 || !EDS.equalsIgnoreCase(MetadataTypeUtils.toEnglishSingular(p[0])))
        {
            return 2;
        }
        if (isKind(p[2], CUBE))
        {
            return p.length >= 6 && isKind(p[4], DIMENSION_TABLE) ? 6 : 4;
        }
        return isKind(p[2], TABLE) ? 4 : 2;
    }

    /**
     * Parses exactly a whole form address (no tail): {@code CommonForm.F}, {@code Type.Obj.Form.F} or a
     * nested form address. Results for 2- and 4-part input are the ones the readers always had.
     *
     * @param normFqn the normalized FQN (may be {@code null})
     * @return the address, or {@code null} when {@code normFqn} is not exactly a form address
     */
    public static FormAddress ofFqn(String normFqn)
    {
        FormAddress address = ofPrefix(normFqn, 0);
        return address != null && normFqn.split("\\.").length == address.partCount ? address : null; //$NON-NLS-1$
    }

    /**
     * Parses a form address that may be followed by a tail of at least {@code minTail} segments.
     * An owned form wins over a CommonForm reading, as it always did.
     *
     * @param normFqn the normalized FQN (may be {@code null})
     * @param minTail the least number of segments that must follow the form address
     * @return the address ({@link #partCount} tells where the tail starts), or {@code null}
     */
    public static FormAddress ofPrefix(String normFqn, int minTail)
    {
        if (normFqn == null)
        {
            return null;
        }
        String[] p = normFqn.split("\\."); //$NON-NLS-1$
        int owner = ownerLength(p);
        if (p.length >= owner + 2 + minTail && FormElementWriter.isFormToken(p[owner]))
        {
            List<String> parts = new ArrayList<>(Arrays.asList(p).subList(0, owner));
            return new FormAddress(owner == 2 ? Shape.OWNED : Shape.EDS_NESTED, parts, null, p[owner + 1],
                owner + 2);
        }
        if (p.length >= 2 + minTail && "CommonForm".equalsIgnoreCase(MetadataTypeUtils.toEnglishSingular(p[0]))) //$NON-NLS-1$
        {
            return new FormAddress(Shape.COMMON, new ArrayList<>(), p[0], p[1], 2);
        }
        return null;
    }

    /**
     * The inverse of {@link #formPath()}: accepts {@code <owner>.forms.F} with a 2, 4 or 6 part owner,
     * or {@code CommonForm.F}.
     *
     * @param formPath the internal form path (may be {@code null})
     * @return the address, or {@code null}
     */
    public static FormAddress ofPath(String formPath)
    {
        if (formPath == null)
        {
            return null;
        }
        String[] p = formPath.split("\\."); //$NON-NLS-1$
        int owner = ownerLength(p);
        if (p.length == owner + 2 && "forms".equalsIgnoreCase(p[owner])) //$NON-NLS-1$
        {
            List<String> parts = new ArrayList<>(Arrays.asList(p).subList(0, owner));
            return new FormAddress(owner == 2 ? Shape.OWNED : Shape.EDS_NESTED, parts, null, p[owner + 1],
                owner + 2);
        }
        if (p.length == 2 && "CommonForm".equalsIgnoreCase(MetadataTypeUtils.toEnglishSingular(p[0]))) //$NON-NLS-1$
        {
            return new FormAddress(Shape.COMMON, new ArrayList<>(), p[0], p[1], 2);
        }
        return null;
    }

    /**
     * The "form not found" reason for a syntactically valid form path ({@link #formPath()} shape): the
     * text {@code get_metadata_details} and {@code modify_metadata} share. Owned forms of top-level
     * objects and CommonForms keep the wording they always had; a form of an external data source
     * Table / Cube / DimensionTable names its owner by the canonical address.
     *
     * @param formPath the internal form path (may be {@code null})
     * @return the message
     */
    public static String notFoundMessage(String formPath)
    {
        String[] parts = formPath == null ? new String[0] : formPath.split("\\."); //$NON-NLS-1$
        FormAddress nested = ofPath(formPath);
        if (nested != null && nested.isNested())
        {
            String owner = MetadataTypeUtils.toCanonicalEnglishFqn(nested.ownerFqn());
            return "Form '" + nested.formName + "' not found on owner '" + owner //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Check the form name and the owner address (ExternalDataSource.<Source>.Table.<T>, " //$NON-NLS-1$
                + "...Cube.<C> or ...Cube.<C>.DimensionTable.<DT>); get_metadata_objects does not list " //$NON-NLS-1$
                + "external data source members."; //$NON-NLS-1$
        }
        if (parts.length == 4)
        {
            String ownerFqn = parts[0] + "." + parts[1]; //$NON-NLS-1$
            return "Form '" + parts[3] + "' not found on owner '" + ownerFqn //$NON-NLS-1$ //$NON-NLS-2$
                + "'. Use get_metadata_details on '" + ownerFqn + "' to list its forms, or " //$NON-NLS-1$ //$NON-NLS-2$
                + "get_metadata_objects to verify the owner FQN."; //$NON-NLS-1$
        }
        if (parts.length == 2)
        {
            return "Common form '" + parts[1] //$NON-NLS-1$
                + "' not found. Use get_metadata_objects to list " //$NON-NLS-1$
                + "available CommonForm FQNs."; //$NON-NLS-1$
        }
        return "Form not found for '" + formPath //$NON-NLS-1$
            + "'. Use get_metadata_objects to verify the owner and form FQN."; //$NON-NLS-1$
    }

    /**
     * The refusal of a tool that does not support forms of external data source Tables, Cubes and
     * DimensionTables yet (#1149); refusing is the only safe answer where the shared form parsers would
     * otherwise make such a form reachable.
     *
     * @param tool the tool or feature name, as the caller words it
     * @return the message
     */
    public static String notSupportedYet(String tool)
    {
        return "Forms of external data source tables, cubes and dimension tables are not supported by " //$NON-NLS-1$
            + tool + " yet; nothing was changed."; //$NON-NLS-1$
    }

    /**
     * Whether {@code fqn} (or a form path) names a form, or a member of a form, owned by an external
     * data source Table / Cube / DimensionTable.
     *
     * @param normFqn the normalized FQN or the internal form path (may be {@code null})
     * @return {@code true} for a nested form or a member of one
     */
    public static boolean isNestedForm(String normFqn)
    {
        FormAddress address = ofPrefix(normFqn, 0);
        if (address == null)
        {
            address = ofPath(normFqn);
        }
        return address != null && address.isNested();
    }

    /**
     * Whether {@code token} is any spelling the shared alias catalogue publishes for the nested kind
     * whose canonical English name is {@code canonicalEnglish}.
     */
    static boolean isKind(String token, String canonicalEnglish)
    {
        if (token == null)
        {
            return false;
        }
        MetadataTypeUtils.NestedKindInfo info = MetadataTypeUtils.resolveNestedKind(token.trim());
        return info != null && canonicalEnglish.equals(info.getEnglish());
    }
}
