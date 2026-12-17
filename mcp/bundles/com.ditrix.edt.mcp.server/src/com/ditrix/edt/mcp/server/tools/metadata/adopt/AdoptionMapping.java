/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.metadata.adopt;


import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com._1c.g5.v8.bm.core.IBmObject;
import com._1c.g5.v8.bm.core.IBmTransaction;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ExtensionRootBuilder;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;

public final class AdoptionMapping
{
    private AdoptionMapping() { }

    /**
     * What a call's mapping note is judged with besides the copy: the extension's model, where the copy is read
     * ({@link AdoptionMapping#carriesBaseLink}), the platform version and the root's flag, read before the
     * adoption as EDT's copier reads it. The two paths differ only in the copy's history.
     */
    public static final class MappingEvidence
    {
        private final String extName;
        private final IBmModel extensionModel;
        private final Version version;
        private final Boolean keepsMappingByIds;

        /**
         * @param extName the extension project's name
         * @param extensionModel the extension project's model, or {@code null} when it is not available
         * @param version the extension's platform version, or {@code null}
         * @param keepsMappingByIds the root's flag ({@link AdoptionMapping#keepsMappingByIds}), or {@code null}
         *     when it could not be read
         */
        public MappingEvidence(String extName, IBmModel extensionModel, Version version, Boolean keepsMappingByIds)
        {
            this.extName = extName;
            this.extensionModel = extensionModel;
            this.version = version;
            this.keepsMappingByIds = keepsMappingByIds;
        }

        /**
         * @param copy the copy that was already there ('alreadyAdopted'), or {@code null}
         * @return its note, or {@code null}
         */
        public String forEarlierCopy(EObject copy)
        {
            return mappingNote(extName, extensionModel, copy, version, keepsMappingByIds, true);
        }

        /**
         * @param copyId the stored identity captured during this call's adoption, or {@code null}
         * @return its note, or {@code null}
         */
        public String forNewCopy(Long copyId)
        {
            Boolean linked = copyId == null ? null : readCopyLink(extensionModel, tx -> tx.getObjectById(copyId));
            return byNameMappingNote(extName, linked, version, keepsMappingByIds, false);
        }
    }

