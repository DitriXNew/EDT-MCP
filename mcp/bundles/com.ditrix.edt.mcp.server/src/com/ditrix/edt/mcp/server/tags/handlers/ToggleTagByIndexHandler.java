/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.handlers;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import org.eclipse.core.commands.ExecutionEvent;
import org.eclipse.core.commands.ExecutionException;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.jface.viewers.IStructuredSelection;
import org.eclipse.ui.handlers.HandlerUtil;

import com.ditrix.edt.mcp.server.tags.TagConstants;
import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.navigator.NavigatorObjects;
import com.ditrix.edt.mcp.server.tags.model.Tag;

/**
 * Handler for toggling tags by index (1-10) via keyboard shortcuts.
 * 
 * <p>Keyboard shortcuts Ctrl+Alt+1 through Ctrl+Alt+0 toggle the 1st through 10th tag.
 * If the tag is already assigned to the object, it will be removed.
 * If not assigned, it will be added.</p>
 * 
 * <p>Supports multi-selection: all selected metadata objects will have the tag toggled.
 * If objects are from different projects, each object uses tags from its own project.</p>
 */
public class ToggleTagByIndexHandler extends AbstractTagHandler {
    
    @Override
    public Object execute(ExecutionEvent event) throws ExecutionException {
        String indexParam = event.getParameter(TagConstants.PARAM_TAG_INDEX);
        if (indexParam == null) {
            return null;
        }
        
        int tagIndex;
        try {
            tagIndex = Integer.parseInt(indexParam);
            // Convert 0 to 10 (Ctrl+Alt+0 = 10th tag)
            if (tagIndex == 0) {
                tagIndex = 10;
            }
        } catch (NumberFormatException e) {
            return null;
        }
        
        // Get all selected metadata objects
        ISelection selection = HandlerUtil.getCurrentSelection(event);
        if (!(selection instanceof IStructuredSelection ssel) || ssel.isEmpty()) {
            return null;
        }
        
        // Group selected objects by project
        List<ObjectInfo> objectsToProcess = collectObjectsToProcess(ssel);

        if (objectsToProcess.isEmpty()) {
            return null;
        }
        
        // Process each object
        TagService tagService = TagService.getInstance();
        for (ObjectInfo info : objectsToProcess) {
            List<Tag> projectTags = tagService.getTags(info.project());
            if (tagIndex > projectTags.size()) {
                // Not enough tags in this project, skip
                continue;
            }
            
            Tag targetTag = projectTags.get(tagIndex - 1);
            String tagName = targetTag.getName();
            
            // Check if already assigned
            Set<Tag> assignedTags = tagService.getObjectTags(info.project(), info.fqn());
            boolean isAssigned = assignedTags.stream()
                .anyMatch(t -> t.getName().equals(tagName));
            
            if (isAssigned) {
                tagService.unassignTag(info.project(), info.fqn(), tagName);
            } else {
                tagService.assignTag(info.project(), info.fqn(), tagName);
            }
        }
        
        return null;
    }

    /**
     * Collects the resolvable metadata objects from the current structured
     * selection, paired with their owning project. Behaviour is identical to the
     * inline grouping loop it replaces: same iteration order, same null/fqn
     * filtering, same resulting list.
     *
     * @param ssel the current structured selection
     * @return the (possibly empty) list of objects to process
     */
    private List<ObjectInfo> collectObjectsToProcess(IStructuredSelection ssel) {
        List<ObjectInfo> objectsToProcess = new ArrayList<>();
        for (Iterator<?> it = ssel.iterator(); it.hasNext();) {
            Object element = it.next();
            EObject mdObject = NavigatorObjects.extractMdObject(element);
            if (mdObject != null) {
                IProject project = NavigatorObjects.extractProjectFromElement(element);
                String fqn = NavigatorObjects.extractFqn(mdObject);
                if (project != null && fqn != null) {
                    objectsToProcess.add(new ObjectInfo(project, fqn));
                }
            }
        }
        return objectsToProcess;
    }

    /**
     * Record for storing object info during processing.
     */
    private record ObjectInfo(IProject project, String fqn) {}
}
