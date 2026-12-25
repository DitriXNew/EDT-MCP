/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.write;

import static com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.*;
import static com.ditrix.edt.mcp.server.tools.metadata.write.CreationModel.BmContext;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.dt.core.model.IModelObjectFactory;
import com._1c.g5.v8.dt.core.platform.IV8Project;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.HostKind;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.protocol.ToolResult;
import com.ditrix.edt.mcp.server.tools.metadata.write.CreateMetadataService.Session;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.MdNameNormalizer;
import com.ditrix.edt.mcp.server.utils.MetadataAutoSort;
import com.ditrix.edt.mcp.server.utils.MetadataLanguageUtils;
import com.ditrix.edt.mcp.server.utils.MetadataNodeResolver;
import com.ditrix.edt.mcp.server.utils.MetadataOrdering;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyApplier;
import com.ditrix.edt.mcp.server.utils.SubsystemUtils;

/** Creates a subsystem as a top object and links its parent by reference. */
final class CreateNestedSubsystem
{
    private final Session session;

    CreateNestedSubsystem(Session session)
    {
        this.session = session;
    }

    /**
     * The inputs of a NESTED-subsystem create, grouped so {@link #createNestedSubsystem} takes one
     * holder instead of a long argument list (the same shape {@link TopLevelRequest} has).
     */
    static final class NestedSubsystemRequest
    {
        final IProject project;
        final String projectName;
        final Configuration config;
        /** The address EXACTLY as requested (type-normalized); the well-formedness check needs the
         * raw text, which the trimmed {@link #chain} no longer carries. */
        final String normFqn;
        /** The parsed subsystem chain; the last entry is the node to create. */
        final String[] chain;
        final Props props;
        final boolean expectedNotExists;
        final MdNameNormalizer.Report normReport;

        NestedSubsystemRequest(IProject project, String projectName, Configuration config, // NOSONAR signature is inherent / public-or-test-contract; a parameter-object would not improve clarity
            String normFqn, String[] chain, Props props, boolean expectedNotExists,
            MdNameNormalizer.Report normReport)
        {
            this.project = project;
            this.projectName = projectName;
            this.config = config;
            this.normFqn = normFqn;
            this.chain = chain;
            this.props = props;
            this.expectedNotExists = expectedNotExists;
            this.normReport = normReport;
        }
    }

    /**
     * Creates a subsystem NESTED under another subsystem ({@code Subsystem.Sales.Subsystem.Orders},
     * at any depth).
     *
     * <p>Structurally this is a TOP-object create, not a member create, even though the address has
     * a member's shape: {@code Subsystem.subsystems} is a reference list rather than a containment,
     * and EDT stores every nested subsystem in its own {@code .mdo} under
     * {@code Subsystems/<Parent>/Subsystems/<Child>/} with a {@code parentSubsystem} back-reference.
     * So the new object is created by the EDT factory, {@code attachTopObject}-ed under the chain
     * FQN and only THEN referenced by its parent - the same order {@link CreateTopObject#createTopLevel} uses for a
     * configuration-level object.</p>
     *
     * <p>The attach FQN is derived from the PARENT's own {@code bmGetFqn()} inside the transaction,
     * never from the requested address: only the parent knows the stored spelling and casing of
     * every ancestor, and the requested address may carry Russian type tokens at any position
     * ({@code normalizeFqn} canonicalizes the leading token only).</p>
     *
     * @param req the grouped create inputs
     * @return the create-result JSON (success or a ready-to-return error)
     */
    Supplier<String> createNestedSubsystem(NestedSubsystemRequest req)
    {
        // FIRST, before anything reads the parsed chain: the chain is built from TRIMMED segments and
        // survives a stray trailing separator, so an address that reads differently from a well-formed
        // one would otherwise be acted on AS the well-formed one - ' Child ' stored as 'Child',
        // '...Child.' created as '...Child'. The identifier check below cannot see either, because by
        // then the name is already the trimmed one.
        String malformed = SubsystemUtils.malformedSegmentError(req.normFqn);
        if (malformed != null)
        {
            return () -> ToolResult.error(malformed).toJson();
        }
        final String name = req.chain[req.chain.length - 1];
        if (!CreationNames.isValidIdentifier(name))
        {
            return () -> CreationNames.invalidNameError(name);
        }

        int parentDepth = req.chain.length - 1;
        Subsystem parent = SubsystemUtils.resolveByPath(req.config, req.chain, parentDepth);
        if (parent == null)
        {
            String parentFqn = SubsystemUtils.chainFqn(req.chain, parentDepth);
            return () -> ToolResult.error("Parent subsystem not found: " + parentFqn //$NON-NLS-1$
                + ". A nested subsystem is created under an EXISTING parent, so create '" //$NON-NLS-1$
                + parentFqn + "' first (or fix the spelling). Use list_subsystems to see the " //$NON-NLS-1$
                + "subsystem tree." + MetadataNodeResolver.yoNotFoundHint(parentFqn)).toJson(); //$NON-NLS-1$
        }
        String requestedFqn = SubsystemUtils.chainFqn(req.chain, req.chain.length);
        if (SubsystemUtils.resolveByPath(req.config, req.chain, req.chain.length) != null)
        {
            return () -> CreationNames.duplicateError(requestedFqn, req.expectedNotExists);
        }

        return planSubsystemWrite(req, name, parent);
    }

