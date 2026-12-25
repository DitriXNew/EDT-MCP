/**
 * MCP Server for EDT
 * Copyright (C) 2025 DitriX (https://github.com/DitriXNew)
 * Licensed under AGPL-3.0-or-later
 */

package com.ditrix.edt.mcp.server.tools.rename;

import java.util.Collection;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

import org.eclipse.core.resources.IFile;
import org.eclipse.ltk.core.refactoring.Change;
import org.eclipse.text.edits.TextEdit;

import com._1c.g5.v8.dt.lcore.refactoring.IFullTextSearchChange;
import com._1c.g5.v8.dt.refactoring.core.INativeChangeRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.IRefactoring;
import com._1c.g5.v8.dt.refactoring.core.IRefactoringItem;
import com._1c.g5.v8.dt.refactoring.core.ltk.BmObjectTextContentChange;
import com.ditrix.edt.mcp.server.host.Log;
import com.ditrix.edt.mcp.server.utils.BslLiteralScanner;
import com.ditrix.edt.mcp.server.utils.BslModuleText;

/** Tells the kinds of text matches apart and applies the requested text policy to native changes. */
final class RenameTextOccurrences
{
    /** An edit EDT derived from a reference, or a model-side text edit. */
    static final String KIND_REFERENCE = "reference"; //$NON-NLS-1$
    /** The old name after the target's type or owner ({@code Catalog.Old}), wherever it stands. */
    static final String KIND_QUALIFIED = "text-qualified"; //$NON-NLS-1$
    /** The old name alone in code or in a string literal: query text, a name passed to a method. */
    static final String KIND_CODE = "text-code"; //$NON-NLS-1$
    /** The old name alone in a comment or in an NStr text: nothing that runs reads it as a name. */
    static final String KIND_WORD = "text-word"; //$NON-NLS-1$

    private static final String NSTR_EN = "NStr"; //$NON-NLS-1$
    private static final String NSTR_RU = "\u041D\u0421\u0442\u0440"; // НСтр //$NON-NLS-1$

    private final MetadataRenameService service;
    private RenameTextTarget target;
    /** One verdict per leaf, so the policy, the rows and the signature cannot disagree. */
    private final Map<Change, String> kinds = new IdentityHashMap<>();
    private final Map<IFile, ModuleText> modules = new HashMap<>();

    /** A module's text and where its literals and comments are. */
    private record ModuleText(BslModuleText.OffsetText source, BslLiteralScanner.TextRegions regions)
    {
    }

    RenameTextOccurrences(MetadataRenameService service)
    {
        this.service = service;
    }

    static boolean isText(String kind)
    {
        return KIND_QUALIFIED.equals(kind) || KIND_CODE.equals(kind) || KIND_WORD.equals(kind);
    }

    /**
     * The only text-policy mutation point, shared by preview and confirm before either signs the
     * tree. The existing leaf walk preserves numbering and never disables composites or plain items.
     * EDT makes every whole-word match its own leaf: the file-level composite that groups a file's
     * matches carries no full-text marker, and each child edit becomes a separate full-text leaf
     * with its own '#' index, so the policy (like disableIndices) skips matches one by one.
     * Ambiguous model-side text edits stay references.
     *
     * @param objectFqn the normalized address being renamed; decides what counts as qualified
     * @return the leaves the policy switched off, or -1 under include, which switches off none
     */
    int applyPolicy(String objectFqn, Collection<IRefactoring> refactorings)
    {
        target = new RenameTextTarget(objectFqn);
        if (service.textPolicy == RenameTextPolicy.INCLUDE)
        {
            return -1;
        }
        int[] skipped = {0};
        walkLeaves(refactorings, (leaf, item) -> {
            service.control.checkCanceled();
            if (service.textPolicy.skips(kindOf(leaf)))
            {
                leaf.setEnabled(false);
                skipped[0]++;
            }
        });
        return skipped[0];
    }

    /** The text matches of the plan as it now stands, by kind and by whether the rename changes them. */
    RenameTextCounts count(Collection<IRefactoring> refactorings)
    {
        RenameTextCounts counts = new RenameTextCounts();
        walkLeaves(refactorings, (leaf, item) -> {
            String kind = kindOf(leaf);
            if (isText(kind))
            {
                counts.add(kind, leaf.isEnabled() && item.isChecked());
            }
        });
        return counts;
    }

