/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import org.eclipse.jface.preference.PreferenceStore;
import org.eclipse.jface.viewers.CheckboxTreeViewer;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Link;
import org.eclipse.swt.widgets.Shell;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.WorkmateTools;
import com.ditrix.edt.mcp.server.tools.registry.WorkmateToolCatalogue;
import com.ditrix.edt.mcp.server.utils.ConsentSettingsService;
import com.ditrix.edt.mcp.server.utils.DestructiveConsentGate;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway;
import com.ditrix.edt.mcp.server.Activator;

/** The Progressive disclosure checkbox on the real Tools tab: shown, pending until OK, reset by defaults. */
public class ToolsTabProgressiveDisclosureTest
{
    private PreferenceStore store;
    private Field plugin;
    private Object previousPlugin;
    private Display display;
    private boolean ownsDisplay;
    private Shell shell;
    private ToolsTab tab;

    @Before
    public void setUp() throws Exception
    {
        assumeTrue("SWT UI tests require Windows or an available display", //$NON-NLS-1$
            System.getProperty("os.name").startsWith("Windows") //$NON-NLS-1$ //$NON-NLS-2$
                || (System.getenv("DISPLAY") != null && !System.getenv("DISPLAY").isBlank()) //$NON-NLS-1$ //$NON-NLS-2$
                || (System.getenv("WAYLAND_DISPLAY") != null //$NON-NLS-1$
                    && !System.getenv("WAYLAND_DISPLAY").isBlank())); //$NON-NLS-1$
        store = new PreferenceStore();
        Activator activator = mock(Activator.class);
        when(activator.getPreferenceStore()).thenReturn(store);
        plugin = Activator.class.getDeclaredField("plugin"); //$NON-NLS-1$
        plugin.setAccessible(true);
        previousPlugin = plugin.get(null);
        plugin.set(null, activator);
        new PreferenceInitializer().initializeDefaultPreferences();
        display = Display.getCurrent();
        ownsDisplay = display == null;
        if (ownsDisplay)
        {
            display = new Display();
        }
        shell = new Shell(display);
        tab = new ToolsTab(shell);
    }

    @After
    public void tearDown() throws Exception
    {
        if (tab != null)
        {
            tab.dispose();
        }
        if (shell != null)
        {
            shell.dispose();
        }
        if (ownsDisplay && display != null)
        {
            display.dispose();
        }
        if (plugin != null)
        {
            plugin.set(null, previousPlugin);
        }
    }

    @Test
    public void workmateControlsFollowAvailabilityAndSaveOnlyOnOk() throws Exception
    {
        Button bulk = (Button) field("useWorkmate");
        Button group = (Button) field("unavailableGroup");
        var viewer = (CheckboxTreeViewer) field("treeViewer");
        tab.showWorkmateTools(WorkmateTools.empty("Workmate bundles are missing"));
        Link comparison = Arrays.stream(bulk.getParent().getChildren())
            .filter(Link.class::isInstance).map(Link.class::cast)
            .filter(link -> link.getText().contains("<a>What differs</a>")).findFirst().orElseThrow();
        assertTrue(comparison.getVisible() && comparison.getEnabled());
        assertFalse(bulk.getEnabled());
        assertTrue(group.getVisible());
        assertFalse(group.getEnabled());
        assertTrue(group.getText().contains("Workmate bundles are missing"));
        for (var item : viewer.getTree().getItems())
        {
            assertFalse(item.getData() == ToolGroup.WORKMATE);
        }

        tab.showWorkmateTools(new WorkmateTools(Map.of("workmate_Read", mock(IMcpTool.class)), "Available"));
        assertTrue(comparison.getVisible() && comparison.getEnabled());
        assertTrue(bulk.getEnabled());
        assertFalse(group.getVisible());
        viewer.setExpandedState(ToolGroup.WORKMATE, true);
        for (String name : WorkmateSelection.DUPLICATES)
        {
            viewer.setExpandedState(ToolGroup.getGroupForTool(name), true);
        }
        assertFalse(viewer.getChecked("workmate_Read"));
        var service = ToolSettingsService.getInstance();
        var before = service.getStoredDisabledTools();
        bulk.notifyListeners(SWT.Selection, new Event());
        assertTrue(viewer.getChecked("workmate_Read"));
        for (String name : WorkmateSelection.DUPLICATES)
        {
            assertFalse(name, viewer.getChecked(name));
        }
        assertTrue(bulk.getSelection());
        assertFalse(bulk.getGrayed());
        assertFalse(service.storedWorkmateEnabled());
        assertEquals(before, service.getStoredDisabledTools());
        tab.performOk();
        assertTrue(service.storedWorkmateEnabled());
        assertTrue(service.getStoredDisabledTools().containsAll(WorkmateSelection.DUPLICATES));
        bulk.notifyListeners(SWT.Selection, new Event());
        assertFalse(bulk.getSelection());
        assertFalse(viewer.getChecked("workmate_Read"));
        assertTrue(service.storedWorkmateEnabled());
        for (String name : WorkmateSelection.DUPLICATES)
        {
            assertTrue(name, viewer.getChecked(name));
        }
        tab.performOk();
        assertFalse(service.storedWorkmateEnabled());
        assertTrue(service.getStoredDisabledTools().contains("workmate_Read"));
        assertTrue(java.util.Collections.disjoint(service.getStoredDisabledTools(), WorkmateSelection.DUPLICATES));
    }

