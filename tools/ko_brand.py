#!/usr/bin/env python3
"""Shows this fork as Griffin (그리핀) without editing upstream's string files.

Every upstream string that names the app is copied, renamed, into
app/src/brand/res/<values dir>/strings_brand.xml. That directory is a resource
source of both product flavours, which outranks src/main, so the copies win and
upstream's files stay untouched -- a merge never conflicts on them.

Run it again after merging a new upstream (BrandStringsTest fails until then):

    python3 tools/ko_brand.py

Strings that mean upstream itself keep its name: the official BitChord server,
the BitChord watch app, BitChord's testers. Korean particles follow the new
name's final consonant (BitChord를 -> 그리핀을).

English carries one thing more: where the two Griffin apps agreed on another word
("Queue" is "Up Next"), tools/ko_terms.json holds upstream's text ("from") and ours
("to"), and the copy written here is ours. An upstream edit of such a string stops
the tool until "from" and "to" are looked at again. Korean needs no such list:
values-ko/strings.xml is this fork's own wording already, and is edited in place.
"""
import glob
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
MAIN = os.path.join(ROOT, "app/src/main/res")
BRAND = os.path.join(ROOT, "app/src/brand/res")
TERMS = os.path.join(ROOT, "tools/ko_terms.json")
OLD = "BitChord"
NEW = "Griffin"
NEW_KO = NEW  # read 그리핀: particles still follow its final consonant (Griffin을)

# These name upstream's own things, not this app.
KEEP = {
    "tester_code_message",  # BitChord's addon testers
    "listen_together_official_server_dialog_message",  # the official BitChord server
    "wear_os_section",  # the watch app is BitChord's
    "wear_os_not_installed",
    "wear_os_installing",
    "about_griffin_subtitle",  # this fork's own credits: "built on BitChord"
    "upstream_project_row",
    "upstream_project_subtitle",
}

# 그리핀 ends in a consonant: the particles that change after one. Longer forms first.
KO_PARTICLES = (
    ("로부터", "으로부터"), ("로는", "으로는"), ("로도", "으로도"), ("로서", "으로서"), ("로써", "으로써"),
    ("와의", "과의"), ("라는", "이라는"), ("라고", "이라고"), ("예요", "이에요"), ("였", "이었"),
    ("를", "을"), ("가", "이"), ("는", "은"), ("와", "과"), ("로", "으로"), ("랑", "이랑"), ("야", "이야"),
)
# What may follow a bare particle: anything but more Hangul (so "가" in "BitChord가요" is not one).
AFTER = r"(?![가-힣])"

# Turkish suffixes follow the last vowel: BitChord's back "o" -> Griffin's front "i".
TR_SUFFIXES = (("unkinden", "inkinden"), ("undan", "inden"), ("una", "ine"), ("un", "in"), ("u", "i"),
               ("dan", "den"), ("da", "de"), ("a", "e"))


def rename_ko(text):
    for after_vowel, after_consonant in KO_PARTICLES:
        text = re.sub(OLD + after_vowel + AFTER, NEW_KO + after_consonant, text)
    return text.replace(OLD, NEW_KO)


def rename_tr(text):
    for back, front in TR_SUFFIXES:
        text = re.sub(OLD + r"(\\?['’])" + back + r"(?![a-zçğıöşü])", NEW + r"\g<1>" + front, text)
    return text.replace(OLD, NEW)


def rename(text, korean, turkish=False):
    # The download folder keeps one, Latin name in every language.
    text = text.replace("Music/" + OLD, "Music/" + NEW)
    # Upstream's update dialog writes the name in lower case ("bitchord 1.10 …").
    text = re.sub(r"\bbitchord\b", OLD, text)
    if korean:
        return rename_ko(text)
    return rename_tr(text) if turkish else text.replace(OLD, NEW)


def names_app(body):
    return OLD.lower() in body.lower()


STRING = re.compile(r'(<string\s+name="([^"]+)"[^>]*>)(.*?)(</string>)', re.S)
PLURALS = re.compile(r'(<plurals\s+name="([^"]+)"[^>]*>)(.*?)(</plurals>)', re.S)


def overrides(path, korean, turkish, terms):
    out, text, left = [], open(path, encoding="utf-8").read(), dict(terms)
    for pattern in (STRING, PLURALS):
        for m in pattern.finditer(text):
            name, body = m.group(2), m.group(3)
            term = left.pop(name, None)
            if term:
                if term["from"] != body:
                    sys.exit(f"{name}: upstream's English changed; update tools/ko_terms.json\n  {body}")
                body = term["to"]
            if term or (names_app(body) and name not in KEEP):
                out.append(f"    {m.group(1)}{rename(body, korean, turkish) if name not in KEEP else body}{m.group(4)}")
    if left:
        sys.exit(f"upstream dropped {sorted(left)}: take them out of tools/ko_terms.json")
    return out


def write_brand():
    written = set()
    with open(TERMS, encoding="utf-8") as f:
        terms = json.load(f)
    for path in sorted(glob.glob(os.path.join(MAIN, "values*", "strings.xml"))):
        folder = os.path.basename(os.path.dirname(path))
        korean = folder == "values-ko"
        lines = overrides(path, korean, folder == "values-tr", terms if folder == "values" else {})
        if not lines:
            continue
        os.makedirs(os.path.join(BRAND, folder), exist_ok=True)
        target = os.path.join(BRAND, folder, "strings_brand.xml")
        with open(target, "w", encoding="utf-8") as f:
            f.write('<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by tools/ko_brand.py from '
                    f'src/main/res/{folder}/strings.xml: do not edit. -->\n<resources>\n')
            f.write("\n".join(lines) + "\n</resources>\n")
        written.add(target)
        print(f"{folder}: {len(lines)} strings")
    for stale in glob.glob(os.path.join(BRAND, "values*", "strings_brand.xml")):
        if stale not in written:
            os.remove(stale)


def rename_in_place(paths):
    """Files that are this fork's own (KO strings) or that a flavour cannot overlay (Compose resources)."""
    for path in paths:
        korean = "values-ko" in path
        turkish = "values-tr" in path
        s = open(path, encoding="utf-8").read()

        def sub(m):
            if m.group(2) in KEEP or OLD not in m.group(3):
                return m.group(0)
            return m.group(1) + rename(m.group(3), korean, turkish) + m.group(4)

        t = STRING.sub(sub, s)
        if t != s:
            open(path, "w", encoding="utf-8").write(t)
            print("renamed in", os.path.relpath(path, ROOT))


if __name__ == "__main__":
    write_brand()
    rename_in_place(sorted(glob.glob(os.path.join(MAIN, "values*", "strings_ko.xml"))))
    rename_in_place(sorted(glob.glob(os.path.join(ROOT, "sharedUi/src/commonMain/composeResources/values*/strings.xml"))))
