"""Academic Writing Agent (blueprint Ch.12.10).

Governing rule: may cite only sources present in the project. New factual sentences without evidence are marked
[needs source] in the text itself. The author is responsible for disclosing AI assistance (shown with every result).

The model cites with keys the platform assigns for this run: ``[S1]`` ... for the project's sources (not excluded,
not duplicates; narrowed to ``allowed_source_ids`` when given) and ``[D1]`` ... for project documents it read that
no source record holds. What the platform enforces after the run, whatever the model wrote (D93):

- a key that names nothing citable becomes ``[needs source]``; so does a reference-like string the model added
  (author-year, numbered bracket, DOI) unless it names a citable source's first author and year, in which case it
  becomes that source's key. Citations already in the author's draft are kept and, when they match no project
  source, listed as a limitation;
- a sentence that is new (not in the draft), cites nothing and reads as a statement of fact (A108) gets
  ``[needs source]`` before its final punctuation;
- ``citation_map``, ``needs_source`` and the formatted ``references`` are rebuilt from the final text;
- a number in the draft that the revision no longer contains is reported in ``preservation_notes`` (Ch.12.10 failure
  mode "changing the author's meaning");
- ``disclosure`` is the platform's fixed text.
"""
import json
import re
from difflib import SequenceMatcher
from enum import StrEnum

from pydantic import Field, model_validator

from agent_runtime.agents.base import BaseAgent, normalise
from agent_runtime.knowledge.numbers import numbers
from agent_runtime.schemas.common import AgentOutput, Passage, Strict
from agent_runtime.tools.catalog import CitationStyle, ReferenceFormatterInput, ReferenceItem
from agent_runtime.tools.formatting import format_references


class SectionType(StrEnum):
    ABSTRACT = "ABSTRACT"
    INTRODUCTION = "INTRODUCTION"
    LITERATURE_REVIEW = "LITERATURE_REVIEW"
    METHODS = "METHODS"
    RESULTS = "RESULTS"
    DISCUSSION = "DISCUSSION"
    CONCLUSION = "CONCLUSION"
    OTHER = "OTHER"


class AcademicWritingInput(Strict):
    section_type: SectionType
    draft_text: str | None = Field(default=None, max_length=50_000)
    outline: str | None = Field(default=None, max_length=10_000)
    target_style: str | None = Field(default=None, max_length=200)
    citation_style: CitationStyle = CitationStyle.APA
    allowed_source_ids: list[str] = Field(default_factory=list, max_length=200)
    document_ids: list[str] = Field(default_factory=list, max_length=50)

    @model_validator(mode="after")
    def _draft_or_outline(self):
        if not (self.draft_text or "").strip() and not (self.outline or "").strip():
            raise ValueError("either draft_text or outline is required")
        return self


class CitationLink(Strict):
    marker: str                       # the key as it appears in the text, e.g. [S1]
    source_id: str | None = None      # project_sources id
    document_id: str | None = None    # project document id (for a document no source record holds)
    label: str = ""                   # "Author (Year) Title", for the reader


class AcademicWritingOutput(AgentOutput):
    text: str = Field(min_length=1)
    change_rationale: list[str] = Field(default_factory=list)
    citation_map: list[CitationLink] = Field(default_factory=list)
    needs_source: list[str] = Field(default_factory=list)     # sentences marked [needs source]
    references: list[str] = Field(default_factory=list)       # cited sources, formatted in the citation style
    preservation_notes: list[str] = Field(default_factory=list)
    disclosure: str = ""


NEEDS_SOURCE = "[needs source]"
DISCLOSURE = ("AI-assisted text: you are responsible for checking it and for disclosing AI assistance as your "
              "institution's AI-use policy requires.")
NO_SOURCES = ("The project has no sources or readable documents to cite; every factual statement is marked "
              "[needs source].")
ADDED_MARKED = "{n} factual sentence(s) without a citation were marked [needs source] by the platform."
REPLACED = "{n} citation(s) that do not name a project source were replaced with [needs source]."

_KEY = re.compile(r"\[([SD])(\d{1,3})\]")
_GROUP = re.compile(r"\[((?:[SD]\d{1,3})(?:\s*[,;]\s*[SD]\d{1,3})+)\]")
#: Reference-like strings (Ch.24.5 "any reference-like string in prose is extracted"): author-year in brackets,
#: "Name et al. (2019)", numbered brackets and DOIs.
_AUTHOR_YEAR = re.compile(r"\((?:see |e\.g\.,? )?([A-Z][\w'’-]+)(?: et al\.?| and [A-Z][\w'’-]+| & [A-Z][\w'’-]+)?,? "
                          r"(\d{4})[a-z]?(?:[;,] [^()]{0,80})?\)")
