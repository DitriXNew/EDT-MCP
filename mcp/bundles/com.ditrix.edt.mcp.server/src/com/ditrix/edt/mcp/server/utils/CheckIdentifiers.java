/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.eclipse.core.resources.IProject;

import com.e1c.g5.v8.dt.check.settings.CheckUid;
import com.e1c.g5.v8.dt.check.settings.ICheckDescription;
import com.e1c.g5.v8.dt.check.settings.ICheckRepository;

/** Canonical and shorthand identifiers for checks in the EDT repository. */
public final class CheckIdentifiers
{
    private CheckIdentifiers() { }

    /**
     * The MCP checkId|contributorId identifier, deliberately different from CheckUid.toString().
     * EDT stores bare checkId keys in .cset files, or contributorId|checkId on a collision.
     */
    public static String key(CheckUid uid)
    {
        return uid.getCheckId() + "|" + uid.getContributorId();
    }

    /** Resolve a registered pipe key, symbolic id, or project-local short UID. Without a project use the global registry. */
    public static CheckUid resolveUid(ICheckRepository repo, IProject project, String id)
    {
        if (id == null || id.isBlank())
        {
            throw new IllegalArgumentException("checkId is required; use project_checks list to find check ids.");
        }
        Map<CheckUid, ICheckDescription> descriptions = repo.getChecksWithDescriptions();
        int pipe = id.indexOf('|');
        if (pipe >= 0)
        {
            return checkByQualifiedId(id, descriptions, pipe);
        }
        return resolveUnqualified(repo, project, id, descriptions);
    }

    private static CheckUid resolveUnqualified(ICheckRepository repo, IProject project, String id,
        Map<CheckUid, ICheckDescription> descriptions)
    {
        Set<CheckUid> candidates = project == null
            ? descriptions.keySet().stream().filter(uid -> uid.getCheckId().equalsIgnoreCase(id)).collect(Collectors.toSet())
            : repo.getCheckUidForCheckId(id, project);
        if (candidates.size() > 1)
        {
            String choices = candidates.stream().map(CheckIdentifiers::key).sorted()
                .collect(Collectors.joining(", "));
            throw new IllegalArgumentException("Ambiguous checkId '" + id + "'; choose a checkId|contributorId: "
                + choices + ". Use project_checks list to inspect them.");
        }
        if (candidates.size() == 1)
        {
            return candidates.iterator().next();
        }
        CheckUid shortUid = project == null ? null : repo.getUidForShortUid(id, project);
        if (shortUid != null && descriptions.containsKey(shortUid))
        {
            return shortUid;
        }
        throw unknownCheck(id);
    }

    private static CheckUid checkByQualifiedId(String id, Map<CheckUid, ICheckDescription> descriptions, int pipe)
    {
        if (pipe > 0 && pipe < id.length() - 1 && id.indexOf('|', pipe + 1) < 0)
        {
            CheckUid uid = new CheckUid(id.substring(0, pipe), id.substring(pipe + 1));
            if (descriptions.containsKey(uid))
            {
                return uid;
            }
        }
        throw unknownCheck(id);
    }

    private static IllegalArgumentException unknownCheck(String id)
    {
        return new IllegalArgumentException("Unknown checkId '" + id
            + "'; use project_checks list to find a symbolic id, checkId|contributorId or shortUid.");
    }
}
