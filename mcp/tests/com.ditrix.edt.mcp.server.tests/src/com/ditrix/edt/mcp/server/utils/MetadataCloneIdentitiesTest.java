// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 DitriX
package com.ditrix.edt.mcp.server.utils;

import static org.junit.Assert.*;

import java.util.List;
import java.util.UUID;

import org.junit.Test;

import com._1c.g5.v8.dt.metadata.mdclass.MdClassFactory;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.MetadataSetReferences.Member;

public class MetadataCloneIdentitiesTest
{
    private static MdObject catalog(String name)
    {
        var catalog = MdClassFactory.eINSTANCE.createCatalog();
        catalog.setName(name);
        var section = MdClassFactory.eINSTANCE.createCatalogTabularSection();
        section.setName(name + "Rows");
        var attribute = MdClassFactory.eINSTANCE.createTabularSectionAttribute();
        attribute.setName(name + "Value");
        section.getAttributes().add(attribute);
        catalog.getTabularSections().add(section);
        MetadataClonePlan.graph(catalog).values().forEach(node -> ((MdObject)node).setUuid(UUID.randomUUID()));
        return catalog;
    }

    @Test
    public void everyTopAndNestedMetadataIdentityMustBeFresh()
    {
        List<Member> members = List.of(new Member(catalog("Old_A"), catalog("New_A")),
            new Member(catalog("Old_B"), catalog("New_B")));
        MetadataCloneIdentities.validate(members);
        for (Member member : members)
        {
            var sources = MetadataClonePlan.graph(member.source());
            for (var entry : MetadataClonePlan.graph(member.copy()).entrySet())
            {
                MdObject clone = (MdObject)entry.getValue();
                UUID valid = clone.getUuid();
                for (UUID bad : new UUID[] {null, ((MdObject)sources.get(entry.getKey())).getUuid(),
                    members.get(0).source().getUuid()})
                {
                    clone.setUuid(bad);
                    var error = assertThrows(IllegalStateException.class,
                        () -> MetadataCloneIdentities.validate(members));
                    assertTrue(error.getMessage(), error.getMessage().contains(member.source().getName()));
                    assertTrue(error.getMessage(), error.getMessage().contains(entry.getKey()));
                }
                clone.setUuid(valid);
            }
        }
        MetadataCloneIdentities.validate(members);
    }

    @Test
    public void clonesCannotShareAnIdentityAcrossDifferentSetMembers()
    {
        List<Member> members = List.of(new Member(catalog("Old_A"), catalog("New_A")),
            new Member(catalog("Old_B"), catalog("New_B")));
        members.get(1).copy().setUuid(members.get(0).copy().getUuid());
        assertThrows(IllegalStateException.class, () -> MetadataCloneIdentities.validate(members));
    }

    @Test
    public void cloneOnlyMetadataMembersMustAlsoHaveFreshIdentities()
    {
        var source = MdClassFactory.eINSTANCE.createCatalog();
        source.setName("Old_A");
        source.setUuid(UUID.randomUUID());
        var copy = MdClassFactory.eINSTANCE.createCatalog();
        copy.setName("New_A");
        copy.setUuid(UUID.randomUUID());
        var extra = MdClassFactory.eINSTANCE.createCatalogAttribute();
        extra.setName("Generated");
        copy.getAttributes().add(extra);
        var members = List.of(new Member(source, copy));
        for (UUID bad : new UUID[] {null, source.getUuid(), copy.getUuid()})
        {
            extra.setUuid(bad);
            assertThrows(IllegalStateException.class, () -> MetadataCloneIdentities.validate(members));
        }
        extra.setUuid(UUID.randomUUID());
        MetadataCloneIdentities.validate(members);
    }

    @Test
    public void exchangePlansRequireFreshDistinctThisNodeIdentities()
    {
        var source = MdClassFactory.eINSTANCE.createExchangePlan();
        source.setName("Old_Plan");
        source.setUuid(UUID.randomUUID());
        source.setThisNode(UUID.randomUUID());
        var clone = MdClassFactory.eINSTANCE.createExchangePlan();
        clone.setName("New_Plan");
        clone.setUuid(UUID.randomUUID());
        List<Member> members = List.of(new Member(catalog("Old_A"), catalog("New_A")), new Member(source, clone));
        for (UUID invalid : new UUID[] {null, source.getThisNode(), source.getUuid(), clone.getUuid(),
            members.get(0).copy().getUuid()})
        {
            clone.setThisNode(invalid);
            assertTrue(assertThrows(IllegalStateException.class, () -> MetadataCloneIdentities.validate(members))
                .getMessage().contains("thisNode UUID"));
        }
        clone.setThisNode(UUID.randomUUID());
        MetadataCloneIdentities.validate(members);
    }

    @Test
    public void missingAndReusedMemberObjectsAreRefused()
    {
        MdObject source = catalog("Old_A");
        assertThrows(IllegalStateException.class,
            () -> MetadataCloneIdentities.validate(List.of(new Member(source, source))));
        var copy = MdClassFactory.eINSTANCE.createCatalog();
        copy.setName("New_A");
        copy.setUuid(UUID.randomUUID());
        assertThrows(IllegalStateException.class,
            () -> MetadataCloneIdentities.validate(List.of(new Member(source, copy))));
    }
}