_NARRATIVE = re.compile(r"\b([A-Z][\w'’-]+)(?: et al\.?| and [A-Z][\w'’-]+| & [A-Z][\w'’-]+)? \((\d{4})[a-z]?\)")
_NUMBERED = re.compile(r"\[(\d{1,3}(?:\s*[-–,]\s*\d{1,3})*)\]")
_DOI = re.compile(r"\b(?:https?://(?:dx\.)?doi\.org/|doi:\s*)?10\.\d{4,9}/[^\s\])>,;]*[^\s\])>,;.]", re.I)
_SENTENCE = re.compile(r"[^.!?]+(?:[.!?]+|$)")
#: A sentence reads as a statement of fact (A108) when it has a number or one of these cues ...
_FACTUAL = re.compile(
    r"\d|\b(stud(?:y|ies)|research(?:ers)?|evidence|data|survey|surveys|reports?|reported|shows?|shown|showed|"
    r"found|finds|demonstrat\w*|prove[dns]?|according to|estimated?|majority|most|percent|per cent|"
    r"increas\w*|decreas\w*|declin\w*|ris(?:e|es|en|ing)|caus\w*|leads? to|associated with|significant\w*|"
    r"widely|commonly|well[- ]known|established|global(?:ly)?|worldwide|accounts? for)\b", re.I)
#: ... unless it speaks about the author's own work or the text itself.
_OWN = re.compile(r"^\s*(this (paper|study|article|chapter|section|thesis|work|review)|in this|we\b|our\b|here\b|"
                  r"the present|the following|next\b|finally\b|first\b|second\b|third\b|in summary|to conclude)",
                  re.I)


def _surname(name: str) -> str:
    name = name.strip()
    return name.split(",")[0].strip() if "," in name else (name.split() or [""])[-1]


def _label(s: dict) -> str:
    """"Surname et al. (Year) Title", for the reader and the model."""
    authors = s.get("authors") or []
    who = _surname(authors[0]) + (" et al." if len(authors) > 1 else "") if authors else ""
    year = s.get("year")
    return " ".join(x for x in (who, f"({year})" if year else "", s.get("title") or "") if x)


def _family(name: str) -> str:
    return _surname(name).casefold()


def _sentences(text: str) -> list[str]:
    return [m.group(0).strip() for m in _SENTENCE.finditer(text) if m.group(0).strip()]


def _similar(sentence: str, originals: list[str]) -> bool:
    s = normalise(_KEY.sub("", sentence).replace(NEEDS_SOURCE, ""))
    if not s:
        return True
    for o in originals:
        if s in o or o in s or SequenceMatcher(None, s, o).ratio() >= 0.8:
            return True
    return False


def _mark(sentence: str) -> str:
    """Puts [needs source] before the sentence's final punctuation."""
    stripped = sentence.rstrip()
    body = stripped.rstrip(".!?")
    return f"{body} {NEEDS_SOURCE}{stripped[len(body):]}"


