"""Identifier splitter and keyword tokenizer for the Phase 0A benchmark (card #1129, section 2).

Splits on '.', '_' and other non-alphanumerics, at a lower->upper change, before the last capital
of an upper-case run that is followed by lower case, at a Latin<->Cyrillic change and at a
letter<->digit change. Emits a linear stream (no stacked original token).
"""
import re
import unicodedata

import snowballstemmer

_WORD = re.compile(r"[^\W_]+", re.UNICODE)
_STEM_RU = snowballstemmer.stemmer("russian")
_STEM_EN = snowballstemmer.stemmer("english")

# Declaration tokens only (card section 2): general BSL keywords are meaningful in method names.
DECLARATION_STOP = {
    "процедура", "функция", "экспорт", "знач",
    "procedure", "function", "export", "val",
}


def _script(ch):
    if not ch.isalpha():
        return None
    name = unicodedata.name(ch, "")
    if name.startswith("CYRILLIC"):
        return "cyr"
    if name.startswith("LATIN"):
        return "lat"
    return "other"


def _kind(ch):
    if ch.isdigit():
        return "D"
    if ch.isupper():
        return "U"
    if ch.islower():
        return "L"
    return "O"


def split_word(word):
    """Split one alphanumeric run into parts, keeping the original case."""
    parts = []
    start = 0
    for i in range(1, len(word)):
        prev, cur = word[i - 1], word[i]
        kp, kc = _kind(prev), _kind(cur)
        boundary = False
        if (kp == "D") != (kc == "D"):
            boundary = True
        elif kp != "D" and kc != "D" and _script(prev) != _script(cur):
            boundary = True
        elif kp == "L" and kc == "U":
            boundary = True
        elif kp == "U" and kc == "U" and i + 1 < len(word) and _kind(word[i + 1]) == "L":
            boundary = True
        if boundary:
            parts.append(word[start:i])
            start = i
    parts.append(word[start:])
    return [p for p in parts if p]


def split_identifier(text):
    """All parts of all identifiers in text, original case."""
    out = []
    for m in _WORD.finditer(text):
        out.extend(split_word(m.group(0)))
    return out


def words_of(text):
    """Human-readable split form, e.g. 'ЗначениеРеквизитаОбъекта' -> 'Значение Реквизита Объекта'."""
    return " ".join(split_identifier(text))


def stem(token):
    if _script(token[0]) == "cyr":
        return _STEM_RU.stemWord(token)
    if _script(token[0]) == "lat":
        return _STEM_EN.stemWord(token)
    return token


def bm25_tokens(text, stop=DECLARATION_STOP):
    toks = []
    for part in split_identifier(text):
        low = part.lower().replace("ё", "е")
        if low in stop:
            continue
        toks.append(stem(low))
    return toks
