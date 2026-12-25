/**
 * Copyright (c) 2025 DitriX
 */
package com.ditrix.edt.mcp.server.tools.form;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;
import org.eclipse.swt.graphics.ImageData;
import org.eclipse.swt.graphics.Rectangle;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;

import com._1c.g5.v8.dt.mcore.UndefinedValue;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpKeys;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.utils.EditorScreenshotHelper;
import com.ditrix.edt.mcp.server.utils.FormEditorAddress;
import com.ditrix.edt.mcp.server.utils.NativeRenderModeProbe;
import com.ditrix.edt.mcp.server.utils.NativeRenderModeProbe.NativeRenderMode;
import com.ditrix.edt.mcp.server.utils.PlatformFailures;
import com.ditrix.edt.mcp.server.utils.ReflectionUtils;

/**
 * Domain logic for extracting calculated WYSIWYG layout data from an EDT form editor.
 */
public class FormLayoutSnapshotService
{
    /** What this service returns, named in the wrong-form errors. */
    public static final String PRODUCT = "layout snapshot"; //$NON-NLS-1$
    private static final String BOUNDS = "bounds"; //$NON-NLS-1$
    private static final String CHILDREN = "children"; //$NON-NLS-1$

    private final java.util.Set<String> reflectiveFailures = new java.util.LinkedHashSet<>();
    private static final String HIPPO_LAY_FORM_FIELD = "hippoLayForm"; //$NON-NLS-1$
    private static final String HIPPO_SESSION_FIELD = "hippoSession"; //$NON-NLS-1$
    private static final String MODEL_PROJECTION_FIELD = "modelProjection"; //$NON-NLS-1$
    private static final String LAYOUT_PROJECTION_FIELD = "layoutProjection"; //$NON-NLS-1$
    private static final String VIEW_PROJECTION_FIELD = "viewProjection"; //$NON-NLS-1$
    private static final String MODE_COMPACT = "compact"; //$NON-NLS-1$
    private static final String MODE_FULL = "full"; //$NON-NLS-1$
    /** Bounds map key for element height. */
    private static final String KEY_HEIGHT = "height"; //$NON-NLS-1$
    /** Bounds map key for element width. */
    private static final String KEY_WIDTH = "width"; //$NON-NLS-1$
    private static final List<String> DISPLAY_PROPERTY_NAMES = List.of(
        "visible", "groupVisible", "enabled", "groupEnabled", "readOnly", "groupReadOnly", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "skipOnInput", "defaultControl", "stretchableMode", "gridLeft", "gridTop", "gridWidth", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "gridHeight", "gridHAlign", "gridVAlign", "gridLeftPadding", "gridTopPadding", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "gridRightPadding", "gridBottomPadding", "alignedAreaTopOffset", KEY_WIDTH, KEY_HEIGHT, //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "minWidth", "maxWidth", "minHeight", "maxHeight", "backColor", "textColor", "borderColor", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        "tooltip", "representation", "shape", "pictureLocation", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "textHAlign", "hAlign", "vAlign", "wrap", "multiLine", "passwordMode", "choiceButton", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        "clearButton", "spinButton", "openButton", "dropListButton", "showAsCard", "buttonImportance", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "markRequiredComplete", "textBreakMode", "scale", "useOutput", "formModelElement"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
    private static final List<String> INSPECTABLE_VALUE_GETTERS = List.of(
        "getName", "getKind", "getRed", "getGreen", "getBlue", "getAlpha", "getSize", "getHeight", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$ //$NON-NLS-8$
        "getWidth", "getScale", "getFaceName", "getFontName", "getPictureName", "getUuid", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "getBorderType", "getStyle", "isBold", "isItalic", "isUnderline", "isStrikeout"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
    private static final List<String> HIPPO_LAYOUTER_CATEGORY_NAMES = List.of(
        "Main", "Title", "AlignedTitle", "ExtTooltip", "CloseBtnImage", "ShowData", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "WidthDependedHeight", "ChangeHeightOnChangeData", "HorStretchPriority", "HorCompressPriority", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "VerCompressPriority", "Spacing", "NoCalcHorContent", "NoCalcVerContent", "AlwaysVerticalAlign", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "Align", "Primary", "AutoChangeVAlign", "AutoChangeRowsCount", "ContentStretchableMode", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "ContentIndepended", "BehaviorIcon", "MasterColumn", "SlaveColumn", "HasSingleElement", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "Layered", "LinkToAnchor", "FullScreen", "Anchor", "Sticky", "Splitter", "SlaveChangeVAlign", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$ //$NON-NLS-7$
        "NoHorStretchable", "NoVerStretchable", "SlaveVisibility", "AmpersandIsData", "PostGeneratorSizesInDLU", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
        "MobileLeftCaption", "MobileRightCaption", "MobileAutoCloseButton", "MobileSpecialRightAlign", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "MobileNoMobileTransformation", "MobileSeparatedColumn", "MobileSkippedColumns", "MobileTableGroupData", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "ContainMobileSeparatedColumns", "MarkRequired", "CheckboxOrRadioButtonLabel", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "SelectedItemsActionsPanelGroup", "SelectedItemsActionsPanelInGridGroup", "SelectedItemsActionsPanelInMoxelGroup", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "SelectedItemsActionsPanelButton", "SelectedItemsActionsPanelLabelButton", "SelectedItemsActionsPanelCommandBar", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        "SelectedItemsActionsPanelInGridCommandBar", "SelectedItemsActionsPanelInMoxelCommandBar", //$NON-NLS-1$ //$NON-NLS-2$
        "RowActionsPanelGroup", "RowActionsPanelCommandBar", "HierarchyPanelMenuGroup", "CollapsibleGroupTitle", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
        "GroupTitle", "TopCommandBar", "SearchControl", "BottomCommandBar", "CreateButton", "FABCommandBar", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
        "CollapsibleGroupCollapseButton", "EditInCommandBar", "Last"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

    record Projections(Object model, Object layout, Object view)
    {
        boolean complete()
        {
            return model != null && layout != null && view != null;
        }
    }

    static NativeRenderMode renderMode(Object representation, boolean modern)
    {
        if (!modern)
            return NativeRenderModeProbe.getNativeRenderMode();
        try
        {
            Method method = representation.getClass().getMethod("isNativeWindow");
            method.setAccessible(true); // NOSONAR EDT internals
            return (boolean)method.invoke(representation) ? NativeRenderMode.ON : NativeRenderMode.OFF;
        }
        catch (Exception | LinkageError failure)
        {
            EditorScreenshotHelper.warnMissingRenderMember("isNativeWindow");
            return NativeRenderMode.UNKNOWN;
        }
    }

    static Projections projections(Object representation, boolean modern, NativeRenderMode mode) throws Exception
    {
        if (modern && mode != NativeRenderMode.OFF)
            return new Projections(null, null, null);
        Object owner = modern ? ReflectionUtils.getFieldValue(representation, "view") : representation;
        if (owner == null)
        {
            EditorScreenshotHelper.warnMissingRenderMember("view");
            return new Projections(null, null, null);
        }
        Projections result = new Projections(ReflectionUtils.getFieldValue(owner, MODEL_PROJECTION_FIELD),
            ReflectionUtils.getFieldValue(owner, LAYOUT_PROJECTION_FIELD),
            ReflectionUtils.getFieldValue(owner, VIEW_PROJECTION_FIELD));
        if (modern && !result.complete())
            EditorScreenshotHelper.warnMissingRenderMember("Java view projections");
        return result;
    }

    static String modernDiagnosis(NativeRenderMode mode)
    {
        if (mode == NativeRenderMode.UNKNOWN)
            return "EDT's effective native render mode could not be read. Check the form preview in EDT "
                + "or use get_metadata_details with the form FQN for the element tree.";
        return "EDT 2027.1 returns no per-element bounds in native render mode. Retrying or setting refresh "
            + "will not help. Disable native rendering in EDT form preferences or restart with "
            + "-DnativeFormLayoutRender=false if overridden. Use get_metadata_details with the form FQN for the tree.";
    }

    /** Refreshes the viewer and renders the form now; a form that could not be re-rendered gets a warning. */
    private static void refreshAndRender(Object wysiwygViewer, Object representation, List<String> warnings)
    {
        EditorScreenshotHelper.refreshViewer(wysiwygViewer);
        // The refresh above only schedules a rebuild; this one runs now, so the fields read
        // below are one whole layout produced during this call.
        if (!EditorScreenshotHelper.renderFormNow(representation))
        {
            warnings.add("The form could not be re-rendered during this call, so the layout below may " //$NON-NLS-1$
                + "predate it. Retry the call."); //$NON-NLS-1$
        }
    }

    /** Warns about the EDT members that could not be read, if any. */
    private void addReflectiveFailuresWarning(List<String> warnings)
    {
        if (!reflectiveFailures.isEmpty())
        {
            warnings.add("Some layout values are unknown because EDT members could not be read: "
                + String.join(", ", reflectiveFailures));
        }
    }

    /**
     * Takes the snapshot. With {@code showElement} it also confirms that element has calculated bounds
     * in the snapshot. No page is switched: the Java layout lays out every page of a Pages group, so a
     * non-default page is already in the snapshot.
     */
    public String captureLayoutSnapshot(String projectName, FormEditorAddress requested, boolean refresh, String mode,
        String showElement)
    {
        reflectiveFailures.clear();
        boolean showRequested = showElement != null && !showElement.isEmpty();
        List<String> warnings = new ArrayList<>();
        boolean fullMode = MODE_FULL.equals(mode);

        try
        {
            // Opens the requested form (or takes the active editor) and runs both identity guards: the
            // layout is produced from the representation's own form model.
            EditorScreenshotHelper.FormEditorTarget editor =
                EditorScreenshotHelper.resolveFormEditor(requested, PRODUCT);
            if (editor.getError() != null)
            {
                return refusal(editor.getError());
            }
            Object wysiwygViewer = editor.getViewer();
            Object representation = editor.getRepresentation();

            boolean modern = NativeRenderModeProbe.hasRenderingPreferences();
            // Before the refresh: an unknown name or a mode where the element can have no bounds fails fast.
            String showError = showRequested
                ? checkShowElement(representation, showElement, renderMode(representation, modern), modern) : null;
            if (showError != null)
            {
                return refusal(showError);
            }

            if (refresh)
            {
                refreshAndRender(wysiwygViewer, representation, warnings);
            }

            Object hippoLayForm = ReflectionUtils.getFieldValue(representation, HIPPO_LAY_FORM_FIELD);
            if (!(hippoLayForm instanceof EObject))
            {
                return refusal("WYSIWYG layout model is not available"); //$NON-NLS-1$
            }

            Object hippoSession = ReflectionUtils.getFieldValue(representation, HIPPO_SESSION_FIELD);
            NativeRenderMode modeNow = renderMode(representation, modern);
            Projections projections = projections(representation, modern, modeNow);

            if (modern && modeNow == NativeRenderMode.OFF && !projections.complete())
                return refusal("EDT Java layout projections are unavailable. Reopen the form and retry.");

            List<Map<String, Object>> elements = collectElements((EObject)hippoLayForm, hippoSession,
                projections, fullMode, warnings);

            Map<String, Object> shownElement = null;
            if (showRequested)
            {
                shownElement = findElementWithBounds(elements, showElement);
                if (shownElement == null)
                {
                    return refusal(shownElementDiagnosis(showElement, modern, modeNow));
                }
            }

            int elementCount = countElements(elements);
            int elementsWithBounds = countElementsWithBounds(elements);
            addNoBoundsWarning(warnings, elementsWithBounds, modern, modeNow);

            Map<String, Object> formSize = modern ? null : getFormSize(wysiwygViewer, representation, refresh);

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("success", true); //$NON-NLS-1$
            result.put("projectName", projectName); //$NON-NLS-1$
            result.put(McpKeys.FQN, editor.getFqn());
            result.put("mode", mode); //$NON-NLS-1$
            result.put("formSize", formSize); //$NON-NLS-1$
            result.put("elementCount", elementCount); //$NON-NLS-1$
            result.put("elementsWithBounds", elementsWithBounds); //$NON-NLS-1$
            result.put("boundsCoordinateSpace", "form WYSIWYG pixels"); //$NON-NLS-1$ //$NON-NLS-2$
            if (shownElement != null)
            {
                result.put("shownElement", shownElementEntry(shownElement)); //$NON-NLS-1$
            }
            addReflectiveFailuresWarning(warnings);
            result.put("warnings", warnings); //$NON-NLS-1$
            result.put("elements", elements); //$NON-NLS-1$
            return dumpYaml(result);
        }
        catch (Exception e)
        {
            Log.error("Failed to capture form layout snapshot", e); //$NON-NLS-1$
            return refusal("Failed to capture form layout snapshot: " + e.getMessage()); //$NON-NLS-1$
        }
    }

    /** Why the element to show has no bounds: the modern render diagnosis, or the classic no-bounds message. */
    private static String shownElementDiagnosis(String showElement, boolean modern, NativeRenderMode modeNow)
    {
        return modern && modeNow != NativeRenderMode.OFF
            ? modernDiagnosis(modeNow) : noBoundsForShownElement(showElement, modeNow);
    }

    /** Warns when no element of the snapshot has calculated bounds. */
    private static void addNoBoundsWarning(List<String> warnings, int elementsWithBounds, boolean modern,
        NativeRenderMode modeNow)
    {
        if (elementsWithBounds == 0)
        {
            warnings.add(modern && modeNow != NativeRenderMode.OFF
                ? modernDiagnosis(modeNow) : buildNoBoundsWarning(elementsWithBounds, modeNow));
        }
    }

    /**
     * Builds the no-bounds diagnosis without requiring a workbench or probing EDT internals.
     *
     * @param elementsWithBounds number of returned elements with calculated bounds
     * @param renderMode effective native render mode from {@link NativeRenderModeProbe}
     * @return the diagnosis, or {@code null} when calculated bounds were found
     */
    public static String buildNoBoundsWarning(int elementsWithBounds, NativeRenderMode renderMode)
    {
        if (elementsWithBounds != 0)
        {
            return null;
        }

        NativeRenderMode effectiveMode = renderMode == null ? NativeRenderMode.UNKNOWN : renderMode;
        switch (effectiveMode)
        {
        case ON:
            return "No calculated element bounds were found because EDT does not produce Java-side " //$NON-NLS-1$
                + "per-element bounds in native render mode. EDT computes the layout in its C++ visualizer " //$NON-NLS-1$
                + "and does not return per-element rectangles to Java. This is structural rather than transient, " //$NON-NLS-1$
                + "so retrying the call or setting refresh to true will not help. Per-element bounds require " //$NON-NLS-1$
                + "relaunching EDT with -DnativeFormLayoutRender=false, which is a trade-off: native render is " //$NON-NLS-1$
                + "the mode get_form_screenshot's image path uses. If you only need the element tree and its " //$NON-NLS-1$
                + "nesting, call get_metadata_details with the form FQN instead."; //$NON-NLS-1$
        case OFF:
            return "No calculated element bounds were found. Native render mode is off, so the form may not " //$NON-NLS-1$
                + "have finished rendering. Retry the call or ensure refresh is true."; //$NON-NLS-1$
        case UNKNOWN:
        default:
            return "No calculated element bounds were found, and EDT's effective native render mode could not be read. " //$NON-NLS-1$
                + "Two causes are possible: when native render mode is on, EDT does not produce Java-side " //$NON-NLS-1$
                + "per-element bounds; when native render mode is off, the form may not have finished rendering. " //$NON-NLS-1$
                + "Call get_metadata_details with the form FQN to inspect the element tree regardless of render mode. " //$NON-NLS-1$
                + "EDT uses native render by default when -DnativeFormLayoutRender is not set explicitly, so an " //$NON-NLS-1$
                + "installation with no such setting is most likely in the structural case."; //$NON-NLS-1$
        }
    }

    /**
     * Resolves {@code showElement} with the resolver {@code get_form_screenshot} uses, then refuses the
     * native render, where no element has calculated bounds on any page. Name first, so a typo gets
     * not-found in every render mode.
     *
     * @param representation the {@code FormWysiwygRepresentation} instance
     * @param showElement the element's programmatic name
     * @param renderMode effective native render mode from {@link NativeRenderModeProbe}
     * @return {@code null} when the snapshot may proceed, otherwise the error
     */
    public static String checkShowElement(Object representation, String showElement, NativeRenderMode renderMode)
    {
        return checkShowElement(representation, showElement, renderMode, false);
    }

    public static String checkShowElement(Object representation, String showElement, NativeRenderMode renderMode,
        boolean modern)
    {
        String error = EditorScreenshotHelper.resolveShowElement(representation, showElement).getError();
        if (error != null)
        {
            return error;
        }
        if (renderMode == NativeRenderMode.ON)
        {
            if (modern)
                return "showElement cannot change get_form_layout_snapshot. " + modernDiagnosis(renderMode);
            return "showElement cannot change get_form_layout_snapshot in native render mode: EDT returns no " //$NON-NLS-1$
                + "per-element bounds there, on any page. To see the page holding '" + showElement //$NON-NLS-1$
                + "', call get_form_screenshot with showElement; for its elements' bounds, relaunch EDT with " //$NON-NLS-1$
                + "-DnativeFormLayoutRender=false, where every page is laid out and in the snapshot."; //$NON-NLS-1$
        }
        return null;
    }

    /**
     * The {@code shownElement} entry: the element's name and a copy of its bounds (the same map twice in
     * the dump would come out as a YAML anchor and alias).
     *
     * @param element the element found by {@link #findElementWithBounds}
     * @return the entry
     */
    public static Map<String, Object> shownElementEntry(Map<String, Object> element)
    {
        Map<String, Object> shown = new LinkedHashMap<>();
        shown.put("name", element.get("name")); //$NON-NLS-1$ //$NON-NLS-2$
        shown.put(BOUNDS, new LinkedHashMap<>((Map<?, ?>)element.get(BOUNDS)));
        return shown;
    }

    /**
     * Finds the snapshot element named {@code name} (case-insensitive) that has positive bounds.
     *
     * @param elements the snapshot element tree
     * @param name the element's programmatic name
     * @return the element, or {@code null} when it is absent or has no positive bounds
     */
    public static Map<String, Object> findElementWithBounds(List<Map<String, Object>> elements, String name)
    {
        for (Map<String, Object> element : elements)
        {
            Object elementName = element.get("name"); //$NON-NLS-1$
            if (elementName instanceof String text && text.equalsIgnoreCase(name)
                && hasPositiveBoundsMap(element.get(BOUNDS)))
            {
                return element;
            }
            Object children = element.get(CHILDREN);
            if (children instanceof List<?>)
            {
                @SuppressWarnings("unchecked")
                Map<String, Object> found = findElementWithBounds((List<Map<String, Object>>)children, name);
                if (found != null)
                {
                    return found;
                }
            }
        }
        return null; // NOSONAR null = no such element with bounds, caller reports it
    }

    /**
     * The error when {@code showElement} exists in the form but has no calculated bounds in the snapshot.
     *
     * @param showElement the element's programmatic name
     * @param renderMode effective native render mode from {@link NativeRenderModeProbe}
     * @return the error message
     */
    public static String noBoundsForShownElement(String showElement, NativeRenderMode renderMode)
    {
        String prefix = "Element '" + showElement + "' exists in the form but has no calculated bounds in " //$NON-NLS-1$ //$NON-NLS-2$
            + "the snapshot"; //$NON-NLS-1$
        if (renderMode == NativeRenderMode.OFF)
        {
            return prefix + ": the form may not have finished rendering, or the element is not visible. " //$NON-NLS-1$
                + "Retry with refresh: true."; //$NON-NLS-1$
        }
        return prefix + ". EDT's render mode could not be read: in native render mode no element has bounds " //$NON-NLS-1$
            + "(relaunch EDT with -DnativeFormLayoutRender=false, or call get_form_screenshot with " //$NON-NLS-1$
            + "showElement to see the page); otherwise the form may not have finished rendering, so retry " //$NON-NLS-1$
            + "with refresh: true."; //$NON-NLS-1$
    }

    private static boolean hasPositiveBoundsMap(Object bounds)
    {
        if (!(bounds instanceof Map<?, ?> map))
        {
            return false;
        }
        return map.get(KEY_WIDTH) instanceof Number width && map.get(KEY_HEIGHT) instanceof Number height
            && width.intValue() > 0 && height.intValue() > 0;
    }

    public String normalizeMode(String mode)
    {
        if (mode == null || mode.isEmpty() || MODE_COMPACT.equalsIgnoreCase(mode))
        {
            return MODE_COMPACT;
        }
        if (MODE_FULL.equalsIgnoreCase(mode))
        {
            return MODE_FULL;
        }
        return null;
    }

    List<Map<String, Object>> collectElements(EObject hippoLayForm, Object hippoSession,
        Projections projections, boolean fullMode, List<String> warnings)
    {
        return collectElementTree(hippoLayForm, hippoSession, projections.model(), projections.layout(), projections.view(),
            fullMode, warnings);
    }

    private List<Map<String, Object>> collectElementTree(EObject element, Object hippoSession, Object modelProjection,
        Object layoutProjection, Object viewProjection, boolean fullMode, List<String> warnings)
    {
        List<Map<String, Object>> childItems = new ArrayList<>();
        for (EObject child : element.eContents())
        {
            childItems.addAll(collectElementTree(child, hippoSession, modelProjection, layoutProjection, viewProjection,
                fullMode, warnings));
        }

        Map<String, Object> item = createElementItem(element, hippoSession, modelProjection,
            layoutProjection, viewProjection, fullMode);
        if (item == null)
        {
            return childItems;
        }

        if (!childItems.isEmpty())
        {
            item.put(CHILDREN, childItems);
        }

        List<Map<String, Object>> result = new ArrayList<>();
        result.add(item);
        return result;
    }

    private Map<String, Object> createElementItem(EObject element, Object hippoSession, Object modelProjection,
        Object layoutProjection, Object viewProjection, boolean fullMode)
    {
        Object formEntity = getOriginalFormEntity(hippoSession, element);
        Object presentation = getProjectedModel(modelProjection, element);
        Map<String, Object> bounds = getBounds(presentation, layoutProjection, viewProjection);
        if (!fullMode && !hasPositiveBounds(bounds))
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("layoutType", getEType(element)); //$NON-NLS-1$
        putIfNotNull(item, "formEntityType", getEType(formEntity)); //$NON-NLS-1$
        putIfNotNull(item, "name", firstNonBlank(getName(formEntity), getName(element))); //$NON-NLS-1$
        putIfNotNull(item, "title", firstNonBlank(getStringValue(formEntity, "getTitle"), //$NON-NLS-1$ //$NON-NLS-2$
            getStringValue(element, "getTitle"))); //$NON-NLS-1$
        putIfNotNull(item, "formEntity", describeEObject(formEntity)); //$NON-NLS-1$
        item.put(BOUNDS, bounds);
        item.put("boundsSource", getBoundsSource(presentation, layoutProjection, viewProjection)); //$NON-NLS-1$
        Map<String, Object> properties = collectProperties(element, fullMode);
        if (!properties.isEmpty())
        {
            item.put("properties", properties); //$NON-NLS-1$
        }

        if (formEntity instanceof EObject)
        {
            Map<String, Object> entityProperties = collectProperties((EObject)formEntity, fullMode);
            if (!entityProperties.isEmpty())
            {
                item.put("formProperties", entityProperties); //$NON-NLS-1$
            }
        }

        return item;
    }

    private Object getOriginalFormEntity(Object hippoSession, EObject element)
    {
        // The containment walk also visits absence values and layout helpers. These have no form entity.
        if (hippoSession == null || element instanceof UndefinedValue || isLayoutHelper(element))
        {
            return null;
        }
        return invokeOneArg(hippoSession, "getOriginalFormEntity", element); //$NON-NLS-1$
    }

    /** A type of the layout model that is not one of its elements, such as a virtual grid cell. */
    private static boolean isLayoutHelper(EObject element)
    {
        EClass type = element.eClass();
        return type.getEPackage() != null
            && type.getEPackage().getEClassifier("HippoLayElementBase") instanceof EClass base //$NON-NLS-1$
            && !base.isSuperTypeOf(type);
    }

    private Object getProjectedModel(Object projection, Object domain)
    {
        if (projection == null || domain == null)
        {
            return null;
        }
        return invokeOneArg(projection, "getModel", domain); //$NON-NLS-1$
    }

    private Map<String, Object> getBounds(Object presentation, Object layoutProjection, Object viewProjection)
    {
        Object layout = getProjectedModel(layoutProjection, presentation);
        Map<String, Object> bounds = getLayoutBounds(layout);
        if (bounds != null)
        {
            return bounds;
        }

        Object view = getProjectedModel(viewProjection, presentation);
        Object controlBounds = invokeNoArg(view, "getBounds"); //$NON-NLS-1$
        if (controlBounds instanceof Rectangle)
        {
            Rectangle rectangle = (Rectangle)controlBounds;
            return boundsMap(rectangle.x, rectangle.y, rectangle.width, rectangle.height);
        }

        return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
    }

    private String getBoundsSource(Object presentation, Object layoutProjection, Object viewProjection)
    {
        Object layout = getProjectedModel(layoutProjection, presentation);
        if (getLayoutBounds(layout) != null)
        {
            return LAYOUT_PROJECTION_FIELD;
        }

        Object view = getProjectedModel(viewProjection, presentation);
        Object controlBounds = invokeNoArg(view, "getBounds"); //$NON-NLS-1$
        if (controlBounds instanceof Rectangle)
        {
            return VIEW_PROJECTION_FIELD;
        }

        return null;
    }

    private boolean hasPositiveBounds(Map<String, Object> bounds)
    {
        if (bounds == null)
        {
            return false;
        }
        Object width = bounds.get(KEY_WIDTH);
        Object height = bounds.get(KEY_HEIGHT);
        return width instanceof Number && height instanceof Number
            && ((Number)width).intValue() > 0 && ((Number)height).intValue() > 0;
    }

    private Map<String, Object> getLayoutBounds(Object layout)
    {
        if (layout == null)
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        Object left = invokeNoArg(layout, "getLeft"); //$NON-NLS-1$
        Object top = invokeNoArg(layout, "getTop"); //$NON-NLS-1$
        Object width = invokeNoArg(layout, "getWidth"); //$NON-NLS-1$
        Object height = invokeNoArg(layout, "getHeight"); //$NON-NLS-1$
        if (left instanceof Number && top instanceof Number && width instanceof Number && height instanceof Number)
        {
            return boundsMap(((Number)left).intValue(), ((Number)top).intValue(),
                ((Number)width).intValue(), ((Number)height).intValue());
        }

        return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
    }

    private Map<String, Object> boundsMap(int left, int top, int width, int height)
    {
        Map<String, Object> bounds = new LinkedHashMap<>();
        bounds.put("left", left); //$NON-NLS-1$
        bounds.put("top", top); //$NON-NLS-1$
        bounds.put(KEY_WIDTH, width);
        bounds.put(KEY_HEIGHT, height);
        bounds.put("right", left + width); //$NON-NLS-1$
        bounds.put("bottom", top + height); //$NON-NLS-1$
        return bounds;
    }

    private Map<String, Object> collectProperties(EObject object, boolean fullMode)
    {
        Map<String, Object> properties = new LinkedHashMap<>();
        for (EStructuralFeature feature : object.eClass().getEAllStructuralFeatures()) // NOSONAR intentional multiple loop exits; restructuring with flags would reduce readability
        {
            if ("categoriesHolder".equals(feature.getName())) //$NON-NLS-1$
            {
                collectCategoriesHolder(properties, object, feature, fullMode);
                continue;
            }
            if (!fullMode && !DISPLAY_PROPERTY_NAMES.contains(feature.getName()))
            {
                continue;
            }
            if (feature.isMany() && !object.eIsSet(feature))
            {
                continue;
            }
            if (feature instanceof EReference && ((EReference)feature).isContainment())
            {
                continue;
            }

            collectConvertedFeature(properties, object, feature);
        }
        return properties;
    }

    /**
     * Handles the {@code categoriesHolder} feature: in full mode, converts it and adds a
     * {@code categories} entry to {@code properties} when the conversion is non-null. No-op otherwise.
     * Mirrors the original inline branch (the enclosing {@code continue} stays in the caller).
     */
    private void collectCategoriesHolder(Map<String, Object> properties, EObject object,
        EStructuralFeature feature, boolean fullMode)
    {
        if (fullMode)
        {
            Object categories = convertCategoriesHolder(object.eGet(feature, false));
            if (categories != null)
            {
                properties.put("categories", categories); //$NON-NLS-1$
            }
        }
    }

    /**
     * Reads, converts and (when the result is non-null) stores a single feature value into
     * {@code properties}. Uses the border-specific converter for the {@code border} feature.
     */
    private void collectConvertedFeature(Map<String, Object> properties, EObject object, EStructuralFeature feature)
    {
        Object value = object.eGet(feature, false);
        Object converted = "border".equals(feature.getName()) //$NON-NLS-1$
            ? convertBorderValue(value) : convertFeatureValue(value);
        if (converted != null)
        {
            properties.put(feature.getName(), converted);
        }
    }

    private String dumpYaml(Map<String, Object> result)
    {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        options.setWidth(120);
        return new Yaml(options).dump(result);
    }

    /**
     * A refusal as a tool error: the dispatcher sets {@code isError} for it, so a client sees the call failed.
     *
     * @param message what went wrong and what to do
     * @return the error payload
     */
    public String refusal(String message)
    {
        return ToolResult.error(message).toJson();
    }

    private Object convertFeatureValue(Object value)
    {
        if (value == null)
        {
            return null;
        }
        if (value instanceof Enum<?>)
        {
            return String.valueOf(value);
        }
        if (value instanceof String)
        {
            Object decoded = decodeObjectHashString((String)value);
            return decoded != null ? decoded : value;
        }
        if (value instanceof Number || value instanceof Boolean)
        {
            return value;
        }
        if (value instanceof EObject)
        {
            return describeEObject(value);
        }
        if (value instanceof Collection<?>)
        {
            return convertCollectionValue((Collection<?>)value);
        }

        Map<String, Object> inspected = describeInspectableValue(value);
        if (!inspected.isEmpty())
        {
            return inspected;
        }

        return String.valueOf(value);
    }

    /**
     * Converts a collection feature value element-by-element, capping the result
     * at 50 entries with a trailing {@code "..."} marker. Behaviour is identical
     * to the inline Collection branch it was extracted from: same element order,
     * same null-skipping, same cap, same empty-to-{@code null} mapping.
     */
    private Object convertCollectionValue(Collection<?> collection)
    {
        List<Object> values = new ArrayList<>();
        for (Object item : collection)
        {
            Object converted = convertFeatureValue(item);
            if (converted != null)
            {
                values.add(converted);
            }
            if (values.size() >= 50)
            {
                values.add("..."); //$NON-NLS-1$
                break;
            }
        }
        return values.isEmpty() ? null : values;
    }

    private Object convertCategoriesHolder(Object value)
    {
        if (!(value instanceof BitSet))
        {
            return null;
        }
        BitSet categoriesHolder = (BitSet)value;
        if (categoriesHolder.isEmpty())
        {
            return null;
        }

        List<String> categories = new ArrayList<>();
        for (int categoryIndex = categoriesHolder.nextSetBit(0); categoryIndex >= 0;
            categoryIndex = categoriesHolder.nextSetBit(categoryIndex + 1))
        {
            categories.add(categoryIndex < HIPPO_LAYOUTER_CATEGORY_NAMES.size()
                ? HIPPO_LAYOUTER_CATEGORY_NAMES.get(categoryIndex) : "#" + categoryIndex); //$NON-NLS-1$
        }
        return categories;
    }

    private Object convertBorderValue(Object value)
    {
        if (value == null)
        {
            return "Auto"; //$NON-NLS-1$
        }
        if (value instanceof String && decodeObjectHashString((String)value) != null)
        {
            return "Auto"; //$NON-NLS-1$
        }
        // A V8Border with an unset mCoreBorder renders as the "Auto" sentinel. Detect it by the
        // PRESENCE of the public mCoreBorder field, not the class name: V8Border is a platform-internal
        // type not on our classpath (instanceof impossible), and a name match is fragile. Any value
        // without that field simply falls through to the generic conversion.
        try
        {
            if (value.getClass().getField("mCoreBorder").get(value) == null) //$NON-NLS-1$
            {
                return "Auto"; //$NON-NLS-1$
            }
        }
        catch (ReflectiveOperationException e)
        {
            // No public mCoreBorder field on this value — not a border sentinel; fall through.
        }
        return convertFeatureValue(value);
    }

    private Map<String, Object> describeInspectableValue(Object value)
    {
        Map<String, Object> description = new LinkedHashMap<>();
        description.put("type", value.getClass().getSimpleName()); //$NON-NLS-1$

        for (String getterName : INSPECTABLE_VALUE_GETTERS)
        {
            Object getterValue = invokeNoArg(value, getterName, true);
            Object converted = convertInspectableNestedValue(getterValue, 0);
            if (converted != null)
            {
                description.put(propertyNameFromGetter(getterName), converted);
            }
        }

        for (Field field : value.getClass().getFields())
        {
            if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic())
            {
                continue;
            }
            try
            {
                Object fieldValue = field.get(value);
                Object converted = convertInspectableNestedValue(fieldValue, 0);
                if (converted != null)
                {
                    description.put(field.getName(), converted);
                }
            }
            catch (IllegalAccessException e)
            {
                // Ignore inaccessible diagnostic fields.
            }
        }

        return description;
    }

    private Object convertInspectableNestedValue(Object value, int depth)
    {
        Object simpleValue = convertSimpleValue(value);
        if (simpleValue != null)
        {
            return simpleValue;
        }
        if (value instanceof EObject)
        {
            return describeEObject(value);
        }
        if (value == null)
        {
            return null;
        }
        if (depth > 0)
        {
            return String.valueOf(value);
        }

        Map<String, Object> description = new LinkedHashMap<>();
        description.put("type", value.getClass().getSimpleName()); //$NON-NLS-1$
        for (Field field : value.getClass().getFields())
        {
            if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic())
            {
                continue;
            }
            try
            {
                Object converted = convertInspectableNestedValue(field.get(value), depth + 1);
                if (converted != null)
                {
                    description.put(field.getName(), converted);
                }
            }
            catch (IllegalAccessException e)
            {
                // Ignore inaccessible diagnostic fields.
            }
        }
        return description;
    }

    private Object convertSimpleValue(Object value)
    {
        if (value == null)
        {
            return null;
        }
        if (value instanceof Enum<?>)
        {
            return String.valueOf(value);
        }
        if (value instanceof String || value instanceof Number || value instanceof Boolean)
        {
            if (value instanceof String)
            {
                Object decoded = decodeObjectHashString((String)value);
                return decoded != null ? decoded : value;
            }
            return value;
        }
        return null;
    }

    private Object decodeObjectHashString(String value)
    {
        int atIndex = value.lastIndexOf('@');
        if (atIndex <= 0 || atIndex == value.length() - 1)
        {
            return null;
        }
        String hash = value.substring(atIndex + 1);
        if (!hash.matches("[0-9a-fA-F]+")) //$NON-NLS-1$
        {
            return null;
        }

        String className = value.substring(0, atIndex);
        int dotIndex = className.lastIndexOf('.');
        Map<String, Object> description = new LinkedHashMap<>();
        description.put("type", dotIndex >= 0 ? className.substring(dotIndex + 1) : className); //$NON-NLS-1$
        return description;
    }

    private String propertyNameFromGetter(String getterName)
    {
        String name = getterName;
        if (name.startsWith("get")) //$NON-NLS-1$
        {
            name = name.substring(3);
        }
        else if (name.startsWith("is")) //$NON-NLS-1$
        {
            name = name.substring(2);
        }

        if (name.isEmpty())
        {
            return getterName;
        }
        return Character.toLowerCase(name.charAt(0)) + name.substring(1);
    }

    private void putIfNotNull(Map<String, Object> map, String key, Object value)
    {
        if (value != null)
        {
            map.put(key, value);
        }
    }

    private Map<String, Object> describeEObject(Object value)
    {
        if (!(value instanceof EObject))
        {
            return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
        }

        EObject object = (EObject)value;
        Map<String, Object> description = new LinkedHashMap<>();
        description.put("type", getEType(object)); //$NON-NLS-1$
        String name = getName(object);
        if (name != null && !name.isBlank())
        {
            description.put("name", name); //$NON-NLS-1$
        }
        Object fqn = EditorScreenshotHelper.bmGetFqn(object); //$NON-NLS-1$
        if (fqn != null)
        {
            description.put("fqn", String.valueOf(fqn)); //$NON-NLS-1$
        }
        return description;
    }

    private String getEType(Object value)
    {
        if (value instanceof EObject)
        {
            EObject object = (EObject)value;
            String packageName = object.eClass().getEPackage() != null
                ? object.eClass().getEPackage().getName() : null;
            if (packageName != null && !packageName.isBlank())
            {
                return packageName + ":" + object.eClass().getName(); //$NON-NLS-1$
            }
            return object.eClass().getName();
        }
        return value != null ? value.getClass().getName() : null;
    }

    private String getName(Object value)
    {
        return firstNonBlank(getStringValue(value, "getName"), getStringValue(value, "getId")); //$NON-NLS-1$ //$NON-NLS-2$
    }

    private String getStringValue(Object value, String methodName)
    {
        Object result = invokeNoArg(value, methodName, true);
        return result != null ? String.valueOf(result) : null;
    }

    private String firstNonBlank(String... values)
    {
        for (String value : values)
        {
            if (value != null && !value.isBlank())
            {
                return value;
            }
        }
        return null;
    }

    private Object invokeNoArg(Object target, String methodName)
    {
        return invokeNoArg(target, methodName, false);
    }

    private Object invokeNoArg(Object target, String methodName, boolean optional)
    {
        if (target == null)
        {
            return null;
        }
        try
        {
            Method method = target.getClass().getMethod(methodName);
            return method.invoke(target);
        }
        catch (Exception e)
        {
            if ((optional && e instanceof NoSuchMethodException) || PlatformFailures.isRolledBackObjectAccess(e))
            {
                return null;
            }
            String memberName = target.getClass().getName() + "." + methodName;
            if (reflectiveFailures.add(memberName))
            {
                Log.warning("Cannot read form layout member " + memberName + "; value is unknown: " + e);
            }
            return null;
        }
    }

    private Object invokeOneArg(Object target, String methodName, Object argument)
    {
        if (target == null || argument == null)
        {
            return null;
        }
        try
        {
            Method method = ReflectionUtils.findMethod(target.getClass(), methodName, Object.class);
            if (method == null)
            {
                method = ReflectionUtils.publicMethodOrNull(target.getClass(), methodName, Object.class);
            }
            if (method == null)
            {
                method = findOneArgMethod(target.getClass(), methodName, argument);
            }
            if (method == null)
            {
                throw new NoSuchMethodException(target.getClass().getName() + "." + methodName
                    + "(<one argument accepting " + argument.getClass().getName() + ">)");
            }
            method.setAccessible(true); // NOSONAR reflective access is required (EDT internals, no Require-Bundle)
            return method.invoke(target, argument);
        }
        catch (Exception e)
        {
            if (PlatformFailures.isRolledBackObjectAccess(e))
            {
                return null;
            }
            String memberName = target.getClass().getName() + "." + methodName;
            if (reflectiveFailures.add(memberName))
            {
                Log.warning("Cannot read form layout member " + memberName + "; value is unknown: " + e);
            }
            return null;
        }
    }

    /**
     * The most specific one-parameter method accepting {@code argument}, for EDT members declared with a narrower
     * type than Object; {@code null} when none applies or two applicable overloads are unrelated.
     */
    private static Method findOneArgMethod(Class<?> type, String methodName, Object argument)
    {
        Map<Class<?>, Method> byParameter = new LinkedHashMap<>();
        for (Class<?> c = type; c != null; c = c.getSuperclass())
        {
            for (Method method : c.getDeclaredMethods())
            {
                if (method.getName().equals(methodName) && method.getParameterCount() == 1 && !method.isSynthetic()
                    && method.getParameterTypes()[0].isInstance(argument))
                {
                    byParameter.putIfAbsent(method.getParameterTypes()[0], method); // an override: the subclass's
                }
            }
        }
        for (Map.Entry<Class<?>, Method> candidate : byParameter.entrySet())
        {
            if (byParameter.keySet().stream().allMatch(other -> other.isAssignableFrom(candidate.getKey())))
            {
                return candidate.getValue();
            }
        }
        return null;
    }

    /** The rendered size; read without a new render, so it matches the layout the elements came from. */
    private Map<String, Object> getFormSize(Object wysiwygViewer, Object representation, boolean refresh)
        throws Exception
    {
        if (refresh)
        {
            ImageData imageData = EditorScreenshotHelper.readFormImageData(representation);
            if (imageData != null)
            {
                return boundsMap(0, 0, imageData.width, imageData.height);
            }
        }

        ImageData controlImageData = EditorScreenshotHelper.captureControlImageData(wysiwygViewer);
        if (controlImageData != null)
        {
            return boundsMap(0, 0, controlImageData.width, controlImageData.height);
        }

        return null; // NOSONAR null is a deliberate signal (omit/sentinel), not an empty collection
    }

    private int countElementsWithBounds(List<Map<String, Object>> elements)
    {
        int count = 0;
        for (Map<String, Object> element : elements)
        {
            if (element.get(BOUNDS) != null)
            {
                count++;
            }
            count += countElementsWithBounds(getChildren(element));
        }
        return count;
    }

    private int countElements(List<Map<String, Object>> elements)
    {
        int count = 0;
        for (Map<String, Object> element : elements)
        {
            count++;
            count += countElements(getChildren(element));
        }
        return count;
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> getChildren(Map<String, Object> element)
    {
        Object children = element.get(CHILDREN);
        if (children instanceof List<?>)
        {
            return (List<Map<String, Object>>)children;
        }
        return List.of();
    }
}