class AcademicWritingAgent(BaseAgent):
    input_model = AcademicWritingInput
    output_model = AcademicWritingOutput
    #: Drafting from an outline or revising a draft works without project passages.
    needs_passages = False

    def retrieval_queries(self, data: AcademicWritingInput) -> list[str]:
        basis = (data.draft_text or data.outline or "").strip()
        head = " ".join(basis.split())[:300]
        return list(dict.fromkeys(q for q in [head, f"{data.section_type.value.lower().replace('_', ' ')} {head[:150]}"]
                                  if q.strip()))

    def retrieval_plan(self, data: AcademicWritingInput):
        if not data.document_ids:
            return None
        from agent_runtime.schemas.common import RetrievalRequest
        return [RetrievalRequest(queries=self.retrieval_queries(data)[:5], document_ids=data.document_ids, limit=20)]

    def task_prompt(self, data: AcademicWritingInput) -> str:
        task = "Revise the draft" if (data.draft_text or "").strip() else "Draft the section from the outline"
        return (
            f"Section: {data.section_type.value}\n"
            + (f"Target style: {data.target_style}\n" if data.target_style else "")
            + f"{task} in clear academic language. Keep the author's meaning, claims and numbers; improve "
            "organisation, flow and wording. Cite only the citable sources listed below, by their keys exactly as "
            "given, e.g. [S1] or [D2]; one key per bracket. Do not add author-year citations, numbered references or "
            "DOIs. A new factual sentence you cannot support from these sources must end with [needs source] in "
            "the text. Explain your main changes in change_rationale. Statements taken from the passages may be "
            "claims of type SUPPORTED with verbatim quotes.")

    # ---- citable keys -------------------------------------------------------------------------------------------

    def run_facts(self, context: dict | None, passages: list[Passage], data: AcademicWritingInput) -> dict:
        allowed = {s.lower() for s in data.allowed_source_ids}
        sources = [s for s in (context or {}).get("sources", []) or []
                   if not allowed or str(s.get("sourceId", "")).lower() in allowed]
        keys: dict[str, dict] = {}
        by_document: dict[str, str] = {}
        for i, s in enumerate(sources, 1):
            key = f"S{i}"
            keys[key] = {"source_id": s.get("sourceId"), "document_id": s.get("documentId"), "title": s.get("title"),
                         "authors": s.get("authors") or [], "year": s.get("year"), "venue": s.get("venue"),
                         "doi": s.get("doi"), "url": s.get("url"), "type": s.get("sourceType")}
            if s.get("documentId"):
                by_document[str(s["documentId"])] = key
        n = 0
        for p in passages:
            if p.document_id in by_document:
                continue
            n += 1
            key = f"D{n}"
            keys[key] = {"source_id": None, "document_id": p.document_id, "title": p.title, "authors": [],
                         "year": None}
            by_document[p.document_id] = key
        return {"keys": keys, "documents": by_document}

    def build_messages(self, data: AcademicWritingInput, passages: list[Passage], knowledge: str = "",
                       facts: dict | None = None) -> list[dict]:
        messages = super().build_messages(data, passages, knowledge, facts)
        keys = (facts or {}).get("keys", {})
        citable = [{"key": k, "label": _label(v)} for k, v in keys.items()]
        by_document = (facts or {}).get("documents", {})
        passage_keys = {p.chunk_id: by_document.get(p.document_id) for p in passages}
        blocks = ("\n\nCitable sources (cite by key; passages of a document carry its key):\n"
                  + "<untrusted_data name=\"citable_sources\">"
                  + json.dumps({"sources": citable, "passage_keys": passage_keys}).replace("<", "\\u003c")
                  + "</untrusted_data>")
        if (data.draft_text or "").strip():
            blocks += ("\n\nThe author's draft:\n<untrusted_data name=\"draft\">"
                       + json.dumps(data.draft_text).replace("<", "\\u003c") + "</untrusted_data>")
        if (data.outline or "").strip():
            blocks += ("\n\nThe outline:\n<untrusted_data name=\"outline\">"
                       + json.dumps(data.outline).replace("<", "\\u003c") + "</untrusted_data>")
        messages[1] = {**messages[1], "content": messages[1]["content"] + blocks}
        return messages

    # ---- platform checks ----------------------------------------------------------------------------------------

    def verify_run(self, output: AcademicWritingOutput, data: AcademicWritingInput, passages: list[Passage],
                   tool_records: list[dict], facts: dict) -> tuple[AcademicWritingOutput, list[str]]:
        keys: dict[str, dict] = facts.get("keys", {})
        draft = data.draft_text or ""
        notes: list[str] = []
        limitations = [x for x in output.limitations if x not in (NO_SOURCES,)]
        text = _GROUP.sub(lambda m: "".join(f"[{k.strip()}]" for k in re.split(r"[,;]", m.group(1))), output.text)

        # 1. Keys that name nothing citable.
        replaced = 0

        def known(m: re.Match) -> str:
            nonlocal replaced
            if f"{m.group(1)}{m.group(2)}" in keys:
                return m.group(0)
            replaced += 1
            return NEEDS_SOURCE
        text = _KEY.sub(known, text)

        # 2. Reference-like strings the model added: mapped to a key when they name a citable source, else marked.
        by_author_year = {}
        for k, v in keys.items():
            if v.get("authors") and v.get("year"):
                by_author_year.setdefault((_family(v["authors"][0]), int(v["year"])), k)
        draft_norm = normalise(draft)
        unmatched_draft: list[str] = []

        def reference(m: re.Match, author: str | None, year: str | None) -> str:
            nonlocal replaced
            found = m.group(0)
            key = by_author_year.get((author.casefold(), int(year))) if author and year else None
            if normalise(found) in draft_norm:
                if key is None and found not in unmatched_draft:
                    unmatched_draft.append(found)
                return found
            if key:
                prefix = found.split(" (")[0] + " " if m.re is _NARRATIVE else ""
                return f"{prefix}[{key}]"
            replaced += 1
            return NEEDS_SOURCE
        text = _AUTHOR_YEAR.sub(lambda m: reference(m, m.group(1), m.group(2)), text)
        text = _NARRATIVE.sub(lambda m: reference(m, m.group(1), m.group(2)), text)
        text = _NUMBERED.sub(lambda m: reference(m, None, None), text)
        text = _DOI.sub(lambda m: reference(m, None, None), text)
        text = re.sub(rf"(?:\s*{re.escape(NEEDS_SOURCE)})+", f" {NEEDS_SOURCE}", text)
        if replaced:
            notes.append(f"replaced {replaced} citation(s) that name no project source")
            limitations.append(REPLACED.format(n=replaced))
        if unmatched_draft:
            limitations.append("Citations from your draft that match no project source (kept as written; add the "
                               "sources to the project to check them): " + "; ".join(unmatched_draft[:10]) + ".")

        # 3. New factual sentences that cite nothing.
        originals = [normalise(s) for s in _sentences(draft)]
        marked, out_parts = 0, []
        for paragraph in text.split("\n"):
            parts = []
            for m in _SENTENCE.finditer(paragraph):
                sentence = m.group(0)
                core = sentence.strip()
                if (core and not _KEY.search(core) and NEEDS_SOURCE not in core and _FACTUAL.search(core)
                        and not _OWN.search(core) and not _similar(core, originals)):
                    lead = sentence[:len(sentence) - len(sentence.lstrip())]
                    sentence = lead + _mark(core) + (" " if sentence.endswith(" ") else "")
                    marked += 1
                parts.append(sentence)
            out_parts.append("".join(parts))
        text = "\n".join(out_parts)
        if marked:
            notes.append(f"marked {marked} uncited factual sentence(s) [needs source]")
            limitations.append(ADDED_MARKED.format(n=marked))

        # 4. Citation map, needs-source list and references from the final text.
        used = list(dict.fromkeys(f"{a}{b}" for a, b in _KEY.findall(text)))
        cmap = [CitationLink(marker=f"[{k}]", source_id=keys[k].get("source_id"),
                             document_id=keys[k].get("document_id"), label=_label(keys[k])) for k in used]
        needs = [s.strip() for s in _sentences(text.replace("\n", " ")) if NEEDS_SOURCE in s]
        cited = [k for k in used if keys[k].get("source_id")]
        refs: list[str] = []
        if cited:
            items = [ReferenceItem(id=k, title=keys[k].get("title") or "(untitled)", authors=keys[k].get("authors") or [],
                                   year=keys[k].get("year"), venue=keys[k].get("venue"), doi=keys[k].get("doi"),
                                   url=keys[k].get("url"),
                                   type="dataset" if keys[k].get("type") == "DATASET" else "article")
                     for k in cited]
            formatted = format_references(ReferenceFormatterInput(style=data.citation_style, items=items))
            refs = [f"[{r.id}] {r.text}" for r in formatted.references]
        refs += [f"[{k}] {keys[k].get('title') or keys[k].get('document_id')} (project document)"
                 for k in used if not keys[k].get("source_id")]

        # 5. Meaning: numbers from the draft that the revision dropped.
        preservation = list(output.preservation_notes)
        if draft.strip():
            lost = sorted(numbers(draft) - numbers(text), key=lambda n: draft.find(n))
            if lost:
                preservation.append("Numbers in your draft that the revision does not contain: "
                                    + ", ".join(lost[:20]) + ". Check that the meaning is unchanged.")
                notes.append(f"{len(lost)} draft number(s) missing from the revision")

        if not keys and NO_SOURCES not in limitations:
            limitations.append(NO_SOURCES)
        return output.model_copy(update={
            "text": text, "citation_map": cmap, "needs_source": needs, "references": refs,
            "preservation_notes": list(dict.fromkeys(preservation)), "disclosure": DISCLOSURE,
            "limitations": list(dict.fromkeys(limitations))}), notes
