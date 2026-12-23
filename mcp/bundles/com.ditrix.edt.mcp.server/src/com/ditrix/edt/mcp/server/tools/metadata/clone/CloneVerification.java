/**
 * MCP Server for EDT
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.tools.metadata.clone;

import static com.ditrix.edt.mcp.server.tools.base.AbstractMetadataWriteTool.unwrapCauseMessage;
import static com.ditrix.edt.mcp.server.tools.impl.CloneMetadataObjectTool.NAME;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.BmModelResolver;
import com.ditrix.edt.mcp.server.utils.BmTransactions;
import com.ditrix.edt.mcp.server.utils.ContentHash;
import com.ditrix.edt.mcp.server.utils.MetadataCloneContent;
import com.ditrix.edt.mcp.server.utils.MetadataCloneDiskVerifier;
import com.ditrix.edt.mcp.server.utils.MetadataClonePlan;
import com.ditrix.edt.mcp.server.utils.MetadataRegistration;
import com.ditrix.edt.mcp.server.utils.SecureXml;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;

public final class CloneVerification
{
    private static final String EXPECTED_ROOT = "expectedRoot";
    private static final String RLS_OBJECT = "rlsObject";
    private static final String CONFIGURATION = "Configuration";
    /** The answer member listing the registrations to find on disk; removed once verified. */
    public static final String REGISTRATIONS = "registrations";

    private CloneVerification() { }

    /** The platform edges shared by both clone tools. */
    public static Verification verificationForProject(IProject project)
    {
        return new Verification()
        {
            @Override
            public IBmModel model()
            {
                BmModelResolver.Resolution resolution = BmModelResolver.resolve(project);
                return resolution.isAvailable() ? resolution.getModel() : null;
            }

            @Override
            public IFile file(String path) { return project.getFile(path); }

            @Override
            public MetadataRegistration.State registration(String file, String fqn)
            {
                return registration(file, CONFIGURATION, fqn);
            }

            @Override
            public MetadataRegistration.State registration(String file, String container, String fqn)
            {
                return MetadataRegistration.verify(project.getName(), file, container, fqn);
            }
        };
    }

    /** Platform edges of the shared verifier, so every verification exit can be exercised without EDT. */
    public interface Verification
    {
        IBmModel model();
        IFile file(String path);
        MetadataRegistration.State registration(String file, String fqn);
        /** Whether the exported {@code file} of {@code container} registers {@code fqn}. */
        default MetadataRegistration.State registration(String file, String container, String fqn)
        {
            return CONFIGURATION.equals(container) ? registration(file, fqn) : MetadataRegistration.State.UNVERIFIABLE;
        }
        default String decode(byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
    }

    /**
     * The registrations a write whose model hashes are not pinned must find on disk: each entry names the exported
     * {@code file}, the {@code container} it holds and the {@code fqn} it must register.
     */
    public static JsonObject registration(String file, String container, String fqn)
    {
        JsonObject entry = new JsonObject();
        entry.addProperty("file", file);
        entry.addProperty("container", container);
        entry.addProperty("fqn", fqn);
        return entry;
    }

    /** Verifies model hashes, copied bytes, root identities and Configuration.mdo registration after export. */
    public static String verifyCommittedClone(JsonObject response, Map<String, String> cloneHashes,
        String configurationFile, String sourceFqn, JsonArray references,
        java.util.function.UnaryOperator<String> partial, Verification verification)
    {
        try
        {
            IBmModel model = verification.model();
            if (model == null)
            {
                return partial.apply("the model became unavailable during export");
            }
            if (!unchanged(model, cloneHashes))
                return partial.apply("the clone model changed while export was finishing");
            checkModels(model, response);
            if (!checkFiles(response, verification, sourceFqn, references))
                return partial.apply("exported root identity/name differ from the clone model");
            for (String fqn : cloneHashes.keySet())
            {
                if (verification.registration(configurationFile, fqn)
                    != MetadataRegistration.State.PRESENT)
                {
                    return partial.apply("Configuration.mdo does not register the clone"
                        + (cloneHashes.size() > 1 ? " " + fqn : ""));
                }
            }
            return null;
        }
        catch (Exception e)
        {
            return partial.apply(unwrapCauseMessage(e));
        }
    }

    /**
     * Verifies the exported models and copied bytes of a write, and each of its {@link #REGISTRATIONS} in the
     * exported file that must hold it.
     */
    public static String verifyCommittedResources(JsonObject response,
        java.util.function.UnaryOperator<String> partial, Verification verification)
    {
        try
        {
            IBmModel model = verification.model();
            if (model == null)
            {
                return partial.apply("the model became unavailable during export");
            }
            checkModels(model, response);
            checkFiles(response, verification, null, null);
            if (response.has(REGISTRATIONS))
            {
                for (JsonElement element : response.getAsJsonArray(REGISTRATIONS))
                {
                    JsonObject entry = element.getAsJsonObject();
                    String file = entry.get("file").getAsString();
                    String fqn = entry.get("fqn").getAsString();
                    if (verification.registration(file, entry.get("container").getAsString(), fqn)
                        != MetadataRegistration.State.PRESENT)
                    {
                        return partial.apply("the exported " + file + " does not register " + fqn);
                    }
                }
            }
            return null;
        }
        catch (Exception e)
        {
            return partial.apply(unwrapCauseMessage(e));
        }
    }

    private static boolean unchanged(IBmModel model, Map<String, String> cloneHashes)
    {
        for (Map.Entry<String, String> expected : cloneHashes.entrySet())
        {
            String currentHash = BmTransactions.read(model, NAME + ": verify committed clone",
                (tx, monitor) -> {
                    MdObject clone = MetadataClonePlan.source((Configuration)tx.getTopObjectByFqn("Configuration"),
                        expected.getKey());
                    return ContentHash.of(MetadataClonePlan.postconditionFingerprint(clone));
                });
            if (!currentHash.equals(expected.getValue()))
            {
                return false;
            }
        }
        return true;
    }

    private static void checkModels(IBmModel model, JsonObject response)
    {
        BmTransactions.read(model, NAME + ": verify exported models", (tx, monitor) -> {
            for (JsonElement element : response.getAsJsonArray("resources"))
            {
                JsonObject resource = element.getAsJsonObject();
                if (resource.get("modeled").getAsBoolean())
                {
                    EObject object = tx.getTopObjectByFqn(resource.get("modelFqn").getAsString());
                    if (object == null || !ContentHash.of(MetadataClonePlan.postconditionFingerprint(object))
                        .equals(resource.get("modelHash").getAsString()))
                    {
                        throw new IllegalStateException("A written model changed during export: "
                            + resource.get("modelFqn").getAsString());
                    }
                }
            }
            return null;
        });
    }

    private static boolean checkFiles(JsonObject response, Verification verification, String sourceFqn,
        JsonArray references) throws Exception
    {
        for (JsonElement element : response.getAsJsonArray("resources"))
        {
            JsonObject resource = element.getAsJsonObject();
            IFile file = verification.file(resource.get("file").getAsString());
            MetadataCloneContent content = MetadataCloneContent.of(resource);
            byte[] bytes = MetadataCloneDiskVerifier.verifyCopiedFile(file,
                resource.get("modeled").getAsBoolean() ? null : resource.get("sourceHash").getAsString(), content);
            if (resource.has(EXPECTED_ROOT) && resource.get(EXPECTED_ROOT).getAsBoolean())
            {
                if (!matchesRoot(resource, content, file, bytes)) return false;
            }
            scanResourceReferences(resource, bytes, sourceFqn, references, verification::decode);
            resource.addProperty("verified", true);
            resource.remove("modelHash");
        }
        return true;
    }

    private static boolean matchesRoot(JsonObject resource, MetadataCloneContent content, IFile file, byte[] bytes)
        throws Exception
    {
        if (content != MetadataCloneContent.TEXT)
        {
            throw new IllegalStateException("An exported root was planned as binary: " + file);
        }
        org.w3c.dom.Element root = SecureXml.documentBuilderFactory().newDocumentBuilder()
            .parse(new java.io.ByteArrayInputStream(bytes)).getDocumentElement();
        return resource.get("uuid").getAsString().equals(root.getAttribute("uuid"))
            && root.getElementsByTagName("name").item(0).getTextContent()
                .equals(resource.get("name").getAsString());
    }

    /** Decode only resources whose text is actually consumed; pictures and binary formats are never text. */
    public static void scanResourceReferences(JsonObject resource, byte[] bytes, String sourceFqn, JsonArray references,
        java.util.function.Function<byte[], String> decode) throws javax.xml.stream.XMLStreamException
    {
        if (references == null || MetadataCloneContent.of(resource) != MetadataCloneContent.TEXT)
        {
            return;
        }
        String path = resource.get("file").getAsString();
        boolean copied = resource.has("copied") && resource.get("copied").getAsBoolean()
            && !(resource.has(EXPECTED_ROOT) && resource.get(EXPECTED_ROOT).getAsBoolean());
        boolean rls = resource.has(RLS_OBJECT);
        if (!copied && !rls) return;
        String text = decode.apply(bytes);
        if (text.indexOf('\0') >= 0 || text.indexOf('\ufffd') >= 0) return;
        if (copied)
        {
            references.addAll(MetadataClonePlan.textReferences(path, text, sourceFqn));
        }
        if (rls)
        {
            references.addAll(com.ditrix.edt.mcp.server.utils.MetadataCloneRlsReferences.find(
                path, text, sourceFqn, resource.get(RLS_OBJECT).getAsString()));
            resource.remove(RLS_OBJECT);
        }
    }
}