    private Supplier<String> planSubsystemWrite(NestedSubsystemRequest req, String name,
        Subsystem parent)
    {
        final Map<String, String> synonyms;
        try
        {
            synonyms = req.props.synonyms.resolve((value, language, subject) ->
                MetadataLanguageUtils.resolveSynonymLanguage(req.config, value, language, subject));
        }
        catch (IllegalArgumentException e)
        {
            return () -> ToolResult.error(e.getMessage()).toJson();
        }

        BmContext bm = CreationModel.resolveBmContext(req.project, req.projectName);
        if (bm.hasError())
        {
            return () -> bm.error;
        }
        if (!(parent instanceof IBmObject))
        {
            return () -> ToolResult.error("Parent subsystem is not a BM object").toJson(); //$NON-NLS-1$
        }

        return writeSubsystem(req, name, parent, synonyms, bm);
    }

    private static List<String> missingLocales(Configuration config, Map<String, String> synonyms)
    {
        return CreationSynonyms.localesMissing(synonyms, present -> MetadataLanguageUtils.localesMissing(config, present));
    }

    private static boolean unusedLocale(Configuration config, Map<String, String> synonyms)
    {
        return CreationSynonyms.localeUnused(synonyms, code -> MetadataLanguageUtils.isDeclaredButUnused(config, code));
    }

    private static void linkSubsystem(Subsystem owner, Subsystem newObject, Integer insertPosition,
        MetadataAutoSort.Settings autosort)
    {
        // BOTH directions are written: the parent's 'subsystems' list and the child's
        // 'parentSubsystem'. They are two independent references (not an EMF eOpposite
        // pair), and EDT serializes BOTH - the parent lists the child by name, the child
        // names its parent by FQN - so setting only one leaves a half-linked pair on disk.
        owner.getSubsystems().add(newObject);
        EReference subsystems = MdClassPackage.Literals.SUBSYSTEM__SUBSYSTEMS;
        MetadataOrdering.positionCreated(owner, subsystems, newObject, insertPosition,
            autosort.forCollection(subsystems));
        newObject.setParentSubsystem(owner);
    }

    private static Subsystem transactionParent(IBmTransaction tx, long parentBmId)
    {
        EObject txParent = (EObject)tx.getObjectById(parentBmId);
        if (!(txParent instanceof Subsystem))
        {
            throw new IllegalStateException("Parent subsystem not found in transaction"); //$NON-NLS-1$
        }
        return (Subsystem)txParent;
    }

    private static Subsystem requireSubsystem(Object created, EClass eClass)
    {
        if (!(created instanceof Subsystem))
        {
            throw new IllegalStateException("the EDT factory cannot create a '" + eClass.getName() //$NON-NLS-1$
                + "' object"); //$NON-NLS-1$
        }
        return (Subsystem)created;
    }

    private Supplier<String> writeSubsystem(NestedSubsystemRequest req, String name,
        Subsystem parent, Map<String, String> synonyms, BmContext bm)
    {
        final long parentBmId = ((IBmObject)parent).bmGetId();
        final IModelObjectFactory factory = bm.factory;
        final Version version = bm.version;
        final IV8Project v8Project = bm.v8Project;
        final Props props = req.props;
        // The chain FQN's type token is the metamodel's own name for the class - the spelling EDT
        // serializes into 'parentSubsystem' - so the canonical address is read off the metamodel
        // rather than spelled out again here.
        final EClass eClass = MdClassPackage.Literals.SUBSYSTEM;
        final String[] createdFqnHolder = { null };
        final String[] parentFqnHolder = { null };
        final boolean headless = HostKind.current() == HostKind.HEADLESS;
        final List<String> missingSnapshot = headless ? missingLocales(req.config, synonyms) : null;
        final boolean unusedSnapshot = headless && unusedLocale(req.config, synonyms);
        return () -> {
            try
            {
                BmTransactions.<Void>write(bm.bmModel, "CreateNestedSubsystem", (tx, pm) -> //$NON-NLS-1$
                {
                    Subsystem owner = transactionParent(tx, parentBmId);
                    MetadataOrdering.validateInsertPosition(props.insertPosition, owner.getSubsystems().size());
                    String ownerFqn = ((IBmObject)owner).bmGetFqn();
                    Object created = CreationModel.newTopObject(factory, eClass, v8Project, name,
                        MemberTypeDefaults.typeProviderFor(eClass, version));
                    Subsystem newObject = requireSubsystem(created, eClass);
                    CreationFeatures.applyScalarProps(newObject, props, synonyms);
                    String childFqn = ownerFqn + "." + eClass.getName() + "." + name; //$NON-NLS-1$ //$NON-NLS-2$
                    tx.attachTopObject((IBmObject)newObject, childFqn);
                    linkSubsystem(owner, newObject, props.insertPosition, bm.autosort);
                    factory.fillDefaultReferences(newObject);
                    // The properties beyond synonym / comment, by modify_metadata's own writer, after the
                    // factory defaults they replace (issue #930).
                    MetadataPropertyApplier.applyChanges(newObject, props.writerChanges, tx, childFqn);
                    parentFqnHolder[0] = ownerFqn;
                    createdFqnHolder[0] = childFqn;
                    return null;
                });
            }
            catch (Exception e)
            {
                Log.error("Error creating nested subsystem", e); //$NON-NLS-1$
                return ToolResult.error("Failed to create object: " + Session.failure(e)).toJson(); //$NON-NLS-1$
            }

            // The PARENT .mdo has to be written too: it is what registers the child in its <subsystems>.
            // No Configuration.mdo here - a nested subsystem is not listed at configuration level.
            boolean persisted = BmTransactions.forceExportToDisk(req.project,
                Arrays.asList(createdFqnHolder[0], parentFqnHolder[0]));
            List<String> localesMissing = headless ? missingSnapshot : missingLocales(req.config, synonyms);
            boolean localeUnused = headless ? unusedSnapshot : unusedLocale(req.config, synonyms);
            return session.created(new SuccessInfo(createdFqnHolder[0], eClass, name, persisted, props,
                synonyms, localesMissing,
                localeUnused, null, req.normReport));
        };
    }
}
