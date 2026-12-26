/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.utils;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.ecore.InternalEObject;

import com._1c.g5.v8.bm.core.BmUriUtil;
import com._1c.g5.v8.dt.mcore.CommandGroupCategory;
import com._1c.g5.v8.dt.mcore.NamedElement;
import com._1c.g5.v8.dt.mcore.StandardCommandGroup;
import com._1c.g5.v8.dt.metadata.mdclass.Configuration;
import com._1c.g5.v8.dt.metadata.mdclass.MdObject;
import com.ditrix.edt.mcp.server.utils.MetadataPropertyRead.Rendered;

/** Renders the identity and display name of object references and command groups. */
public final class MetadataReferenceLabels
{
    /** A contained member, a form included, needs its owner to distinguish namesakes and to be written back. */
    public static String memberAddress(MdObject target)
    {
        if ((target.eContainer() instanceof MdObject owner && !(owner instanceof Configuration))
            || (target.eClass() != null && ReferencedTopObjects.folderFor(target.eClass()) != null))
        {
            return MetadataNodeResolver.referenceAddressOf(target);
        }
        return null;
    }

    private MetadataReferenceLabels()
    {
    }

    /**
     * One PRESENT reference target, as the pair this class deals in: the cell a reader sees and the
     * identity a comparison uses.
     *
     * <p>Everything that reaches here is present - {@link MetadataPropertyRead#renderCurrent} answers
     * {@link Rendered#ABSENT} for a feature whose {@code eGet} is {@code null}, before the switch -
     * so this method never answers absent. It used to, for every target that is not an
     * {@link MdObject}, and {@link MetadataReferenceKinds#classifyReference} deliberately admits a family that is not:
     * a reference declared against the mcore {@code CommandGroup} interface (issue #262). Read from
     * the platform's own model, that interface has three concrete types - the metadata
     * {@code CommandGroup} (an {@code MdObject}), the platform's {@code StandardCommandGroup}, and
     * the command-interface derived-data {@code UnresolvedGroup} - and only the first was rendered.
     * The other two came back as {@code (null, null, not-failed)}, which is the SAME answer as
     * "this command has no group", so a command sitting in one standard group on one side and
     * another on the other side compared EQUAL and vanished from the differing properties.</p>
     *
     * <p>What a target is CALLED is a separate question with more than one answer -
     * {@link #referenceTargetName}. What a target IS always has one: its type, which is why the
     * identity is built from the type even when there is no name to hang on it.</p>
     *
     * @param value the reference value, never {@code null}
     * @return the rendering; {@link Rendered#READ_FAILED} only for a value with neither a name nor an
     *     EClass name, which no object of a generated EMF model is
     */
    static Rendered referenceTarget(Object value)
    {
        if (value instanceof MdObject md)
        {
            if (md.eIsProxy())
            {
                return Rendered.of(referenceAddress(md));
            }
            String address = md instanceof com._1c.g5.v8.dt.metadata.mdclass.Subsystem subsystem
                && subsystem.getName() != null && !subsystem.getName().isBlank()
                && subsystem.getParentSubsystem() != null
                ? SubsystemUtils.confirmedChainFqn(subsystem) : memberAddress(md);
            if (address != null)
            {
                return Rendered.present(address, address);
            }
        }
        String name = referenceTargetName(value);
        return value instanceof EObject
            ? Rendered.present(name, qualifiedName((EObject)value, name))
            // Unreachable through an EReference, whose values are EObjects by definition. Kept so
            // that a value this method cannot type is still not published as an absent one.
            : Rendered.present(name, name);
    }

