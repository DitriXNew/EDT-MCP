/**
 * Copyright (c) 2026 DitriX
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EAttribute;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EStructuralFeature;

/**
 * The positive-size defaults of the field ext-infos whose EMF validator rejects a value below one
 * ("The value must be greater than zero"), keyed by the ext-info EClass name.
 *
 * <p>A bare EMF instance of these classes has {@code width = height = 0}, which EDT's own
 * {@code FormObjectFactory.newXxxFieldExtInfo} never leaves behind: it sets the sizes (and, for a
 * progress bar or a track bar, the range and the steps) when it builds the node. The plugin creates
 * an ext-info reflectively when a field's {@code type} changes, so it applies the same values here
 * - one place for the writer ({@link FormElementWriter#syncItemExtInfo}) and for the validator
 * ({@link FormModelValidator}).</p>
 *
 * <p>Only what EDT's checks need is carried: the sizes and steps the per-class validators require to
 * be positive, plus the two values EDT sets next to them that the control is meaningless without (a
 * calendar's month grid, a bar's maximum). Cosmetic defaults ({@code autoMaxWidth}, the stretch
 * flags, scroll-bar modes, ...) are not validated by anything, so they are not copied. A
 * {@code PlannerField} is not listed: EDT sets 50 x 10 for it too, but no validator requires it.
 * The values come from the {@code newXxxFieldExtInfo} methods of {@code FormObjectFactory} and the
 * {@code XxxFieldValidator} classes of {@code com._1c.g5.v8.dt.form.model} (EDT 2026.2).</p>
 */
public final class FormFieldExtInfoDefaults
{
    /**
     * One defaulted integer feature.
     *
     * @param feature the ext-info feature name
     * @param value the value EDT's factory sets
     * @param required whether EDT's validator rejects a value below one
     */
    record Entry(String feature, int value, boolean required)
    {
    }

    private static final Map<String, List<Entry>> BY_EXT_INFO = buildTable();

    private FormFieldExtInfoDefaults()
    {
    }

    private static List<Entry> size(int width, int height)
    {
        return List.of(new Entry("width", width, true), new Entry("height", height, true)); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private static List<Entry> plus(List<Entry> base, Entry... more)
    {
        List<Entry> all = new ArrayList<>(base);
        all.addAll(List.of(more));
        return List.copyOf(all);
    }

    private static Map<String, List<Entry>> buildTable()
    {
        Map<String, List<Entry>> table = new LinkedHashMap<>();
        // 50 x 10: the document / chart / schema fields (a PDF field also gets scale and page below).
        for (String extInfo : new String[] { "HtmlFieldExtInfo", "SpreadSheetDocFieldExtInfo", //$NON-NLS-1$ //$NON-NLS-2$
            "TextDocFieldExtInfo", "ChartFieldExtInfo", "GanttChartFieldExtInfo", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "DendrogramFieldExtInfo", "FlowchartFieldExtInfo", "GeographicalMapFieldExtInfo", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            "FormattedDocFieldExtInfo" }) //$NON-NLS-1$
        {
            table.put(extInfo, size(50, 10));
        }
        table.put("PDFDocumentFieldExtInfo", plus(size(50, 10), //$NON-NLS-1$
            new Entry("scale", 100, false), new Entry("currentPageNumber", 1, false))); //$NON-NLS-1$ //$NON-NLS-2$
        table.put("CalendarFieldExtInfo", plus(size(16, 9), //$NON-NLS-1$
            new Entry("widthInMonths", 1, false), new Entry("heightInMonths", 1, false))); //$NON-NLS-1$ //$NON-NLS-2$
        table.put("ProgressBarFieldExtInfo", plus(size(32, 1), new Entry("maxValue", 100, false))); //$NON-NLS-1$ //$NON-NLS-2$
        table.put("TrackBarFieldExtInfo", plus(size(32, 2), //$NON-NLS-1$
            new Entry("maxValue", 100, false), new Entry("step", 1, true), //$NON-NLS-1$ //$NON-NLS-2$
            new Entry("largeStep", 10, true), new Entry("markingStep", 5, true))); //$NON-NLS-1$ //$NON-NLS-2$
        return Map.copyOf(table);
    }

    /**
     * Raises every defaulted feature of a freshly created ext-info that is still not positive to the
     * value EDT's factory gives it. A value already above zero - one carried over from the previous
     * ext-info, or set by the caller - is never touched.
     *
     * @param extInfo the ext-info just created for a field; {@code null} and classes without a
     *            default are ignored
     * @return the {@code feature=value} pairs that were set, empty when nothing needed one
     */
    public static List<String> apply(EObject extInfo)
    {
        List<String> applied = new ArrayList<>();
        for (Entry entry : entriesOf(extInfo))
        {
            EStructuralFeature feature = intFeature(extInfo, entry.feature());
            if (feature != null && ((Integer)extInfo.eGet(feature)).intValue() <= 0)
            {
                extInfo.eSet(feature, Integer.valueOf(entry.value()));
                applied.add(entry.feature() + "=" + entry.value()); //$NON-NLS-1$
            }
        }
        return applied;
    }

    /**
     * The features EDT requires to be positive that are not: what EDT's validator reports as "The
     * value must be greater than zero".
     *
     * @param extInfo the ext-info of a field; {@code null} and classes without a default are ignored
     * @return feature name to its current value, in declaration order, empty when the node is sound
     */
    public static Map<String, Integer> nonPositiveRequired(EObject extInfo)
    {
        Map<String, Integer> broken = new LinkedHashMap<>();
        for (Entry entry : entriesOf(extInfo))
        {
            EStructuralFeature feature = intFeature(extInfo, entry.feature());
            if (feature != null && entry.required())
            {
                int current = ((Integer)extInfo.eGet(feature)).intValue();
                if (current <= 0)
                {
                    broken.put(entry.feature(), Integer.valueOf(current));
                }
            }
        }
        return broken;
    }

    private static List<Entry> entriesOf(EObject extInfo)
    {
        return extInfo == null ? List.of() : BY_EXT_INFO.getOrDefault(extInfo.eClass().getName(), List.of());
    }

    /** The single-valued int attribute named {@code name}, or {@code null} when the model has none. */
    private static EStructuralFeature intFeature(EObject extInfo, String name)
    {
        EStructuralFeature feature = extInfo.eClass().getEStructuralFeature(name);
        return feature instanceof EAttribute && !feature.isMany()
            && feature.getEType().getInstanceClass() == int.class ? feature : null;
    }
}
