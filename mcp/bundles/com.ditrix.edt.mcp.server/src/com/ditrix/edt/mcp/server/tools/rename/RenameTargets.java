/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringProblem;
import com._1c.g5.v8.dt.refactoring.core.RefactoringStatus;
import com.ditrix.edt.mcp.server.utils.BmObjectAddress;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataScope;
import com.ditrix.edt.mcp.server.utils.MetadataTypeUtils;
import com.ditrix.edt.mcp.server.utils.ProjectContext;
import com.ditrix.edt.mcp.server.utils.ReadToolExecution;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;
import com.ditrix.edt.mcp.server.utils.VendorSupportGuard;

/** Resolves metadata members, reports ambiguous targets and checks support locks. */
final class RenameTargets
{
    private RenameTargets()
    {
    }

    /**
     * The vendor-support refusal of renaming {@code objectFqn}, judged before any refactoring exists
     * (#642): the object the address names is asked like any changed object, with the shared guard's
     * {@link VendorSupportGuard.Intent#RENAME}. That intent leaves a configuration ROOT address unjudged:
     * this tool cannot address the root (it answers "not found" for it), so the root's lock is never the
     * reason a rename of it fails (issue #741). Package-visible for tests.
     *
     * @param scope the project's resolution root
     * @param objectFqn the normalized FQN of the rename target
     * @return the refusal message, or {@code null} when the rename may go on to its own checks
     */
    static String vendorSupportRefusal(MetadataScope scope, String objectFqn)
    {
        return ReadToolExecution.readOnHost(scope.project(), "Check rename support",
            () -> VendorSupportGuard.refusalForFqn(com.ditrix.edt.mcp.server.host.HostKind.current()
                == com.ditrix.edt.mcp.server.host.HostKind.HEADLESS && scope.project() != null
                ? ProjectContext.of(scope.project().getName()).resolveMetadataRootInTransaction().scope() : scope,
                objectFqn, VendorSupportGuard.Intent.RENAME));
    }

    /**
     * The refusal for a rename whose cascade would update references inside objects vendor support
     * locks: EDT's rename records those as {@link com._1c.g5.v8.dt.refactoring.core.EditingForbiddenProblem}
     * and still performs the edit, so the tool refuses before preview or perform (#642).
     *
     * @param objectFqn the renamed object's FQN
     * @param refactorings the prepared refactorings
     * @return the refusal message, or {@code null} when no problem is a support lock
     */
    static String supportLockRefusal(String objectFqn, Collection<IRefactoring> refactorings)
    {
        Set<String> locked = new java.util.LinkedHashSet<>();
        for (IRefactoring refactoring : refactorings)
        {
            RefactoringStatus status = refactoring.getStatus();
            Collection<IRefactoringProblem> problems = status == null ? null : status.getProblems();
            if (problems == null)
            {
                continue;
            }
            for (IRefactoringProblem problem : problems)
            {
                if (VendorSupportGuard.isSupportLockProblem(problem))
                {
                    locked.add(lockedObjectLabel(problem));
                }
            }
        }
        return locked.isEmpty() ? null
            : VendorSupportGuard.cascadeRefusal(objectFqn, "renamed", //$NON-NLS-1$
                "the rename would update references inside", new ArrayList<>(locked)); //$NON-NLS-1$
    }

    /** The owner and local child label for a support lock, or the generic label without an owner. */
    private static String lockedObjectLabel(IRefactoringProblem problem)
    {
        try
        {
            if (problem.getObject() instanceof IBmObject object && BmObjectAddress.topFqnOrNull(object) != null)
            {
                String label = BmObjectAddress.labelOrNull(object);
                if (label != null)
                {
                    return label;
                }
            }
        }
        catch (RuntimeException e) // NOSONAR a label only
        {
            // fall through to the generic label
        }
        return "an object EDT could not name"; //$NON-NLS-1$
    }

    /**
     * The most specific message in {@code e}'s cause chain - the deepest non-empty one - so a
     * generic wrapper does not hide what the platform actually said. Falls back to the exception's
     * simple type name when nothing in the chain carries a message.
     */
    static String causeMessage(Throwable e)
    {
        String message = null;
        Throwable current = e;
        int depth = 0;
        while (current != null && depth < 10)
        {
            if (current.getMessage() != null && !current.getMessage().isEmpty())
            {
                message = current.getMessage();
            }
            current = current.getCause();
            depth++;
        }
        return message != null ? message : e.getClass().getSimpleName();
    }