    private static void walkLeaves(Collection<IRefactoring> refactorings,
        java.util.function.BiConsumer<Change, INativeChangeRefactoringItem> consumer)
    {
        for (IRefactoring refactoring : refactorings)
        {
            Collection<IRefactoringItem> items = refactoring.getItems();
            if (items == null)
            {
                continue;
            }
            for (IRefactoringItem item : items)
            {
                if (item instanceof INativeChangeRefactoringItem nativeItem && nativeItem.getNativeChange() != null)
                {
                    MetadataRenameService.walkLeafChanges(nativeItem.getNativeChange(), new int[1],
                        (leaf, index) -> consumer.accept(leaf, nativeItem));
                }
            }
        }
    }

    /**
     * EDT also marks BmObjectTextContentChange as full text; that class cannot distinguish
     * model-side textual hits from semantic edits. Keep those leaves as references on every version.
     */
    private static boolean isTextOccurrence(Change leaf)
    {
        return leaf instanceof IFullTextSearchChange && !(leaf instanceof BmObjectTextContentChange<?>);
    }

    /** The kind of a leaf: a reference, or one of the three text kinds. */
    String kindOf(Change leaf)
    {
        return kinds.computeIfAbsent(leaf, this::classify);
    }

    /** A match whose place cannot be read counts as code: only a proven ordinary word may be left alone. */
    private String classify(Change leaf)
    {
        if (!isTextOccurrence(leaf))
        {
            return KIND_REFERENCE;
        }
        IFile file = RenameEdits.getIFile(leaf);
        TextEdit edit = RenameEdits.getChangeEdit(leaf);
        ModuleText module = file == null || edit == null || target == null ? null
            : modules.computeIfAbsent(file, RenameTextOccurrences::read);
        String kind = null;
        if (module != null)
        {
            for (TextEdit match : RenameEdits.getLeafEdits(edit))
            {
                String found = classify(module.source().text(), module.regions(), target,
                    module.source().at(match.getOffset()));
                // One index switches all edits of a leaf, so a single word cannot take the others with it.
                kind = kind == null || kind.equals(found) ? found : KIND_CODE;
            }
        }
        return kind == null ? KIND_CODE : kind;
    }

    /** The kind of the match at {@code offset} of a module's text. */
    static String classify(String text, BslLiteralScanner.TextRegions regions, RenameTextTarget target, int offset)
    {
        if (!target.isAt(text, offset))
        {
            return KIND_CODE;
        }
        if (target.isQualifiedAt(text, offset))
        {
            return KIND_QUALIFIED;
        }
        return regions.inComment(offset) || isNStrText(text, regions, regions.literalStart(offset)) ? KIND_WORD : KIND_CODE;
    }

    /** Whether the literal opened at {@code quote} is the first thing in the parentheses of the built-in NStr. */
    private static boolean isNStrText(String text, BslLiteralScanner.TextRegions regions, int quote)
    {
        int open = lastCode(text, regions, quote);
        if (open < 0 || text.charAt(open) != '(')
        {
            return false;
        }
        int end = lastCode(text, regions, open) + 1;
        int start = end;
        while (start > 0 && RenameTextTarget.isNamePart(text.charAt(start - 1)))
        {
            start--;
        }
        String call = text.substring(start, end);
        if (!NSTR_EN.equalsIgnoreCase(call) && !NSTR_RU.equalsIgnoreCase(call))
        {
            return false;
        }
        // A method of that name of a module or an object is not the built-in function.
        int before = lastCode(text, regions, start);
        return before < 0 || text.charAt(before) != '.';
    }

    /** The offset of the last character of code before {@code end}, past white space and comments, or negative. */
    private static int lastCode(String text, BslLiteralScanner.TextRegions regions, int end)
    {
        int index = end - 1;
        while (index >= 0 && (Character.isWhitespace(text.charAt(index)) || regions.inComment(index)))
        {
            index--;
        }
        return index;
    }

    private static ModuleText read(IFile file)
    {
        try
        {
            BslModuleText.OffsetText source = BslModuleText.readOffsetText(file);
            return new ModuleText(source, BslLiteralScanner.regions(source.text()));
        }
        catch (Exception e)
        {
            Log.warning("Could not read a module to classify its rename text matches: " + e); //$NON-NLS-1$
            return new ModuleText(new BslModuleText.OffsetText("", 0), BslLiteralScanner.regions("")); //$NON-NLS-1$ //$NON-NLS-2$
        }
    }
}
