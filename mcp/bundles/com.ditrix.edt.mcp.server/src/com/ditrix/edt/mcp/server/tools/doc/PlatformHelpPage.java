// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;

import com._1c.g5.v8.dt.mcore.Parameter;

/** One syntax helper page: the texts of a type or a member, ready for Markdown. */
final class PlatformHelpPage
{
    /** The page of what the help does not document. */
    static final PlatformHelpPage NONE = new PlatformHelpPage(id -> null);

    private static final String PARAMETER = "parameter-"; //$NON-NLS-1$

    private final UnaryOperator<String> sections;

    /** The signatures, read on the first question about parameters. */
    private List<Variant> variants;

    /** @param sections gives the HTML of a section by its id, or {@code null} */
    PlatformHelpPage(UnaryOperator<String> sections)
    {
        this.sections = sections;
    }

    /** @return the prose about the type or the member, or {@code null} */
    String description()
    {
        return PlatformHelpText.toMarkdown(sections.apply("description")); //$NON-NLS-1$
    }

    /** @return what the method returns; {@code null} for a procedure and for a return without a text */
    String returnValue()
    {
        return PlatformHelpText.toMarkdown(sections.apply("return")); //$NON-NLS-1$
    }

    /**
     * The texts of one signature's parameters. The help lists syntax variants in its own order, so the variant is
     * found by its parameter names; a parameter without a namesake in it gets no text.
     *
     * @param parameters the parameters of the signature
     * @param overload the position of the signature among the member's signatures
     * @return one text per parameter, {@code null} where the help has none
     */
    List<String> parameterDescriptions(List<Parameter> parameters, int overload)
    {
        Variant variant = variantOf(parameters, overload);
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < parameters.size(); i++)
        {
            int at = variant == null ? -1 : variant.indexOf(parameters.get(i), i);
            texts.add(at < 0 ? null
                : PlatformHelpText.toMarkdown(sections.apply(variant.prefix + PARAMETER + at + "-description"))); //$NON-NLS-1$
        }
        return texts;
    }

    private Variant variantOf(List<Parameter> parameters, int overload)
    {
        if (variants().size() == 1)
        {
            return variants.get(0);
        }
        Variant best = null;
        int likeness = 0;
        boolean tie = false;
        for (int i = 0; i < variants.size(); i++)
        {
            int current = variants.get(i).likeness(parameters);
            if (current > likeness || (current > 0 && current == likeness && i == overload))
            {
                best = variants.get(i);
                likeness = current;
                tie = false;
            }
            else if (current > 0 && current == likeness && variants.indexOf(best) != overload)
            {
                tie = true;
            }
        }
        return tie ? null : best;
    }

    /** The page's signatures: the only one, or the numbered syntax variants. */
    private List<Variant> variants()
    {
        if (variants != null)
        {
            return variants;
        }
        List<Variant> found = new ArrayList<>();
        for (int i = 0;; i++)
        {
            String prefix = "sv-" + i; //$NON-NLS-1$
            Variant variant = new Variant(prefix + "-"); //$NON-NLS-1$
            if (variant.names.isEmpty() && sections.apply(prefix) == null)
            {
                break;
            }
            found.add(variant);
        }
        variants = found.isEmpty() ? List.of(new Variant("")) : found; //$NON-NLS-1$
        return variants;
    }

    private final class Variant
    {
        final String prefix;
        final List<String> names = new ArrayList<>();

        Variant(String prefix)
        {
            this.prefix = prefix;
            String name = sections.apply(prefix + PARAMETER + 0);
            while (name != null)
            {
                names.add(folded(PlatformHelpService.toPlainText(name)));
                name = sections.apply(prefix + PARAMETER + names.size());
            }
        }

        /** 2 for the same names in the same order, 1 for the same names in another order, 0 otherwise. */
        int likeness(List<Parameter> parameters)
        {
            if (names.size() != parameters.size())
            {
                return 0;
            }
            int result = 2;
            for (int i = 0; i < names.size(); i++)
            {
                int at = indexOf(parameters.get(i), i);
                if (at < 0)
                {
                    return 0;
                }
                result = at == i ? result : 1;
            }
            return result;
        }

        /** The documented place of a parameter: its own when the names agree there, else its only namesake. */
        int indexOf(Parameter parameter, int position)
        {
            if (position < names.size() && named(names.get(position), parameter))
            {
                return position;
            }
            int found = -1;
            for (int i = 0; i < names.size(); i++)
            {
                if (named(names.get(i), parameter))
                {
                    if (found >= 0)
                    {
                        return -1;
                    }
                    found = i;
                }
            }
            return found;
        }
    }

    /** Pages in one language sometimes carry the parameter's name in the other. */
    private static boolean named(String documented, Parameter parameter)
    {
        return !documented.isEmpty()
            && (documented.equalsIgnoreCase(folded(parameter.getName()))
                || documented.equalsIgnoreCase(folded(parameter.getNameRu())));
    }

    /** The help writes some names with the dots, commas and spaces that the model leaves out. */
    private static String folded(String name)
    {
        return name == null ? "" : name.replaceAll("[^\\p{L}\\p{N}_]+", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
