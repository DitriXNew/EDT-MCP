// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.tools.doc;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import com._1c.g5.v8.dt.mcore.DuallyNamedElement;
import com._1c.g5.v8.dt.mcore.Parameter;
import com._1c.g5.v8.dt.mcore.TypeItem;

/** One syntax helper page: the texts of a type or a member, ready for Markdown. */
final class PlatformHelpPage
{
    /** The page of what the help does not document. */
    static final PlatformHelpPage NONE = new PlatformHelpPage(id -> null, id -> null);

    private static final String PARAMETER = "parameter-"; //$NON-NLS-1$

    /** The types without kinds and other names, as the pages of both languages write them. */
    private static final Set<String> SIMPLE_TYPES = Set.of("String", "Строка", "Number", "Число", "Date", "Дата", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "Boolean", "Булево"); //$NON-NLS-1$ //$NON-NLS-2$

    private static final Set<String> ANY_TYPE = Set.of("Arbitrary", "Произвольный"); //$NON-NLS-1$ //$NON-NLS-2$

    private final UnaryOperator<String> sections;
    private final Function<String, Boolean> optional;

    /** The signatures, read on the first question about parameters. */
    private List<Variant> variants;

    /**
     * @param sections gives the HTML of a section by its id, or {@code null}
     * @param optional tells whether the parameter of this id is optional; {@code null} when that is unknown
     */
    PlatformHelpPage(UnaryOperator<String> sections, Function<String, Boolean> optional)
    {
        this.sections = sections;
        this.optional = optional;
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
     * The texts of one signature's parameters. The help lists syntax variants in its own order and leaves some out,
     * so a variant is found by its parameters: no text is better than the text of another signature.
     *
     * @param signatures the parameters of every signature of the member
     * @param index which of the signatures to describe
     * @return one text per parameter, {@code null} where the help has none
     */
    List<String> parameterDescriptions(List<? extends List<Parameter>> signatures, int index)
    {
        List<Parameter> parameters = signatures.get(index);
        List<Variant> found = variantsOf(signatures, index);
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < parameters.size(); i++)
        {
            texts.add(commonText(found, parameters.get(i), i));
        }
        return texts;
    }

    /** What every variant says about the parameter; {@code null} when they differ or one is silent. */
    private String commonText(List<Variant> found, Parameter parameter, int position)
    {
        String common = null;
        for (Variant variant : found)
        {
            int at = variant.indexOf(parameter, position);
            String text = at < 0 ? null
                : PlatformHelpText.toMarkdown(sections.apply(variant.prefix + PARAMETER + at + "-description")); //$NON-NLS-1$
            if (text == null || (common != null && !common.equals(text)))
            {
                return null;
            }
            common = text;
        }
        return common;
    }

    /** Whether the only signature of the page is not this one: the model gives two constructors one code. */
    boolean describesAnother(List<Parameter> signature)
    {
        return variants().size() == 1 && variants.get(0).contradicts(signature);
    }

