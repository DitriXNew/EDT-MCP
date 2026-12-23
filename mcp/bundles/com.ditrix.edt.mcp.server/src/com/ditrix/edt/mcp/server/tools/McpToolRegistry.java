/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools;

import java.util.Collection;
import java.util.Comparator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.settings.ToolPolicy;
import com.ditrix.edt.mcp.server.tools.WorkmateTools.Forwarded;
import com.ditrix.edt.mcp.server.utils.WorkmateGateway;

/**
 * Registry for MCP tools.
 * Manages registration and lookup of tools by name.
 */
public class McpToolRegistry // NOSONAR intentional singleton (Eclipse service / getInstance); a single instance is by design
{
    private static final McpToolRegistry INSTANCE = new McpToolRegistry();

    /**
     * The live catalogue, REPLACED as a whole rather than emptied and refilled.
     * <p>
     * Readers - {@code tools/list}, {@code tools/call} and the in-process bridge - run
     * concurrently with a server restart, which re-registers every tool. Refilling in place
     * would let them observe an empty or half-populated catalogue and report an existing tool
     * as unknown, so a bulk update publishes a finished map instead: every reader sees either
     * the whole previous catalogue or the whole new one.
     */
    private record Publication(Map<String, IMcpTool> builtIns,
        Function<Set<String>, WorkmateTools> discovery) {}

    private final AtomicReference<Publication> tools =
        new AtomicReference<>(new Publication(new ConcurrentHashMap<>(), null));

    public WorkmateTools workmate()
    {
        return workmate(tools.get());
    }

    private WorkmateTools workmate(Publication publication)
    {
        if (!policy().workmateEnabled())
        {
            return WorkmateTools.empty("Disabled. Enable Workmate in MCP Server > Tools.");
        }
        return discoverWorkmate(publication);
    }

    /** Preview the available checkboxes before opt-in. Does not publish or enable any tool. */
    public WorkmateTools workmateForPreferences()
    {
        return discoverWorkmate(tools.get());
    }

    private static WorkmateTools discoverWorkmate(Publication publication)
    {
        return publication.discovery() == null
            ? WorkmateTools.empty("Workmate registry unavailable. Start the server and reopen preferences.")
            : publication.discovery().apply(publication.builtIns().keySet());
    }

    // A bare registry has no preference store. The registrar binds the live policy before
    // publishing the built-ins, including when the bridge starts without an HTTP listener.
    private final AtomicReference<ToolPolicy> currentPolicy = new AtomicReference<>(new ToolPolicy()
    {
        @Override public Set<String> getDisabledTools() { return Set.copyOf(DEFAULT_DISABLED); }
        @Override public boolean storedProgressiveDisclosure() { return false; }
    });

    /** Binds the settings source, without resolving the launch preset or reading the store. */
    public void setPolicy(ToolPolicy policy)
    {
        currentPolicy.set(java.util.Objects.requireNonNull(policy));
    }

    ToolPolicy policy()
    {
        return currentPolicy.get();
    }

    private McpToolRegistry()
    {
        // Private constructor for singleton
    }
    
    /**
     * Returns the singleton instance.
     * 
     * @return registry instance
     */
    public static McpToolRegistry getInstance()
    {
        return INSTANCE;
    }
    
    /**
     * Registers a tool.
     * 
     * @param tool the tool to register
     */
    public void register(IMcpTool tool)
    {
        if (tool == null || tool.getName() == null)
        {
            return;
        }
        tools.get().builtIns().put(tool.getName(), tool);
        Log.info("Registered MCP tool: " + tool.getName()); //$NON-NLS-1$
    }

    /**
     * Replaces the whole catalogue in one step.
     * <p>
     * This is what a (re)start must use instead of {@link #clear()} followed by
     * {@link #register(IMcpTool)} per tool: a concurrent {@code tools/list} would otherwise
     * see the gap between the two and answer with a partial catalogue, and a concurrent
     * {@code tools/call} would report a tool that exists as unknown.
     *
     * @param replacement the tools to publish; {@code null} entries and unnamed tools are
     *            ignored, a {@code null} collection empties the registry
     */
    public void replaceAll(Collection<IMcpTool> replacement)
    {
        replaceAll(replacement, null);
    }

    public void replaceAll(Collection<IMcpTool> replacement,
        Function<Set<String>, WorkmateTools> discovery)
    {
        Map<String, IMcpTool> published = new ConcurrentHashMap<>();
        if (replacement != null)
        {
            for (IMcpTool tool : replacement)
            {
                if (tool == null || tool.getName() == null)
                {
                    continue;
                }
                published.put(tool.getName(), tool);
                Log.info("Registered MCP tool: " + tool.getName()); //$NON-NLS-1$
            }
        }
        // The single point where readers switch over, and they switch over completely.
        tools.set(new Publication(published, discovery));
    }

