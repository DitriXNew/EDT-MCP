/**
 * MCP Server for EDT - Tests
 * Copyright (C) 2026 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import org.eclipse.core.resources.IFile;
import org.eclipse.core.resources.IFolder;
import org.eclipse.core.resources.IProject;
import org.eclipse.core.runtime.Path;
import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;
import org.eclipse.emf.ecore.util.EcoreUtil;
import org.junit.Test;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.bm.integration.IBmModel;
import com._1c.g5.v8.dt.core.filesystem.IProjectFileSystemSupport;
import com._1c.g5.v8.dt.mcore.McoreFactory;
import com._1c.g5.v8.dt.mcore.TypeDescription;
import com._1c.g5.v8.dt.metadata.mdclass.Catalog;
import com._1c.g5.v8.dt.metadata.mdclass.CatalogAttribute;
import com._1c.g5.v8.dt.metadata.mdclass.CompatibilityMode;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdClassPackage;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com._1c.g5.v8.dt.metadata.mdclass.ScriptVariant;
import com._1c.g5.v8.dt.metadata.mdclass.Subsystem;
import com.google.gson.JsonElement;

/** Issue #933 PR-3: what a clone into another project needs there, and what binds the preview to it. */
public class MetadataCloneDestinationTest
{
    private static final String SRC = "Src";
    private static final String DST = "Dst";
    private static final String BASE = "BaseNs";

    @Test
    public void customRefNamesReserveBothSpellingsEvenWithStandardAttributeSettings() throws Exception
    {
        for (ScriptVariant script : ScriptVariant.VALUES)
        {
            var fixture = new MetadataCloneFilesFixture();
            fixture.config.setScriptVariant(script == ScriptVariant.RUSSIAN ? ScriptVariant.ENGLISH
                : ScriptVariant.RUSSIAN);
            var attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
            fixture.source.getAttributes().add(attribute);
            // Persisted standard-attribute settings use canonical keys, independent of the script variant.
            var standard = MdClassFactory.eINSTANCE.createStandardAttribute();
            standard.setName("Ref");
            fixture.source.getStandardAttributes().add(standard);
            var target = MdClassFactory.eINSTANCE.createConfiguration();
            target.setScriptVariant(script);
            var destination = destination(target, false, null, uri -> null);
            for (PrefixRename rename : List.of(PrefixRename.NONE, new PrefixRename("Old_", "New_")))
            {
                attribute.setName("LinkB");
                MetadataClonePlan.captureInto(destination, fixture.origin(), "Copy", false, Set.of(), rename);
                for (String reserved : List.of("Ref", "Ссылка", "rEf", "сСыЛкА"))
                {
                    attribute.setName(reserved);
                    var failure = assertThrows(MetadataClonePlan.Refusal.class, () ->
                        MetadataClonePlan.captureInto(destination, fixture.origin(), "Copy", false, Set.of(), rename));
                    assertTrue(failure.getMessage(), failure.getMessage().contains(reserved));
                }
            }
        }
    }

    @Test
    public void singleObjectCaptureChecksUnchangedMembersUsingTheTargetMode() throws Exception
    {
        for (String name : List.of("Ref", "Ссылка"))
            for (ScriptVariant script : ScriptVariant.VALUES)
            {
                var fixture = new MetadataCloneFilesFixture();
                fixture.config.setCompatibilityMode(CompatibilityMode.VERSION8_32);
                var section = MdClassFactory.eINSTANCE.createCatalogTabularSection();
                section.setName("Rows");
                fixture.source.getTabularSections().add(section);
                var attribute = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
                attribute.setName(name);
                section.getAttributes().add(attribute);
                var target = MdClassFactory.eINSTANCE.createConfiguration();
                target.setScriptVariant(script);
                target.setCompatibilityMode(CompatibilityMode.VERSION8_32);
                var destination = destination(target, false, null, uri -> null);
                for (String newName : java.util.Arrays.asList(null, "Copy"))
                {
                    MetadataClonePlan.captureInto(destination, fixture.origin(), newName, false);
                    target.setCompatibilityMode(CompatibilityMode.VERSION8_33);
                    var failure = assertThrows(MetadataClonePlan.Refusal.class, () ->
                        MetadataClonePlan.captureInto(destination, fixture.origin(), newName, false));
                    assertTrue(failure.getMessage(), failure.getMessage().contains(name));
                    target.setCompatibilityMode(CompatibilityMode.VERSION8_32);
                }
            }
    }

    @Test
    public void unchangedTopNamesAreCheckedInEverySupportedKind()
    {
        for (String kind : MetadataClonePlan.SUPPORTED)
        {
            EClass type = (EClass)MdClassPackage.eINSTANCE.getEClassifier(kind);
            MdObject source = (MdObject)EcoreUtil.create(type);
            source.setName("Source");
            var target = MdClassFactory.eINSTANCE.createConfiguration();
            var base = MdClassFactory.eINSTANCE.createConfiguration();
            MdObject existing = (MdObject)EcoreUtil.create(type);
            existing.setName("SOURCE");
            @SuppressWarnings("unchecked")
            List<MdObject> siblings = (List<MdObject>)target.eGet(MetadataClonePlan.collection(target, source));
            siblings.add(existing);
            for (String newName : java.util.Arrays.asList(null, "Source"))
                assertTrue(refusal(() -> destination(target, false, null, uri -> null).checkName(source, newName))
                    .contains("already exists"));
            @SuppressWarnings("unchecked")
            List<MdObject> inherited = (List<MdObject>)base.eGet(MetadataClonePlan.collection(base, source));
            siblings.clear();
            inherited.add(existing);
            for (String newName : java.util.Arrays.asList(null, "Source"))
            {
                String failure = refusal(() -> destination(target, true, base, uri -> null).checkName(source, newName));
                assertTrue(kind + ": " + failure, failure.contains("repeat a base name"));
            }
        }
    }

