/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.preferences;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.eclipse.jface.viewers.CheckboxTreeViewer;
import org.eclipse.jface.viewers.StructuredSelection;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Text;
import org.eclipse.swt.widgets.TreeItem;
import org.junit.Before;
import org.junit.Test;

import com.ditrix.edt.mcp.server.tools.IMcpTool;
import com.ditrix.edt.mcp.server.tools.WorkmateTools;

/** The search field of the real Tools tab: a flat list while it has text, the same tree after it is cleared. */
public class ToolsTabSearchTest extends ToolsTabWidgetTestSupport
{
    private CheckboxTreeViewer viewer;
    private Text search;
    private Set<String> disabled;

    @Before
    @SuppressWarnings("unchecked")
    public void findWidgets() throws Exception
    {
        viewer = (CheckboxTreeViewer)field("treeViewer");
        disabled = (Set<String>)field("disabledTools");
        search = Arrays.stream(viewer.getTree().getParent().getChildren())
            .filter(Text.class::isInstance).map(Text.class::cast).findFirst().orElseThrow();
        shell.setSize(900, 700);
        shell.layout(true, true);
    }

    @Test
    public void testTextRemovesTheGroupsAndClearingRestoresThem()
    {
        assertTrue("the field is above the tree", search.getBounds().y < viewer.getTree().getBounds().y);
        List<Object> groups = roots();
        viewer.setExpandedState(ToolGroup.DEBUG, true);
        viewer.setExpandedState(ToolGroup.GIT, true);
        Object[] expanded = viewer.getExpandedElements();

        for (String text : List.of("infobase", "INFOBASE"))
        {
            search.setText(text);
            List<Object> found = roots();
            assertTrue(found.toString(), found.containsAll(List.of("infobase_sessions", "infobase_extensions",
                "create_infobase", "delete_infobase", "set_infobase_credentials", "set_branch_infobase")));
            assertTrue(found.toString(), found.stream().allMatch(e -> e instanceof String s && s.contains("infobase")));
            assertEquals(found.stream().map(String.class::cast).sorted().toList(), found);
            assertRootsMatchTheState();
        }
        search.setText("no_such_tool");
        assertEquals(List.of(), roots());

        search.setText("");
        assertEquals(groups, roots());
        assertArrayEquals(expanded, viewer.getExpandedElements());
        assertTrue(disabled.contains("git"));
        for (String name : ToolGroup.GIT.getToolNames())
        {
            assertEquals(name, !disabled.contains(name), viewer.getChecked(name));
        }
        assertTrue("a group with one disabled tool is mixed again", viewer.getGrayed(ToolGroup.GIT));
        assertFalse(viewer.getGrayed(ToolGroup.DEBUG));
    }

    @Test
    public void testACheckboxChangedInTheListKeepsItsChangeAndTouchesNoOther() throws Exception
    {
        Set<String> expected = new HashSet<>(disabled);
        expected.add("set_branch_infobase");
        String count = ((Label)field("countLabel")).getText();
        search.setText("infobase");
        click("set_branch_infobase", false);
        assertEquals(expected, disabled);
        assertRootsMatchTheState();
        assertFalse(count.equals(((Label)field("countLabel")).getText()));

        search.setText("");
        assertEquals(expected, disabled);
        viewer.setExpandedState(ToolGroup.GIT, true);
        search.setText("x");
        search.setText("");
        assertFalse(viewer.getChecked("set_branch_infobase"));
        assertTrue(viewer.getChecked("list_git_branches"));
    }

    @Test
    public void testBulkActionsKeepActingOnEveryTool()
    {
        search.setText("infobase");
        tab.disableAllTools();
        assertTrue(disabled.contains("launch") && disabled.contains("set_branch_infobase"));
        assertRootsMatchTheState();
        tab.enableAllTools();
        assertEquals(Set.of(), disabled);
        assertRootsMatchTheState();
        tab.selectPreset(ToolPreset.ANALYSIS_ONLY);
        assertEquals(ToolPreset.ANALYSIS_ONLY.getDisabledTools(), disabled);
        assertRootsMatchTheState();
        tab.performDefaults();
        assertRootsMatchTheState();
    }

    @Test
    public void testASelectedToolShowsTheSameDetailsAndNeverExpandsAGroup() throws Exception
    {
        viewer.setExpandedState(ToolGroup.GIT, true);
        viewer.setSelection(new StructuredSelection("set_branch_infobase"));
        List<String> inTheTree = details();
        assertTrue(inTheTree.toString(), inTheTree.contains("set_branch_infobase"));
        viewer.setSelection(StructuredSelection.EMPTY);

        search.setText("infobase");
        viewer.setSelection(new StructuredSelection("set_branch_infobase"));
        assertEquals(inTheTree, details());
        search.setText("");
        assertEquals("an expanded group keeps the selection", inTheTree, details());
        assertEquals("set_branch_infobase", viewer.getStructuredSelection().getFirstElement());

        viewer.setSelection(StructuredSelection.EMPTY);
        viewer.setExpandedState(ToolGroup.GIT, false);
        search.setText("infobase");
        viewer.setSelection(new StructuredSelection("set_branch_infobase"));
        search.setText("");
        assertEquals(0, viewer.getExpandedElements().length);
        assertEquals(List.of(Messages.ToolsTab_SelectHint), details());
    }