    /**
     * Returns a tool by name.
     * 
     * @param name the tool name (may be null)
     * @return tool or null if not found
     */
    public IMcpTool getTool(String name)
    {
        Publication current = tools.get();
        IMcpTool builtIn = name == null ? null : current.builtIns().get(name);
        return builtIn == null && WorkmateGateway.forwarded(name) ? workmate(current).tools().get(name) : builtIn;
    }
    
    /**
     * Unregisters a tool by name.
     *
     * @param name the tool name to remove
     */
    public void unregister(String name)
    {
        if (name != null)
        {
            tools.get().builtIns().remove(name);
        }
    }

    /**
     * Returns all registered tools (regardless of enablement state), sorted by name.
     *
     * @return an unmodifiable snapshot of all tools in ascending name order
     */
    public Collection<IMcpTool> getAllTools()
    {
        Publication current = tools.get();
        return java.util.stream.Stream.concat(current.builtIns().values().stream(),
            workmate(current).tools().values().stream())
            .sorted(Comparator.comparing(IMcpTool::getName))
            .collect(Collectors.toUnmodifiableList());
    }

    /**
     * Returns every tool on the headless host; windowed enablement follows the current policy.
     * This is the method used by the MCP protocol handler to determine
     * which tools are exposed to clients.
     *
     * @return an unmodifiable snapshot of enabled tools in ascending name order
     */
    public Collection<IMcpTool> getEnabledTools()
    {
        Set<String> disabled = HostKind.current() == HostKind.HEADLESS ? Set.of() : policy().getDisabledTools();
        var all = getAllTools();
        Set<String> excluded = all.stream().anyMatch(Forwarded.class::isInstance)
            ? policy().workmateDisabledTools() : Set.of();
        return all.stream()
            .filter(tool -> !(tool instanceof Forwarded ? excluded : disabled).contains(tool.getName()))
            .collect(Collectors.toUnmodifiableList());
    }

    /**
     * Returns the tools VISIBLE in {@code tools/list} (and {@code resources/list}).
     * <p>
     * When progressive tool disclosure is off (the default) this is exactly
     * {@link #getEnabledTools()} — no behavior change. When it is on, the result is
     * further narrowed to tools whose {@link Toolsets toolset} is currently visible
     * ({@link Toolsets#CORE} plus the toolsets the calling client revealed via {@code enable_toolset},
     * see {@link ToolsetState}), shrinking the always-loaded surface. Visibility
     * never affects callability: a hidden tool is still registered and can be called
     * by name (the protocol handler gates calls on {@link #isToolEnabled} only).
     *
     * @return an unmodifiable snapshot of visible tools in ascending name order
     */
    public Collection<IMcpTool> getVisibleTools()
    {
        Collection<IMcpTool> enabled = getEnabledTools().stream()
            .filter(tool -> HostToolCapabilities.availableOnCurrentHost(tool.getName()))
            .collect(Collectors.toUnmodifiableList());
        if (HostKind.current() == HostKind.HEADLESS || !Toolsets.isProgressiveDisclosureEnabled())
        {
            return enabled;
        }
        ToolsetState state = ToolsetState.current();
        return enabled.stream()
            .filter(tool -> state.isVisible(Toolsets.toolsetOf(tool.getName())))
            .collect(Collectors.toUnmodifiableList());
    }

    /**
     * Checks whether a registered tool is currently enabled.
     *
     * @param name the tool name
     * @return true if the tool is registered and enabled
     */
    public boolean isToolEnabled(String name)
    {
        if (name == null)
        {
            return false;
        }
        return enabled(getTool(name));
    }

    public boolean enabled(IMcpTool tool)
    {
        if (tool instanceof Forwarded)
        {
            return policy().workmateEnabled() && !policy().workmateDisabledTools().contains(tool.getName());
        }
        return tool != null
            && (HostKind.current() == HostKind.HEADLESS
                || !policy().getDisabledTools().contains(tool.getName()));
    }
    
    /**
     * Returns the number of registered tools.
     * 
     * @return tool count
     */
    public int getToolCount()
    {
        return getAllTools().size();
    }
    
    /**
     * Clears all registered tools.
     * <p>
     * To REPLACE the catalogue use {@link #replaceAll(Collection)}: clearing and re-registering
     * exposes the empty state in between.
     */
    public void clear()
    {
        tools.set(new Publication(new ConcurrentHashMap<>(), null));
    }
}