    /**
     * Resolves the object a rename addresses through the ONE shared resolver every other metadata
     * tool uses ({@link MetadataNodeResolver#resolveAddress}), exactly - no yo retry, as before: a top
     * object ({@code Catalog.Products}), any member its grammar has a kind token for
     * ({@code ...Attribute.X}, {@code ...TabularSection.T.Attribute.X}, {@code ...Command.C},
     * {@code ...Template.T}, {@code Enum.E.EnumValue.V}, ...), an owned form OBJECT
     * ({@code Catalog.X.Form.F}) and a subsystem by its chain. EDT's
     * {@code createMdObjectRenameRefactoring} takes any {@link MdObject} - it is what EDT's own Name
     * editor calls for every metadata object - so the kinds a rename accepts are the kinds this
     * resolver addresses, with no second list to keep in step (issue #994). An address with an odd
     * number of segments ({@code Catalog.X.Attribute}) names nothing: it never falls back to its owner.
     *
     * @param scope the resolution root (may be {@code null})
     * @param fqn the normalized FQN (may be {@code null})
     * @return the object, or {@code null} when the address names nothing in this root
     */
    static MdObject resolveTarget(MetadataScope scope, String fqn)
    {
        // An empty segment ('Catalog.X.Form.F.', 'Catalog..X') is malformed: the shared parser's split
        // drops a trailing one, so without this a cascading write would run on the shorter address.
        // A padded segment ('Subsystem. Sales ') is malformed too: the subsystem lookup trims every
        // name, so it would rename 'Sales' for an address that does not spell it - the other subsystem
        // writes refuse the same shape (SubsystemUtils.malformedSegmentError).
        if (fqn == null || hasEmptySegment(fqn) || paddedSegment(fqn) != null)
        {
            return null;
        }
        return MetadataNodeResolver.resolveAddress(scope, fqn, false);
    }

    /** The first segment of {@code fqn} with whitespace at either end, or {@code null}. */
    static String paddedSegment(String fqn)
    {
        for (String part : fqn.split("\\.", -1)) //$NON-NLS-1$
        {
            if (!part.equals(part.trim()))
            {
                return part;
            }
        }
        return null;
    }

    static boolean hasEmptySegment(String fqn)
    {
        for (String part : fqn.split("\\.", -1)) //$NON-NLS-1$
        {
            if (part.isEmpty())
            {
                return true;
            }
        }
        return false;
    }

    /**
     * The refusal when {@code newName} is already the Name of another object the address grammar puts
     * at the same place - the target's address with its last segment replaced resolves to a different
     * object (a sibling member of the same kind, a top object of the same type, a nested subsystem of the
     * same parent, a form of the same owner), letter case ignored as 1C does - or {@code null}. EDT's
     * rename operation sets the Name without such a check, so a confirm would leave two members of one
     * name and rewrite references to an ambiguous one. A rename that only changes the letter case of the
     * target's own name is not a clash. Reads the model: call it inside a read boundary.
     *
     * @param scope the resolution root
     * @param fqn the normalized address of the target (resolved by {@link #resolveTarget})
     * @param target the resolved target
     * @param newName the requested new Name
     * @return the refusal message, or {@code null}
     */
    static String nameClashRefusal(MetadataScope scope, String fqn, MdObject target, String newName)
    {
        int dot = fqn.lastIndexOf('.');
        if (dot < 0 || newName == null)
        {
            return null;
        }
        MdObject other = resolveTarget(scope, fqn.substring(0, dot + 1) + newName);
        if (other == null || other == target)
        {
            return null;
        }
        return "Cannot rename '" + fqn + "' to '" + newName + "': '" + fqn.substring(0, dot + 1) //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            + other.getName() + "' already exists (names are compared ignoring letter case). Choose another " //$NON-NLS-1$
            + "name. Nothing was renamed."; //$NON-NLS-1$
    }