    /** The variant of a signature; several when the page does not tell them apart; none when it is not documented. */
    private List<Variant> variantsOf(List<? extends List<Parameter>> signatures, int index)
    {
        List<Parameter> own = signatures.get(index);
        if (signatures.size() == 1 && variants().size() == 1)
        {
            // Nothing to confuse: one side may spell a parameter or its type wrongly or lack it, the texts are right.
            return describesAnother(own) ? List.of() : variants;
        }
        List<Variant> possible =
            variants().stream().filter(variant -> variant.mayDescribe(signatures, index)).toList();
        List<List<Parameter>> rivals = new ArrayList<>();
        for (int i = 0; i < signatures.size(); i++)
        {
            int other = i;
            if (other != index && possible.stream().anyMatch(variant -> variant.mayDescribe(signatures, other)))
            {
                rivals.add(signatures.get(other));
            }
        }
        // The same names: the types decide, then the order and what is optional. The place of a variant and the
        // page's codes are often wrong.
        List<Variant> typed = possible.stream().filter(variant -> variant.hasTypesOf(own)).toList();
        if (typed.size() == 1 && rivals.stream().noneMatch(typed.get(0)::hasTypesOf))
        {
            return typed;
        }
        List<Variant> equal = typed.stream().filter(variant -> variant.isEqualTo(own)).toList();
        if (rivals.isEmpty())
        {
            // No other signature can claim these variants, so the closest ones need no proof.
            return !equal.isEmpty() ? equal : !typed.isEmpty() ? typed : possible;
        }
        // Of signatures equal in everything, one may be undocumented unless there is a variant for each.
        long twins = rivals.stream().filter(rival -> equal.stream().anyMatch(variant -> variant.isEqualTo(rival))).count();
        return equal.size() > twins ? equal : List.of();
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

        /** Whether the page has a parameter of quite another type in the place of one that it does not name. */
        boolean contradicts(List<Parameter> parameters)
        {
            for (int i = 0; i < Math.min(names.size(), parameters.size()); i++)
            {
                String documented = names.get(i);
                if (indexOf(parameters.get(i), i) < 0
                    && parameters.stream().noneMatch(parameter -> named(documented, parameter))
                    && hasOtherTypes(parameters.get(i), i))
                {
                    return true;
                }
            }
            return false;
        }

        /** Whether the names are those of the signature and no type is known to contradict it. */
        boolean mayDescribe(List<? extends List<Parameter>> signatures, int index)
        {
            List<Parameter> own = signatures.get(index);
            if (likeness(own) == 0)
            {
                return false;
            }
            if (namesTypesOf(own))
            {
                return true;
            }
            // The model often names a common type where the help lists its kinds. So other names contradict only when
            // a simple type is among them or the variant suits another signature.
            for (int i = 0; i < own.size(); i++)
            {
                int at = indexOf(own.get(i), i);
                if (hasOtherTypes(own.get(i), at) && (typesOf(at).stream().anyMatch(SIMPLE_TYPES::contains)
                    || own.get(i).getType().stream().anyMatch(type -> SIMPLE_TYPES.contains(folded(type.getName())))))
                {
                    return false;
                }
            }
            return signatures.stream().noneMatch(other -> likeness(other) > 0 && namesTypesOf(other));
        }

        /** Whether no parameter has quite other types here. */
        private boolean namesTypesOf(List<Parameter> parameters)
        {
            for (int i = 0; i < parameters.size(); i++)
            {
                if (hasOtherTypes(parameters.get(i), indexOf(parameters.get(i), i)))
                {
                    return false;
                }
            }
            return true;
        }

        /** Whether both sides name types and none in common; an arbitrary type agrees with any. */
        private boolean hasOtherTypes(Parameter parameter, int position)
        {
            List<String> types = typesOf(position);
            List<TypeItem> expected = parameter.getType();
            return !types.isEmpty() && !expected.isEmpty() && types.stream().noneMatch(ANY_TYPE::contains)
                && expected.stream().noneMatch(type -> ANY_TYPE.contains(folded(type.getName()))
                    || types.stream().anyMatch(name -> named(name, type)));
        }

        /** Whether the signature has the same parameters in the same order, of the same types, optional alike. */
        boolean isEqualTo(List<Parameter> parameters)
        {
            return likeness(parameters) == 2 && hasTypesOf(parameters) && hasOptionalsOf(parameters);
        }

        /** Whether every parameter has here exactly the types it has in the signature. */
        boolean hasTypesOf(List<Parameter> parameters)
        {
            for (int i = 0; i < parameters.size(); i++)
            {
                int at = indexOf(parameters.get(i), i);
                List<String> types = at < 0 ? List.of() : typesOf(at);
                List<TypeItem> expected = parameters.get(i).getType();
                if (types.isEmpty() || types.size() != expected.size()
                    || !expected.stream().allMatch(type -> types.stream().anyMatch(name -> named(name, type))))
                {
                    return false;
                }
            }
            return true;
        }

        /** Whether the same parameters are optional here and in the signature. */
        boolean hasOptionalsOf(List<Parameter> parameters)
        {
            for (int i = 0; i < parameters.size(); i++)
            {
                Boolean documented = optional.apply(prefix + PARAMETER + indexOf(parameters.get(i), i));
                if (documented == null || documented != parameters.get(i).isDefaultValue())
                {
                    return false;
                }
            }
            return true;
        }

        private List<String> typesOf(int position)
        {
            List<String> types = new ArrayList<>();
            String id = prefix + PARAMETER + position + "-type-"; //$NON-NLS-1$
            for (String type = sections.apply(id + 0); type != null; type = sections.apply(id + types.size()))
            {
                types.add(folded(PlatformHelpService.toPlainText(type)));
            }
            return types;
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

    /** Pages in one language sometimes carry a name in the other. */
    private static boolean named(String documented, DuallyNamedElement element)
    {
        return !documented.isEmpty() && (documented.equalsIgnoreCase(folded(element.getName()))
            || documented.equalsIgnoreCase(folded(element.getNameRu())));
    }

    /** The help writes some names with the dots, commas and spaces that the model leaves out. */
    private static String folded(String name)
    {
        return name == null ? "" : name.replaceAll("[^\\p{L}\\p{N}_]+", ""); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
    }
}