    /**
     * Why an adopted copy is mapped to its base object by NAME, or {@code null} when it is mapped by ID - or when that
     * cannot be told. The COPY decides, not the root's flag: EDT links an adopted object to its base object by ID only
     * through the {@code extendedConfigurationObject} link its copier writes at adoption, and only when, at that
     * moment, the platform version is above 8.3.14 ({@link ExtensionRootBuilder#versionMapsByNameOnly}) and the
     * extension ROOT keeps mapping by IDs; nothing in EDT adds the link later, and EDT's own rename of a base object
     * carries along exactly the counterpart whose link names it ({@code MdRefactoringService.getAdoptedCounterpart}).
     * So a copy with the link gets no note whatever the root's flag says now, a copy without one gets the note
     * whatever it says now, and a copy that could not be read gets none - an unknown fact is never blamed (what counts
     * as the link, and what that leaves out, is at {@link #carriesBaseLink}). The flag and the version only name the
     * reason: for a copy adopted by this call they are the ones its adoption ran under, for an earlier copy they are
     * read now, so they are named as the likely reason, and when neither holds the copy is said to have most likely
     * been adopted while the extension mapped by name - inferred, not known: such a copy also comes from an XML import
     * of an extension exported without IDs, or from a platform version raised after the adoption. A change is advised
     * only for a reason that has one: turning the flag on (or recreating the extension) only when the version does not
     * already decide, since a recreated extension keeps its base's version; an earlier copy with neither reason gets no
     * advice, as EDT adds no link to an existing copy.
     *
     * @param extName the extension project's name
     * @param copyLinked whether the adopted copy carries the link, or {@code null} when the copy could not be read
     * @param version the extension's platform version - the one EDT adopts with - or {@code null}
     * @param keepsMappingByIds the root's {@code keepMappingToExtendedConfigurationObjectsByIDs}, or
     *     {@code null} when it could not be read
     * @param adoptedEarlier {@code true} for a copy that was already there ('alreadyAdopted'), {@code false} for one
     *     this call adopted
     * @return the note, or {@code null}
     */
    public static String byNameMappingNote(String extName, Boolean copyLinked, Version version, Boolean keepsMappingByIds, // NOSONAR the copy's fact, the two reasons and the path, one each
        boolean adoptedEarlier)
    {
        if (!Boolean.FALSE.equals(copyLinked))
        {
            return null;
        }
        boolean flagOff = Boolean.FALSE.equals(keepsMappingByIds);
        boolean versionTooOld = ExtensionRootBuilder.versionMapsByNameOnly(version);
        List<String> reasons = new ArrayList<>(2);
        if (flagOff)
        {
            reasons.add("the root's keepMappingToExtendedConfigurationObjectsByIDs is false"); //$NON-NLS-1$
        }
        if (versionTooOld)
        {
            reasons.add("the extension's platform version is " + version); //$NON-NLS-1$
        }
        StringBuilder note = new StringBuilder("The adopted copy in extension '").append(extName) //$NON-NLS-1$
            .append("' is mapped to the base by NAME, not by ID: it carries no extendedConfigurationObject link, ") //$NON-NLS-1$
            .append("which EDT writes only when, at adoption, the extension root keeps mapping by IDs ") //$NON-NLS-1$
            .append("(keepMappingToExtendedConfigurationObjectsByIDs) and the platform version is above 8.3.14"); //$NON-NLS-1$
        if (!reasons.isEmpty())
        {
            String why = String.join(" and ", reasons); //$NON-NLS-1$
            note.append(adoptedEarlier ? "; it was adopted earlier, and now " + why + " - the likely reason" //$NON-NLS-1$ //$NON-NLS-2$
                : ", and here " + why); //$NON-NLS-1$
        }
        else if (adoptedEarlier)
        {
            // Inferred, never stated as a fact: only the copy, the flag and the version NOW are known, and a copy
            // without a link also comes from an XML import of an extension exported without IDs, or from a version
            // raised later.
            note.append("; it was most likely adopted while the extension mapped by name, and EDT does not add the ") //$NON-NLS-1$
                .append("link afterwards, so objects adopted before stay mapped by name"); //$NON-NLS-1$
        }
        note.append(". Renaming the base object or the copy breaks such a mapping."); //$NON-NLS-1$
        if (versionTooOld)
        {
            note.append(" Mapping by ID needs a platform version above 8.3.14."); //$NON-NLS-1$
        }
        else if (flagOff)
        {
            // Only where the version does not already decide: an extension recreated over the same base keeps the
            // base's version, and at 8.3.14 or lower EDT maps by name whatever the flag says.
            note.append(" To map by ID, turn keepMappingToExtendedConfigurationObjectsByIDs on in EDT, or ") //$NON-NLS-1$
                .append("recreate the extension with create_project, which sets it; objects adopted before ") //$NON-NLS-1$
                .append("that stay mapped by name."); //$NON-NLS-1$
        }
        return note.toString();
    }

    /**
     * The {@link AdoptionMapping#byNameMappingNote} for the adopted copy {@code copy} in the extension whose model is
     * {@code extensionModel}: whether the copy carries the link, read by {@link #carriesBaseLink}, with the root's
     * flag and the platform version as the reason.
     *
     * @param extName the extension project's name
     * @param extensionModel the extension project's model, or {@code null} when it is not available
     * @param copy the adopted copy - the object this call adopted, or the one already there - or {@code null}
     * @param version the extension's platform version, or {@code null}
     * @param keepsMappingByIds the root's flag ({@link #keepsMappingByIds}), or {@code null} when it could not be read
     * @param adoptedEarlier whether the copy was already there
     * @return the note, or {@code null}
     */
    public static String mappingNote(String extName, IBmModel extensionModel, EObject copy, Version version, // NOSONAR the copy, where to read it, the two reasons and the path
        Boolean keepsMappingByIds, boolean adoptedEarlier)
    {
        return byNameMappingNote(extName, carriesBaseLink(extensionModel, copy), version, keepsMappingByIds,
            adoptedEarlier);
    }