    /**
     * What the PLATFORM calls a reference target, asked of the interface that actually declares the
     * name rather than of one accessor assumed to be universal.
     *
     * <p>{@code MdObject.getName()} is NOT universal. {@link MdObject} declares its own
     * {@code String[1] name} and does not extend mcore's {@link NamedElement}: the two naming
     * contracts are unrelated types that spell the accessor alike. (Read from {@code model/
     * MdClass.xcore} and {@code model/Mcore.xcore} inside the EDT bundles - the Javadoc shows the
     * accessors but not which interface introduces them.) The admitted targets, and their answer:</p>
     * <ul>
     * <li>an {@link MdObject} - {@code MdObject.getName()}, e.g. {@code Sales};</li>
     * <li>an mcore {@link NamedElement} - its own {@code getName()}. The
     * {@code StandardCommandGroup} the {@code CommandGroup} interface admits is a
     * {@code DuallyNamedElement}, which extends {@code NamedElement}, so the general interface
     * answers it; the platform's catalogue of those names is
     * {@code IEObjectStandardCommandGroupNames} ({@code FormCommandBarImportant},
     * {@code NavigationPanelSeeAlso}, ...), and that is the token a {@code .mdo} stores. A group
     * that carries no name still carries the {@code category} its own class declares, and the
     * category is what the rest of this server already prints for such a group (the formatter layer
     * elects the enum as a wrapper's primary value), so it stands in - a half-built group is still
     * not the same value as a differently-categorised one;</li>
     * <li>anything else, including the derived-data {@code UnresolvedGroup} that lives in another
     * bundle - no name. It is not thereby absent: {@link #referenceTarget} still identifies it by
     * its type.</li>
     * </ul>
     *
     * <p>A standard group is not addressable by FQN, so {@code modify_metadata} takes it as the bare
     * identifier the platform itself uses - the English {@code name} or the Russian {@code nameRu}
     * (issue #508). Reading and reporting one is what was missing here.</p>
     *
     * @param value the reference target, never {@code null}
     * @return the target's name, or {@code null} when the platform gives it none
     */
    private static String referenceTargetName(Object value)
    {
        if (value instanceof MdObject)
        {
            return ((MdObject)value).getName();
        }
        if (value instanceof StandardCommandGroup && ((EObject)value).eIsProxy())
        {
            // The platform's unresolved proxy - what modify_metadata writes (issue #508). None of its
            // attributes is loaded: the name is null and the category its default literal, which is
            // another group's. The platform keys each group by name in the proxy URI's fragment
            // (StdCommandGroupLoader appends "/" + name), so that is where its name is read.
            return standardCommandGroupNameFromProxyUri(((InternalEObject)value).eProxyURI());
        }
        if (value instanceof NamedElement)
        {
            String name = ((NamedElement)value).getName();
            if (name != null && !name.isEmpty())
            {
                return name;
            }
            if (value instanceof StandardCommandGroup)
            {
                // Rendered through the literal NAME, the same vocabulary the ENUM kind publishes.
                CommandGroupCategory category = ((StandardCommandGroup)value).getCategory();
                return category == null ? null : category.getName();
            }
        }
        return null;
    }

    /**
     * How a command's {@code group} is printed wherever it is read back (issue #733): a configuration
     * group as its {@code CommandGroup.<Name>} FQN, a platform standard group by the name
     * {@code modify_metadata} takes ({@code ActionsPanelTools}), its category only when it has no name -
     * the {@link #referenceTargetName} rule, qualified for an {@link MdObject}.
     *
     * <p>The formatter's generic "first enum attribute" rendering answers neither: it reads a
     * configuration group's {@code objectBelonging} ({@code Native}) and a standard group's
     * {@code category}, which every group of one panel shares.</p>
     *
     * <p>An unresolved proxy whose URI names no group is printed as that URI: its attributes are
     * not loaded, so the generic rendering would print a default category as if it were real.</p>
     *
     * @param group the group, may be {@code null}
     * @return the label, or {@code null} when the platform gives the group no name or category
     */
    public static String commandGroupLabel(EObject group)
    {
        if (group == null)
        {
            return null;
        }
        String name = referenceTargetName(group);
        if (name == null && group.eIsProxy())
        {
            return String.valueOf(((InternalEObject)group).eProxyURI());
        }
        return group instanceof MdObject && name != null ? qualifiedName(group, name) : name;
    }