    @Test
    public void workmateApprovalAppliesOnlyToTheSelectedForwardedName() throws Exception
    {
        var settings = ConsentSettingsService.getInstance();
        settings.setLevel(ConsentSettingsService.Level.PER_TOOL);
        var denied = List.of("Execute", "JShell", "JShellSession", "JShellManual", "JShellReflection", "Fetch", "JGit");
        var gateway = new WorkmateGateway()
        {
            @Override public List<Specification> specifications()
            {
                return Stream.concat(denied.stream(), Stream.of("Read", "Write"))
                    .map(name -> new Specification(name, name, "{}")).toList();
            }
        };
        var snapshot = WorkmateToolCatalogue.discover(gateway, Set.of());
        for (String name : denied)
        {
            assertFalse(name, DestructiveConsentGate.isGated("workmate_" + name, snapshot.tools().keySet()));
        }
        tab.showWorkmateTools(snapshot);
        var viewer = (CheckboxTreeViewer) field("treeViewer");
        viewer.setExpandedState(ToolGroup.WORKMATE, true);
        var group = Arrays.stream(viewer.getTree().getItems())
            .filter(item -> item.getData() == ToolGroup.WORKMATE).findFirst().orElseThrow();
        assertEquals(List.of("workmate_Read", "workmate_Write"),
            Arrays.stream(group.getItems()).map(item -> item.getData()).toList());

        Button check = selectForConsent(viewer, "workmate_Read");
        assertTrue(check.getEnabled());
        assertFalse(check.getSelection());
        check.setSelection(true);
        check.notifyListeners(SWT.Selection, new Event());
        assertTrue(settings.getAllowedTools().isEmpty());
        tab.performOk();
        assertEquals(Set.of("workmate_Read"), settings.getAllowedTools());
        // Exercise the windowed policy after the shell probe, without an Eclipse workbench.
        var policy = DestructiveConsentGate.class.getDeclaredMethod("policyOutcome", String.class);
        policy.setAccessible(true);
        var gate = DestructiveConsentGate.getInstance();
        assertEquals("ALLOW", policy.invoke(gate, "workmate_Read").toString());
        assertEquals("PROMPT", policy.invoke(gate, "workmate_Write").toString());
        assertEquals("PROMPT", policy.invoke(gate, "ask_workmate").toString());

        tab.dispose();
        shell.dispose();
        shell = new Shell(display);
        tab = new ToolsTab(shell);
        tab.showWorkmateTools(snapshot);
        viewer = (CheckboxTreeViewer) field("treeViewer");
        viewer.setExpandedState(ToolGroup.WORKMATE, true);
        assertFalse(selectForConsent(viewer, "workmate_Write").getSelection());
        assertTrue(selectForConsent(viewer, "workmate_Read").getSelection());
    }

    private Button selectForConsent(CheckboxTreeViewer viewer, String name) throws Exception
    {
        viewer.setSelection(new StructuredSelection(name));
        var details = (Composite) field("detailPanel");
        return Arrays.stream(details.getChildren()).filter(Button.class::isInstance).map(Button.class::cast)
            .filter(button -> Messages.ToolsTab_AllowDestructive.equals(button.getText()))
            .findFirst().orElseThrow(() -> new AssertionError("Missing approval for " + name));
    }

    private Object field(String name) throws Exception
    {
        Field field = ToolsTab.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(tab);
    }

    @Test
    public void theCheckboxIsShownOffAndSavesOnlyOnOk() throws Exception
    {
        Button check = checkbox();
        assertNotNull(check);
        assertEquals(Messages.ToolsTab_ProgressiveDisclosure, check.getText());
        assertFalse("disclosure ships off", check.getSelection()); //$NON-NLS-1$

        check.setSelection(true);
        check.notifyListeners(SWT.Selection, new Event());
        assertFalse("a tick alone must not write preferences", //$NON-NLS-1$
            store.getBoolean(PreferenceConstants.PREF_PROGRESSIVE_DISCLOSURE));
        tab.performOk();
        assertTrue(store.getBoolean(PreferenceConstants.PREF_PROGRESSIVE_DISCLOSURE));

        tab.performDefaults();
        assertFalse("Restore Defaults unticks it", check.getSelection()); //$NON-NLS-1$
        tab.performOk();
        assertFalse(store.getBoolean(PreferenceConstants.PREF_PROGRESSIVE_DISCLOSURE));
    }

    @Test
    public void theCheckboxShowsTheStoredValue() throws Exception
    {
        tab.dispose();
        shell.dispose();
        store.setValue(PreferenceConstants.PREF_PROGRESSIVE_DISCLOSURE, true);
        shell = new Shell(display);
        tab = new ToolsTab(shell);
        assertTrue(checkbox().getSelection());
    }

    private Button checkbox() throws Exception
    {
        Field field = ToolsTab.class.getDeclaredField("progressiveDisclosureCheck"); //$NON-NLS-1$
        field.setAccessible(true);
        return (Button)field.get(tab);
    }
}
