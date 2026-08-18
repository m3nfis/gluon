#!/usr/bin/env python3
"""Build the street-type abbreviation table used to expand what users type.

Source data is libpostal's per-language street_types dictionaries (MIT licensed):
https://github.com/openvenues/libpostal/tree/master/resources/dictionaries

Each source line is a pipe-separated list whose first entry is the canonical form:

    bulevardul|bd|bul|bdul|blv|blvd|b-dul|b.dul|bulev|bulevardu|bulevard

The output is a committed JSON resource so the service needs no network at runtime.
Re-run after a libpostal update:  python3 scripts/build-street-abbreviations.py

CJK, Thai, and most RTL dictionaries are omitted on purpose: StreetTypeExpander
tokenizes on whitespace and looks for a street type at one end of the query.
Those writing systems need a different rewriter. Countries that still type Latin
Rd/St/Ave (Gulf states, India, much of Africa) are mapped to English instead.
"""

import json
import pathlib
import sys
import unicodedata
import urllib.request

BASE = "https://raw.githubusercontent.com/openvenues/libpostal/master/resources/dictionaries/{lang}/street_types.txt"
OUT = pathlib.Path(__file__).resolve().parent.parent / "src/main/resources/street-abbreviations.json"

# Where the street type sits relative to the name, and whether the language glues it
# onto the name as a compound ("Hauptstraße" rather than "Haupt Straße").
LANGUAGES = {
    "af": ("suffix", True),
    "az": ("suffix", False),
    "be": ("prefix", False),
    "bg": ("prefix", False),
    "bs": ("prefix", False),
    "ca": ("prefix", False),
    "cs": ("suffix", False),
    "da": ("suffix", True),
    "de": ("suffix", True),
    "el": ("prefix", False),
    "en": ("suffix", False),
    "es": ("prefix", False),
    "et": ("suffix", False),
    "eu": ("suffix", False),
    "fi": ("suffix", True),
    "fr": ("prefix", False),
    "ga": ("prefix", False),
    "gl": ("prefix", False),
    "hr": ("prefix", False),
    "hu": ("suffix", False),
    "id": ("prefix", False),
    "is": ("suffix", True),
    "it": ("prefix", False),
    "lt": ("suffix", False),
    "lv": ("suffix", False),
    "ms": ("prefix", False),
    "nb": ("suffix", True),
    "nl": ("suffix", True),
    "pl": ("prefix", False),
    "pt": ("prefix", False),
    "ro": ("prefix", False),
    "ru": ("prefix", False),
    "sk": ("suffix", False),
    "sl": ("prefix", False),
    "sr": ("prefix", False),
    "sv": ("suffix", True),
    "tr": ("suffix", False),
    "uk": ("prefix", False),
    "vi": ("prefix", False),
}


def _country_languages():
    """ISO 3166-1 alpha-2 (plus XK) → languages to try, first match wins.

    Multilingual countries list every dictionary that should run; unique
    abbreviations in the later languages still fire when the first misses
    (Spanish av → avenida, Catalan pg → passeig).
    """
    by_country = {}

    def add(langs, *codes):
        for code in codes:
            by_country[code] = list(langs)

    add(["en"],
        "AE", "AG", "AI", "AS", "AU", "BB", "BD", "BH", "BM", "BS", "BW", "CC",
        "CK", "CX", "DM", "EG", "ET", "FJ", "FK", "FM", "GB", "GD", "GG", "GH",
        "GI", "GM", "GS", "GY", "HK", "IL", "IM", "IN", "IO", "IQ", "JE", "JM",
        "JO", "KE", "KH", "KI", "KN", "KW", "KY", "LC", "LK", "LR", "LS", "LY",
        "MH", "MM", "MP", "MS", "MT", "MV", "MW", "NG", "NF", "NP", "NR", "NU",
        "NZ", "OM", "PG", "PH", "PK", "PN", "PS", "PW", "QA", "SA", "SB", "SD",
        "SH", "SL", "SS", "SZ", "TC", "TK", "TO", "TT", "TV", "TZ", "UG", "UM",
        "US", "VC", "VG", "VI", "WS", "YE", "ZM", "ZW")
    add(["es"],
        "AR", "BO", "CL", "CO", "CR", "CU", "DO", "EC", "EH", "GT", "HN", "MX",
        "NI", "PA", "PE", "PY", "SV", "UY", "VE")
    add(["fr"],
        "BF", "BI", "BJ", "BL", "CD", "CF", "CG", "CI", "DJ", "DZ", "FR", "GA",
        "GF", "GN", "GP", "HT", "KM", "MA", "MC", "MF", "MG", "ML", "MQ", "MR",
        "NC", "NE", "PF", "PM", "RE", "SN", "TD", "TF", "TG", "TN", "WF", "YT")
    add(["pt"], "AO", "BR", "CV", "GW", "MZ", "PT", "ST", "TL")
    add(["de"], "AT", "DE", "LI")
    add(["it"], "IT", "SM", "VA")
    add(["nl"], "AW", "BQ", "CW", "NL", "SR")
    add(["ru"], "KG", "KZ", "RU", "TJ", "TM", "UZ")
    add(["sv"], "AX", "SE")
    add(["da"], "DK", "FO", "GL")
    add(["nb"], "NO", "SJ")
    add(["sr"], "ME", "RS", "XK")
    add(["el"], "GR")
    add(["bg"], "BG")
    add(["cs"], "CZ")
    add(["et"], "EE")
    add(["hr"], "HR")
    add(["hu"], "HU")
    add(["id"], "ID")
    add(["is"], "IS")
    add(["lt"], "LT")
    add(["lv"], "LV")
    add(["pl"], "PL")
    add(["ro"], "MD", "RO")
    add(["sk"], "SK")
    add(["sl"], "SI")
    add(["tr"], "TR")
    add(["uk"], "UA")
    add(["vi"], "VN")
    add(["az"], "AZ")

    # Overwrite the monolingual assignment where more than one dictionary applies.
    add(["ca", "es", "fr"], "AD")
    add(["nl", "fr", "de"], "BE")
    add(["ms", "en"], "BN")
    add(["bs", "hr", "sr"], "BA")
    add(["be", "ru"], "BY")
    add(["en", "es"], "BZ")
    add(["en", "fr"], "CA")
    add(["de", "fr", "it"], "CH")
    add(["fr", "en"], "CM")
    add(["el", "en"], "CY")
    add(["es", "ca", "eu", "gl"], "ES")
    add(["fi", "sv"], "FI")
    add(["es", "fr", "pt"], "GQ")
    add(["en", "ga"], "IE")
    add(["fr", "en"], "LB")
    add(["fr", "de"], "LU")
    add(["pt", "en"], "MO")
    add(["en", "fr"], "MU")
    add(["ms", "en"], "MY")
    add(["en", "af"], "NA")
    add(["es", "en"], "PR")
    add(["en", "fr"], "RW")
    add(["en", "fr"], "SC")
    add(["en", "ms"], "SG")
    add(["nl", "en"], "SX")
    add(["en", "fr"], "VU")
    add(["en", "af"], "ZA")
    return by_country


