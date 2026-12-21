/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import java.io.IOException;

import org.eclipse.jface.preference.PreferencePage;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.ui.IWorkbench;
import org.eclipse.ui.IWorkbenchPreferencePage;

import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.execution.ServerLifecycleReason;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.McpConstants;

/**
 * MCP Server preference page with tabbed layout.
 * Tab 1: General - port, auto-start, checks folder, plain text, tags, updates, server control
 * Tab 2: Tools - tree of tool groups with enable/disable, description, and parameter settings
 * Tab 3: History - request/response history recorder + file-log settings
 * Tab 4: Privacy - PII redaction master toggle, pseudonym salt, and the detection rule table
 * Tab 5: Skills - the served workflow skills, read-only
 */
public class McpServerPreferencePage extends PreferencePage implements IWorkbenchPreferencePage
{
    private GeneralTab generalTab;
    private ToolsTab toolsTab;
    private HistoryTab historyTab;
    private PrivacyTab privacyTab;
    private SkillsTab skillsTab;

    public McpServerPreferencePage()
    {
        setPreferenceStore(PluginState.current().getPreferenceStore());
        setDescription(NLS.bind(Messages.McpServerPreferencePage_Description,
            McpConstants.PLUGIN_VERSION, McpConstants.AUTHOR));
    }

    @Override
    public void init(IWorkbench workbench)
    {
        // Initialization
    }

    @Override
    protected Control createContents(Composite parent)
    {
        Composite container = new Composite(parent, SWT.NONE);
        GridLayout containerLayout = new GridLayout(1, false);
        containerLayout.marginWidth = 0;
        containerLayout.marginHeight = 0;
        container.setLayout(containerLayout);
        container.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));

        CTabFolder tabFolder = new CTabFolder(container, SWT.BORDER);
        tabFolder.setLayoutData(new GridData(SWT.FILL, SWT.FILL, true, true));
        tabFolder.setSimple(true);

        // Tab 1: General
        CTabItem generalItem = new CTabItem(tabFolder, SWT.NONE);
        generalItem.setText(Messages.McpServerPreferencePage_TabGeneral);
        generalTab = new GeneralTab(tabFolder);
        generalItem.setControl(generalTab.getControl());

        // Tab 2: Tools
        CTabItem toolsItem = new CTabItem(tabFolder, SWT.NONE);
        toolsItem.setText(Messages.McpServerPreferencePage_TabTools);
        toolsTab = new ToolsTab(tabFolder);
        // Link so the per-tool destructive-consent checkbox reflects the PENDING level chosen on the
        // General tab (before Apply), not just the persisted value.
        toolsTab.setGeneralTab(generalTab);
        toolsItem.setControl(toolsTab.getControl());

        // Tab 3: History
        CTabItem historyItem = new CTabItem(tabFolder, SWT.NONE);
        historyItem.setText(Messages.McpServerPreferencePage_TabHistory);
        historyTab = new HistoryTab(tabFolder);
        historyItem.setControl(historyTab.getControl());

        // Tab 4: Privacy
        CTabItem privacyItem = new CTabItem(tabFolder, SWT.NONE);
        privacyItem.setText(Messages.McpServerPreferencePage_TabPrivacy);
        privacyTab = new PrivacyTab(tabFolder);
        privacyItem.setControl(privacyTab.getControl());

        // Tab 5: Skills (read-only)
        CTabItem skillsItem = new CTabItem(tabFolder, SWT.NONE);
        skillsItem.setText(Messages.McpServerPreferencePage_TabSkills);
        skillsTab = new SkillsTab(tabFolder);
        skillsItem.setControl(skillsTab.getControl());

        // Select the first tab
        tabFolder.setSelection(0);

        return container;
    }

    @Override
    public boolean performOk()
    {
        String rootsProblem = generalTab.allowedRootsProblem();
        setErrorMessage(rootsProblem);
        if (rootsProblem != null)
        {
            return false;
        }
        boolean toolsChanged = toolsTab.hasChanges();

        generalTab.performOk();
        toolsTab.performOk();
        historyTab.performOk();
        privacyTab.performOk();

        // If tool enablement changed and server is running, restart to apply
        if (toolsChanged)
        {
            ServerRuntime server = ServerAccess.current();
            if (server != null && server.isRunning())
            {
                try
                {
                    server.restart(generalTab.getPort(), ServerLifecycleReason.TOOL_SET_CHANGED);
                    Log.info("MCP Server restarted after tool configuration change"); //$NON-NLS-1$
                }
                catch (IOException e)
                {
                    Log.error("Failed to restart MCP Server after tool change", e); //$NON-NLS-1$
                }
                // The General tab saved and repainted BEFORE this restart, so everything it says
                // about the live server is now one bind out of date - including the warning that
                // the endpoint refuses every request, which this restart may have just cured.
                // Repaint after the catch as well: a failed restart leaves the server stopped,
                // which the tab must also show.
                generalTab.refreshServerState();
            }
        }

        return super.performOk();
    }

    @Override
    protected void performDefaults()
    {
        generalTab.performDefaults();
        toolsTab.performDefaults();
        historyTab.performDefaults();
        privacyTab.performDefaults();
        super.performDefaults();
    }

    @Override
    public void dispose()
    {
        if (generalTab != null)
        {
            generalTab.dispose();
        }
        if (toolsTab != null)
        {
            toolsTab.dispose();
        }
        if (historyTab != null)
        {
            historyTab.dispose();
        }
        if (privacyTab != null)
        {
            privacyTab.dispose();
        }
        if (skillsTab != null)
        {
            skillsTab.dispose();
        }
        super.dispose();
    }
}