    /**
     * Whether the adopted copy carries the {@code extendedConfigurationObject} link to its base object - the
     * {@code .mdo} attribute of that name, {@code MdObject.extendedConfigurationObject} - read in a READ transaction
     * of the extension's model, the copy re-resolved there: by its BM id, or by its URI when it is a proxy (EDT's
     * adopter can name an existing copy by a global-scope entry, {@code IEObjectDescription.getEObjectOrProxy}, whose id
     * means nothing). {@code null} when that cannot be told: no model, no BM object, nothing there, or a read that
     * failed.
     * <p>
     * The link counts as soon as it is set: EDT's adopter and its XML import always set it together with the copy's
     * own state for it ({@code MdObjectExtension.extendedConfigurationObject}) Checked. EDT's readers of the link ask
     * more, and not the same: its XML export writes the link only while that state is Checked or Notify, and its
     * model updater follows a copy found by its base object's UUID only while that state is set and not None - but
     * its rename of a base object carries along the counterpart whose link equals the base object's UUID, whatever
     * that state ({@code MdRefactoringService}). So two kinds of copy read as linked here are mapped by name by some of
     * EDT: one whose link is left in the state None, and one whose link names a base object that is gone (a recreated
     * base object; EDT's validator reports it while the root keeps mapping by IDs). EDT's readers disagree on both, so
     * neither is told apart here.
     *
     * @param extensionModel the extension project's model, or {@code null}
     * @param copy the adopted copy, or {@code null}
     * @return the answer, or {@code null}
     */
    public static Boolean carriesBaseLink(IBmModel extensionModel, EObject copy)
    {
        if (extensionModel == null || !(copy instanceof IBmObject))
        {
            return null; // NOSONAR tri-state: null means "could not be read"
        }
        return readCopyLink(extensionModel, tx -> {
            URI proxyUri = copy.eIsProxy() ? ((InternalEObject)copy).eProxyURI() : null;
            return proxyUri != null ? tx.getObjectByUri(proxyUri) : tx.getObjectById(((IBmObject)copy).bmGetId());
        });
    }

    private static Boolean readCopyLink(IBmModel model, Function<IBmTransaction, IBmObject> resolve)
    {
        if (model == null)
        {
            return null; // NOSONAR tri-state: null means "could not be read"
        }
        try
        {
            return BmTransactions.read(model, "adopt_metadata_object: read the copy's link", //$NON-NLS-1$
                (tx, monitor) -> {
                    IBmObject inTx = resolve.apply(tx);
                    return inTx instanceof MdObject
                        ? Boolean.valueOf(((MdObject)inTx).getExtendedConfigurationObject() != null)
                        : null;
                });
        }
        catch (RuntimeException e)
        {
            // The note is informational: a failed read claims nothing either way.
            Log.info("adopt_metadata_object: could not read the adopted copy's link: " + e); //$NON-NLS-1$
            return null; // NOSONAR tri-state: null means "could not be read"
        }
    }

    /**
     * The extension root's {@code keepMappingToExtendedConfigurationObjectsByIDs}, read in a READ transaction of
     * the extension's model, or {@code null} when it cannot be read: the model holds no configuration root, or
     * the read failed.
     *
     * @param extensionModel the extension project's model
     * @return the flag, or {@code null}
     */
    public static Boolean keepsMappingByIds(IBmModel extensionModel)
    {
        try
        {
            return BmTransactions.read(extensionModel, "adopt_metadata_object: read the mapping mode", //$NON-NLS-1$
                (tx, monitor) -> {
                    IBmObject root = tx.getTopObjectByFqn("Configuration"); //$NON-NLS-1$
                    return root instanceof Configuration
                        ? Boolean.valueOf(((Configuration)root).isKeepMappingToExtendedConfigurationObjectsByIDs())
                        : null;
                });
        }
        catch (RuntimeException e)
        {
            // The note is informational: a failed read claims nothing either way.
            Log.info("adopt_metadata_object: could not read the extension root's mapping mode: " + e); //$NON-NLS-1$
            return null; // NOSONAR tri-state: null means "could not be read"
        }
    }
}
