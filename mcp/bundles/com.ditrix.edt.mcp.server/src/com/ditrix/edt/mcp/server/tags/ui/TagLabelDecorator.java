/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tags.ui;

import java.util.Set;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.jface.util.IPropertyChangeListener;
import org.eclipse.jface.util.PropertyChangeEvent;
import org.eclipse.jface.viewers.IDecoration;
import org.eclipse.jface.viewers.ILabelProviderListener;
import org.eclipse.jface.viewers.ILightweightLabelDecorator;

import com.ditrix.edt.mcp.server.host.PluginState;
import com.ditrix.edt.mcp.server.settings.PreferenceConstants;
import com.ditrix.edt.mcp.server.tags.TagDecorationUtils;
import com.ditrix.edt.mcp.server.tags.TagService;
import com.ditrix.edt.mcp.server.tags.TagService.ITagChangeListener;
import com.ditrix.edt.mcp.server.navigator.NavigatorObjects;
import com.ditrix.edt.mcp.server.tags.model.Tag;

/**
 * Label decorator that shows tags assigned to metadata objects.
 * Tags are displayed as badges/suffixes next to the object name.
 *
 * <p>Uses {@link NavigatorObjects} for FQN and project extraction to avoid code duplication.</p>
 *
 * <p>Implements debouncing for refresh requests to avoid excessive updates
 * when multiple tag changes occur in quick succession.</p>
 */
public class TagLabelDecorator implements ILightweightLabelDecorator, ITagChangeListener, IPropertyChangeListener {
    private final TagService tagService;

    private final TagDecorationRefresh refresh = new TagDecorationRefresh();

    /**
     * Creates a new decorator.
     */
    public TagLabelDecorator() {
        this.tagService = TagService.getInstance();
        this.tagService.addTagChangeListener(this);
        PluginState.current().getPreferenceStore().addPropertyChangeListener(this);
    }

    @Override
    public void propertyChange(PropertyChangeEvent event) {
        String prop = event.getProperty();
        if (PreferenceConstants.PREF_TAGS_SHOW_IN_NAVIGATOR.equals(prop)
                || PreferenceConstants.PREF_TAGS_DECORATION_STYLE.equals(prop)) {
            refresh.schedule();
        }
    }

    @Override
    public void decorate(Object element, IDecoration decoration) {
        if (!isDecorationEnabled()) {
            return;
        }

        if (element instanceof EObject eobj) {
            IProject project = NavigatorObjects.extractProject(eobj);
            String fqn = NavigatorObjects.extractFqn(eobj);

            if (project != null && fqn != null) {
                Set<Tag> tags = tagService.getObjectTags(project, fqn);
                if (!tags.isEmpty()) {
                    String suffix = TagDecorationUtils.formatTags(tags, getDecorationStyle());
                    decoration.addSuffix(suffix);
                }
            }
        }
    }

    private boolean isDecorationEnabled() {
        IPreferenceStore store = PluginState.current().getPreferenceStore();
        return store.getBoolean(PreferenceConstants.PREF_TAGS_SHOW_IN_NAVIGATOR);
    }

    private String getDecorationStyle() {
        IPreferenceStore store = PluginState.current().getPreferenceStore();
        return store.getString(PreferenceConstants.PREF_TAGS_DECORATION_STYLE);
    }

    @Override
    public void onTagsChanged(IProject project) {
        refresh.schedule();
    }

    @Override
    public void onAssignmentsChanged(IProject project, String objectFqn) {
        refresh.schedule();
    }

    @Override
    public void addListener(ILabelProviderListener listener) {
        // Not needed for lightweight decorators
    }

    @Override
    public void removeListener(ILabelProviderListener listener) {
        // Not needed for lightweight decorators
    }

    @Override
    public boolean isLabelProperty(Object element, String property) {
        return false;
    }

    @Override
    public void dispose() {
        tagService.removeTagChangeListener(this);
        PluginState.current().getPreferenceStore().removePropertyChangeListener(this);
    }
}