    @Test
    public void missingReferencesComeFromEveryReferenceAndOnlyFromWhatTheDestinationLacks()
    {
        Catalog source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Source");
        // An owner the destination lacks, one it has, the source itself, a non-model value and one the source
        // cannot resolve either.
        source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Gone")));
        source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Here")));
        source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Source")));
        source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, URI.createURI("unresolved:/Catalog.Any")));
        source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Broken")));
        // A type of an owned attribute: types in type descriptions are found by the same generic walk.
        CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Link");
        TypeDescription type = McoreFactory.eINSTANCE.createTypeDescription();
        type.getTypes().add(proxy(com._1c.g5.v8.dt.mcore.McorePackage.Literals.TYPE,
            member(SRC, "Document.Absent", "/producedTypes/refType/type")));
        type.getTypes().add(proxy(com._1c.g5.v8.dt.mcore.McorePackage.Literals.TYPE,
            member(SRC, "Document.Order", "/producedTypes/refType/type")));
        type.getTypes().add(proxy(com._1c.g5.v8.dt.mcore.McorePackage.Literals.TYPE,
            member(SRC, "Catalog.Source", "/producedTypes/refType/type")));
        attribute.setType(type);
        source.getAttributes().add(attribute);

        Set<String> resolvable = new HashSet<>(List.of(
            top(SRC, "Catalog.Gone").toString(), top(SRC, "Catalog.Here").toString(), top(DST, "Catalog.Here").toString(),
            member(SRC, "Document.Absent", "/producedTypes/refType/type").toString(),
            member(SRC, "Document.Order", "/producedTypes/refType/type").toString(),
            // The destination has the document, but not the referenced member.
            top(DST, "Document.Order").toString(),
            // The source's own addresses resolve in the source and are still not missing: they are copied.
            top(SRC, "Catalog.Source").toString(),
            member(SRC, "Catalog.Source", "/producedTypes/refType/type").toString()));
        List<String> missing = MetadataCloneDestination.missingReferences(source, SRC, DST, resolver(resolvable));
        String orderPath = BmUriUtil.extractContainmentPath(member(SRC, "Document.Order", "/producedTypes/refType/type"));
        assertEquals(List.of("Catalog.Gone", "Document.Absent", "Document.Order#" + orderPath), missing);

        resolvable.add(top(DST, "Catalog.Gone").toString());
        resolvable.add(member(DST, "Document.Absent", "/producedTypes/refType/type").toString());
        resolvable.add(member(DST, "Document.Order", "/producedTypes/refType/type").toString());
        assertEquals("Everything resolves in the destination", List.of(),
            MetadataCloneDestination.missingReferences(source, SRC, DST, resolver(resolvable)));
    }

    /** #1057 part 2: an object cloned together with the source is copied, so it is not missing. */
    @Test
    public void membersOfTheSetAreNotMissingAndTheRestIsReportedAsBefore()
    {
        Catalog source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Source");
        source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Peer")));
        source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Peer.Form.Item.Form")));
        source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.PeerExtra")));
        source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Gone")));
        CatalogAttribute attribute = MdClassFactory.eINSTANCE.createCatalogAttribute();
        attribute.setName("Link");
        TypeDescription type = McoreFactory.eINSTANCE.createTypeDescription();
        type.getTypes().add(proxy(com._1c.g5.v8.dt.mcore.McorePackage.Literals.TYPE,
            member(SRC, "Catalog.Peer", "/producedTypes/refType/type")));
        attribute.setType(type);
        source.getAttributes().add(attribute);
        Set<String> resolvable = new HashSet<>(List.of(
            top(SRC, "Catalog.Peer").toString(), top(SRC, "Catalog.Peer.Form.Item.Form").toString(),
            top(SRC, "Catalog.PeerExtra").toString(), top(SRC, "Catalog.Gone").toString(),
            member(SRC, "Catalog.Peer", "/producedTypes/refType/type").toString()));

        assertEquals("Without a set every other object is missing",
            List.of("Catalog.Gone", "Catalog.Peer", "Catalog.Peer.Form.Item.Form", "Catalog.PeerExtra"),
            MetadataCloneDestination.missingReferences(source, SRC, DST, resolver(resolvable)));
        assertEquals(List.of("Catalog.Gone", "Catalog.PeerExtra"),
            MetadataCloneDestination.missingReferences(source, SRC, DST, resolver(resolvable),
                Set.of("Catalog.Peer")));
        assertEquals(List.of(), MetadataCloneDestination.missingReferences(source, SRC, DST, resolver(resolvable),
            Set.of("Catalog.Peer", "Catalog.PeerExtra", "Catalog.Gone")));
        assertEquals("An empty set is the old behaviour",
            MetadataCloneDestination.missingReferences(source, SRC, DST, resolver(resolvable)),
            MetadataCloneDestination.missingReferences(source, SRC, DST, resolver(resolvable), Set.of()));
    }

    /** The label of a missing member is its metadata FQN, which adopt_metadata_object accepts as it is. */
    @Test
    public void aMissingMemberOfAnExistingObjectIsNamedByItsMetadataAddress()
    {
        Configuration sourceConfig = MdClassFactory.eINSTANCE.createConfiguration();
        Catalog goods = catalog("Goods");
        CatalogAttribute weight = MdClassFactory.eINSTANCE.createCatalogAttribute();
        weight.setName("Weight");
        goods.getAttributes().add(weight);
        sourceConfig.getCatalogs().add(goods);
        com._1c.g5.v8.dt.metadata.mdclass.Constant flag = MdClassFactory.eINSTANCE.createConstant();
        flag.setName("Flag");
        sourceConfig.getConstants().add(flag);

        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        URI weightUri = member(SRC, "Catalog.Goods", "/attributes/0");
        option.setLocation(proxy(MdClassPackage.Literals.CONSTANT, top(SRC, "Constant.Flag")));
        option.getContent().add(proxy(MdClassPackage.Literals.CATALOG_ATTRIBUTE, weightUri));

        java.util.Map<String, EObject> known = new java.util.HashMap<>();
        known.put(top(SRC, "Constant.Flag").toString(), flag);
        known.put(top(SRC, "Catalog.Goods").toString(), goods);
        known.put(weightUri.toString(), weight);
        // The destination has the catalog, but neither its attribute nor the constant.
        known.put(top(DST, "Catalog.Goods").toString(), catalog("Goods"));
        List<String> missing = MetadataCloneDestination.missingReferences(option, SRC, DST,
            uri -> known.get(uri.toString()));
        assertEquals(List.of("Catalog.Goods.Attribute.Weight", "Constant.Flag"), missing);

        // A member without a metadata address (a produced type) keeps the BM path label.
        known.put(top(DST, "Constant.Flag").toString(), flag);
        known.put(weightUri.toString(), MdClassFactory.eINSTANCE.createCatalog());
        assertEquals(List.of("Catalog.Goods#" + BmUriUtil.extractContainmentPath(weightUri)),
            MetadataCloneDestination.missingReferences(option, SRC, DST,
            uri -> known.get(uri.toString())));
    }

    @Test
    public void aCommandsGroupAndParameterTypesAreCheckedAndStandardGroupsAreNot()
    {
        com._1c.g5.v8.dt.metadata.mdclass.CommonCommand command = MdClassFactory.eINSTANCE.createCommonCommand();
        command.setName("Open");
        command.setGroup(proxy(MdClassPackage.Literals.COMMAND_GROUP, top(SRC, "CommandGroup.Tools")));
        TypeDescription types = McoreFactory.eINSTANCE.createTypeDescription();
        types.getTypes().add(proxy(com._1c.g5.v8.dt.mcore.McorePackage.Literals.TYPE,
            member(SRC, "Catalog.Gone", "/producedTypes/refType/type")));
        command.setCommandParameterType(types);
        Set<String> resolvable = new HashSet<>(Set.of(top(SRC, "CommandGroup.Tools").toString(),
            member(SRC, "Catalog.Gone", "/producedTypes/refType/type").toString()));
        assertEquals(List.of("Catalog.Gone", "CommandGroup.Tools"),
            MetadataCloneDestination.missingReferences(command, SRC, DST, resolver(resolvable)));

        // A standard group is not a BM object: it exists in every project.
        command.setGroup(proxy(com._1c.g5.v8.dt.mcore.McorePackage.Literals.STANDARD_COMMAND_GROUP,
            URI.createURI("platform:/plugin/com._1c.g5.v8.dt.mcore/model/standard.mcore#//FormCommandBarImportant")));
        assertEquals(List.of("Catalog.Gone"),
            MetadataCloneDestination.missingReferences(command, SRC, DST, resolver(resolvable)));
    }

    @Test
    public void exchangePlanContentRequiresTheReferencedObjectInTheDestination()
    {
        var source = MdClassFactory.eINSTANCE.createExchangePlan();
        source.setName("Queue");
        var item = MdClassFactory.eINSTANCE.createExchangePlanContentItem();
        item.setMdObject(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Products")));
        source.getContent().add(item);
        assertSame(item, MetadataClonePlan.graph(source).get("/content/0"));
        Set<String> resolvable = new HashSet<>(Set.of(top(SRC, "Catalog.Products").toString()));
        assertEquals(List.of("Catalog.Products"),
            MetadataCloneDestination.missingReferences(source, SRC, DST, resolver(resolvable)));
        resolvable.add(top(DST, "Catalog.Products").toString());
        assertEquals(List.of(), MetadataCloneDestination.missingReferences(source, SRC, DST, resolver(resolvable)));
    }

    @Test
    public void aDestinationNameAndAnUnadoptedBaseNameAreRefused()
    {
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        target.getCatalogs().add(catalog("Taken"));
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        base.getCatalogs().add(catalog("BaseOnly"));
        Catalog source = catalog("Source");
        MetadataCloneDestination extension = destination(target, true, base, uri -> null);
        MetadataCloneDestination configuration = destination(target, false, null, uri -> null);

        String taken = refusal(() -> extension.checkName(source, "taken"));
        assertTrue(taken, taken.contains("Catalog.taken already exists in project 'Dst'"));
        assertTrue(taken, taken.contains("Choose another newName"));
        String inBase = refusal(() -> extension.checkName(source, "BaseOnly"));
        assertTrue(inBase, inBase.contains("Catalog.BaseOnly exists in 'Base'"));
        assertTrue(inBase, inBase.contains("has not adopted it"));
        assertTrue(inBase, inBase.contains("adopt_metadata_object"));
        extension.checkName(source, "Free");
        configuration.checkName(source, "BaseOnly");

        // Without newName the clone keeps the source name, which must then be free.
        target.getCatalogs().add(catalog("Source"));
        String kept = refusal(() -> configuration.checkName(source, null));
        assertTrue(kept, kept.contains("Catalog.Source already exists"));
        assertTrue(kept, kept.contains("Pass a newName"));
        assertEquals("Source", MetadataCloneDestination.effectiveName(source, null));
        assertEquals("Copy", MetadataCloneDestination.effectiveName(source, "Copy"));
    }

    @Test
    public void aFunctionalOptionNameMustNotRepeatASessionParameterOfTheDestination()
    {
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.dt.metadata.mdclass.SessionParameter parameter = MdClassFactory.eINSTANCE.createSessionParameter();
        parameter.setName("Region");
        target.getSessionParameters().add(parameter);
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        MetadataCloneDestination extension = destination(target, true, MdClassFactory.eINSTANCE.createConfiguration(),
            uri -> null);
        MetadataCloneDestination configuration = destination(target, false, null, uri -> null);

        String clash = refusal(() -> configuration.checkName(option, "REGION"));
        assertTrue(clash, clash.contains("FunctionalOption.REGION would repeat the name of SessionParameter.REGION"));
        assertTrue(clash, clash.contains("project 'Dst'"));
        assertTrue(refusal(() -> extension.checkName(option, "Region")).contains("SessionParameter.Region"));
        configuration.checkName(option, "Free");
        // The source name is the clone's name without newName.
        option.setName("Region");
        assertTrue(refusal(() -> configuration.checkName(option, null)).contains("SessionParameter.Region"));
        // Another kind with the same name is fine.
        Catalog catalog = catalog("Region");
        configuration.checkName(catalog, null);
        extension.checkName(catalog, null);
    }

    /** Codex review of #1090: a session parameter that only the base configuration has is inherited by the extension. */
    @Test
    public void aFunctionalOptionNameMustNotRepeatASessionParameterOfTheBaseConfiguration()
    {
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.dt.metadata.mdclass.SessionParameter inherited = MdClassFactory.eINSTANCE.createSessionParameter();
        inherited.setName("Region");
        base.getSessionParameters().add(inherited);
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption option = MdClassFactory.eINSTANCE.createFunctionalOption();
        option.setName("Premium");
        MetadataCloneDestination extension = destination(target, true, base, uri -> null);

        String clash = refusal(() -> extension.checkName(option, "region"));
        assertTrue(clash, clash.contains("FunctionalOption.region would repeat the name of SessionParameter.region"));
        assertTrue(clash, clash.contains("'Base', the base configuration of the extension 'Dst'"));
        // The source name is the clone's name without newName.
        option.setName("Region");
        assertTrue(refusal(() -> extension.checkName(option, null)).contains("the base configuration"));
        extension.checkName(option, "Free");
        // A configuration destination has no base to look at, and another kind may share the name.
        destination(target, false, null, uri -> null).checkName(option, null);
        extension.checkName(catalog("Region"), null);
    }

    /**
     * Codex review of #1090 (round 2): the same-kind name rule of an extension destination holds for the three new
     * kinds too, and it is the one the clone inside the extension uses. A clone from the base without newName keeps
     * the source name, which the base has by definition: refused; from a foreign project the base decides.
     */
    @Test
    public void anUnadoptedBaseNameIsRefusedForTheNewKindsFromTheBaseAndFromAForeignProject()
    {
        for (EClass kind : List.of(MdClassPackage.Literals.COMMON_TEMPLATE, MdClassPackage.Literals.COMMON_COMMAND,
            MdClassPackage.Literals.FUNCTIONAL_OPTION))
        {
            String type = kind.getName();
            Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
            Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
            MdObject source = named(base, kind, "Shared");
            named(base, kind, "BaseOnly");

            // The source lives in the base: its own name is a base name the extension has not adopted.
            MetadataCloneDestination fromBase = extensionOfTheSource(target, base);
            String kept = refusal(() -> fromBase.checkName(source, null));
            assertTrue(kept, kept.startsWith(type + ".Shared exists in 'Main', the base configuration of extension "
                + "'Dst', and the extension has not adopted it"));
            assertTrue(kept, kept.contains("Pass a newName that is unused there."));
            String explicit = refusal(() -> fromBase.checkName(source, "BASEONLY"));
            assertTrue(explicit, explicit.contains(type + ".BASEONLY exists in 'Main'"));
            assertTrue(explicit, explicit.contains("Choose another newName."));
            fromBase.checkName(source, "ext_Shared");

            // A foreign source: the destination's base still decides, whatever the source project has.
            MdObject foreign = (MdObject)MdClassFactory.eINSTANCE.create(kind);
            foreign.eSet(kind.getEStructuralFeature("name"), "BaseOnly");
            MetadataCloneDestination fromForeign = destination(target, true, base, uri -> null);
            assertTrue(refusal(() -> fromForeign.checkName(foreign, null)).contains(type + ".BaseOnly exists in "
                + "'Base'"));
            assertTrue(refusal(() -> fromForeign.checkName(foreign, "shared")).contains(type + ".shared exists in "
                + "'Base'"));
            fromForeign.checkName(foreign, "ext_Free");
            // A configuration destination has no base, and an adopted base object answers as the extension's own.
            destination(target, false, null, uri -> null).checkName(foreign, null);
            named(target, kind, "BaseOnly");
            assertTrue(refusal(() -> fromForeign.checkName(foreign, null)).contains(type + ".BaseOnly already "
                + "exists in project 'Dst'"));
        }
    }

    /** Codex review of #1090 (round 2): an extension inherits its base, so a source there stays visible. */
    @Test
    public void onlyAnExtensionOfTheSourceProjectInheritsTheSource()
    {
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        MetadataCloneDestination fromBase = extensionOfTheSource(target, base);
        assertTrue(fromBase.inheritsSource());
        assertEquals("The source stays in 'Main', the base configuration that extension 'Dst' inherits, so the "
            + "extended configuration has both.", fromBase.sourceNote("Main"));
        assertFalse(fromBase.extendedTogetherWithSource());
        assertNull("A base name kept by the clone is a refusal there, not a warning",
            fromBase.sameNameWarning(catalog("Goods"), null, "Main"));

        MetadataCloneDestination foreign = destination(target, true, base, uri -> null);
        assertFalse("The base is a third project", foreign.inheritsSource());
        assertNull(foreign.sourceNote("Src"));
        MetadataCloneDestination configuration = destination(target, false, null, uri -> null);
        assertFalse("A configuration inherits nothing", configuration.inheritsSource());
        assertNull(configuration.sourceNote("Src"));
        assertFalse("A base namespace without an extension is not a base",
            new MetadataCloneDestination(new MetadataCloneDestination.Projects(DST, DST, false, null, SRC, SRC, null),
                target, null, uri -> null, folder -> false).inheritsSource());
        assertFalse("An extension whose base is unknown inherits nothing known",
            new MetadataCloneDestination(new MetadataCloneDestination.Projects(DST, DST, true, "Main", null, SRC, null),
                target, base, uri -> null, folder -> false).inheritsSource());
    }

    /**
     * The other direction of the same class: an own object of an extension cloned into the configuration that
     * extension extends, or into another extension of it. The destination project does not see the source, the
     * extended configuration has both; a clone that keeps the source's name then repeats it there.
     */
    @Test
    public void aSourceInAnExtensionOfTheSameConfigurationMeetsItsCloneInTheExtendedConfiguration()
    {
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        Catalog source = catalog("Goods");

        MetadataCloneDestination intoBase = baseOfTheSource(target);
        assertTrue(intoBase.extendedTogetherWithSource());
        assertFalse("The configuration does not inherit its extension", intoBase.inheritsSource());
        assertEquals("The source stays in 'Ext', an extension of 'Dst', so the configuration extended by it has "
            + "both.", intoBase.sourceNote("Ext"));
        String kept = intoBase.sameNameWarning(source, null, "Ext");
        assertTrue(kept, kept.startsWith("Catalog.Goods keeps the name of its source, an own object of 'Ext', an "
            + "extension of 'Dst': an own object of an extension must not repeat a base name."));
        assertTrue(kept, kept.contains("or pass a newName"));
        assertTrue("Names are compared case-insensitively",
            intoBase.sameNameWarning(source, "GOODS", "Ext").startsWith("Catalog.GOODS keeps the name"));
        assertNull("Another name does not repeat the source's", intoBase.sameNameWarning(source, "Wares", "Ext"));

        MetadataCloneDestination sibling = siblingOfTheSource(target, base);
        assertTrue(sibling.extendedTogetherWithSource());
        assertFalse(sibling.inheritsSource());
        assertEquals("The source stays in extension 'Ext', which extends 'Main' like extension 'Dst' does, so the "
            + "configuration extended by both has both.", sibling.sourceNote("Ext"));
        String twice = sibling.sameNameWarning(source, null, "Ext");
        assertTrue(twice, twice.startsWith("Catalog.Goods keeps the name of its source, an own object of extension "
            + "'Ext', which extends 'Main' like extension 'Dst' does"));
        assertTrue(twice, twice.contains("collide when both extensions are applied"));
        assertNull(sibling.sameNameWarning(source, "ext2_Goods", "Ext"));

        // An extension of some other configuration, and a source that is not an extension at all.
        for (MetadataCloneDestination unrelated : List.of(
            new MetadataCloneDestination(new MetadataCloneDestination.Projects(DST, DST, false, null, null, SRC,
                "Other"), target, null, uri -> null, folder -> false),
            new MetadataCloneDestination(new MetadataCloneDestination.Projects(DST, DST, true, "Main", BASE, SRC,
                "Other"), target, base, uri -> null, folder -> false),
            destination(target, false, null, uri -> null), destination(target, true, base, uri -> null)))
        {
            assertFalse(unrelated.extendedTogetherWithSource());
            assertNull(unrelated.sourceNote("Ext"));
            assertNull(unrelated.sameNameWarning(source, null, "Ext"));
        }
    }

    /** A clone out of an extension into its base carries both warnings through capture; a new name carries one. */
    @Test
    public void aCrossCaptureFromAnExtensionIntoItsBaseWarnsAboutTheKeptNameAndTheSourceNextToTheClone()
        throws Exception
    {
        Configuration sourceConfig = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption option =
            (com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption)named(sourceConfig,
                MdClassPackage.Literals.FUNCTIONAL_OPTION, "ext_Premium");
        option.getContent().add(proxy(MdClassPackage.Literals.CATALOG, URI.createURI("unresolved:/Catalog.Goods")));
        IProjectFileSystemSupport fs = files(option);
        IProject extensionProject = mock(IProject.class);
        when(extensionProject.getName()).thenReturn("Ext");
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();

        List<String> kept = MetadataClonePlan.captureInto(baseOfTheSource(target),
            new MetadataClonePlan.Origin(extensionProject, mock(IBmModel.class), sourceConfig, option, fs), null,
            false).kindWarnings;
        assertEquals(String.valueOf(kept), 2, kept.size());
        assertEquals(MetadataClonePlan.kindWarningsFor(option).get(0) + " The source stays in 'Ext', an extension of "
            + "'Dst', so the configuration extended by it has both.", kept.get(0));
        assertTrue(kept.get(1), kept.get(1).startsWith("FunctionalOption.ext_Premium keeps the name of its source, "
            + "an own object of 'Ext', an extension of 'Dst'"));

        List<String> renamed = MetadataClonePlan.captureInto(baseOfTheSource(target),
            new MetadataClonePlan.Origin(extensionProject, mock(IBmModel.class), sourceConfig, option, fs), "Premium",
            false).kindWarnings;
        assertEquals("A new name leaves the side-by-side consequence only", List.of(kept.get(0)), renamed);

        // A kind without a side-by-side consequence still repeats the name, and only when it is kept.
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        when(fixture.project.getName()).thenReturn("Ext");
        List<String> catalog = MetadataClonePlan.captureInto(baseOfTheSource(target), fixture.origin(), null,
            false).kindWarnings;
        assertEquals(String.valueOf(catalog), 1, catalog.size());
        assertTrue(catalog.get(0), catalog.get(0).startsWith("Catalog.Source keeps the name of its source"));
        assertEquals(List.of(), MetadataClonePlan.captureInto(baseOfTheSource(target), fixture.origin(), "Copy",
            false).kindWarnings);
    }

    /** The destination read in a transaction knows its base by namespace, which is how it knows the source. */
    @Test
    public void aDestinationReadInATransactionKnowsWhetherItsBaseIsTheSourceProject()
    {
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        Configuration main = MdClassFactory.eINSTANCE.createConfiguration();
        Configuration third = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.bm.core.IBmTransaction tx = mock(com._1c.g5.v8.bm.core.IBmTransaction.class);
        when(tx.getObjectByUri(top(DST, "Configuration"))).thenReturn((com._1c.g5.v8.bm.core.IBmObject)target);
        when(tx.getObjectByUri(top(SRC, "Configuration"))).thenReturn((com._1c.g5.v8.bm.core.IBmObject)main);
        when(tx.getObjectByUri(top(BASE, "Configuration"))).thenReturn((com._1c.g5.v8.bm.core.IBmObject)third);

        MetadataCloneDestination fromBase = MetadataCloneDestination.read(tx, new MetadataCloneDestination.Projects(DST,
            DST, true, "Main", SRC, SRC, null), folder -> false);
        assertSame(target, fromBase.configuration);
        assertSame(main, fromBase.base);
        assertTrue("The extension's base is the source project", fromBase.inheritsSource());
        assertFalse(fromBase.extendedTogetherWithSource());
        MetadataCloneDestination foreign = MetadataCloneDestination.read(tx, new MetadataCloneDestination.Projects(DST,
            DST, true, "Third", BASE, SRC, null), folder -> false);
        assertSame(third, foreign.base);
        assertFalse("The extension's base is a third project", foreign.inheritsSource());
        assertFalse(foreign.extendedTogetherWithSource());
        MetadataCloneDestination configuration = MetadataCloneDestination.read(tx,
            new MetadataCloneDestination.Projects(DST, DST, false, null, SRC, SRC, null), folder -> false);
        assertNull(configuration.base);
        assertFalse("A configuration destination has no base, whatever namespace is passed",
            configuration.inheritsSource());
        assertFalse(configuration.extendedTogetherWithSource());

        // The source project is an extension: of the destination configuration, or of the destination's base.
        MetadataCloneDestination intoBase = MetadataCloneDestination.read(tx, new MetadataCloneDestination.Projects(DST,
            DST, false, null, null, SRC, DST), folder -> false);
        assertTrue("The source extension extends the destination", intoBase.extendedTogetherWithSource());
        assertFalse(intoBase.inheritsSource());
        MetadataCloneDestination sibling = MetadataCloneDestination.read(tx, new MetadataCloneDestination.Projects(DST,
            DST, true, "Third", BASE, SRC, BASE), folder -> false);
        assertTrue("Both extensions extend the third project", sibling.extendedTogetherWithSource());
        assertFalse(sibling.inheritsSource());
    }

    /**
     * Codex review of #1090 (round 2): a clone into an extension from its base carries what follows from the clone
     * living next to its source; a clone from a foreign project or into a configuration does not.
     */
    @Test
    public void aCrossCaptureIntoAnExtensionOfTheSourceKeepsTheSideBySideWarnings() throws Exception
    {
        Configuration sourceConfig = MdClassFactory.eINSTANCE.createConfiguration();
        com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption option =
            (com._1c.g5.v8.dt.metadata.mdclass.FunctionalOption)named(sourceConfig,
                MdClassPackage.Literals.FUNCTIONAL_OPTION, "Premium");
        com._1c.g5.v8.dt.metadata.mdclass.Constant flag = MdClassFactory.eINSTANCE.createConstant();
        flag.setName("Flag");
        sourceConfig.getConstants().add(flag);
        option.setLocation(flag);
        com._1c.g5.v8.dt.metadata.mdclass.CommonCommand command =
            (com._1c.g5.v8.dt.metadata.mdclass.CommonCommand)named(sourceConfig,
                MdClassPackage.Literals.COMMON_COMMAND, "Open");
        TypeDescription types = McoreFactory.eINSTANCE.createTypeDescription();
        types.getTypes().add(proxy(com._1c.g5.v8.dt.mcore.McorePackage.Literals.TYPE,
            URI.createURI("unresolved:/Catalog.Goods")));
        command.setCommandParameterType(types);
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();

        for (MdObject source : List.of(option, command))
        {
            String consequence = source == option ? "both options read the same storage"
                : "the clone appears next to the source";
            IProjectFileSystemSupport fs = files(source);
            String name = "ext_" + source.getName();
            // The base of the destination extension is the source project.
            List<String> inherited = MetadataClonePlan.captureInto(extensionOfTheSource(target, sourceConfig),
                new MetadataClonePlan.Origin(mock(IProject.class), mock(IBmModel.class), sourceConfig, source, fs),
                name, false).kindWarnings;
            assertEquals(String.valueOf(inherited), 1, inherited.size());
            assertTrue(inherited.get(0), inherited.get(0).contains(consequence));
            assertTrue(inherited.get(0), inherited.get(0).endsWith("The source stays in 'Main', the base "
                + "configuration that extension 'Dst' inherits, so the extended configuration has both."));
            assertEquals("The consequence is the same-project one", MetadataClonePlan.kindWarningsFor(source).get(0)
                + " " + extensionOfTheSource(target, sourceConfig).sourceNote("Main"), inherited.get(0));

            // An extension of a third project, and a configuration: the source is not there.
            assertEquals(List.of(), MetadataClonePlan.captureInto(destination(target, true,
                MdClassFactory.eINSTANCE.createConfiguration(), uri -> null),
                new MetadataClonePlan.Origin(mock(IProject.class), mock(IBmModel.class), sourceConfig, source, fs),
                name, false).kindWarnings);
            assertEquals(List.of(), MetadataClonePlan.captureInto(destination(target, false, null, uri -> null),
                new MetadataClonePlan.Origin(mock(IProject.class), mock(IBmModel.class), sourceConfig, source, fs),
                name, false).kindWarnings);
        }
    }

    /** A named object of {@code kind} in the collection of {@code config} that owns the kind. */
    @SuppressWarnings("unchecked")
    private static MdObject named(Configuration config, EClass kind, String name)
    {
        MdObject object = (MdObject)MdClassFactory.eINSTANCE.create(kind);
        object.eSet(kind.getEStructuralFeature("name"), name);
        ((List<EObject>)config.eGet(MetadataClonePlan.collection(config, object))).add(object);
        return object;
    }

    @Test
    public void aDataCompositionSchemaTemplateIsRefusedForAnotherProjectButOtherTemplatesAreNot()
    {
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        MetadataCloneDestination configuration = destination(target, false, null, uri -> null);
        MetadataCloneDestination extension = destination(target, true, MdClassFactory.eINSTANCE.createConfiguration(),
            uri -> null);
        com._1c.g5.v8.dt.metadata.mdclass.CommonTemplate schema = MdClassFactory.eINSTANCE.createCommonTemplate();
        schema.setName("Schema");
        schema.setTemplateType(com._1c.g5.v8.dt.metadata.mdclass.TemplateType.DATA_COMPOSITION_SCHEMA);

        String refused = refusal(() -> configuration.checkName(schema, null));
        assertTrue(refused, refused.contains("CommonTemplate.Schema is a data composition schema"));
        assertTrue(refused, refused.contains("not checked yet"));
        assertTrue(refused, refused.contains("dangling references"));
        assertTrue(refused, refused.contains("omit targetProjectName"));
        assertTrue(refused, refused.contains("export_configuration_to_xml"));
        assertTrue(refusal(() -> extension.checkName(schema, "Copy")).contains("data composition schema"));

        for (com._1c.g5.v8.dt.metadata.mdclass.TemplateType other : new com._1c.g5.v8.dt.metadata.mdclass.TemplateType[] {
            com._1c.g5.v8.dt.metadata.mdclass.TemplateType.TEXT_DOCUMENT,
            com._1c.g5.v8.dt.metadata.mdclass.TemplateType.HTML_DOCUMENT })
        {
            com._1c.g5.v8.dt.metadata.mdclass.CommonTemplate template = MdClassFactory.eINSTANCE.createCommonTemplate();
            template.setName("Plain");
            template.setTemplateType(other);
            configuration.checkName(template, null);
            extension.checkName(template, "Copy");
        }
    }

    @Test
    public void theMissingRefusalNamesEveryReferenceAndTheWayOut()
    {
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        MetadataCloneDestination extension = destination(target, true, MdClassFactory.eINSTANCE.createConfiguration(),
            uri -> null);
        MetadataCloneDestination.MissingReferences adopt =
            extension.missing("Document.Order", List.of("AccumulationRegister.Stock"));
        assertTrue(adopt.getMessage(), adopt.getMessage().contains("AccumulationRegister.Stock"));
        assertTrue(adopt.getMessage(), adopt.getMessage().contains("adopt_metadata_object (projectName 'Base', "
            + "extensionProjectName 'Dst')"));
        assertTrue(adopt.getMessage(), adopt.getMessage().contains("Nothing was written"));
        assertEquals(List.of("AccumulationRegister.Stock"), adopt.references);
        assertNotNull("A missing reference is a final refusal, not a stale source", MetadataClonePlan.Refusal.in(
            new IllegalStateException(adopt)));

        List<String> many = new ArrayList<>();
        for (int i = 0; i < MetadataCloneDestination.MESSAGE_LIMIT + 3; i++)
        {
            many.add("Catalog.C" + i);
        }
        MetadataCloneDestination.MissingReferences create =
            destination(target, false, null, uri -> null).missing("Catalog.Source", many);
        assertTrue(create.getMessage(), create.getMessage().contains("create_metadata"));
        assertFalse(create.getMessage(), create.getMessage().contains("adopt_metadata_object"));
        assertTrue(create.getMessage(), create.getMessage().contains("and 3 more (see missingReferences)"));
        assertFalse(create.getMessage(), create.getMessage().contains("Catalog.C" + MetadataCloneDestination.MESSAGE_LIMIT
            + ","));
        assertEquals(many, create.references);
    }

    /** #1057 part 2: a capture for a member of a set does not refuse the other members of the set. */
    @Test
    public void aCrossCaptureOfASetMemberDoesNotRefuseTheOtherMembers() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        fixture.source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Peer")));
        fixture.source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Gone")));
        MetadataCloneDestination destination = destination(MdClassFactory.eINSTANCE.createConfiguration(), false, null,
            resolver(Set.of(top(SRC, "Catalog.Peer").toString(), top(SRC, "Catalog.Gone").toString())));
        MetadataCloneDestination.MissingReferences refused = assertThrows(
            MetadataCloneDestination.MissingReferences.class, () -> MetadataClonePlan.captureInto(destination,
                fixture.origin(), "Copy", false,
                Set.of("Catalog.Peer")));
        assertEquals(List.of("Catalog.Gone"), refused.references);
        MetadataClonePlan plan = MetadataClonePlan.captureInto(destination, fixture.origin(), "Copy", false,
            Set.of("Catalog.Peer", "Catalog.Gone"));
        assertNotNull(plan.fingerprint);
    }

    @Test
    public void aCrossCaptureRefusesMissingReferencesBeforeAnythingElse() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        fixture.source.getOwners().add(proxy(MdClassPackage.Literals.CATALOG, top(SRC, "Catalog.Gone")));
        MetadataCloneDestination destination = destination(MdClassFactory.eINSTANCE.createConfiguration(), false, null,
            resolver(Set.of(top(SRC, "Catalog.Gone").toString())));
        try
        {
            MetadataClonePlan.captureInto(destination, fixture.origin(), "Copy", false);
            fail("A reference the destination lacks must refuse the preview");
        }
        catch (MetadataCloneDestination.MissingReferences expected)
        {
            assertEquals(List.of("Catalog.Gone"), expected.references);
        }
    }

    @Test
    public void aCrossCaptureBindsTheDestinationAndLeavesTheSameProjectHashAlone() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        String sameProject = fixture.preview().fingerprint;
        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        target.getCatalogs().add(catalog("Sibling"));
        String into = capture(fixture, destination(target, false, null, uri -> null));
        assertEquals("A cross capture is deterministic", into, capture(fixture, destination(target, false, null,
            uri -> null)));
        assertNotEquals("The destination joins the fingerprint", sameProject, into);
        assertEquals("The same-project capture is unchanged", sameProject, fixture.preview().fingerprint);

        assertNotEquals("Another destination project", into, capture(fixture,
            new MetadataCloneDestination(new MetadataCloneDestination.Projects("Other", DST, false, null, null, SRC,
                null), target, null, uri -> null, folder -> false)));
        Configuration base = MdClassFactory.eINSTANCE.createConfiguration();
        String asExtension = capture(fixture, destination(target, true, base, uri -> null));
        assertNotEquals("The destination kind", into, asExtension);
        base.getCatalogs().add(catalog("BaseSibling"));
        assertNotEquals("A base-configuration sibling", asExtension, capture(fixture, destination(target, true, base,
            uri -> null)));
        target.getCatalogs().get(0).setUuid(UUID.randomUUID());
        assertNotEquals("A destination sibling's identity", into, capture(fixture, destination(target, false, null,
            uri -> null)));
        target.setNamePrefix("p_");
        assertNotEquals("The destination configuration root", into, capture(fixture, destination(target, false, null,
            uri -> null)));
    }

    @Test
    public void aCrossCaptureReportsSourceRelationsOnlyAndUsesTheDestinationsPrefixAndFolder() throws Exception
    {
        MetadataCloneFilesFixture fixture = new MetadataCloneFilesFixture();
        Subsystem subsystem = MdClassFactory.eINSTANCE.createSubsystem();
        subsystem.setName("Sales");
        subsystem.getContent().add(fixture.source);
        fixture.config.getSubsystems().add(subsystem);
        fixture.config.setNamePrefix("src_");
        assertEquals("supported", support(fixture.preview()));

        Configuration target = MdClassFactory.eINSTANCE.createConfiguration();
        target.setNamePrefix("ext_");
        MetadataClonePlan into = MetadataClonePlan.captureInto(destination(target, true,
            MdClassFactory.eINSTANCE.createConfiguration(), uri -> null), fixture.origin(), "Copy", false);
        assertEquals("The owner lives in the source project", "reportedOnly", support(into));
        assertEquals(1, into.kindWarnings.size());
        assertTrue(into.kindWarnings.get(0), into.kindWarnings.get(0).contains("namePrefix 'ext_'"));

        List<String> asked = new ArrayList<>();
        MetadataCloneDestination occupied = new MetadataCloneDestination(new MetadataCloneDestination.Projects(DST, DST,
            false, null, null, SRC, null), target, null, uri -> null, folder -> asked.add(folder));
        try
        {
            MetadataClonePlan.captureInto(occupied, fixture.origin(), "Copy", false);
            fail("An existing destination folder must refuse");
        }
        catch (IllegalArgumentException expected)
        {
            assertTrue(expected.getMessage(), expected.getMessage().contains("'src/Catalogs/Copy' already exists in "
                + "project 'Dst'"));
        }
        assertEquals(List.of("src/Catalogs/Copy"), asked);
    }

    private static String support(MetadataClonePlan plan)
    {
        for (JsonElement relation : plan.incoming)
        {
            if ("subsystem".equals(relation.getAsJsonObject().get("kind").getAsString()))
            {
                return relation.getAsJsonObject().get("transferSupport").getAsString();
            }
        }
        throw new AssertionError("no subsystem relation in " + plan.incoming);
    }

    private static String capture(MetadataCloneFilesFixture fixture, MetadataCloneDestination destination)
    {
        return MetadataClonePlan.captureInto(destination, fixture.origin(), "Copy", false).fingerprint;
    }

    /** A destination whose base configuration, if any, is a third project: the source is foreign to it. */
    private static MetadataCloneDestination destination(Configuration target, boolean extension, Configuration base,
        Function<URI, EObject> resolve)
    {
        return new MetadataCloneDestination(new MetadataCloneDestination.Projects(DST, DST, extension,
            base == null ? null : "Base", base == null ? null : BASE, SRC, null), target, base, resolve,
            folder -> false);
    }

    /** An extension destination whose base configuration is the source project. */
    private static MetadataCloneDestination extensionOfTheSource(Configuration target, Configuration base)
    {
        return new MetadataCloneDestination(new MetadataCloneDestination.Projects(DST, DST, true, "Main", SRC, SRC,
            null), target, base, uri -> null, folder -> false);
    }

    /** A configuration destination that the source project, an extension, extends. */
    private static MetadataCloneDestination baseOfTheSource(Configuration target)
    {
        return new MetadataCloneDestination(new MetadataCloneDestination.Projects(DST, DST, false, null, null, SRC,
            DST), target, null, uri -> null, folder -> false);
    }

    /** An extension destination of the configuration that the source project, another extension, extends too. */
    private static MetadataCloneDestination siblingOfTheSource(Configuration target, Configuration base)
    {
        return new MetadataCloneDestination(new MetadataCloneDestination.Projects(DST, DST, true, "Main", BASE, SRC,
            BASE), target, base, uri -> null, folder -> false);
    }

    /** The filesystem boundary of a source that is one metadata file. */
    private static IProjectFileSystemSupport files(MdObject source) throws Exception
    {
        IProjectFileSystemSupport fs = mock(IProjectFileSystemSupport.class);
        IFile file = MetadataCloneFilesFixture.file(source.getName() + "/" + source.getName() + ".mdo", true,
            "<Object/>");
        IFolder folder = mock(IFolder.class);
        IFolder collection = mock(IFolder.class);
        when(fs.getFile(source)).thenReturn(file);
        when(file.getParent()).thenReturn(folder);
        when(folder.getProjectRelativePath()).thenReturn(new Path("src/Catalogs/" + source.getName()));
        when(folder.getParent()).thenReturn(collection);
        when(collection.getProjectRelativePath()).thenReturn(new Path("src/Catalogs"));
        return fs;
    }

    private static String refusal(Runnable call)
    {
        try
        {
            call.run();
        }
        catch (MetadataClonePlan.Refusal expected)
        {
            return expected.getMessage();
        }
        throw new AssertionError("expected a refusal");
    }

    private static Function<URI, EObject> resolver(Set<String> resolvable)
    {
        return uri -> resolvable.contains(uri.toString()) ? MdClassFactory.eINSTANCE.createCatalog() : null;
    }

    private static Catalog catalog(String name)
    {
        Catalog result = MdClassFactory.eINSTANCE.createCatalog();
        result.setName(name);
        result.setUuid(UUID.randomUUID());
        return result;
    }

    private static URI top(String namespace, String fqn)
    {
        return BmUriUtil.createTopBmObjectUri(namespace, fqn);
    }

    private static URI member(String namespace, String fqn, String path)
    {
        return BmUriUtil.createContainedBmObjectUri(namespace, fqn, path);
    }

    @SuppressWarnings("unchecked")
    private static <T extends EObject> T proxy(EClass type, URI uri)
    {
        EObject result = EcoreUtil.create(type);
        ((InternalEObject)result).eSetProxyURI(uri);
        return (T)result;
    }
}
