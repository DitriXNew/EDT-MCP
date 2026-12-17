/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Predicate;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;

import com._1c.g5.v8.dt.mcore.Color;
import com._1c.g5.v8.dt.mcore.ColorRef;
import com._1c.g5.v8.dt.mcore.Font;
import com._1c.g5.v8.dt.mcore.FontRef;
import com._1c.g5.v8.dt.mcore.McorePackage;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.IEObjectProvider;
import com.ditrix.edt.mcp.server.utils.AppearanceValueBuilder.Result;

/** Resolves style and palette names before platform names and suggests corrections. */
final class AppearanceLookup
{
    private AppearanceLookup()
    {
    }

    /** How many candidate names a refusal lists before it summarizes the rest. */
    private static final int MAX_LISTED = 25;

    /** What a named value resolves against, and how it is told apart: colour or font. */
    static final class Kind
    {
        static final Kind COLOR_KIND = new Kind("color", McorePackage.Literals.COLOR, Color.class); //$NON-NLS-1$

        static final Kind FONT_KIND = new Kind("font", McorePackage.Literals.FONT, Font.class); //$NON-NLS-1$

        final String label;

        final EClass type;

        final Class<?> valueClass;

        private Kind(String label, EClass type, Class<?> valueClass)
        {
            this.label = label;
            this.type = type;
            this.valueClass = valueClass;
        }
    }

    /**
     * Resolves a named colour / font onto {@code ref}: a configuration item first for a source that
     * has one (as the designer's merged list does), else the platform catalogue.
     */
    static Result named(Kind kind, String source, String name, EObject ref, // NOSONAR one named lookup's inputs
        Configuration configuration, IEObjectProvider catalogue, String forms)
    {
        if (name.isEmpty())
        {
            return Result.error("A named " + kind.label + " needs a name after '" + source + ".'. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
                + forms);
        }
        Configuration searched = hasConfigurationSource(kind, source) ? configuration : null;
        MdObject item = searched == null ? null : configurationItem(searched, source, name);
        if (item != null)
        {
            if (!kind.valueClass.isInstance(StyleValueBuilder.appearanceOf(item)))
            {
                return Result.error(source + " item '" + item.getName() + "' holds no " + kind.label //$NON-NLS-1$ //$NON-NLS-2$
                    + " (it holds another kind of value, or none yet). Set a " + kind.label //$NON-NLS-1$
                    + " value on it, or name another " + source + " " + kind.label + "."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            }
            // The target is bound inside the write transaction - see bind().
            return Result.ok(ref, item);
        }
        PlatformCatalogue.Lookup found = PlatformCatalogue.find(catalogue, source + "." + name, kind.type); //$NON-NLS-1$
        if (found.status == PlatformCatalogue.Status.FOUND)
        {
            setTarget(ref, found.proxy);
            return Result.ok(ref, null);
        }
        return new Result("Unknown " + source + " " + kind.label + " '" + name + "'. " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
            + candidatesTail(kind, source, name, searched, catalogue, found.status, forms),
            false, null, null, found.status);
    }

    /** Whether a source has configuration items: Style (colours and fonts), Palette (colours). */
    private static boolean hasConfigurationSource(Kind kind, String source)
    {
        return AppearanceValueBuilder.STYLE.equals(source) || AppearanceValueBuilder.PALETTE.equals(source) && kind == Kind.COLOR_KIND;
    }

    private static MdObject configurationItem(Configuration configuration, String source, String name)
    {
        return AppearanceValueBuilder.STYLE.equals(source) ? StyleValueBuilder.findStyleItem(configuration, name)
            : StyleValueBuilder.findPaletteColor(configuration, name);
    }

    /**
     * The refusal tail: what is known about the name, then the valid names - built by the SAME
     * precedence and kind rule as resolution, so every listed name resolves when retried.
     */
    private static String candidatesTail(Kind kind, String source, String name, // NOSONAR one refusal's inputs
        Configuration configuration, IEObjectProvider catalogue, PlatformCatalogue.Status status, String forms)
    {
        StringBuilder sb = new StringBuilder();
        if (status == PlatformCatalogue.Status.UNAVAILABLE)
        {
            sb.append("The platform catalogue is unavailable for this project's platform version, " //$NON-NLS-1$
                + "so platform names cannot be checked. "); //$NON-NLS-1$
        }
        String prefix = source + "."; //$NON-NLS-1$
        Set<String> candidates = availableNames(kind, source, prefix, configuration, catalogue, status);
        if (candidates.isEmpty())
        {
            return sb.append(forms).toString();
        }
        // Similar names first (the shared not-found suggestion rule), then the rest, bounded.
        List<String> ordered = new ArrayList<>();
        for (String candidate : candidates)
        {
            if (MetadataTypeUtils.isSimilarName(candidate.substring(prefix.length()), name))
            {
                ordered.add(candidate);
            }
        }
        for (String candidate : candidates)
        {
            if (!ordered.contains(candidate))
            {
                ordered.add(candidate);
            }
        }
        sb.append("Valid names: ").append(String.join(", ", //$NON-NLS-1$ //$NON-NLS-2$
            ordered.subList(0, Math.min(MAX_LISTED, ordered.size()))));
        if (ordered.size() > MAX_LISTED)
        {
            sb.append(", ... (").append(ordered.size() - MAX_LISTED).append(" more)"); //$NON-NLS-1$ //$NON-NLS-2$
        }
        return sb.append('.').toString();
    }

    private static Set<String> availableNames(Kind kind, String source, String prefix, Configuration configuration,
        IEObjectProvider catalogue, PlatformCatalogue.Status status)
    {
        Set<String> candidates = new LinkedHashSet<>();
        Set<String> shadowed = new LinkedHashSet<>();
        if (configuration != null)
        {
            List<? extends MdObject> items = AppearanceValueBuilder.STYLE.equals(source) ? configuration.getStyleItems()
                : configuration.getPaletteColors();
            for (MdObject item : items)
            {
                // A configuration item shadows the platform name it shares, whatever it holds.
                shadowed.add(item.getName().toLowerCase(Locale.ROOT));
                if (kind.valueClass.isInstance(StyleValueBuilder.appearanceOf(item)))
                {
                    candidates.add(source + "." + item.getName()); //$NON-NLS-1$
                }
            }
        }
        List<String> platform = status == PlatformCatalogue.Status.UNAVAILABLE ? null
            : PlatformCatalogue.names(catalogue, unshadowed(prefix, shadowed));
        if (platform != null)
        {
            candidates.addAll(platform);
        }
        return candidates;
    }

    /** A platform name under {@code prefix} that no configuration item of the same name shadows. */
    private static Predicate<String> unshadowed(String prefix, Set<String> shadowed)
    {
        return n -> n.startsWith(prefix) && !shadowed.contains(n.substring(prefix.length()).toLowerCase(Locale.ROOT));
    }

    static void setTarget(EObject ref, EObject target)
    {
        if (ref instanceof ColorRef)
        {
            ((ColorRef)ref).setColor((Color)target);
        }
        else
        {
            ((FontRef)ref).setFont((Font)target);
        }
    }

    // ---- transaction binding --------------------------------------------------------------------
}
