/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.runtime.jobs.Job;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.viewers.CheckStateChangedEvent;
import org.eclipse.jface.viewers.CheckboxTreeViewer;
import org.eclipse.jface.viewers.ICheckStateListener;
import org.eclipse.jface.viewers.ISelectionChangedListener;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.jface.viewers.ITreeContentProvider;
import org.eclipse.jface.viewers.ITreeViewerListener;
import org.eclipse.jface.viewers.LabelProvider;
import org.eclipse.jface.viewers.SelectionChangedEvent;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.jface.viewers.TreeExpansionEvent;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.plugin.AbstractUIPlugin;

import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.settings.EnvSwitch;
import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.ditrix.edt.mcp.server.settings.WholeModuleOverwrite;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.McpToolRegistry;
import com.ditrix.edt.mcp.server.tools.Toolsets;
import com.ditrix.edt.mcp.server.tools.WorkmateTools;
import com.ditrix.edt.mcp.server.utils.ConsentSettingsService;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings.ParameterDef;
import com.ditrix.edt.mcp.server.utils.ToolParameterSettings;

/**
 * Tools management tab for MCP Server preferences.
 * Left side: tree of tool groups with checkboxes to enable/disable tools and groups.
 * Right side: description and configurable parameter settings for the selected item.
 */
public class ToolsTab
{
    private static final String WORKMATE_COMPARISON_URL =
        "https://github.com/DitriXNew/EDT-MCP/blob/master/docs/workmate-tools.md";

    private Composite composite;
    private CheckboxTreeViewer treeViewer;
    private final ToolsTabModel toolList = new ToolsTabModel(this::namesOf);
    /** The groups that were expanded when the search removed the grouping. */
    private Object[] expandedGroups = {};
    /** The element selected last, before or during the search; selected again when the groups are back. */
    private Object lastSelected;
    private Combo presetCombo;
    private Label countLabel;
    private Composite detailPanel;

    /** Local copy of disabled tools for editing (committed on performOk) */
    private final Set<String> disabledTools;

    /** Pending choice, retained through checkbox edits and committed only on performOk. */
    private ToolPreset selectedPreset;

    /** Local copy of destructive-allowed tools for editing (committed on performOk) */
    private final Set<String> destructiveAllowedTools;

    /** Pending progressive-disclosure choice (committed on performOk) */
    private boolean progressiveDisclosure;
    private WorkmateTools snapshot = WorkmateTools.empty("Checking Workmate availability...");
    private WorkmateSelection workmate;
    private Button useWorkmate;
    private Button unavailableGroup;

    private Button progressiveDisclosureCheck;

    /** Pending choice to share this server's tools with Workmate (committed on performOk) */
    private boolean workmateSharesTools;
    private Button workmateSharesToolsCheck;

    /** Flag to avoid recursion when updating check states (SWT is single-threaded) */
    private boolean updatingChecks = false;

    /** Track created images for disposal */
    private final List<Image> managedImages = new ArrayList<>();

    // Parameter management (merged from ToolSettingsTab)
    private final ToolParameterSettings paramSettings = ToolParameterSettings.getInstance();
    /** Pending values: tool.param -> value */
    private final Map<String, Integer> pendingValues = new LinkedHashMap<>();
    /** Currently displayed parameter controls (a Spinner, or a Combo for a choice) for the selected tool */
    private final List<Control> currentSpinners = new ArrayList<>();
    private String selectedTool;

    /**
     * Sibling General tab, used to read the PENDING (not-yet-committed) consent level so the
     * per-tool allow checkbox reflects the user's current combo choice, not the persisted store.
     * May be {@code null} (then the persisted level is used).
     */
    private GeneralTab generalTab;

    /** Loads the editable stored model independently of SWT control creation. */
    ToolsTab()
    {
        disabledTools = new HashSet<>(ToolSettingsService.getInstance().getStoredDisabledTools());
        workmate = new WorkmateSelection(snapshot, disabledTools, ToolSettingsService.getInstance().storedWorkmateEnabled());
        selectedPreset = ToolPreset.fromId(ToolSettingsService.getInstance().getStoredPresetId());
        destructiveAllowedTools = new HashSet<>(ConsentSettingsService.getInstance().getAllowedTools());
        progressiveDisclosure = ToolSettingsService.getInstance().getStoredProgressiveDisclosure();
        workmateSharesTools = ToolSettingsService.getInstance().workmateSharesTools();
        loadAllValues();
    }

