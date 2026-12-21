/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.List;
import org.eclipse.swt.widgets.Text;

import com.ditrix.edt.mcp.server.skills.SkillCatalogue;

/**
 * Read-only Skills tab: the workflow skills this server serves, and for the selected one its description, the tools
 * it covers and its text. Everything shown comes from {@link SkillsTabModel}; the tab stores no preference.
 */
public class SkillsTab
{
    private final Composite composite;
    private final SkillsTabModel model;

    private final List skillList;
    private final Text uriText;
    private final Text descriptionText;
    private final Text toolsText;
    private final Text bodyText;

    public SkillsTab(Composite parent)
    {
        model = new SkillsTabModel(SkillCatalogue.bundled());

        composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(1, false);
        layout.marginWidth = 5;
        layout.marginHeight = 5;
        composite.setLayout(layout);

        Label intro = new Label(composite, SWT.WRAP);
        intro.setText(Messages.SkillsTab_Intro);
        GridData introGd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        introGd.widthHint = 480;
        intro.setLayoutData(introGd);

        SashForm sash = new SashForm(composite, SWT.HORIZONTAL);
        sash.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        skillList = new List(sash, SWT.BORDER | SWT.SINGLE | SWT.V_SCROLL);
        skillList.setItems(model.names());
        skillList.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                showSelection();
            }
        });

        Composite details = details(sash);
        uriText = field(details, Messages.SkillsTab_Uri, SWT.SINGLE);
        descriptionText = field(details, Messages.SkillsTab_Description, SWT.MULTI | SWT.WRAP);
        toolsText = field(details, Messages.SkillsTab_Tools, SWT.MULTI | SWT.WRAP);
        bodyText = body(details);
        sash.setWeights(new int[] { 1, 3 });

        if (skillList.getItemCount() > 0)
        {
            skillList.select(0);
        }
        showSelection();
    }

    public Composite getControl()
    {
        return composite;
    }

    private static Composite details(Composite parent)
    {
        Composite details = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(2, false);
        layout.marginWidth = 5;
        layout.marginHeight = 0;
        details.setLayout(layout);
        return details;
    }

    private static Text body(Composite details)
    {
        Label bodyLabel = new Label(details, SWT.NONE);
        bodyLabel.setText(Messages.SkillsTab_Text);
        bodyLabel.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false, 2, 1));
        Text body = new Text(details, SWT.BORDER | SWT.MULTI | SWT.WRAP | SWT.V_SCROLL | SWT.READ_ONLY);
        GridData bodyGd = new GridData(SWT.FILL, SWT.FILL, true, true, 2, 1);
        bodyGd.widthHint = 400;
        bodyGd.heightHint = 240;
        body.setLayoutData(bodyGd);
        return body;
    }

    private static Text field(Composite parent, String label, int style)
    {
        Label caption = new Label(parent, SWT.NONE);
        caption.setText(label);
        caption.setLayoutData(new GridData(SWT.LEFT, SWT.TOP, false, false));
        Text text = new Text(parent, style | SWT.READ_ONLY);
        GridData gd = new GridData(SWT.FILL, SWT.TOP, true, false);
        gd.widthHint = 300;
        text.setLayoutData(gd);
        return text;
    }

    private void showSelection()
    {
        SkillsTabModel.Row row = model.row(skillList.getSelectionIndex());
        uriText.setText(row == null ? "" : row.uri()); //$NON-NLS-1$
        descriptionText.setText(row == null ? "" : row.description()); //$NON-NLS-1$
        toolsText.setText(row == null || row.tools().isEmpty() ? Messages.SkillsTab_NoTools : row.tools());
        bodyText.setText(row == null ? "" : row.body()); //$NON-NLS-1$
        composite.layout(true, true);
    }

    /** The tab owns no SWT resources; kept for the page's uniform lifecycle. */
    public void dispose()
    {
        // No managed resources to dispose.
    }
}
