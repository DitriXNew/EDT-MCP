/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.resource.ImageDescriptor;
import org.eclipse.osgi.util.NLS;
import org.eclipse.swt.SWT;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.DirectoryDialog;
import org.eclipse.swt.widgets.Group;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Spinner;
import org.eclipse.swt.widgets.Text;
import org.eclipse.ui.plugin.AbstractUIPlugin;

import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.ditrix.edt.mcp.server.execution.ServerAccess;
import com.ditrix.edt.mcp.server.execution.ServerLifecycleReason;
import com.ditrix.edt.mcp.server.execution.ServerRuntime;
import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.host.PluginContext;
import com.ditrix.edt.mcp.server.host.Log;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.ditrix.edt.mcp.server.utils.AllowedRoots;
import com.ditrix.edt.mcp.server.utils.ConsentSettingsService;
import com.ditrix.edt.mcp.server.utils.ToolPreferences;
import com.ditrix.edt.mcp.server.protocol.McpConstants;
import com.ditrix.edt.mcp.server.transport.HttpAuthorization;
import com.ditrix.edt.mcp.server.transport.StdioPluginSupport;
import com.ditrix.edt.mcp.server.transport.TransportStatus;

/**
 * General settings tab for MCP Server preferences.
 * Contains server port, auto-start, checks folder, plain text, tag decoration,
 * update check, and server control settings.
 */
public class GeneralTab
{
    private final Composite composite;
    private final IPreferenceStore store;

    private Group httpGroup;
    private Button httpEnabledCheck;
    private Button copyConfigButton;
    private Label stdioStatusLabel;
    private Label stdioLaunchNote;
    private Spinner portSpinner;
    private Button autoStartCheck;
    private Text allowedRootsText;
    private Text checksFolderText;
    private Button allowRemoteCheck;
    private Text authTokenText;
    private Button plainTextCheck;
    private Button allowUiNavigationCheck;
    private Button enhanceNavigatorCheck;
    private Button showTagsCheck;
    private Combo tagStyleCombo;
    private Combo consentLevelCombo;
    private Spinner consentWaitSpinner;
    private Combo updateCheckCombo;
    private Label statusLabel;
    private Label endpointLabel;
    private Button startButton;
    private Button stopButton;
    private Button restartButton;
    // A saved enable is still pending until a listener actually runs.
    private boolean httpEnablePending;

    /** Track created images for disposal */
    private final List<org.eclipse.swt.graphics.Image> managedImages = new ArrayList<>();

    private static final String[][] TAG_STYLES = {
        {Messages.GeneralTab_TagStyle_AllTagsSuffix, PreferenceConstants.TAGS_STYLE_SUFFIX},
        {Messages.GeneralTab_TagStyle_FirstTagOnly, PreferenceConstants.TAGS_STYLE_FIRST_TAG},
        {Messages.GeneralTab_TagStyle_TagCount, PreferenceConstants.TAGS_STYLE_COUNT}
    };

    private static final String[][] CONSENT_LEVELS = {
        {Messages.GeneralTab_ConsentLevel_AskAlways, ToolPreferences.CONSENT_LEVEL_ASK_ALWAYS},
        {Messages.GeneralTab_ConsentLevel_AllowAll, ToolPreferences.CONSENT_LEVEL_ALLOW_ALL},
        {Messages.GeneralTab_ConsentLevel_PerTool, ToolPreferences.CONSENT_LEVEL_PER_TOOL}
    };

    private static final String[][] UPDATE_INTERVALS = {
        {Messages.GeneralTab_UpdateInterval_OnStartup, PreferenceConstants.UPDATE_CHECK_ON_STARTUP},
        {Messages.GeneralTab_UpdateInterval_Hourly, PreferenceConstants.UPDATE_CHECK_HOURLY},
        {Messages.GeneralTab_UpdateInterval_Daily, PreferenceConstants.UPDATE_CHECK_DAILY},
        {Messages.GeneralTab_UpdateInterval_Never, PreferenceConstants.UPDATE_CHECK_NEVER}
    };

    public GeneralTab(Composite parent)
    {
        this.store = PluginState.current().getPreferenceStore();

        composite = new Composite(parent, SWT.NONE);
        GridLayout layout = new GridLayout(3, false);
        layout.marginWidth = 5;
        layout.marginHeight = 5;
        composite.setLayout(layout);

        createHttpSection();
        createServerSection();
        createLimitsSection();
        createTagsSection();
        createConsentSection();
        createUpdateSection();
        createConnectionSection();
        updateHttpVisibility();
        scheduleStatusRefresh();
    }

    public Composite getControl()
    {
        return composite;
    }

