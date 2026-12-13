/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.jface.resource.LocalResourceManager;
import org.eclipse.jface.resource.ResourceManager;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.dialogs.SelectionDialog;
import org.eclipse.ui.plugin.AbstractUIPlugin;

import com.ditrix.edt.mcp.server.host.PluginContext;
import com._1c.g5.v8.dt.core.platform.IV8ProjectManager;
import com.ditrix.edt.mcp.server.tags.model.Tag;

/**
 * Dialog for filtering navigator by tags.
 * Shows a tree of projects with their tags as checkboxes.
 * Similar to EDT's "Filter by Subsystems" dialog.
 */
public class FilterByTagDialog extends SelectionDialog {
    private static final int TURN_OFF_ID = 1024;

    private final FilterTagTree tags;
    // Selected tags per project
    private Map<IProject, Set<Tag>> selectedTags = new HashMap<>();

    // Result flags
    private boolean isFilterEnabled = false;
    private boolean isTurnedOff = false;
    private boolean showUntaggedOnly = false;

    /**
     * Creates a new filter dialog.
     *
     * @param parentShell the parent shell
     * @param v8ProjectManager the V8 project manager
     */
    public FilterByTagDialog(Shell parentShell, IV8ProjectManager v8ProjectManager) {
        super(parentShell);
        this.tags = new FilterTagTree(v8ProjectManager);
        setTitle(Messages.FilterByTagDialog_Title);
    }

    /**
     * Returns whether filter was turned on.
     */
    public boolean isFilterEnabled() {
        return isFilterEnabled;
    }

    /**
     * Returns whether filter was turned off.
     */
    public boolean isTurnedOff() {
        return isTurnedOff;
    }

    /**
     * Returns the selected tags per project.
     */
    public Map<IProject, Set<Tag>> getSelectedTags() {
        return selectedTags;
    }

    /**
     * Returns whether "show untagged objects only" is selected.
     */
    public boolean isShowUntaggedOnly() {
        return showUntaggedOnly;
    }

    /**
     * Sets the initial selection (currently selected tags).
     */
    public void setInitialSelection(Map<IProject, Set<Tag>> initialSelection) {
        if (initialSelection != null) {
            this.selectedTags = new HashMap<>(initialSelection);
        }
    }

    /**
     * Sets the initial state for "show untagged only" option.
     */
    public void setInitialShowUntaggedOnly(boolean showUntaggedOnly) {
        this.showUntaggedOnly = showUntaggedOnly;
    }

    @Override
    protected void buttonPressed(int buttonId) {
        if (buttonId == TURN_OFF_ID) {
            isTurnedOff = true;
            turnOffPressed();
        } else if (buttonId == IDialogConstants.OK_ID) {
            isFilterEnabled = true;
            okPressed();
        } else {
            cancelPressed();
        }
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent) {
        createButton(parent, IDialogConstants.OK_ID, Messages.FilterByTagDialog_SetButton, true);
        createButton(parent, TURN_OFF_ID, Messages.FilterByTagDialog_TurnOffButton, false);
        createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
    }

    @Override
    protected Control createDialogArea(Composite parent) {
        Composite container = (Composite) super.createDialogArea(parent);
        GridLayoutFactory.fillDefaults().margins(10, 10).applyTo(container);

        // Create resource manager tied to container lifecycle
        ResourceManager resourceManager = new LocalResourceManager(TagColorIconFactory.getJFaceResources(), container);

        // Info label
        Label infoLabel = new Label(container, SWT.WRAP);
        infoLabel.setText(Messages.FilterByTagDialog_Description);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(infoLabel);

        // Search bar with icon buttons
        Composite searchBar = new Composite(container, SWT.NONE);
        GridLayoutFactory.fillDefaults().numColumns(3).spacing(5, 0).applyTo(searchBar);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(searchBar);

        // Load icons for Select All / Deselect All buttons
        ImageDescriptor selectAllIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/check_all.png");
        ImageDescriptor deselectAllIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/uncheck_all.png");

        // Select All button (icon only)
        Button selectAllButton = new Button(searchBar, SWT.PUSH);
        selectAllButton.setToolTipText(Messages.FilterByTagDialog_SelectAll);
        if (selectAllIcon != null) {
            selectAllButton.setImage(resourceManager.get(selectAllIcon));
        }
        selectAllButton.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                tags.selectAll(true);
            }
        });

        // Deselect All button (icon only)
        Button deselectAllButton = new Button(searchBar, SWT.PUSH);
        deselectAllButton.setToolTipText(Messages.FilterByTagDialog_DeselectAll);
        if (deselectAllIcon != null) {
            deselectAllButton.setImage(resourceManager.get(deselectAllIcon));
        }
        deselectAllButton.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                tags.selectAll(false);
            }
        });

        // Search filter text field
        Text searchText = new Text(searchBar, SWT.BORDER | SWT.SEARCH | SWT.ICON_SEARCH | SWT.ICON_CANCEL);
        searchText.setMessage(Messages.FilterByTagDialog_SearchPlaceholder);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(searchText);
        searchText.addModifyListener(e -> tags.search(searchText.getText()));

        // Show untagged objects only checkbox
        Button showUntaggedCheckbox = new Button(container, SWT.CHECK);
        showUntaggedCheckbox.setText(Messages.FilterByTagDialog_ShowUntaggedOnly);
        showUntaggedCheckbox.setToolTipText(Messages.FilterByTagDialog_ShowUntaggedOnlyTooltip);
        showUntaggedCheckbox.setSelection(showUntaggedOnly);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(showUntaggedCheckbox);
        showUntaggedCheckbox.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                showUntaggedOnly = showUntaggedCheckbox.getSelection();
                // Disable tag tree when showing untagged only
                tags.setEnabled(!showUntaggedOnly);
            }
        });

        tags.create(container, resourceManager, selectedTags);
        return container;
    }

    @Override
    protected Point getInitialSize() {
        return new Point(600, 500);
    }

    @Override
    protected void okPressed() {
        // Collect selected tags
        tags.collectSelectedTags(selectedTags);
        super.okPressed();
    }

    protected void turnOffPressed() {
        selectedTags.clear();
        super.okPressed();
    }
}
