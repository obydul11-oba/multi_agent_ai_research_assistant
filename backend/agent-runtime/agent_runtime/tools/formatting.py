"""reference_formatter (blueprint Ch.16.2): APA, IEEE, Harvard, MLA, Chicago (author-date) and BibTeX.

A small built-in formatter instead of a full Citation Style Language processor (Deviation D51): the six styles the
catalog offers, for the reference types agents produce. Missing parts are left out, never invented; a missing year
is "n.d.".
"""
import re
import unicodedata

from agent_runtime.tools.catalog import (CitationStyle, FormattedReference, ReferenceFormatterInput,
                                         ReferenceFormatterOutput, ReferenceItem)


def split_name(name: str) -> tuple[str, str]:
    """(given, family) from "Given Family" or "Family, Given"."""
    name = " ".join(name.split())
    if "," in name:
        family, given = (p.strip() for p in name.split(",", 1))
        return given, family
    parts = name.split(" ")
    return " ".join(parts[:-1]), parts[-1]


def initials(given: str, spaced: bool = True) -> str:
    out = [f"{p[0]}." for p in re.split(r"[\s-]+", given) if p]
    return (" " if spaced else "").join(out)


def _list(names: list[str], last_sep: str) -> str:
    if len(names) <= 1:
        return "".join(names)
    if len(names) == 2:
        return f"{names[0]}{last_sep}{names[1]}"
    return ", ".join(names[:-1]) + "," + last_sep + names[-1]


def _doi(item: ReferenceItem) -> str:
    return f"https://doi.org/{item.doi}" if item.doi else (item.url or "")


def _vol(item: ReferenceItem) -> str:
    return (item.volume or "") + (f"({item.issue})" if item.issue else "")


def apa(item: ReferenceItem) -> str:
    names = [f"{f}, {initials(g)}" if g else f for g, f in map(split_name, item.authors[:20])]
    authors = _list(names, " & ") if len(names) != 2 else f"{names[0]}, & {names[1]}"
    parts = [f"{authors} " if authors else "", f"({item.year or 'n.d.'}). ", f"{item.title.rstrip('.')}."]
    tail = ", ".join(x for x in (item.venue, _vol(item), item.pages) if x)
    if tail:
        parts.append(f" {tail}.")
    if _doi(item):
        parts.append(f" {_doi(item)}")
    return "".join(parts).strip()


def ieee(item: ReferenceItem) -> str:
    names = [f"{initials(g)} {f}".strip() for g, f in map(split_name, item.authors)]
    authors = _list(names, " and ") if len(names) <= 6 else f"{names[0]} et al."
    bits = [f'{authors}, "{item.title.rstrip(".")},"' if authors else f'"{item.title.rstrip(".")},"']
    if item.venue:
        bits.append(f" {item.venue},")
    bits += [f" vol. {item.volume}," if item.volume else "", f" no. {item.issue}," if item.issue else "",
             f" pp. {item.pages}," if item.pages else "", f" {item.year}" if item.year else ""]
    text = "".join(bits).rstrip(",") + "."
    return text + (f" doi: {item.doi}." if item.doi else (f" [Online]. Available: {item.url}" if item.url else ""))


def harvard(item: ReferenceItem) -> str:
    names = [f"{f}, {initials(g, spaced=False)}" if g else f for g, f in map(split_name, item.authors)]
    authors = _list(names, " and ") if len(names) <= 3 else f"{names[0]} et al."
    text = f"{authors} ({item.year or 'n.d.'}) '{item.title.rstrip('.')}'"
    if item.venue:
        text += f", {item.venue}"
    if item.volume:
        text += f", {_vol(item)}"
    if item.pages:
        text += f", pp. {item.pages}"
    text += "."
    return text + (f" doi:{item.doi}." if item.doi else (f" Available at: {item.url}." if item.url else ""))


def mla(item: ReferenceItem) -> str:
    people = list(map(split_name, item.authors))
    if not people:
        authors = ""
    elif len(people) == 1:
        authors = f"{people[0][1]}, {people[0][0]}".rstrip(", ")
    elif len(people) == 2:
        authors = f"{people[0][1]}, {people[0][0]}, and {people[1][0]} {people[1][1]}".strip()
    else:
        authors = f"{people[0][1]}, {people[0][0]}, et al."
    bits = [f"{authors.rstrip('.')}. " if authors else "", f'"{item.title.rstrip(".")}."']
    rest = [x for x in (item.venue, f"vol. {item.volume}" if item.volume else None,
                        f"no. {item.issue}" if item.issue else None, str(item.year) if item.year else None,
                        f"pp. {item.pages}" if item.pages else None) if x]
    if rest:
        bits.append(" " + ", ".join(rest) + ".")
    if item.doi:
        bits.append(f" https://doi.org/{item.doi}.")
    return "".join(bits)


def chicago(item: ReferenceItem) -> str:
    people = list(map(split_name, item.authors))
    names = [f"{f}, {g}".rstrip(", ") if i == 0 else f"{g} {f}".strip() for i, (g, f) in enumerate(people[:10])]
    authors = _list(names, " and ") if len(people) <= 10 else f"{names[0]} et al."
    text = (f"{authors}. " if authors else "") + f"{item.year or 'n.d.'}. \"{item.title.rstrip('.')}.\""
    if item.venue:
        text += f" {item.venue}"
        if item.volume:
            text += f" {item.volume}" + (f" ({item.issue})" if item.issue else "")
        if item.pages:
            text += f": {item.pages}"
        text += "."
    return text + (f" https://doi.org/{item.doi}." if item.doi else (f" {item.url}." if item.url else ""))


BIBTEX_TYPES = {"article": "article", "book": "book", "chapter": "incollection", "conference": "inproceedings",
                "dataset": "misc", "preprint": "misc", "thesis": "phdthesis", "web": "misc", "other": "misc"}


def _ascii(text: str) -> str:
    return "".join(ch for ch in unicodedata.normalize("NFKD", text) if ch.isascii() and ch.isalnum())


def bibtex(item: ReferenceItem) -> str:
    first = split_name(item.authors[0])[1] if item.authors else "anon"
    key = f"{_ascii(first).lower() or 'anon'}{item.year or 'nd'}{_ascii(item.title.split()[0]).lower() if item.title else ''}"
    venue_field = {"conference": "booktitle", "chapter": "booktitle", "book": "publisher"}.get(item.type, "journal")

    def esc(v: str) -> str:
        return v.replace("{", "\\{").replace("}", "\\}")

    fields = [("author", " and ".join(f"{f}, {g}".rstrip(", ") for g, f in map(split_name, item.authors))),
              ("title", item.title), (venue_field, item.venue), ("year", str(item.year) if item.year else None),
              ("volume", item.volume), ("number", item.issue), ("pages", item.pages and item.pages.replace("-", "--")),
              ("doi", item.doi), ("url", item.url if not item.doi else None)]
    body = ",\n".join(f"  {k} = {{{esc(v)}}}" for k, v in fields if v)
    return f"@{BIBTEX_TYPES[item.type]}{{{key},\n{body}\n}}"


STYLES = {CitationStyle.APA: apa, CitationStyle.IEEE: ieee, CitationStyle.HARVARD: harvard, CitationStyle.MLA: mla,
          CitationStyle.CHICAGO: chicago, CitationStyle.BIBTEX: bibtex}


def format_references(data: ReferenceFormatterInput) -> ReferenceFormatterOutput:
    fmt = STYLES[data.style]
    return ReferenceFormatterOutput(style=data.style,
                                    references=[FormattedReference(id=i.id, text=fmt(i)) for i in data.items])
