/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.ColorValue;
import com._1c.g5.v8.dt.mcore.FontValue;
import com._1c.g5.v8.dt.mcore.QName;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.AdjustableBoolean;
import com._1c.g5.v8.dt.schedule.model.Schedule;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.CollectionItem;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyIntrospector.ValueKind;
import com.google.gson.JsonArray;
import com.google.gson.JsonParser;

/** Reads one property, distinguishing absence, unreadable values and comparison identity. */
final class MetadataPropertyRead
{
    private MetadataPropertyRead()
    {
    }

    /**
     * Renders an {@code AdjustableBoolean}'s current value in the shape {@code modify_metadata} takes:
     * the bare {@code common} flag, or {@code {common, roles}} once a role has a value of its own.
     */
    private static String renderAdjustableBoolean(Object value)
    {
        if (value instanceof AdjustableBoolean)
        {
            return AdjustableBooleanSupport.render((AdjustableBoolean)value);
        }
        if (!(value instanceof EObject))
        {
            return null;
        }
        EObject adjustable = (EObject)value;
        EStructuralFeature common = adjustable.eClass().getEStructuralFeature(MetadataPropertyIntrospector.COMMON_FEATURE);
        if (common == null)
        {
            return null;
        }
        Object flag = adjustable.eGet(common);
        return flag == null ? null : String.valueOf(flag);
    }

    /**
     * One rendering attempt, kept apart from its result so that "nothing there" and "could not
     * look" do not arrive at the caller as the same {@code null}.
     */
    static final class Rendered
    {
        /** No value, and nothing went wrong: the property is genuinely empty. */
        static final Rendered ABSENT = new Rendered(null, null, false);
        /** Reading or rendering threw, so nothing is known about the value. */
        static final Rendered READ_FAILED = new Rendered(null, null, true);

        final String text;
        /** The same value as an identity; see {@link PropertyInfo#valueIdentity}. */
        final String identity;
        final boolean failed;
        final List<CollectionItem> items;

        private Rendered(String text, String identity, boolean failed)
        {
            this(text, identity, failed, null);
        }

        Rendered(String text, String identity, boolean failed, List<CollectionItem> items)
        {
            this.text = text;
            this.identity = identity;
            this.failed = failed;
            this.items = items;
        }

        static Rendered array(JsonArray array)
        {
            List<CollectionItem> items = new ArrayList<>();
            array.forEach(item -> items.add(new CollectionItem(item.getAsString(), item.getAsString())));
            return new Rendered(array.toString(), array.toString(), false, items);
        }

        /** A rendering that identifies itself: what it shows is exactly what it is. */
        static Rendered of(String text)
        {
            return of(text, text);
        }

        /**
         * A rendering whose displayed text is DELIBERATELY shorter than the value it stands for.
         *
         * @param text what a reader sees
         * @param identity what the value is, for a caller that compares rather than prints
         * @return the rendering, or {@link #ABSENT} when there is no value to show
         */
        static Rendered of(String text, String identity)
        {
            return text == null ? ABSENT : new Rendered(text, identity, false);
        }

        /**
         * A value that IS there, whatever it renders as.
         *
         * <p>{@link #of(String, String)} folds a {@code null} text into {@link #ABSENT}, which is
         * right for the kinds whose renderer returns {@code null} to mean "there is nothing here",
         * and wrong for a reference: whether a reference is empty was already decided by
         * {@code eGet} returning {@code null}, before any rendering. A target that is present but
         * has no printable name is not an unset reference, and reporting it as one is the same
         * mistake this class documents for a failed read - two sides that both say "nothing"
         * compare equal.</p>
         *
         * @param text what a reader sees; {@code null} prints as an empty cell
         * @param identity what the value IS; a blank one cannot be told from an unset reference
         * @return the rendering, or {@link #READ_FAILED} when nothing at all identifies the value
         */
        static Rendered present(String text, String identity)
        {
            // Not "absent": a value we cannot identify is a value we know nothing about, and the
            // empty identity an ABSENT would carry is exactly the one an unset reference carries.
            return identity == null || identity.isEmpty() ? READ_FAILED
                : new Rendered(text, identity, false);
        }
    }

    static Rendered renderCurrent(EObject obj, EStructuralFeature feature, ValueKind kind)
    {
        // The whole render is guarded: reading or rendering one feature (e.g. a dangling type proxy
        // whose name resolver is unavailable) must NOT abort introspecting the rest of the object.
        // The guard REPORTS, though - answering ABSENT here would make a failed read look like an
        // unset property, which is the one thing a side-by-side comparison must never do.
        try
        {
            if (kind == ValueKind.SCHEDULE)
            {
                return renderSchedule(obj, feature);
            }
            Object value = obj.eGet(feature);
            if (value == null)
            {
                return Rendered.ABSENT;
            }
            return renderValue(obj, feature, kind, value);
        }
        catch (Exception e)
        {
            return Rendered.READ_FAILED;
        }
    }

