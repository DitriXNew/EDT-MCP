/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.List;
import java.util.function.BooleanSupplier;

import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.Role;
import com._1c.g5.v8.dt.rights.model.ObjectRight;
import com._1c.g5.v8.dt.rights.model.ObjectRights;
import com._1c.g5.v8.dt.rights.model.Right;
import com._1c.g5.v8.dt.rights.model.RightValue;
import com._1c.g5.v8.dt.rights.model.RoleDescription;
import com._1c.g5.v8.dt.rights.model.util.RightsModelUtil;
import com.ditrix.edt.mcp.server.protocol.ToolResult;

/** One object and right across the requested project's roles, inside the caller's BM read. */
public final class ObjectRightRoles
{
    private ObjectRightRoles() {}

    public static String read(String projectName, String fqn, String name, int limit, int offset,
        BooleanSupplier cancelled)
    {
        var resolved = ProjectContext.resolveMetadataRoot(projectName);
        if (!resolved.ok())
        {
            return resolved.errorJson();
        }
        if (resolved.scope().isExternalObjects())
        {
            return ToolResult.error("Project '" + projectName
                + "' holds external objects. Choose a configuration or extension with list_projects.").toJson();
        }
        var config = resolved.configuration();
        MdObject object = RoleRightsWriter.resolveObject(config, fqn);
        if (object == null || object.eIsProxy())
        {
            return ToolResult.error("Cannot resolve rights target '" + fqn
                + "'. Choose an object or member with get_metadata_objects.").toJson();
        }
        var infos = EdtAccess.editors().getRightInfosService();
        if (infos == null)
        {
            return ToolResult.error("EDT right information is unavailable. Wait for project loading and retry.").toJson();
        }
        Right right = RoleRightsWriter.resolveRight(infos, object, name);
        if (right == null)
        {
            return RoleRightsWriter.rightNotFound(infos, object, name, fqn);
        }
        return render(config.getRoles(), object, right, limit, offset, new BoundedJob.Deadline(10_000L), cancelled);
    }

    static String render(List<Role> roles, MdObject object, Right right, int limit, int offset,
        BoundedJob.Deadline deadline, BooleanSupplier cancelled)
    {
        int total = roles.size();
        StringBuilder text = new StringBuilder("## Roles for ").append(MetadataNodeResolver.addressOf(object))
            .append("\n\n**Roles:** ").append(total);
        if (offset >= total)
        {
            return text.append(total == 0 ? "\n\nNo roles in this project.\n"
                : "\n\nNo roles at offset=" + offset + ". Use a smaller offset.\n").toString();
        }
        int notice = text.length();
        text.append("\n\n").append(MarkdownUtils.tableHeader("Role", "Right", "Value", "From", "RLS"));
        int shown = 0;
        while (shown < limit && offset + shown < total)
        {
            if (cancelled.getAsBoolean())
            {
                return ToolResult.error("Role scan cancelled. Retry the same page with a smaller limit.").toJson();
            }
            if (shown > 0 && deadline.remainingMs() == 0)
            {
                break;
            }
            String row = row(roles.get(offset + shown), object, right);
            if (!Pagination.appendRow(text, row))
            {
                if (shown == 0)
                {
                    return ToolResult.error("Role at offset=" + offset
                        + " exceeds the output budget. Inspect it with get_metadata_details.").toJson();
                }
                break;
            }
            shown++;
        }
        return text.insert(notice, Pagination.pageNotice(offset, shown, total)).toString();
    }

    private static String row(Role role, MdObject object, Right right)
    {
        String roleFqn = MetadataNodeResolver.addressOf(role);
        if (!(role.getRights() instanceof RoleDescription matrix) || matrix.eIsProxy())
        {
            return MarkdownUtils.tableRow(roleFqn, right.getName(), "unknown", "matrix unavailable", "unknown");
        }
        ObjectRights rights = matrix.getRights().isEmpty() ? null
            : RightsModelUtil.filterObjectRightsByEObjectFastly(object, matrix);
        ObjectRight cell = rights == null ? null : RightsModelUtil.filterObjectRightByRight(right, rights.getRights());
        RightValue value = cell == null ? RightsModelUtil.getDefaultRightValue(object, role) : cell.getValue();
        String source = cell == null ? defaultSource(object, value) : "explicit row";
        String label = value == RightValue.PROVIDED ? "inherited" : RoleRightsReader.rightValueLabel(value);
        boolean restricted = cell != null && !cell.getRestrictionsByCondition().isEmpty();
        return MarkdownUtils.tableRow(roleFqn, right.getName(), label, source, restricted ? "yes" : "no");
    }

    private static String defaultSource(MdObject object, RightValue value)
    {
        if (RightsModelUtil.isAdoptedMdObject(object) || value == RightValue.PROVIDED)
        {
            return "adoption default";
        }
        return RightsModelUtil.useSetRightsForAttributesAndTabularSectionsByDefault(object)
            ? "set rights for attributes by default" : "set rights for new objects";
    }
}