    @Test
    public void testAGroupSelectedBeforeTheSearchIsSelectedAgain() throws Exception
    {
        viewer.setExpandedState(ToolGroup.GIT, true);
        assertRestored(ToolGroup.DEBUG, "infobase");
        assertRestored(ToolGroup.GIT, "no_such_tool");
    }

    @Test
    public void testANonMatchingToolSelectedBeforeTheSearchIsSelectedAgain() throws Exception
    {
        viewer.setExpandedState(ToolGroup.GIT, true);
        assertRestored("list_git_branches", "infobase");
    }

    @Test
    public void testASelectionMadeDuringTheSearchReplacesTheEarlierOne() throws Exception
    {
        viewer.setExpandedState(ToolGroup.GIT, true);
        viewer.setSelection(new StructuredSelection(ToolGroup.DEBUG));
        search.setText("infobase");
        viewer.setSelection(new StructuredSelection("set_branch_infobase"));
        search.setText("infobase_s");
        assertTrue("the selected tool no longer matches", viewer.getStructuredSelection().isEmpty());
        search.setText("");
        assertEquals("set_branch_infobase", viewer.getStructuredSelection().getFirstElement());

        viewer.setSelection(new StructuredSelection(ToolGroup.DEBUG));
        search.setText("infobase");
        viewer.setSelection(new StructuredSelection("create_infobase"));
        search.setText("");
        assertTrue("its group stays collapsed", viewer.getStructuredSelection().isEmpty());
        assertArrayEquals(new Object[] {ToolGroup.GIT}, viewer.getExpandedElements());
    }

    /** Selects the element in the tree, searches and clears: the same selection, details and expanded groups. */
    private void assertRestored(Object element, String text) throws Exception
    {
        viewer.setSelection(new StructuredSelection(element));
        List<String> before = details();
        Object[] expanded = viewer.getExpandedElements();
        search.setText(text);
        assertTrue(viewer.getStructuredSelection().isEmpty());
        search.setText("");
        assertEquals(element, viewer.getStructuredSelection().getFirstElement());
        assertEquals(before, details());
        assertArrayEquals(expanded, viewer.getExpandedElements());
    }

    @Test
    public void testWorkmateToolsAreFoundAndKeepTheirOptIn() throws Exception
    {
        search.setText("workmate_");
        assertEquals(List.of(), roots());
        tab.showWorkmateTools(new WorkmateTools(
            Map.of("workmate_Read", mock(IMcpTool.class), "workmate_Write", mock(IMcpTool.class)), "Available"));
        assertEquals("tools that arrive during a search are listed", List.of("workmate_Read", "workmate_Write"), roots());
        assertFalse(viewer.getChecked("workmate_Read"));
        click("workmate_Read", true);
        assertTrue(viewer.getChecked("workmate_Read"));
        assertFalse("one checked row must not enable the other", viewer.getChecked("workmate_Write"));
        assertTrue(((WorkmateSelection)field("workmate")).enabled());

        search.setText("");
        assertTrue(roots().contains(ToolGroup.WORKMATE));
        assertTrue(viewer.getChecked(ToolGroup.WORKMATE) && viewer.getGrayed(ToolGroup.WORKMATE));
        assertEquals(ToolPreset.CUSTOM.ordinal(), ((Combo)field("presetCombo")).getSelectionIndex());
    }

    @Test
    public void testEnterDoesNotReachTheDefaultButton()
    {
        Event enter = new Event();
        enter.detail = SWT.TRAVERSE_RETURN;
        enter.doit = true;
        search.notifyListeners(SWT.Traverse, enter);
        assertFalse(enter.doit);
        Event next = new Event();
        next.detail = SWT.TRAVERSE_TAB_NEXT;
        next.doit = true;
        search.notifyListeners(SWT.Traverse, next);
        assertTrue(next.doit);
    }

    /** Clicks a checkbox the way the platform reports it. */
    private void click(String toolName, boolean checked)
    {
        TreeItem item = Arrays.stream(viewer.getTree().getItems())
            .filter(root -> toolName.equals(root.getData())).findFirst().orElseThrow();
        item.setChecked(checked);
        Event event = new Event();
        event.item = item;
        event.detail = SWT.CHECK;
        viewer.getTree().notifyListeners(SWT.Selection, event);
    }

    private List<Object> roots()
    {
        return Arrays.stream(viewer.getTree().getItems()).map(TreeItem::getData).toList();
    }

    private void assertRootsMatchTheState()
    {
        assertTrue(viewer.getTree().getItemCount() > 0);
        for (TreeItem item : viewer.getTree().getItems())
        {
            assertEquals(item.getText(), !disabled.contains(item.getData()), item.getChecked());
            assertFalse(item.getText(), item.getGrayed());
            assertEquals(item.getText(), 0, item.getItemCount());
        }
    }

    private List<String> details() throws Exception
    {
        return Arrays.stream(((Composite)field("detailPanel")).getChildren())
            .map(child -> child instanceof Label label ? label.getText()
                : child instanceof Text text ? text.getText() : child.getClass().getSimpleName())
            .toList();
    }
}