    // Pure renderers need only the value. The few cases depending on the owning object or
    // feature stay in renderValue, after the guarded read has established presence.
    private static final Map<ValueKind, Function<Object, Rendered>> RENDERERS = Map.ofEntries(
        Map.entry(ValueKind.LOCALIZED_STRING, MetadataCollectionRead::renderLocalizedString),
        Map.entry(ValueKind.TYPE_DESCRIPTION, value -> value instanceof TypeDescription type
            ? MetadataTypeIdentity.renderTypeDescription(type) : Rendered.ABSENT),
        Map.entry(ValueKind.ENUM, value -> Rendered.of(value instanceof org.eclipse.emf.common.util.Enumerator entry
            ? entry.getName() : String.valueOf(value))),
        Map.entry(ValueKind.MANY_ENUM, MetadataCollectionRead::renderEnumList),
        Map.entry(ValueKind.REFERENCE, MetadataReferenceLabels::referenceTarget),
        Map.entry(ValueKind.MANY_REFERENCE, MetadataCollectionRead::renderReferenceList),
        Map.entry(ValueKind.FORM_CHOICE_VALUES, value -> Rendered.of(FormChoiceParameters.render(value).toString())),
        Map.entry(ValueKind.FIELD_LIST, MetadataCollectionRead::renderFieldList),
        Map.entry(ValueKind.EXCLUDED_COMMANDS, value ->
            Rendered.array(JsonParser.parseString(ExcludedCommandsSupport.render(value)).getAsJsonArray())),
        Map.entry(ValueKind.MCORE_VALUE_LIST, MetadataXdtoRead::renderMcoreValueList),
        Map.entry(ValueKind.STYLE_VALUE, value -> Rendered.of(renderStyleValue(value))),
        Map.entry(ValueKind.PICTURE, value -> Rendered.of(MetadataPictureRead.renderPicture(value))),
        Map.entry(ValueKind.QNAME, value -> Rendered.of(value instanceof QName qname ? renderQName(qname) : null)),
        Map.entry(ValueKind.ADJUSTABLE_BOOLEAN, value -> value instanceof AdjustableBoolean flag
            ? Rendered.of(renderAdjustableBoolean(value), AdjustableBooleanSupport.identity(flag))
            : Rendered.of(renderAdjustableBoolean(value))),
        Map.entry(ValueKind.COLOR, value -> appearance(AppearanceValueBuilder.renderColor(value))),
        Map.entry(ValueKind.FONT, value -> appearance(AppearanceValueBuilder.renderFont(value))));

    private static Rendered appearance(String text)
    {
        // A broken reference is a failed read because the slot already contains a value.
        return Rendered.present(text, text);
    }

    private static Rendered renderValue(EObject obj, EStructuralFeature feature, ValueKind kind, Object value)
    {
        if (kind == ValueKind.MEMBER_VALUES)
        {
            return Rendered.of(MetadataMemberValues.render(feature.getName(), value).toString());
        }
        if (kind == ValueKind.SETTINGS_SAVED_DATA)
        {
            return Rendered.array(SettingsSavedData.render(obj));
        }
        if (kind == ValueKind.USE_ALWAYS)
        {
            String[] useAlways = UseAlwaysSupport.render(obj);
            return useAlways == null ? Rendered.ABSENT : Rendered.of(useAlways[0], useAlways[1]);
        }
        Function<Object, Rendered> renderer = RENDERERS.get(kind);
        return renderer == null ? Rendered.of(String.valueOf(value)) : renderer.apply(value);
    }

    /**
     * A ScheduledJob's schedule in the input grammar. Read resolving, like the designer's
     * {@code getSchedule()}: an absent or unresolvable external top object stays ABSENT, and nothing is
     * ever attached on a read (issue #1145).
     */
    private static Rendered renderSchedule(EObject obj, EStructuralFeature feature)
    {
        Object raw = obj.eGet(feature, true);
        if (!(raw instanceof Schedule) || ((Schedule)raw).eIsProxy())
        {
            return Rendered.ABSENT;
        }
        ScheduledJobScheduleSupport.Plan plan = ScheduledJobScheduleSupport.fromModel((Schedule)raw);
        return Rendered.of(ScheduledJobScheduleSupport.render(plan), ScheduledJobScheduleSupport.identity(plan));
    }

    /** Reads a feature normally while keeping a failed proxy resolution local to its rendered value. */
    static Object resolvingGet(EObject object, EStructuralFeature feature)
    {
        try
        {
            return object.eGet(feature, true);
        }
        catch (RuntimeException e)
        {
            return null;
        }
    }

    /**
     * Renders a StyleItem {@code value} (an mcore {@code Value}): a Color as {@code Color: RGB(r, g, b)} /
     * {@code Color: Auto}, a Font as {@code Font: ...}. Delegates to {@link StyleValueBuilder} so the
     * AutoColor-first ordering is shared with the get_metadata_details formatter.
     */
    private static String renderStyleValue(Object value)
    {
        if (value instanceof ColorValue)
        {
            String color = StyleValueBuilder.renderColor(((ColorValue)value).getValue());
            return color != null ? "Color: " + color : null; //$NON-NLS-1$
        }
        if (value instanceof FontValue)
        {
            String font = StyleValueBuilder.renderFont(((FontValue)value).getValue());
            return font != null ? "Font: " + font : null; //$NON-NLS-1$
        }
        return null;
    }

    /** Renders a QName in the standard compact {@code {nsUri}name} form. */
    private static String renderQName(QName qname)
    {
        String name = qname.getName();
        String nsUri = qname.getNsUri();
        return name == null || name.isEmpty() || nsUri == null || nsUri.isEmpty() ? null
            : "{" + nsUri + "}" + name; //$NON-NLS-1$ //$NON-NLS-2$
    }
}
