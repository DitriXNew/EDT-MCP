/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import org.eclipse.core.resources.IProject;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.resource.ResourceManager;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.ColorDialog;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;

import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.model.Tag;

/** Name and color controls for creating a tag in a project. */
final class NewTagSection
{
    private final IProject project;
    private final TagService tagService;
    private Text newTagNameText;
    private Button newTagColorButton;
    private String newTagColor = "#3399FF";
    private ResourceManager resourceManager;
    private final Runnable onCreated;

    NewTagSection(Composite parent, IProject project, TagService tagService, ResourceManager resourceManager,
            Runnable onCreated) {
        this.project = project;
        this.tagService = tagService;
        this.resourceManager = resourceManager;
        this.onCreated = onCreated;
        Group group = new Group(parent, SWT.NONE);
        group.setText(Messages.ManageTagsDialog_CreateNewTag);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(group);
        GridLayoutFactory.fillDefaults().margins(5, 5).numColumns(4).applyTo(group);

        // Name
        Label nameLabel = new Label(group, SWT.NONE);
        nameLabel.setText(Messages.ManageTagsDialog_NameLabel);

        newTagNameText = new Text(group, SWT.BORDER);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(newTagNameText);

        // Color button
        newTagColorButton = new Button(group, SWT.PUSH);
        newTagColorButton.setToolTipText(Messages.ManageTagsDialog_SelectColorTooltip);
        updateColorButton();
        newTagColorButton.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                ColorDialog colorDialog = new ColorDialog(parent.getShell());
                colorDialog.setRGB(TagColorIconFactory.hexToRgb(newTagColor));
                RGB rgb = colorDialog.open();
                if (rgb != null) {
                    newTagColor = TagColorIconFactory.rgbToHex(rgb);
                    updateColorButton();
                }
            }
        });

        // Add button
        Button addButton = new Button(group, SWT.PUSH);
        addButton.setText(Messages.ManageTagsDialog_Add);
        addButton.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent e) {
                createNewTag();
            }
        });
    }

    private void createNewTag() {
        String name = newTagNameText.getText().trim();
        if (name.isEmpty()) {
            return;
        }

        Tag newTag = tagService.createTag(project, name, newTagColor, "");
        if (newTag != null) {
            newTagNameText.setText("");
            onCreated.run();
        }
    }

    private void updateColorButton() {
        newTagColorButton.setImage(resourceManager.get(
            TagColorIconFactory.getColorIcon(newTagColor)));
    }
}