    public ToolsTab(Composite parent)
    {
        this();
        composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 0;
        layout.marginHeight = 0;
        composite.setLayout(layout);
        createSessionPresetNote();
        createWorkmateControls();

        SashForm sash = new SashForm(composite, SWT.HORIZONTAL);
        GridData sashGd = new GridData(SWT.FILL, SWT.FILL, true, true);
        sashGd.widthHint = 550;
        sashGd.heightHint = 350;
        sash.setLayoutData(sashGd);

        // Left side: preset bar + search + checkbox tree + count label
        Composite left = new Composite(sash, SWT.NONE);
        GridLayout leftLayout = new GridLayout(1, false);
        leftLayout.marginWidth = 5;
        leftLayout.marginHeight = 5;
        left.setLayout(leftLayout);
        createPresetBar(left);
        createSearchField(left);
        createToolTree(left);
        createCountLabel(left);
        createProgressiveDisclosureControl(left);

        // Right side: detail panel (description + settings)
        createDetailPanel(sash);

        sash.setWeights(new int[]{40, 60});
    }

    public Composite getControl()
    {
        return composite;
    }

    /**
     * Links the sibling General tab so the per-tool destructive-consent checkbox can reflect the
     * PENDING consent level selected on that tab (before it is committed on {@code performOk}),
     * instead of the persisted store value.
     *
     * @param generalTab the sibling General tab, or {@code null} to fall back to the persisted level
     */
    public void setGeneralTab(GeneralTab generalTab)
    {
        this.generalTab = generalTab;
    }

    String getSessionPresetNote()
    {
        ToolPreset preset = ToolSettingsService.getInstance().getSessionPreset();
        return preset == null ? null
            : NLS.bind("Launch preset {0} is active via EDT_MCP_TOOL_PRESET; " //$NON-NLS-1$
                + "saved changes apply when it is unset, blank or custom.", preset.getDisplayName()); //$NON-NLS-1$
    }

    private void createSessionPresetNote()
    {
        String text = getSessionPresetNote();
        String override = System.getenv("EDT_MCP_WORKMATE_TOOLS");
        if (EnvSwitch.forcesOn(override) || EnvSwitch.forcesOff(override))
        {
            text = (text == null ? "" : text + " ")
                + "EDT_MCP_WORKMATE_TOOLS overrides the saved Workmate group switch.";
        }
        if (text != null)
        {
            Label note = new Label(composite, SWT.WRAP);
            note.setText(text);
            note.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        }
    }

    private void createWorkmateControls()
    {
        useWorkmate = new Button(composite, SWT.CHECK);
        useWorkmate.setText("Use Workmate tools instead of this server's duplicates");
        useWorkmate.setToolTipText("Checked: every Workmate tool on, these built-in tools off. Unchecked: the reverse.\n"
            + String.join("\n", WorkmateSelection.DUPLICATES.stream().sorted().toList()));
        useWorkmate.addListener(SWT.Selection, event -> {
            workmate.useWorkmate(workmate.position() != WorkmateSelection.Position.ON);
            selectedPreset = ToolPreset.CUSTOM;
            refreshCheckStates();
            selectSelectedPreset();
            updateCountLabel();
        });

        Link comparison = new Link(composite, SWT.WRAP);
        comparison.setText("Forwarded tools run as Workmate defines them, outside this server's guarantees. "
            + "<a>What differs</a>");
        comparison.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        comparison.addListener(SWT.Selection, event -> {
            if (!Program.launch(WORKMATE_COMPARISON_URL))
            {
                MessageDialog.openError(composite.getShell(), "Workmate tools",
                    "Could not open the system browser. Open " + WORKMATE_COMPARISON_URL);
            }
        });

        // SWT tree items cannot be disabled individually. Show a disabled group in place
        // of the tree entry until the registry supplies at least one selectable function.
        unavailableGroup = new Button(composite, SWT.CHECK);
        unavailableGroup.setEnabled(false);
        unavailableGroup.setText(ToolGroup.WORKMATE.getDisplayName() + " — " + snapshot.status());
        unavailableGroup.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        workmateSharesToolsCheck = new Button(composite, SWT.CHECK);
        workmateSharesToolsCheck.setText(Messages.ToolsTab_WorkmateSharesTools);
        workmateSharesToolsCheck.setToolTipText(Messages.ToolsTab_WorkmateSharesTools_Tooltip);
        workmateSharesToolsCheck.setSelection(workmateSharesTools);
        workmateSharesToolsCheck.addListener(SWT.Selection,
            event -> workmateSharesTools = workmateSharesToolsCheck.getSelection());

        var display = composite.getDisplay();
        Job.create("Check Workmate tools", monitor -> {
            WorkmateTools result = McpToolRegistry.getInstance().workmateForPreferences();
            if (display.isDisposed()) { return; }
            display.asyncExec(() -> showWorkmateTools(result));
        }).schedule();
    }