    private void createHttpSection()
    {
        httpEnabledCheck = new Button(composite, SWT.CHECK);
        httpEnabledCheck.setText(Messages.GeneralTab_HttpEnabled);
        httpEnabledCheck.setSelection(store.getBoolean(PreferenceConstants.PREF_HTTP_ENABLED));
        httpEnabledCheck.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 3, 1));
        httpEnabledCheck.addListener(SWT.Selection, event -> updateHttpVisibility());

        httpGroup = new Group(composite, SWT.NONE);
        httpGroup.setText(Messages.GeneralTab_HttpGroup);
        httpGroup.setLayout(new GridLayout(3, false));
        httpGroup.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));

        // Port
        createHttpLabel(Messages.GeneralTab_ServerPort);
        portSpinner = new Spinner(httpGroup, SWT.BORDER);
        portSpinner.setMinimum(1024);
        portSpinner.setMaximum(65535);
        portSpinner.setSelection(store.getInt(PreferenceConstants.PREF_PORT));
        portSpinner.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
        createHttpLabel(""); // spacer //$NON-NLS-1$

        // Auto-start
        autoStartCheck = new Button(httpGroup, SWT.CHECK);
        autoStartCheck.setText(Messages.GeneralTab_AutoStart);
        autoStartCheck.setSelection(store.getBoolean(PreferenceConstants.PREF_AUTO_START));
        GridData autoStartGd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        autoStartGd.horizontalSpan = 3;
        autoStartCheck.setLayoutData(autoStartGd);

        // Allow remote (non-loopback) access — security
        allowRemoteCheck = new Button(httpGroup, SWT.CHECK);
        allowRemoteCheck.setText(Messages.GeneralTab_AllowRemote);
        allowRemoteCheck.setSelection(store.getBoolean(PreferenceConstants.PREF_ALLOW_REMOTE_ACCESS));
        GridData allowRemoteGd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        allowRemoteGd.horizontalSpan = 3;
        allowRemoteCheck.setLayoutData(allowRemoteGd);

        // Auth token (empty = authentication disabled)
        createHttpLabel(Messages.GeneralTab_AuthToken);
        authTokenText = new Text(httpGroup, SWT.BORDER | SWT.PASSWORD);
        authTokenText.setText(store.getString(PreferenceConstants.PREF_AUTH_TOKEN));
        GridData authTokenGd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        authTokenGd.horizontalSpan = 2;
        authTokenText.setLayoutData(authTokenGd);
        stdioLaunchNote = new Label(httpGroup, SWT.WRAP);
        stdioLaunchNote.setText(Messages.GeneralTab_StdioLaunchNote);
        stdioLaunchNote.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        createServerControlSection();
    }

    private void createConnectionSection()
    {
        stdioStatusLabel = new Label(composite, SWT.NONE);
        stdioStatusLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 3, 1));
        copyConfigButton = new Button(composite, SWT.PUSH);
        copyConfigButton.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false, 3, 1));
        copyConfigButton.addListener(SWT.Selection, event -> {
            try
            {
                copyToClipboard(connectionMode(TransportStatus.read()) == ConnectionMode.STDIO
                    ? StdioPluginSupport.clientConfiguration() : mcpClientConfigJson());
            }
            catch (Exception failure)
            {
                MessageDialog.openError(composite.getShell(), Messages.GeneralTab_CopyFailedTitle,
                    failure.getMessage());
            }
        });
        refreshServerState();
    }

    private ConnectionMode connectionMode(TransportStatus status)
    {
        return ConnectionMode.resolve(httpEnabledCheck.getSelection(),
            Boolean.getBoolean("edt.mcp.stdioOnly"), status.http()); //$NON-NLS-1$
    }

    private void updateHttpVisibility()
    {
        boolean visible = httpEnabledCheck.getSelection();
        ((GridData)httpGroup.getLayoutData()).exclude = !visible;
        httpGroup.setVisible(visible);
        updateConnectionState();
        composite.layout(true, true);
        composite.requestLayout();
    }

    private void updateConnectionState()
    {
        TransportStatus status = TransportStatus.read();
        boolean noteVisible = Boolean.getBoolean("edt.mcp.stdioOnly") && !status.http(); //$NON-NLS-1$
        ((GridData)stdioLaunchNote.getLayoutData()).exclude = !noteVisible;
        stdioLaunchNote.setVisible(noteVisible);
        if (copyConfigButton != null)
        {
            boolean stdio = connectionMode(status) == ConnectionMode.STDIO;
            copyConfigButton.setText(stdio ? Messages.GeneralTab_CopyStdioConfig : Messages.GeneralTab_CopyConfig);
            copyConfigButton.setToolTipText(stdio ? Messages.GeneralTab_CopyStdioConfig_Tooltip
                : Messages.GeneralTab_CopyConfig_Tooltip);
            stdioStatusLabel.setText(status.ipc() ? Messages.GeneralTab_StdioReady : Messages.GeneralTab_StdioUnavailable);
        }
    }

    private void scheduleStatusRefresh()
    {
        composite.getDisplay().timerExec(1000, () -> {
            if (!composite.isDisposed())
            {
                refreshServerState();
                scheduleStatusRefresh();
            }
        });
    }

    private void createServerSection()
    {
        allowUiNavigationCheck = new Button(composite, SWT.CHECK);
        allowUiNavigationCheck.setText(Messages.GeneralTab_AllowUiNavigation);
        allowUiNavigationCheck.setToolTipText(Messages.GeneralTab_AllowUiNavigation_Tooltip);
        allowUiNavigationCheck.setSelection(store.getBoolean(ToolPreferences.PREF_ALLOW_UI_NAVIGATION));
        GridData navigationGd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        navigationGd.horizontalSpan = 3;
        allowUiNavigationCheck.setLayoutData(navigationGd);

        createLabel(Messages.GeneralTab_AllowedRoots);
        allowedRootsText = new Text(composite, SWT.BORDER);
        allowedRootsText.setText(namedRoots(store.getString(ToolPreferences.PREF_ALLOWED_ROOTS)));
        allowedRootsText.setMessage(Messages.GeneralTab_AllowedRoots_Hint);
        allowedRootsText.setToolTipText(Messages.GeneralTab_AllowedRoots_Hint);
        allowedRootsText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false, 2, 1));

        // Checks folder
        createLabel(Messages.GeneralTab_ChecksFolder);
        checksFolderText = new Text(composite, SWT.BORDER);
        checksFolderText.setText(store.getString(ToolPreferences.PREF_CHECKS_FOLDER));
        checksFolderText.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        Button browseButton = new Button(composite, SWT.PUSH);
        browseButton.setText(Messages.GeneralTab_Browse);
        browseButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                DirectoryDialog dialog = new DirectoryDialog(composite.getShell());
                dialog.setMessage(Messages.GeneralTab_SelectChecksFolder);
                String path = dialog.open();
                if (path != null)
                {
                    checksFolderText.setText(path);
                }
            }
        });
    }

    private void createLimitsSection()
    {
        // Plain text mode
        plainTextCheck = new Button(composite, SWT.CHECK);
        plainTextCheck.setText(Messages.GeneralTab_PlainTextMode);
        plainTextCheck.setToolTipText(Messages.GeneralTab_PlainTextMode_Tooltip);
        plainTextCheck.setSelection(store.getBoolean(PreferenceConstants.PREF_PLAIN_TEXT_MODE));
        GridData ptGd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        ptGd.horizontalSpan = 3;
        plainTextCheck.setLayoutData(ptGd);
    }

    private void createTagsSection()
    {
        // Separator
        Label separator = new Label(composite, SWT.HORIZONTAL | SWT.SEPARATOR);
        GridData sepGd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        sepGd.horizontalSpan = 3;
        sepGd.verticalIndent = 5;
        separator.setLayoutData(sepGd);

        // Navigator tree contributions
        enhanceNavigatorCheck = new Button(composite, SWT.CHECK);
        enhanceNavigatorCheck.setText(Messages.GeneralTab_EnhanceNavigator);
        enhanceNavigatorCheck.setToolTipText(Messages.GeneralTab_EnhanceNavigator_Tooltip);
        enhanceNavigatorCheck.setSelection(
            store.getBoolean(PreferenceConstants.PREF_ENHANCE_NAVIGATOR));
        GridData enhanceNavigatorGd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        enhanceNavigatorGd.horizontalSpan = 3;
        enhanceNavigatorCheck.setLayoutData(enhanceNavigatorGd);

        // Show tags in navigator
        showTagsCheck = new Button(composite, SWT.CHECK);
        showTagsCheck.setText(Messages.GeneralTab_ShowTags);
        showTagsCheck.setSelection(store.getBoolean(PreferenceConstants.PREF_TAGS_SHOW_IN_NAVIGATOR));
        GridData stGd = new GridData(SWT.LEFT, SWT.CENTER, false, false);
        stGd.horizontalSpan = 3;
        showTagsCheck.setLayoutData(stGd);

        // Tag decoration style
        createLabel(Messages.GeneralTab_TagDecorationStyle);
        tagStyleCombo = new Combo(composite, SWT.DROP_DOWN | SWT.READ_ONLY);
        String currentStyle = store.getString(PreferenceConstants.PREF_TAGS_DECORATION_STYLE);
        int styleIndex = 0;
        for (int i = 0; i < TAG_STYLES.length; i++)
        {
            tagStyleCombo.add(TAG_STYLES[i][0]);
            if (TAG_STYLES[i][1].equals(currentStyle))
            {
                styleIndex = i;
            }
        }
        tagStyleCombo.select(styleIndex);
        tagStyleCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
        createLabel(""); //$NON-NLS-1$
    }

    private void createConsentSection()
    {
        // Separator
        Label separator = new Label(composite, SWT.HORIZONTAL | SWT.SEPARATOR);
        GridData sepGd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        sepGd.horizontalSpan = 3;
        sepGd.verticalIndent = 5;
        separator.setLayoutData(sepGd);

        // Destructive operations consent level
        createLabel(Messages.GeneralTab_DestructiveOperations);
        consentLevelCombo = new Combo(composite, SWT.DROP_DOWN | SWT.READ_ONLY);
        consentLevelCombo.setToolTipText(Messages.GeneralTab_DestructiveOperations_Tooltip);
        String currentLevel = store.getString(ToolPreferences.PREF_DESTRUCTIVE_CONSENT_LEVEL);
        int levelIndex = 0;
        for (int i = 0; i < CONSENT_LEVELS.length; i++)
        {
            consentLevelCombo.add(CONSENT_LEVELS[i][0]);
            if (CONSENT_LEVELS[i][1].equals(currentLevel))
            {
                levelIndex = i;
            }
        }
        consentLevelCombo.select(levelIndex);
        consentLevelCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
        createLabel(""); //$NON-NLS-1$

        // How long a confirmation dialog waits before the call is refused
        createLabel(Messages.GeneralTab_ConsentWait);
        consentWaitSpinner = new Spinner(composite, SWT.BORDER);
        consentWaitSpinner.setMinimum(ToolPreferences.MIN_DESTRUCTIVE_CONSENT_WAIT_SECONDS);
        consentWaitSpinner.setMaximum(ToolPreferences.MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS);
        consentWaitSpinner.setSelection(ConsentSettingsService.clampPromptWaitSeconds(
            store.getString(ToolPreferences.PREF_DESTRUCTIVE_CONSENT_WAIT_SECONDS)));
        consentWaitSpinner.setToolTipText(NLS.bind(Messages.GeneralTab_ConsentWait_Tooltip,
            ToolPreferences.MIN_DESTRUCTIVE_CONSENT_WAIT_SECONDS,
            ToolPreferences.MAX_DESTRUCTIVE_CONSENT_WAIT_SECONDS));
        consentWaitSpinner.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
        createLabel(""); //$NON-NLS-1$

        // The PII redaction master toggle lives on the dedicated Privacy tab
        // (see PrivacyTab); it is not duplicated here.
    }

    private void createUpdateSection()
    {
        // Update check interval
        createLabel(Messages.GeneralTab_CheckForUpdates);
        updateCheckCombo = new Combo(composite, SWT.DROP_DOWN | SWT.READ_ONLY);
        String currentInterval = store.getString(PreferenceConstants.PREF_UPDATE_CHECK_INTERVAL);
        int intervalIndex = 0;
        for (int i = 0; i < UPDATE_INTERVALS.length; i++)
        {
            updateCheckCombo.add(UPDATE_INTERVALS[i][0]);
            if (UPDATE_INTERVALS[i][1].equals(currentInterval))
            {
                intervalIndex = i;
            }
        }
        updateCheckCombo.select(intervalIndex);
        updateCheckCombo.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
        createLabel(""); //$NON-NLS-1$

        // Check now row
        createLabel(""); //$NON-NLS-1$
        Composite checkNowRow = new Composite(composite, SWT.NONE);
        GridLayout rowLayout = new GridLayout(2, false);
        rowLayout.marginWidth = 0;
        rowLayout.marginHeight = 0;
        checkNowRow.setLayout(rowLayout);
        checkNowRow.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));

        Button checkNowButton = new Button(checkNowRow, SWT.PUSH);
        checkNowButton.setText(Messages.GeneralTab_CheckNow);

        Link checkResultLink = new Link(checkNowRow, SWT.NONE);
        checkResultLink.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        checkResultLink.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                UpdateChecker checker = UpdateChecker.getInstance();
                new com.ditrix.edt.mcp.server.preferences.ReleaseNotesDialog(
                    composite.getShell(),
                    checker.getLatestVersion(),
                    checker.getReleaseNotes(),
                    checker.getReleaseUrl()).open();
            }
        });
        updateCheckResultLink(checkResultLink);

        checkNowButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                checkResultLink.setText(Messages.GeneralTab_Checking);
                checkResultLink.getParent().layout(true, true);
                Thread t = new Thread(() -> {
                    UpdateChecker.getInstance().checkNow();
                    org.eclipse.swt.widgets.Display display = checkResultLink.getDisplay();
                    if (display != null && !display.isDisposed())
                    {
                        display.asyncExec(() -> {
                            if (!checkResultLink.isDisposed())
                            {
                                updateCheckResultLink(checkResultLink);
                                checkResultLink.getParent().layout(true, true);
                            }
                        });
                    }
                }, "MCP-CheckNow-UI"); //$NON-NLS-1$
                t.setDaemon(true);
                t.start();
            }
        });

        createLabel(""); // spacer //$NON-NLS-1$
    }

    private void updateCheckResultLink(Link link)
    {
        UpdateChecker checker = UpdateChecker.getInstance();
        String latest = checker.getLatestVersion();
        if (latest.isEmpty())
        {
            link.setText(""); //$NON-NLS-1$
        }
        else if (checker.isUpdateAvailable())
        {
            link.setText(NLS.bind(Messages.GeneralTab_NewReleaseAvailable, latest));
        }
        else
        {
            link.setText(NLS.bind(Messages.GeneralTab_UpToDate, McpConstants.PLUGIN_VERSION));
        }
    }

    /**
     * A row of controls packed to the LEFT, spanning the section's full width. Buttons live here
     * rather than in the section grid itself: a grid column shared with a label that stretches
     * carries every button in it to the far right, away from the controls it belongs with.
     */
    private static Composite leftPackedBar(Composite parent, int columns)
    {
        Composite bar = new Composite(parent, SWT.NONE);
        GridLayout barLayout = new GridLayout(columns, false);
        barLayout.marginWidth = 0;
        barLayout.marginHeight = 0;
        bar.setLayout(barLayout);
        GridData barGd = new GridData(SWT.LEFT, SWT.CENTER, true, false);
        barGd.horizontalSpan = 2;
        bar.setLayoutData(barGd);
        return bar;
    }

    private void createServerControlSection()
    {
        Composite controlComposite = new Composite(httpGroup, SWT.NONE);
        GridLayout controlLayout = new GridLayout(2, false);
        controlLayout.marginWidth = 0;
        controlLayout.marginHeight = 0;
        controlComposite.setLayout(controlLayout);
        GridData compositeGd = new GridData(SWT.FILL, SWT.CENTER, true, false);
        compositeGd.horizontalSpan = 3;
        controlComposite.setLayoutData(compositeGd);

        // Status
        Label statusTitleLabel = new Label(controlComposite, SWT.NONE);
        statusTitleLabel.setText(Messages.GeneralTab_Status);

        statusLabel = new Label(controlComposite, SWT.NONE);
        statusLabel.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, true, false));
        updateStatusLabel();

        Composite buttonBar = leftPackedBar(controlComposite, 3);

        // Control buttons
        ImageDescriptor startIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/start.png"); //$NON-NLS-1$
        ImageDescriptor stopIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/stop.png"); //$NON-NLS-1$
        ImageDescriptor restartIcon = AbstractUIPlugin.imageDescriptorFromPlugin(
            PluginContext.PLUGIN_ID, "icons/restart.png"); //$NON-NLS-1$

        startButton = new Button(buttonBar, SWT.PUSH);
        startButton.setText(Messages.GeneralTab_Start);
        setManagedImage(startButton, startIcon);
        startButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                startServer(ServerLifecycleReason.PREFERENCES_START_BUTTON);
            }
        });

        stopButton = new Button(buttonBar, SWT.PUSH);
        stopButton.setText(Messages.GeneralTab_Stop);
        setManagedImage(stopButton, stopIcon);
        stopButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                stopServer(ServerLifecycleReason.PREFERENCES_STOP_BUTTON);
            }
        });

        restartButton = new Button(buttonBar, SWT.PUSH);
        restartButton.setText(Messages.GeneralTab_Restart);
        setManagedImage(restartButton, restartIcon);
        restartButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                restartServer(ServerLifecycleReason.PREFERENCES_RESTART_BUTTON);
            }
        });

        // The endpoint and Copy URL use the running port, or the pending port when stopped.
        Composite infoBar = leftPackedBar(controlComposite, 2);
        endpointLabel = new Label(infoBar, SWT.NONE);
        endpointLabel.setLayoutData(new GridData(SWT.LEFT, SWT.CENTER, false, false));
        updateEndpointLabel();

        Button copyUrlButton = new Button(infoBar, SWT.PUSH);
        copyUrlButton.setText(Messages.GeneralTab_CopyUrl);
        copyUrlButton.setToolTipText(Messages.GeneralTab_CopyUrl_Tooltip);
        copyUrlButton.addSelectionListener(new SelectionAdapter()
        {
            @Override
            public void widgetSelected(SelectionEvent e)
            {
                copyToClipboard(serviceUrl());
            }
        });

        // The line follows every input it is derived from while the page is open: the spinner, the
        // token field (an unsaved edit is called out), and whether a server is running
        // (updateButtons runs on every start/stop/restart).
        portSpinner.addModifyListener(e -> updateEndpointLabel());
        authTokenText.addModifyListener(e -> updateEndpointLabel());

        updateButtons();
    }

    /**
     * The address an MCP client connects to.
     * <p>
     * The port is the one a client can reach RIGHT NOW: a running server keeps serving the port it
     * was started on, and changing the spinner does not move it - Apply only stores the preference,
     * and only a manual Restart re-binds. Copying the spinner's value while the server ran on
     * another port would hand out an endpoint nothing is listening on. When the server is stopped
     * there is no actual port, so the spinner's value - what the next start will use - is the
     * honest answer.
     * </p>
     * <p>
     * Always {@code localhost}: the "allow remote access" preference widens what the server BINDS
     * to, but the address to hand a client on this machine is the loopback one either way, and a
     * remote client needs this machine's hostname, which this page cannot know.
     * </p>
     *
     * @return the MCP endpoint URL
     */
    private String serviceUrl()
    {
        return "http://localhost:" + effectivePort() + "/mcp"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    /**
     * The auth token the copy buttons speak for: the SAVED one, not what is currently typed.
     * <p>
     * Same rule as the port, for the same reason. {@code HttpAuthorization} reads this preference on
     * every request, so a token becomes real the moment it is saved and not a keystroke earlier -
     * copying an unsaved one would produce an entry the server rejects, which is the exact defect
     * the header was added to fix. An unsaved edit is not hidden either: the endpoint line says
     * so.
     * </p>
     *
     * @return the saved token, trimmed; empty when authentication is off
     */
    private String effectiveAuthToken()
    {
        return store == null ? "" : HttpAuthorization.normalizeToken( //$NON-NLS-1$
            store.getString(PreferenceConstants.PREF_AUTH_TOKEN));
    }

    /**
     * Whether the URL on this page is one the running server would refuse - so the line can say
     * so instead of handing out an endpoint and a config that cannot work.
     * <p>
     * The reachable case is a remote listener whose token was cleared: the bind stands, the
     * preference is empty, and {@code isAuthorized} fails closed on every request. Nothing in the
     * page would otherwise show it - the port is right, the token field agrees with the store,
     * and the copied entry carries no header because none is configured.
     * </p>
     *
     * @return true when a client built from this page's own values would be refused
     */
    private boolean endpointRefusesItsOwnConfiguration()
    {
        ServerRuntime server = ServerAccess.current();
        return server != null && server.isRunning()
            && HttpAuthorization.refusesItsOwnConfiguration(effectiveAuthToken(), server.isBoundRemotely());
    }

    /**
     * The port the endpoint line and the copy buttons speak for: the running server's, or the
     * spinner's when no server is running.
     *
     * @return the port a client should use
     */
    private int effectivePort()
    {
        ServerRuntime server = ServerAccess.current();
        if (server != null && server.isRunning())
        {
            return server.getPort();
        }
        return portSpinner.getSelection();
    }

    /**
     * The server entry a {@code mcpServers} + {@code type}/{@code url} config file expects, ready
     * to paste. Some agents have no UI for this at all and are configured only by editing JSON,
     * which is what #464 asked for.
     * <p>
     * This is ONE shape, not a universal one, and the button says so: Cursor, VS Code and Claude
     * Code take it as written, while Cline wants {@code type: "streamableHttp"}, Antigravity a
     * {@code serverUrl} field -
     * see docs/clients.md. Generating those from a picker would mean guessing
     * whether each accepts an auth header, which their documented examples do not show, so it
     * stays out until someone can verify it against the real clients.
     * </p>
     * <p>
     * When an auth token is set the snippet carries the {@code Authorization} header too, because
     * without it every request to {@code /mcp} is a 401 and "ready to paste" would be a lie - and
     * a token is mandatory for any remote-access setup, which is exactly when a config is most
     * likely to be copied. The token is a secret, so this is the ONE place that emits it, on an
     * explicit button press by the operator who owns it; the tooltip says so, and nothing else on
     * this page or in any tool response ever reveals it.
     * </p>
     *
     * @return the JSON snippet naming this server, its URL, and its auth header when there is one
     */
    private String mcpClientConfigJson()
    {
        JsonObject server = new JsonObject();
        server.addProperty("type", "http"); //$NON-NLS-1$ //$NON-NLS-2$
        server.addProperty("url", serviceUrl()); //$NON-NLS-1$
        String token = effectiveAuthToken();
        if (!token.isEmpty())
        {
            JsonObject headers = new JsonObject();
            headers.addProperty("Authorization", "Bearer " + token); //$NON-NLS-1$ //$NON-NLS-2$
            server.add("headers", headers); //$NON-NLS-1$
        }
        JsonObject servers = new JsonObject();
        servers.add("EDT.MCP", server); //$NON-NLS-1$
        JsonObject root = new JsonObject();
        root.add("mcpServers", servers); //$NON-NLS-1$
        // Built through Gson rather than string concatenation so a token carrying a quote or a
        // backslash produces valid JSON instead of a file the agent cannot parse.
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root);
    }

    /**
     * Repaints the endpoint label, and says so when the spinner holds a port the running server is
     * not on yet - otherwise the line would silently disagree with the number right above it.
     */
    private void updateEndpointLabel()
    {
        if (endpointLabel == null || endpointLabel.isDisposed())
        {
            return;
        }
        String text = NLS.bind(Messages.GeneralTab_Endpoint, serviceUrl());
        if (effectivePort() != portSpinner.getSelection())
        {
            text = text + " " + NLS.bind(Messages.GeneralTab_EndpointPending, //$NON-NLS-1$
                Integer.valueOf(portSpinner.getSelection()));
        }
        if (!effectiveAuthToken().equals(HttpAuthorization.normalizeToken(authTokenText.getText())))
        {
            text = text + " " + Messages.GeneralTab_TokenPending; //$NON-NLS-1$
        }
        if (!HttpAuthorization.isTransportSafeToken(effectiveAuthToken()))
        {
            // Said separately from the lockout below because the remedy is different: this one
            // is cured by changing the token, not by restarting or setting one.
            text = text + " " + Messages.GeneralTab_TokenNotTransportSafe; //$NON-NLS-1$
        }
        else if (endpointRefusesItsOwnConfiguration())
        {
            text = text + " " + Messages.GeneralTab_EndpointLockedOut; //$NON-NLS-1$
        }
        endpointLabel.setText(text);
        // The whole SECTION is laid out, not just the bar holding the label: a bar sizes itself
        // during its parent's layout, so laying out only the bar would keep it at its old width
        // and push the buttons beside a longer line out of view.
        composite.layout(true, true);
    }

    /**
     * Puts {@code text} on the system clipboard.
     * <p>
     * The {@link Clipboard} is disposed straight away: it holds an OS resource, and the clipboard
     * CONTENT outlives it - the text stays available to other applications after this returns.
     * </p>
     *
     * @param text the text to copy
     */
    private void copyToClipboard(String text)
    {
        Clipboard clipboard = new Clipboard(composite.getDisplay());
        try
        {
            clipboard.setContents(new Object[] {text}, new Transfer[] {TextTransfer.getInstance()});
        }
        finally
        {
            clipboard.dispose();
        }
    }

    /**
     * Saves all values to the preference store.
     */
    public void performOk()
    {
        boolean wasEnabled = store.getBoolean(PreferenceConstants.PREF_HTTP_ENABLED);
        if (!wasEnabled && httpEnabledCheck.getSelection() && autoStartCheck.getSelection())
        {
            httpEnablePending = true;
        }
        savePreferences();
        ServerRuntime server = ServerAccess.current();
        if (!httpEnabledCheck.getSelection())
        {
            httpEnablePending = false;
            if (server != null && server.isRunning())
            {
                stopServer(ServerLifecycleReason.PREFERENCES_HTTP_DISABLED);
            }
        }
        else if (httpEnablePending && autoStartCheck.getSelection() && server != null && !server.isRunning())
        {
            startServer(ServerLifecycleReason.PREFERENCES_HTTP_ENABLED);
        }
        refreshServerState();
    }

    /**
     * Why the Allowed roots field cannot be saved: a malformed entry, a relative folder or a duplicate name.
     *
     * @return the problem, or {@code null} when the field is empty or valid
     */
    public String allowedRootsProblem()
    {
        String text = allowedRootsText.getText();
        if (text.isBlank())
        {
            return null;
        }
        List<String> problems = AllowedRoots.parse(text, null).problems();
        return problems.isEmpty() ? null
            : NLS.bind(Messages.GeneralTab_AllowedRoots_Invalid, String.join("; ", problems)); //$NON-NLS-1$
    }

    /** The entries with their names, unnamed ones named as the runtime names them; blank or invalid text as is. */
    private static String namedRoots(String text)
    {
        if (text == null || text.isBlank())
        {
            return ""; //$NON-NLS-1$
        }
        AllowedRoots.Config config = AllowedRoots.parse(text, null);
        return config.problems().isEmpty() ? AllowedRoots.serialize(config.roots()) : text;
    }

    private void savePreferences()
    {
        store.setValue(PreferenceConstants.PREF_HTTP_ENABLED, httpEnabledCheck.getSelection());
        store.setValue(PreferenceConstants.PREF_PORT, portSpinner.getSelection());
        store.setValue(PreferenceConstants.PREF_AUTO_START, autoStartCheck.getSelection());
        store.setValue(ToolPreferences.PREF_ALLOWED_ROOTS, namedRoots(allowedRootsText.getText()));
        store.setValue(ToolPreferences.PREF_CHECKS_FOLDER, checksFolderText.getText());
        store.setValue(PreferenceConstants.PREF_PLAIN_TEXT_MODE, plainTextCheck.getSelection());
        store.setValue(ToolPreferences.PREF_ALLOW_UI_NAVIGATION, allowUiNavigationCheck.getSelection());
        store.setValue(PreferenceConstants.PREF_ALLOW_REMOTE_ACCESS, allowRemoteCheck.getSelection());
        // Stored the way it is compared. Surrounding whitespace cannot travel in an HTTP header
        // - the authorizer only ever sees the trimmed credential - so keeping it here would save
        // a secret no client could present, and normalising it silently on every request would
        // leave the field showing something other than the token in force.
        String enteredToken = HttpAuthorization.normalizeToken(authTokenText.getText());
        authTokenText.setText(enteredToken);
        store.setValue(PreferenceConstants.PREF_AUTH_TOKEN, enteredToken);
        // The token is now saved, so the "not saved yet" note must go.
        updateEndpointLabel();
        store.setValue(PreferenceConstants.PREF_ENHANCE_NAVIGATOR,
            enhanceNavigatorCheck.getSelection());
        store.setValue(PreferenceConstants.PREF_TAGS_SHOW_IN_NAVIGATOR, showTagsCheck.getSelection());

        int styleIdx = tagStyleCombo.getSelectionIndex();
        if (styleIdx >= 0 && styleIdx < TAG_STYLES.length)
        {
            store.setValue(PreferenceConstants.PREF_TAGS_DECORATION_STYLE, TAG_STYLES[styleIdx][1]);
        }

        int intervalIdx = updateCheckCombo.getSelectionIndex();
        if (intervalIdx >= 0 && intervalIdx < UPDATE_INTERVALS.length)
        {
            String interval = UPDATE_INTERVALS[intervalIdx][1];
            boolean intervalChanged = !interval.equals(store.getString(PreferenceConstants.PREF_UPDATE_CHECK_INTERVAL));
            store.setValue(PreferenceConstants.PREF_UPDATE_CHECK_INTERVAL, interval);
            if (intervalChanged)
            {
                UpdateChecker.getInstance().scheduleCheck();
            }
        }

        int consentIdx = consentLevelCombo.getSelectionIndex();
        if (consentIdx >= 0 && consentIdx < CONSENT_LEVELS.length)
        {
            store.setValue(ToolPreferences.PREF_DESTRUCTIVE_CONSENT_LEVEL, CONSENT_LEVELS[consentIdx][1]);
        }
        store.setValue(ToolPreferences.PREF_DESTRUCTIVE_CONSENT_WAIT_SECONDS, consentWaitSpinner.getSelection());
    }

    /**
     * Resets all values to defaults.
     */
    public void performDefaults()
    {
        httpEnabledCheck.setSelection(PreferenceConstants.DEFAULT_HTTP_ENABLED);
        updateHttpVisibility();
        portSpinner.setSelection(PreferenceConstants.DEFAULT_PORT);
        autoStartCheck.setSelection(PreferenceConstants.DEFAULT_AUTO_START);
        allowedRootsText.setText(ToolPreferences.DEFAULT_ALLOWED_ROOTS);
        checksFolderText.setText(ToolPreferences.DEFAULT_CHECKS_FOLDER);
        plainTextCheck.setSelection(PreferenceConstants.DEFAULT_PLAIN_TEXT_MODE);
        allowUiNavigationCheck.setSelection(ToolPreferences.DEFAULT_ALLOW_UI_NAVIGATION);
        allowRemoteCheck.setSelection(PreferenceConstants.DEFAULT_ALLOW_REMOTE_ACCESS);
        authTokenText.setText(PreferenceConstants.DEFAULT_AUTH_TOKEN);
        enhanceNavigatorCheck.setSelection(PreferenceConstants.DEFAULT_ENHANCE_NAVIGATOR);
        showTagsCheck.setSelection(PreferenceConstants.DEFAULT_TAGS_SHOW_IN_NAVIGATOR);

        // Find index for default style
        for (int i = 0; i < TAG_STYLES.length; i++)
        {
            if (TAG_STYLES[i][1].equals(PreferenceConstants.DEFAULT_TAGS_DECORATION_STYLE))
            {
                tagStyleCombo.select(i);
                break;
            }
        }

        // Find index for default update interval
        for (int i = 0; i < UPDATE_INTERVALS.length; i++)
        {
            if (UPDATE_INTERVALS[i][1].equals(PreferenceConstants.DEFAULT_UPDATE_CHECK_INTERVAL))
            {
                updateCheckCombo.select(i);
                break;
            }
        }

        // Find index for default consent level
        for (int i = 0; i < CONSENT_LEVELS.length; i++)
        {
            if (CONSENT_LEVELS[i][1].equals(ToolPreferences.DEFAULT_DESTRUCTIVE_CONSENT_LEVEL))
            {
                consentLevelCombo.select(i);
                break;
            }
        }
        consentWaitSpinner.setSelection(ToolPreferences.DEFAULT_DESTRUCTIVE_CONSENT_WAIT_SECONDS);
    }

    /**
     * Returns the current port value from the UI.
     */
    public int getPort()
    {
        return portSpinner.getSelection();
    }

    /**
     * Returns the consent level currently SELECTED in the combo (the pending, not-yet-committed
     * value), so a sibling tab can react to the user's choice before {@link #performOk()} persists
     * it. Falls back to {@link ConsentSettingsService.Level#ASK_ALWAYS} when nothing is selected.
     */
    public ConsentSettingsService.Level getPendingConsentLevel()
    {
        int idx = consentLevelCombo.getSelectionIndex();
        if (idx >= 0 && idx < CONSENT_LEVELS.length)
        {
            return ConsentSettingsService.Level.fromPreferenceValue(CONSENT_LEVELS[idx][1]);
        }
        return ConsentSettingsService.Level.ASK_ALWAYS;
    }

    /**
     * Repaints everything that speaks for the LIVE server - the status line, the start/stop
     * buttons and the endpoint line.
     * <p>
     * The tab repaints itself on the start, stop and restart IT performs, but the preference page
     * restarts the server too (when tool enablement changed), and it does so AFTER this tab has
     * already saved and repainted. Everything derived from the live server is stale from that
     * moment: the port it reports, and the lockout warning, which would go on accusing a remote
     * listener that the restart has just replaced with a loopback one.
     * </p>
     */
    public void refreshServerState()
    {
        if (statusLabel == null || statusLabel.isDisposed())
        {
            return;
        }
        updateStatusLabel();
        updateButtons();
    }

    private void updateStatusLabel()
    {
        ServerRuntime server = ServerAccess.current();
        Shell shell = composite.getShell();
        if (server != null && server.isRunning())
        {
            httpEnablePending = false;
            statusLabel.setText(NLS.bind(Messages.GeneralTab_RunningOnPort, server.getPort()));
            statusLabel.setForeground(shell.getDisplay().getSystemColor(SWT.COLOR_DARK_GREEN));
        }
        else
        {
            statusLabel.setText(Messages.GeneralTab_Stopped);
            statusLabel.setForeground(shell.getDisplay().getSystemColor(SWT.COLOR_DARK_RED));
        }
    }

    private void updateButtons()
    {
        ServerRuntime server = ServerAccess.current();
        boolean running = server != null && server.isRunning();
        startButton.setEnabled(!running);
        stopButton.setEnabled(running);
        restartButton.setEnabled(running);
        // The endpoint speaks for the RUNNING port, so it changes meaning here too: this runs on
        // every start, stop and restart.
        updateConnectionState();
        updateEndpointLabel();
    }

    private void startServer(ServerLifecycleReason reason)
    {
        ServerRuntime server = ServerAccess.current();
        if (server == null)
        {
            return;
        }
        try
        {
            savePreferences();
            server.start(portSpinner.getSelection(), reason);
            updateStatusLabel();
            updateButtons();
        }
        catch (IOException e)
        {
            Log.error("Failed to start MCP Server", e); //$NON-NLS-1$
            MessageDialog.openError(composite.getShell(),
                Messages.GeneralTab_StartFailedTitle,
                NLS.bind(Messages.GeneralTab_StartFailedMessage, e.getMessage()));
        }
    }

    private void stopServer(ServerLifecycleReason reason)
    {
        ServerRuntime server = ServerAccess.current();
        if (server == null)
        {
            return;
        }
        try
        {
            server.stop(reason);
        }
        finally
        {
            refreshServerState();
        }
    }

    private void restartServer(ServerLifecycleReason reason)
    {
        ServerRuntime server = ServerAccess.current();
        if (server == null)
        {
            return;
        }
        try
        {
            savePreferences();
            server.restart(portSpinner.getSelection(), reason);
            updateStatusLabel();
            updateButtons();
        }
        catch (IOException e)
        {
            Log.error("Failed to restart MCP Server", e); //$NON-NLS-1$
            MessageDialog.openError(composite.getShell(),
                Messages.GeneralTab_RestartFailedTitle,
                NLS.bind(Messages.GeneralTab_RestartFailedMessage, e.getMessage()));
        }
    }

    /**
     * Creates an Image from the descriptor, sets it on the button, and tracks it for disposal.
     */
    private void setManagedImage(Button button, ImageDescriptor descriptor)
    {
        if (descriptor != null)
        {
            org.eclipse.swt.graphics.Image image = descriptor.createImage();
            button.setImage(image);
            managedImages.add(image);
        }
    }

    /**
     * Disposes all managed SWT images. Must be called when the tab is disposed.
     */
    public void dispose()
    {
        for (org.eclipse.swt.graphics.Image image : managedImages)
        {
            if (image != null && !image.isDisposed())
            {
                image.dispose();
            }
        }
        managedImages.clear();
    }

    private Label createHttpLabel(String text)
    {
        Label label = new Label(httpGroup, SWT.NONE);
        label.setText(text);
        return label;
    }

    private Label createLabel(String text)
    {
        Label label = new Label(composite, SWT.NONE);
        label.setText(text);
        return label;
    }
}