    /**
     * A reference target as {@code Type.Name} - the form that still says WHICH object it is once
     * the bare {@code Name} no longer does.
     *
     * <p>A broad reference (a subsystem's {@code content} is declared against the abstract
     * {@code MdObject}, so it holds objects of any type) can name {@code Catalog.Foo} on one side
     * and {@code Document.Foo} on the other. Both render {@code Foo}, and a consumer comparing the
     * rendered text called them equal - see {@link PropertyInfo#valueIdentity}.</p>
     *
     * <p>The type is the object's CONCRETE EClass, not the reference's declared target type: it is
     * the declared type being broad that creates the ambiguity in the first place, so only the
     * actual object can resolve it.</p>
     *
     * <p>A target with NO name is identified by that type alone. The alternative - no identity -
     * is the empty string an unset reference carries, and "points at an unnamed object" and "points
     * at nothing" are not the same fact. Two unnamed targets of the same type do collapse into one
     * identity; that is the same semantic-identity limit {@link PropertyInfo#valueIdentity} states
     * for two same-named targets under different owners, and it is the safe direction: a comparison
     * of two different models has no object identity it could use instead.</p>
     *
     * @param object the reference target, never {@code null}
     * @param name the target's name, or {@code null} / empty when it has none
     * @return {@code Type.Name}; the bare type when there is no name; the bare name when the object
     *     has no EClass name to qualify by; {@code null} when it has neither
     */
    static String qualifiedName(EObject object, String name)
    {
        EClass type = object.eClass();
        String typeName = type == null ? null : type.getName();
        if (name == null || name.isEmpty())
        {
            return typeName;
        }
        return typeName == null ? name : typeName + '.' + name;
    }

    /**
     * The name of a platform standard command group, read off its proxy URI - but only a URI of the
     * platform's own catalogue. The versioned {@code CommandGroupProvider} roots it at
     * {@code v8:/CommandGroup/Std/<version>} and {@code StdCommandGroupLoader} appends
     * {@code "/" + name}; a fragment of any other URI (a BM object path, another catalogue's key) is
     * not a group name and is not offered as one.
     */
    private static String standardCommandGroupNameFromProxyUri(URI proxyUri)
    {
        if (proxyUri == null || !"v8".equals(proxyUri.scheme()) || proxyUri.segmentCount() < 2 //$NON-NLS-1$
            || !"CommandGroup".equals(proxyUri.segment(0)) || !"Std".equals(proxyUri.segment(1))) //$NON-NLS-1$ //$NON-NLS-2$
        {
            return null;
        }
        String fragment = proxyUri.fragment();
        return commandGroupName(fragment);
    }

    private static String commandGroupName(String fragment)
    {
        if (fragment == null || !fragment.startsWith("/")) //$NON-NLS-1$
        {
            return null;
        }
        String name = fragment.substring(1);
        return name.isEmpty() || name.indexOf('/') >= 0 ? null : name;
    }

    private static final String UNRESOLVED_METADATA = "[unresolved metadata]"; //$NON-NLS-1$

    /** Keep a dangling reference visible with the address its proxy still carries. */
    public static String referenceAddress(MdObject member)
    {
        if (member == null)
        {
            return UNRESOLVED_METADATA;
        }
        if (member.eIsProxy())
        {
            URI uri = member instanceof InternalEObject ? ((InternalEObject)member).eProxyURI() : null;
            String carried = proxyAddress(uri);
            return carried == null ? UNRESOLVED_METADATA : UNRESOLVED_METADATA + " " + carried; //$NON-NLS-1$
        }
        return MetadataNodeResolver.addressOf(member);
    }

    /** The address a proxy URI carries: a BM URI's top-object FQN, otherwise the URI itself. */
    private static String proxyAddress(URI uri)
    {
        if (uri == null)
        {
            return null;
        }
        try
        {
            if (BmUriUtil.isBmUri(uri))
            {
                String fqn = BmUriUtil.extractTopObjectFqn(uri);
                if (fqn != null && !fqn.isEmpty())
                {
                    return fqn;
                }
            }
        }
        catch (RuntimeException e)
        {
            // Not a well-formed BM URI: fall back to the URI text below.
        }
        return uri.toString();
    }
}