    void showWorkmateTools(WorkmateTools result)
    {
        if (composite.isDisposed()) { return; }
        snapshot = result;
        workmate = new WorkmateSelection(result, disabledTools, workmate.enabled());
        GridData layout = (GridData) unavailableGroup.getLayoutData();
        layout.exclude = !workmate.names().isEmpty();
        unavailableGroup.setVisible(!layout.exclude);
        unavailableGroup.setText(ToolGroup.WORKMATE.getDisplayName() + " — " + result.status());
        treeViewer.refresh();
        refreshCheckStates();
        updateCountLabel();
        composite.layout(true, true);
    }

    private List<String> namesOf(ToolGroup group)
    {
        return group == ToolGroup.WORKMATE ? workmate.names() : group.getToolNames();
    }

    private boolean checked(ToolGroup group, String name)
    {
        return group == ToolGroup.WORKMATE ? workmate.checked(name) : !disabledTools.contains(name);
    }

    private void createPresetBar(Composite parent)
    {
        Composite bar = new Composite(parent, SWT.NONE);
        // Layout: [✓] [✗] [Preset: label] [Preset combo]
        GridLayout barLayout = new GridLayout(4, false);
        barLayout.marginWidth = 0;
        barLayout.marginHeight = 0;
        bar.setLayout(barLayout);
        bar.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        // Check All button (leftmost)
        Button checkAllButton = new Button(bar, SWT.PUSH);
        checkAllButton.setToolTipText(Messages.ToolsTab_EnableAllTools);
        ImageDescriptor checkAllIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/check_all.png"); //$NON-NLS-1$
        if (checkAllIcon != null)
        {
            Image img = checkAllIcon.createImage();
            checkAllButton.setImage(img);
            managedImages.add(img);
        }
        else
        {
            checkAllButton.setText(Messages.ToolsTab_AllFallback);
        }
        checkAllButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                enableAllTools();
            }
        });

        // Uncheck All button
        Button uncheckAllButton = new Button(bar, SWT.PUSH);
        uncheckAllButton.setToolTipText(Messages.ToolsTab_DisableAllTools);
        ImageDescriptor uncheckAllIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/uncheck_all.png"); //$NON-NLS-1$
        if (uncheckAllIcon != null)
        {
            Image img = uncheckAllIcon.createImage();
            uncheckAllButton.setImage(img);
            managedImages.add(img);
        }
        else
        {
            uncheckAllButton.setText(Messages.ToolsTab_NoneFallback);
        }
        uncheckAllButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                disableAllTools();
            }
        });

        // Preset label + combo (after buttons)
        Label presetLabel = new Label(bar, SWT.NONE);
        presetLabel.setText(Messages.ToolsTab_Preset);

        presetCombo = new Combo(bar, SWT.DROP_DOWN | SWT.READ_ONLY);
        for (ToolPreset preset : ToolPreset.values())
        {
            presetCombo.add(preset.getDisplayName());
        }
        presetCombo.setToolTipText(Messages.ToolsTab_PresetTooltip);
        GridData comboGd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        presetCombo.setLayoutData(comboGd);
        selectSelectedPreset();

        presetCombo.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                int idx = presetCombo.getSelectionIndex();
                if (idx >= 0)
                {
                    selectPreset(ToolPreset.values()[idx]);
                }
            }
        });
    }

    /** Enable all is an explicit All Tools choice, pending until the page is saved. */
    void enableAllTools()
    {
        workmate.optOut();
        selectedPreset = ToolPreset.ALL_TOOLS;
        disabledTools.clear();
        refreshCheckStates();
        selectSelectedPreset();
        updateCountLabel();
    }

    /** Disable all opts out of preset-owed additions. */
    void disableAllTools()
    {
        workmate.optOut();
        selectedPreset = ToolPreset.CUSTOM;
        disabledTools.clear();
        for (ToolGroup group : ToolGroup.values())
        {
            disabledTools.addAll(namesOf(group));
        }
        refreshCheckStates();
        selectSelectedPreset();
        updateCountLabel();
    }

    /** Record every explicit choice; Custom keeps the current checkboxes. */
    void selectPreset(ToolPreset preset)
    {
        selectedPreset = preset;
        if (preset != ToolPreset.CUSTOM && preset.getDisabledTools() != null)
        {
            workmate.optOut();
            disabledTools.clear();
            disabledTools.addAll(preset.getDisabledTools());
            refreshCheckStates();
            updateCountLabel();
        }
    }

    private void createSearchField(Composite parent)
    {
        Text search = new Text(parent, SWT.BORDER | SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        search.setMessage(Messages.ToolsTab_SearchHint);
        search.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        search.addModifyListener(event -> applySearch(search.getText()));
        // Enter must not press the dialog's default button and close the page.
        search.addTraverseListener(event -> {
            if (event.detail == SWT.TRAVERSE_RETURN) { event.doit = false; }
        });
    }

    private void applySearch(String text)
    {
        boolean wasFlat = toolList.flat();
        Object selected = treeViewer.getStructuredSelection().getFirstElement();
        if (!wasFlat) { expandedGroups = treeViewer.getExpandedElements(); }
        if (!wasFlat || selected != null) { lastSelected = selected; }
        if (!toolList.search(text)) { return; }
        treeViewer.getTree().setRedraw(false);
        try
        {
            treeViewer.refresh();
            if (!toolList.flat()) { restoreGroups(); }
            refreshCheckStates();
        }
        finally
        {
            treeViewer.getTree().setRedraw(true);
        }
    }

    private void restoreGroups()
    {
        treeViewer.setExpandedElements(expandedGroups);
        // Selecting a tool of a collapsed group would expand the group.
        boolean hidden = lastSelected instanceof String toolName
            && !Arrays.asList(expandedGroups).contains(toolList.parentOf(toolName));
        treeViewer.setSelection(lastSelected == null || hidden
            ? StructuredSelection.EMPTY : new StructuredSelection(lastSelected));
    }

    private void createToolTree(Composite parent)
    {
        treeViewer = new CheckboxTreeViewer(parent, SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        treeViewer.getTree().setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        treeViewer.setContentProvider(new ToolTreeContentProvider());
        treeViewer.setLabelProvider(new ToolTreeLabelProvider());
        treeViewer.setInput(ToolGroup.values());

        refreshCheckStates();

        treeViewer.addCheckStateListener(new ICheckStateListener()
        {
            @Override
            public void checkStateChanged(CheckStateChangedEvent event)
            {
                if (updatingChecks)
                {
                    return;
                }
                applyCheckChange(event.getElement(), event.getChecked());

                refreshCheckStates();
                selectSelectedPreset();
                updateCountLabel();
            }
        });

        // Set tool check states lazily when a group is expanded (avoids forcing expansion at startup)
        treeViewer.addTreeListener(new ITreeViewerListener()
        {
            @Override
            public void treeCollapsed(TreeExpansionEvent event)
            {
                // No action needed on collapse; check states are only set lazily on expand.
            }

            @Override
            public void treeExpanded(TreeExpansionEvent event)
            {
                if (event.getElement() instanceof ToolGroup group)
                {
                    updatingChecks = true;
                    try
                    {
                        for (String toolName : namesOf(group))
                        {
                            treeViewer.setChecked(toolName, checked(group, toolName));
                        }
                    }
                    finally
                    {
                        updatingChecks = false;
                    }
                }
            }
        });

        treeViewer.addSelectionChangedListener(new ISelectionChangedListener()
        {
            @Override
            public void selectionChanged(SelectionChangedEvent event)
            {
                IStructuredSelection selection = (IStructuredSelection) event.getSelection();
                showDetailsForElement(selection.getFirstElement());
            }
        });
    }

    /**
     * Applies a single checkbox change to {@link #disabledTools}: a checked element
     * enables (removes from disabled) and an unchecked element disables (adds to
     * disabled). A {@link ToolGroup} element fans the change out to all its tools;
     * a {@link String} element is a single tool. Any other element type is ignored.
     *
     * @param element the changed tree element (a {@link ToolGroup} or tool-name {@link String})
     * @param checked {@code true} when the element was checked (enabled)
     */
    private void applyCheckChange(Object element, boolean checked)
    {
        if (element == ToolGroup.WORKMATE)
        {
            workmate.selectGroup(checked);
            selectedPreset = ToolPreset.CUSTOM;
        }
        else if (element instanceof ToolGroup group)
        {
            for (String toolName : namesOf(group))
            {
                if (checked)
                {
                    disabledTools.remove(toolName);
                }
                else
                {
                    disabledTools.add(toolName);
                }
            }
        }
        else if (element instanceof String toolName)
        {
            if (workmate.names().contains(toolName))
            {
                workmate.select(toolName, checked);
                selectedPreset = ToolPreset.CUSTOM;
            }
            else if (checked)
            {
                disabledTools.remove(toolName);
            }
            else
            {
                disabledTools.add(toolName);
            }
        }
    }

    private void createCountLabel(Composite parent)
    {
        countLabel = new Label(parent, SWT.NONE);
        countLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        updateCountLabel();
    }

    private void createProgressiveDisclosureControl(Composite parent)
    {
        progressiveDisclosureCheck = new Button(parent, SWT.CHECK);
        progressiveDisclosureCheck.setText(Messages.ToolsTab_ProgressiveDisclosure);
        progressiveDisclosureCheck.setToolTipText(Messages.ToolsTab_ProgressiveDisclosure_Tooltip);
        progressiveDisclosureCheck.setSelection(progressiveDisclosure);
        progressiveDisclosureCheck.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        progressiveDisclosureCheck.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                progressiveDisclosure = progressiveDisclosureCheck.getSelection();
            }
        });
        if (Toolsets.hasProgressiveDisclosureOverride())
        {
            Label note = new Label(parent, SWT.WRAP);
            note.setText(Messages.ToolsTab_ProgressiveDisclosure_EnvOverride);
            note.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        }
    }

    private void createDetailPanel(Composite parent)
    {
        detailPanel = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 5;
        layout.marginHeight = 5;
        detailPanel.setLayout(layout);

        Label hint = new Label(detailPanel, SWT.WRAP);
        hint.setText(Messages.ToolsTab_SelectHint);
        hint.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
    }

    private void showDetailsForElement(Object element)
    {
        savePendingSpinnerValues();
        currentSpinners.clear();
        selectedTool = (element instanceof String s) ? s : null;

        for (Control child : detailPanel.getChildren())
        {
            child.dispose();
        }

        if (element instanceof ToolGroup group)
        {
            showGroupDetails(group);
        }
        else if (element instanceof String toolName)
        {
            showToolDetails(toolName);
        }
        else
        {
            Label hint = new Label(detailPanel, SWT.WRAP);
            hint.setText(Messages.ToolsTab_SelectHint);
            hint.setLayoutData(new GridData(SWT.FILL, SWT.TOP, true, false));
        }

        detailPanel.layout(true, true);
    }

    private void showGroupDetails(ToolGroup group)
    {
        Label nameLabel = new Label(detailPanel, SWT.NONE);
        nameLabel.setText(group.getDisplayName());
        nameLabel.setFont(JFaceResources.getBannerFont());
        nameLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        Text descText = new Text(detailPanel, SWT.BORDER | SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL);
        descText.setText(group.getDescription());
        descText.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
    }

    private void showToolDetails(String toolName)
    {
        IMcpTool tool = snapshot.tools().get(toolName);
        if (tool == null) { tool = McpToolRegistry.getInstance().getTool(toolName); }

        Label nameLabel = new Label(detailPanel, SWT.NONE);
        nameLabel.setText(toolName);
        nameLabel.setFont(JFaceResources.getBannerFont());
        nameLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        Text descText = new Text(detailPanel, SWT.BORDER | SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL);
        descText.setText(tool != null ? tool.getDescription() : ""); //$NON-NLS-1$
        descText.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        createDestructiveConsentControl(toolName);

        List<ParameterDef> params = paramSettings.getParametersForTool(toolName);
        if (params.isEmpty())
        {
            return;
        }

        Group settingsGroup = new Group(detailPanel, SWT.NONE);
        settingsGroup.setText(Messages.ToolsTab_Settings);
        GridLayout groupLayout = new GridLayout(2, false);
        groupLayout.marginWidth = 8;
        groupLayout.marginHeight = 8;
        settingsGroup.setLayout(groupLayout);
        GridData groupGd = new GridData(SWT.FILL, SWT.TOP, true, false);
        groupGd.verticalIndent = 8;
        settingsGroup.setLayoutData(groupGd);

        for (ParameterDef param : params)
        {
            Label paramLabel = new Label(settingsGroup, SWT.NONE);
            paramLabel.setText(param.getDisplayName() + ":"); //$NON-NLS-1$
            paramLabel.setToolTipText(param.getDescription());

            String key = ToolParameterSettings.buildKey(toolName, param.getName());
            Integer pending = pendingValues.get(key);
            int shown = pending != null ? pending
                : paramSettings.getParameterValue(toolName, param.getName(), param.getDefaultValue());
            Control control;
            if (param.isChoice())
            {
                Combo combo = new Combo(settingsGroup, SWT.READ_ONLY | SWT.BORDER);
                combo.setItems(param.getChoices().toArray(new String[0]));
                combo.select(Math.max(0, Math.min(param.getMaxValue(), shown)));
                combo.setToolTipText(param.getDescription());
                control = combo;
            }
            else
            {
                Spinner spinner = new Spinner(settingsGroup, SWT.BORDER);
                spinner.setMinimum(param.getMinValue());
                spinner.setMaximum(param.getMaxValue());
                spinner.setSelection(shown);
                spinner.setToolTipText(NLS.bind(Messages.ToolsTab_ParamTooltip, new Object[]{
                    param.getDescription(), param.getDefaultValue(), param.getMinValue(), param.getMaxValue()}));
                control = spinner;
            }
            control.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
            control.setData("key", key); //$NON-NLS-1$
            currentSpinners.add(control);
        }

        Button restoreButton = new Button(settingsGroup, SWT.PUSH);
        restoreButton.setText(Messages.ToolsTab_RestoreDefaults);
        GridData btnGd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        btnGd.horizontalSpan = 2;
        btnGd.verticalIndent = 5;
        restoreButton.setLayoutData(btnGd);
        restoreButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                restoreDefaultsForTool(toolName);
            }
        });
    }

    /**
     * Renders the per-tool "allow destructive without consent" checkbox for gated built-in
     * and forwarded tools. The checkbox is enabled only at the
     * {@code PER_TOOL} consent level (it is the per-tool allow-set for that level); at any
     * other level it is shown disabled with an explanatory tooltip. The selection is held
     * in {@link #destructiveAllowedTools} and committed on {@link #performOk()}.
     *
     * @param toolName the selected tool name
     */
    private void createDestructiveConsentControl(String toolName)
    {
        if (!DestructiveConsentGate.isGated(toolName, snapshot.tools().keySet()))
        {
            return;
        }

        boolean perToolLevel = currentConsentLevel() == ConsentSettingsService.Level.PER_TOOL;

        Button allowCheck = new Button(detailPanel, SWT.CHECK);
        allowCheck.setText(Messages.ToolsTab_AllowDestructive);
        allowCheck.setSelection(destructiveAllowedTools.contains(toolName));
        allowCheck.setEnabled(perToolLevel);
        allowCheck.setToolTipText(perToolLevel
            ? Messages.ToolsTab_AllowDestructive_Tooltip_Enabled
            : Messages.ToolsTab_AllowDestructive_Tooltip_Disabled);
        GridData checkGd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        checkGd.verticalIndent = 8;
        allowCheck.setLayoutData(checkGd);
        allowCheck.addSelectionListener(destructiveAllowSelectionListener(allowCheck, toolName));
    }

    /**
     * Resolves the consent level that governs whether the per-tool allow checkbox is editable.
     * Prefers the PENDING selection on the sibling {@link GeneralTab} (so a level change made on
     * that tab takes effect without pressing Apply first); falls back to the persisted store level
     * when no General tab is linked (e.g. a headless/standalone construction).
     */
    private ConsentSettingsService.Level currentConsentLevel()
    {
        if (generalTab != null)
        {
            return generalTab.getPendingConsentLevel();
        }
        return ConsentSettingsService.getInstance().getLevel();
    }

    private SelectionAdapter destructiveAllowSelectionListener(Button allowCheck, String toolName)
    {
        return new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                if (allowCheck.getSelection())
                {
                    destructiveAllowedTools.add(toolName);
                }
                else
                {
                    destructiveAllowedTools.remove(toolName);
                }
            }
        };
    }

    private void refreshCheckStates()
    {
        updatingChecks = true;
        try
        {
            var position = workmate.position();
            useWorkmate.setEnabled(position != WorkmateSelection.Position.UNAVAILABLE);
            useWorkmate.setGrayed(position == WorkmateSelection.Position.MIXED);
            useWorkmate.setSelection(position == WorkmateSelection.Position.ON || position == WorkmateSelection.Position.MIXED);
            for (ToolGroup group : ToolGroup.values())
            {
                if (namesOf(group).isEmpty()) { continue; }
                boolean allEnabled = true;
                boolean anyEnabled = false;

                for (String toolName : namesOf(group))
                {
                    boolean enabled = checked(group, toolName);
                    // Only update a shown tool (setting a collapsed group's tool would force its expansion)
                    if (toolList.flat() ? toolList.matches(toolName) : treeViewer.getExpandedState(group))
                    {
                        treeViewer.setChecked(toolName, enabled);
                    }
                    if (enabled)
                    {
                        anyEnabled = true;
                    }
                    else
                    {
                        allEnabled = false;
                    }
                }

                if (toolList.flat()) { continue; }
                treeViewer.setChecked(group, anyEnabled);
                treeViewer.setGrayed(group, anyEnabled && !allEnabled);
            }
        }
        finally
        {
            updatingChecks = false;
        }
    }

    /** Display the recorded/pending choice rather than reclassifying its edited snapshot. */
    private void selectSelectedPreset()
    {
        ToolPreset matched = selectedPreset;
        ToolPreset[] presets = ToolPreset.values();
        for (int i = 0; i < presets.length; i++)
        {
            if (presets[i] == matched)
            {
                presetCombo.select(i);
                break;
            }
        }
    }

    private void updateCountLabel()
    {
        int total = 0;
        int enabled = 0;
        for (ToolGroup group : ToolGroup.values())
        {
            for (String toolName : namesOf(group))
            {
                total++;
                if (checked(group, toolName))
                {
                    enabled++;
                }
            }
        }
        countLabel.setText(NLS.bind(Messages.ToolsTab_CountLabel, enabled, total));
    }

    private void savePendingSpinnerValues()
    {
        for (Control control : currentSpinners)
        {
            if (!control.isDisposed())
            {
                String key = (String) control.getData("key"); //$NON-NLS-1$
                if (key != null)
                {
                    pendingValues.put(key, controlValue(control));
                }
            }
        }
    }

    private static int controlValue(Control control)
    {
        return control instanceof Combo ? ((Combo) control).getSelectionIndex() : ((Spinner) control).getSelection();
    }

    private static void setControlValue(Control control, int value)
    {
        if (control instanceof Combo)
        {
            ((Combo) control).select(value);
        }
        else
        {
            ((Spinner) control).setSelection(value);
        }
    }

    private void loadAllValues()
    {
        for (Map.Entry<String, List<ParameterDef>> entry : paramSettings.getAllParameters().entrySet())
        {
            for (ParameterDef param : entry.getValue())
            {
                String key = ToolParameterSettings.buildKey(entry.getKey(), param.getName());
                pendingValues.put(key, paramSettings.getParameterValue(
                    entry.getKey(), param.getName(), param.getDefaultValue()));
            }
        }
    }

    private void restoreDefaultsForTool(String toolName)
    {
        List<ParameterDef> params = paramSettings.getParametersForTool(toolName);
        int spinnerIdx = 0;
        for (ParameterDef param : params)
        {
            String key = ToolParameterSettings.buildKey(toolName, param.getName());
            pendingValues.put(key, param.getDefaultValue());
            if (spinnerIdx < currentSpinners.size())
            {
                setControlValue(currentSpinners.get(spinnerIdx), param.getDefaultValue());
            }
            spinnerIdx++;
        }
    }

    /**
     * Saves tool enablement state and parameter values to preferences.
     */
    public void performOk()
    {
        savePendingSpinnerValues();
        if (!workmate.enabled()) { ToolSettingsService.getInstance().setWorkmateEnabled(false); }
        ToolSettingsService.getInstance().setDisabledTools(disabledTools, selectedPreset);
        if (workmate.enabled()) { ToolSettingsService.getInstance().setWorkmateEnabled(true); }
        ConsentSettingsService.getInstance().setAllowedTools(destructiveAllowedTools);
        ToolSettingsService.getInstance().setProgressiveDisclosure(progressiveDisclosure);
        ToolSettingsService.getInstance().setWorkmateSharesTools(workmateSharesTools);
        boolean overwriteBefore = WholeModuleOverwrite.enabled();
        for (Map.Entry<String, Integer> entry : pendingValues.entrySet())
        {
            String key = entry.getKey();
            String[] parts = key.split("\\.", 3); //$NON-NLS-1$
            if (parts.length == 3)
            {
                paramSettings.setParameterValue(parts[1], parts[2], entry.getValue());
            }
        }
        // The preference changes write_module_source's schema (#1430): clients re-read tools/list.
        if (overwriteBefore != WholeModuleOverwrite.enabled())
        {
            ToolSettingsService.notifyToolsListChangedBounded(ToolSettingsService.NOTIFY_WAIT_MS);
        }
    }

    /**
     * Resets tool enablement and all parameter values to defaults.
     */
    public void performDefaults()
    {
        // Restore the DEFAULT disabled set, not an empty one: tools that ship disabled (the raw
        // git command tool) must stay disabled after "Restore Defaults" - clearing the set would
        // silently enable them.
        selectedPreset = ToolPreset.CUSTOM;
        disabledTools.clear();
        disabledTools.addAll(
            ToolSettingsService.parseDisabledTools(PreferenceConstants.DEFAULT_DISABLED_TOOLS));
        workmate.optOut();
        destructiveAllowedTools.clear();
        progressiveDisclosure = PreferenceConstants.DEFAULT_PROGRESSIVE_DISCLOSURE;
        if (progressiveDisclosureCheck != null)
        {
            progressiveDisclosureCheck.setSelection(progressiveDisclosure);
        }
        workmateSharesTools = PreferenceConstants.DEFAULT_WORKMATE_SHARE_TOOLS;
        if (workmateSharesToolsCheck != null)
        {
            workmateSharesToolsCheck.setSelection(workmateSharesTools);
        }
        refreshCheckStates();
        selectSelectedPreset();
        updateCountLabel();

        for (Map.Entry<String, List<ParameterDef>> entry : paramSettings.getAllParameters().entrySet())
        {
            for (ParameterDef param : entry.getValue())
            {
                String key = ToolParameterSettings.buildKey(entry.getKey(), param.getName());
                pendingValues.put(key, param.getDefaultValue());
            }
        }
        if (selectedTool != null)
        {
            currentSpinners.clear();
            showDetailsForElement(selectedTool);
        }
    }

    /**
     * Returns true if the disabled tools set has changed from the stored value.
     */
    public boolean hasChanges()
    {
        return workmate.enabled() != ToolSettingsService.getInstance().storedWorkmateEnabled()
            || !disabledTools.equals(ToolSettingsService.getInstance().getStoredDisabledTools());
    }

    /**
     * Disposes all managed SWT images. Must be called when the tab is disposed.
     */
    public void dispose()
    {
        for (Image image : managedImages)
        {
            if (image != null && !image.isDisposed())
            {
                image.dispose();
            }
        }
        managedImages.clear();
    }

    // === Tree content provider ===

    private class ToolTreeContentProvider implements ITreeContentProvider
    {
        @Override
        public Object[] getElements(Object inputElement)
        {
            return toolList.roots().toArray();
        }

        @Override
        public Object[] getChildren(Object parentElement)
        {
            if (parentElement instanceof ToolGroup group)
            {
                return namesOf(group).toArray();
            }
            return new Object[0];
        }

        @Override
        public Object getParent(Object element)
        {
            if (element instanceof String toolName)
            {
                return toolList.parentOf(toolName);
            }
            return null;
        }

        @Override
        public boolean hasChildren(Object element)
        {
            return element instanceof ToolGroup;
        }
    }

    // === Tree label provider ===

    private class ToolTreeLabelProvider extends LabelProvider
    {
        private Image groupImage;

        @Override
        public String getText(Object element)
        {
            if (element instanceof ToolGroup group)
            {
                return group.getDisplayName() + " (" + namesOf(group).size() + ")"; //$NON-NLS-1$ //$NON-NLS-2$
            }
            if (element instanceof String toolName)
            {
                return toolName;
            }
            return super.getText(element);
        }

        @Override
        public Image getImage(Object element)
        {
            if (element instanceof ToolGroup)
            {
                if (groupImage == null)
                {
                    ImageDescriptor desc = AbstractUIPlugin.imageDescriptorFromPlugin(
                        PluginContext.PLUGIN_ID, "icons/group.png"); //$NON-NLS-1$
                    if (desc != null)
                    {
                        groupImage = desc.createImage();
                    }
                }
                return groupImage;
            }
            return null;
        }

        @Override
        public void dispose()
        {
            if (groupImage != null)
            {
                groupImage.dispose();
                groupImage = null;
            }
            super.dispose();
        }

    }
}