    /**
     * The "Object not found" refusal for an address {@link #resolveTarget} resolved to nothing. It
     * states the accepted shapes; for an address with an odd number of segments it says so, and when
     * the OWNER of a member address exists it names the member kinds that owner really has, so a
     * caller can tell a misspelled kind from a missing member. Reads the model: call it inside the
     * read boundary the resolution ran in.
     *
     * @param scope the resolution root (may be {@code null})
     * @param fqn the normalized FQN that resolved to nothing (not {@code null})
     * @return the message, never {@code null}
     */
    /** Appended to a rename address that names nothing: a BSL method is not a metadata object. */
    static final String BSL_METHOD_HINT = " This tool renames metadata objects, their members and form " //$NON-NLS-1$
        + "elements. A BSL method is renamed in the code instead: list its callers with " //$NON-NLS-1$
        + "get_method_call_hierarchy, find every module with search_in_code, then run write_module_source " //$NON-NLS-1$
        + "mode=replaceAll in each module."; //$NON-NLS-1$

    static String notFoundMessage(MetadataScope scope, String fqn)
    {
        String malformed = MetadataRenameService.malformedAddressRefusal(fqn);
        if (malformed != null)
        {
            return malformed;
        }
        String unknownType = MetadataTypeUtils.unknownTypeTokenReason(fqn);
        if (unknownType != null)
        {
            return "Cannot rename '" + fqn + "'. " + unknownType + "." + BSL_METHOD_HINT; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        if (SubsystemUtils.parseSubsystemPath(fqn) != null)
        {
            // A subsystem chain is no containment path: its "owner" has no member kinds to name.
            return "Object not found: " + fqn + ". " + SubsystemUtils.addressingHint() + "."; //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }
        StringBuilder sb = new StringBuilder("Object not found: ").append(fqn).append(". ") //$NON-NLS-1$ //$NON-NLS-2$
            .append("Check the FQN format: 'Type.Name' for a top object (e.g. 'Catalog.Products'), ") //$NON-NLS-1$
            .append("'Type.Name.Kind.Name' for a member (e.g. 'Document.Order.Attribute.Amount', ") //$NON-NLS-1$
            .append("'DataProcessor.Import.Command.Open', 'Catalog.Products.Form.ItemForm', ") //$NON-NLS-1$
            .append("'Catalog.Products.Template.Label', 'Enum.Status.EnumValue.Open'). ") //$NON-NLS-1$
            .append("A managed-form ELEMENT is addressed through its form instead: ") //$NON-NLS-1$
            .append("'Type.Object.Form.FormName.<Kind>.Name' or 'CommonForm.FormName.<Kind>.Name', ") //$NON-NLS-1$
            .append("Kind = Attribute / Command / Parameter / Field / Button / Group / Decoration / Table ") //$NON-NLS-1$
            .append("(an attribute column as '...Attribute.AttrName.Column.ColName' or ") //$NON-NLS-1$
            .append("'...Attribute.AttrName.Column.TabularSection.ColName')."); //$NON-NLS-1$
        String[] parts = fqn.split("\\."); //$NON-NLS-1$
        if (parts.length > 2 && !MetadataNodeResolver.isValidArity(parts.length))
        {
            sb.append(" The address has an odd number of segments: every kind token ('") //$NON-NLS-1$
                .append(parts[parts.length - 1])
                .append("') must be followed by a name."); //$NON-NLS-1$
            return sb.append(BSL_METHOD_HINT).toString();
        }
        if (parts.length >= 4)
        {
            appendOwnerHint(scope, parts, sb);
        }
        return sb.append(BSL_METHOD_HINT).toString();
    }

    private static void appendOwnerHint(MetadataScope scope, String[] parts, StringBuilder sb)
    {
        String ownerFqn = String.join(".", java.util.Arrays.copyOf(parts, parts.length - 2)); //$NON-NLS-1$
        MdObject owner = resolveTarget(scope, ownerFqn);
        if (owner != null)
        {
            List<String> kinds = new ArrayList<>(MetadataNodeResolver.childKindsFor(owner));
            if (parts.length == 4 && owner.eClass().getEStructuralFeature("forms") != null) //$NON-NLS-1$
            {
                kinds.add("Form"); //$NON-NLS-1$
            }
            sb.append(" '").append(ownerFqn).append("' exists; its member kinds: ") //$NON-NLS-1$ //$NON-NLS-2$
                .append(kinds.isEmpty() ? "none" : String.join(", ", kinds)) //$NON-NLS-1$ //$NON-NLS-2$
                .append(". List its members with get_metadata_details on '").append(ownerFqn) //$NON-NLS-1$
                .append("'."); //$NON-NLS-1$
        }
    }
}