COUNTRY_LANGUAGES = _country_languages()

# Single letters ("d" for drive, "r" for road) match far too much while someone is typing.
MIN_VARIANT_LENGTH = 2

# Upstream typos that would expand a query into a word that does not exist.
# de: line reads "großser|grosser", meaning "grosser" expands to a misspelling of "großer".
BLOCKED = {("de", "grosser")}


def fold(text):
    """Lowercase, drop accents, and strip the punctuation people sprinkle into abbreviations."""
    stripped = "".join(c for c in unicodedata.normalize("NFD", text.lower().replace("ß", "ss"))
                       if unicodedata.category(c) != "Mn")
    return "".join(c for c in stripped if c.isalnum())


def variant_key(variant, canonical, lang):
    """The lookup key for a variant, or None when it is too risky to expand."""
    key = fold(variant)
    if len(key) < MIN_VARIANT_LENGTH or key.isdigit() or key == fold(canonical):
        return None
    if (lang, key) in BLOCKED:
        return None
    return key


def simpler_canonical(left, right):
    """When two types share a variant because one is a longer phrase of the other
    (avenida vs avenida calle), keep the shorter type. Unrelated clashes return None."""
    a, b = left.lower(), right.lower()
    if a == b:
        return left
    if b.startswith(a + " ") or a.startswith(b + " "):
        return left if len(a) <= len(b) else right
    return None


def build_language(lang):
    with urllib.request.urlopen(BASE.format(lang=lang), timeout=30) as response:
        lines = response.read().decode("utf-8").splitlines()

    expansions = {}
    conflicts = set()
    for line in lines:
        parts = [p.strip() for p in line.split("|") if p.strip()]
        if len(parts) < 2:
            continue
        canonical, variants = parts[0], parts[1:]
        for variant in variants:
            key = variant_key(variant, canonical, lang)
            if key is None:
                continue
            if key in expansions and expansions[key] != canonical:
                winner = simpler_canonical(expansions[key], canonical)
                if winner:
                    expansions[key] = winner
                    continue
                conflicts.add(key)
                continue
            expansions[key] = canonical

    # Unrelated types sharing a variant are a coin flip — drop them rather than guess.
    for key in conflicts:
        expansions.pop(key, None)

    return dict(sorted(expansions.items())), conflicts


def main():
    languages = {}
    for lang, (position, compound) in sorted(LANGUAGES.items()):
        try:
            expansions, conflicts = build_language(lang)
        except Exception as exc:  # noqa: BLE001 - a missing dictionary should not stop the build
            print(f"  {lang}: skipped ({exc})", file=sys.stderr)
            continue
        if not expansions:
            print(f"  {lang}: skipped (no variants left after folding)", file=sys.stderr)
            continue
        languages[lang] = {"position": position, "compound": compound, "expansions": expansions}
        note = f", dropped {len(conflicts)} ambiguous" if conflicts else ""
        print(f"  {lang}: {len(expansions)} variants ({position}{', compound' if compound else ''}{note})")

    countries = {c: [l for l in langs if l in languages]
                 for c, langs in sorted(COUNTRY_LANGUAGES.items())}

    unused = sorted(set(languages) - {l for langs in countries.values() for l in langs})
    if unused:
        print(f"  unused languages (not mapped to a country): {', '.join(unused)}", file=sys.stderr)

    OUT.write_text(json.dumps({
        "_source": "libpostal street_types dictionaries (MIT) - regenerate with scripts/build-street-abbreviations.py",
        "countries": {c: langs for c, langs in countries.items() if langs},
        "languages": languages,
    }, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    total = sum(len(l["expansions"]) for l in languages.values())
    print(f"\nWrote {OUT.relative_to(pathlib.Path.cwd())}: "
          f"{len(languages)} languages, {sum(1 for langs in countries.values() if langs)} countries, "
          f"{total} variants")


if __name__ == "__main__":
    main()
