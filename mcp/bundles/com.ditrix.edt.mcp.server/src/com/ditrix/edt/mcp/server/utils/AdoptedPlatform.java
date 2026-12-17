/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import java.util.Collection;

import org.eclipse.core.resources.IProject;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.EReference;
import org.eclipse.emf.ecore.EStructuralFeature;

import com._1c.g5.v8.dt.mcore.TypeItem;
import com._1c.g5.v8.dt.md.extension.IMdAdoptedPropertyAccess;
import com._1c.g5.v8.dt.md.extension.IMdPropertyTypeProvider;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.extension.type.MdPropertyType;
import com._1c.g5.v8.dt.platform.core.typeinfo.TypeDescriptionInfoWithTypeInfo;
import com._1c.g5.v8.dt.platform.core.typeinfo.TypeInfo;
import com._1c.g5.v8.dt.platform.core.typeinfo.TypeProviderService;
import com._1c.g5.v8.dt.platform.version.Version;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.BaseRead;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Environment;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.Request;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypeInfoView;
import com.ditrix.edt.mcp.server.utils.AdoptedPropertyRouter.TypeInfos;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

/** Connects adoption checks to the installed EDT platform services. */
final class AdoptedPlatform
{
    private AdoptedPlatform()
    {
    }

    /** The production platform. */
    static final Environment INSTANCE = new Environment()
    {
        @Override
        public Collection<MdPropertyType> propertyTypes(EObject owner, EStructuralFeature feature, Version version)
        {
            IMdPropertyTypeProvider provider = ExtensionServices.propertyTypeProvider();
            if (provider == null)
            {
                return null; // NOSONAR null = platform could not answer (refused, never guessed), distinct from no types
            }
            try
            {
                return provider.getPropertyTypes(owner, feature, version);
            }
            catch (RuntimeException e) // NOSONAR an unanswered question is refused, never guessed
            {
                Log.error("Error reading the extension property types of " + feature.getName(), e); //$NON-NLS-1$
                return null; // NOSONAR null = platform could not answer (refused, never guessed), distinct from no types
            }
        }

        @Override
        public BaseRead readBase(IProject extensionProject, MdObject adopted, EStructuralFeature feature)
        {
            return AdoptedBaseReads.readBase(extensionProject, adopted, feature);
        }

        @Override
        public TypeInfos typeInfos(MdObject owner, EStructuralFeature feature)
        {
            if (!(feature instanceof EReference))
            {
                return null;
            }
            try
            {
                TypeDescriptionInfoWithTypeInfo info = TypeProviderService.INSTANCE
                    .getTypeDescriptionInfoWithTypeInfo(owner, owner.eContainer(), (EReference)feature, null);
                if (info == null || info.getTypeInfos().isEmpty())
                {
                    return null;
                }
                return new TypeInfos()
                {
                    @Override
                    public boolean mixSingleEnable()
                    {
                        return info.isMixSingleEnable();
                    }

                    @Override
                    public TypeInfoView info(String typeName, boolean typeSet)
                    {
                        TypeInfo typeInfo = typeName == null ? null : info.getTypeInfo(typeName, typeSet);
                        return typeInfo == null ? null : new TypeInfoView(typeInfo.isSingle(), typeInfo.isStrongSingle());
                    }
                };
            }
            catch (RuntimeException e) // NOSONAR an unanswered question is refused, never guessed
            {
                Log.error("Error reading the type information of " + feature.getName(), e); //$NON-NLS-1$
                return null;
            }
        }

        @Override
        public TypeItem buildSourceItem(Request request, String typeName)
        {
            return buildNamedType(request, typeName, MetadataTypeBuilder.TypeTarget.EVENT_SOURCE);
        }

        @Override
        public TypeItem buildFeatureItem(Request request, String typeName)
        {
            return buildNamedType(request, typeName, MetadataTypeBuilder.TypeTarget.METADATA);
        }

        private TypeItem buildNamedType(Request request, String typeName, MetadataTypeBuilder.TypeTarget target)
        {
            int dot = typeName.indexOf('.');
            JsonObject item = new JsonObject();
            item.addProperty("kind", dot < 0 ? typeName : typeName.substring(0, dot)); //$NON-NLS-1$
            if (dot > 0)
            {
                item.addProperty("ref", typeName.substring(dot + 1)); //$NON-NLS-1$
            }
            JsonArray types = new JsonArray();
            types.add(item);
            JsonObject spec = new JsonObject();
            spec.add("types", types); //$NON-NLS-1$
            try
            {
                MetadataTypeBuilder.Result built = MetadataTypeBuilder.build(spec, request.config, request.scope,
                    request.version, true, target);
                return built.error == null && built.typeDescription != null
                    && built.typeDescription.getTypes().size() == 1 ? built.typeDescription.getTypes().get(0) : null;
            }
            catch (RuntimeException e) // NOSONAR a source the extension cannot build is refused by name
            {
                // A resolution miss comes back in Result.error; a throw is a platform failure - logged, and
                // the source is still refused by name rather than guessed.
                Log.error("Error building the adopted property's type " + typeName //$NON-NLS-1$
                    + " in the extension", e); //$NON-NLS-1$
                return null;
            }
        }

        @Override
        public IMdAdoptedPropertyAccess access()
        {
            return ExtensionServices.adoptedPropertyAccess();
        }

        @Override
        public String baseProjectName(IProject extensionProject)
        {
            IProject base = ExtensionOriginUtils.resolveBaseProject(extensionProject);
            return base != null ? base.getName() : ExtensionOriginUtils.declaredBaseProjectName(extensionProject);
        }
    };
}
