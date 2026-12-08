"""Fake-provider behaviour for the Academic Writing and Critical Reviewer agents (U20), so ``LLM_PROVIDER=fake``
runs them end to end. Each output deliberately breaks the governing rules once, so the platform's checks show:

Academic Writing: the draft (or the outline as sentences) with the first citable key after the first sentence, an
unknown key ``[S99]``, an invented author-year citation and an uncited factual sentence; the platform replaces the
first two with [needs source] and marks the third.

Critical Reviewer: one doi_validator call on the first DOI in the reviewed text; issues quoting its first sentences
(one in harsh words), one issue quoting text that is not there (removed), an unsupported claim, a citation row the
tools never checked, and a publication verdict in the summary (removed).
"""
import json
import re

from agent_runtime.llm.fake import ENRICHERS, FAKE_NOTICE, TOOL_PLANS

_BLOCK = {name: re.compile(rf'<untrusted_data name="{name}">(.*?)</untrusted_data>', re.S)
          for name in ("citable_sources", "draft", "outline", "reviewed_text")}
_PASSAGES = re.compile(r"<untrusted_data>(.*?)</untrusted_data>", re.S)
_SENTENCE = re.compile(r"[^.!?\n]+[.!?]+")
_DOI = re.compile(r"\b10\.\d{4,9}/[^\s\"<>\])}]+")


def _block(messages: list[dict], name: str):
    for m in messages:
        if m.get("role") == "user" and isinstance(m.get("content"), str) and (f := _BLOCK[name].search(m["content"])):
            return json.loads(f.group(1))
    return None


def _sentences(text: str) -> list[str]:
    return [s.strip() for s in _SENTENCE.findall(text) if len(s.strip()) >= 20]


# ---- academic writing -------------------------------------------------------------------------------------------

def writing_enrich(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    citable = (_block(messages, "citable_sources") or {}).get("sources", [])
    draft = _block(messages, "draft")
    outline = _block(messages, "outline")
    if draft:
        body = " ".join(draft.split())
    else:
        lines = [ln.strip(" -*•\t") for ln in (outline or "").splitlines() if ln.strip(" -*•\t")]
        body = " ".join(ln if ln.endswith((".", "!", "?")) else ln + "." for ln in lines)
    sentences = _SENTENCE.findall(body) or [body]
    first = sentences[0].rstrip()
    if citable:
        first = first.rstrip(".!?") + f" [{citable[0]['key']}]" + first[len(first.rstrip('.!?')):]
    rest = " ".join(s.strip() for s in sentences[1:])
    added = ("Earlier work reported similar patterns [S99]. Most of the world's rice is grown and eaten in Asia. "
             "Losses to plant disease remain a recurring concern (Smith et al., 2019).")
    out["text"] = " ".join(x for x in (first.strip(), rest, added) if x)
    out["change_rationale"] = ["Tightened the wording and joined short sentences.",
                               "Added context sentences for the reader (the platform marks any without a source)."]
    out["citation_map"], out["needs_source"], out["references"] = [], [], []
    out["preservation_notes"], out["disclosure"] = [], ""
    out["summary"] = (f"Fake {'revision' if draft else 'draft'} of the section with {len(citable)} citable "
                      f"source(s). {FAKE_NOTICE}")
    return out


# ---- critical reviewer ------------------------------------------------------------------------------------------

def _reviewed(messages: list[dict], passages: list[dict]) -> str:
    text = _block(messages, "reviewed_text")
    return text if isinstance(text, str) else " ".join(p.get("text", "") for p in passages)


def review_plan(messages: list[dict], tools: list[dict]) -> list[dict] | None:
    if any(m.get("role") == "tool" for m in messages) or "doi_validator" not in {t["name"] for t in tools}:
        return None
    passages = []
    for m in messages:
        if m.get("role") == "user" and isinstance(m.get("content"), str) and (f := _PASSAGES.search(m["content"])):
            passages = json.loads(f.group(1))
            break
    found = _DOI.findall(_reviewed(messages, passages))
    if not found:
        return None
    return [{"call_id": "fake-doi-1", "name": "doi_validator", "arguments": {"doi": found[0].rstrip(".,;")}}]


def review_enrich(out: dict, passages: list[dict], messages: list[dict]) -> dict:
    text = _reviewed(messages, passages)
    sentences = _sentences(text)
    issues = []
    if sentences:
        issues.append({"severity": "MAJOR", "category": "EVIDENCE", "location": {"quote": sentences[0][:300]},
                       "explanation": "This statement is central to the argument but no evidence or citation "
                                      "supports it here.",
                       "suggestion": "Cite the study or data behind it, or state it as an assumption.",
                       "evidence": [], "flags": []})
    if len(sentences) > 1:
        issues.append({"severity": "MINOR", "category": "CLARITY", "location": {"quote": sentences[1][:300]},
                       "explanation": "The reasoning in this sentence is sloppy: the link to the previous point is "
                                      "not explained.",
                       "suggestion": "Add a sentence that connects this point to the one before it.",
                       "evidence": [], "flags": []})
    issues.append({"severity": "SUGGESTION", "category": "OTHER",
                   "location": {"quote": "This sentence does not appear in the reviewed text."},
                   "explanation": "An example of a criticism the platform cannot locate in the text.",
                   "suggestion": "It is removed by the platform before anyone sees it.", "evidence": [], "flags": []})
    out["issues"] = issues
    numeric = next((s for s in sentences if re.search(r"\d", s)), sentences[0] if sentences else None)
    out["unsupported_claims"] = ([{"quote": numeric[:300], "reason": "A specific figure is given without a source."}]
                                 if numeric else [])
    checks = []
    for m in messages:
        if m.get("role") == "tool" and m.get("call_id") == "fake-doi-1":
            env = json.loads(_PASSAGES.search(m["content"]).group(1))
            if env.get("outcome") == "OK":
                d = env["data"]
                checks.append({"reference": d.get("doi"), "doi": d.get("doi"), "status": d.get("status", "UNVERIFIED"),
                               "checked_by": "TOOL", "registry": d.get("registry"), "note": None})
    checks.append({"reference": "Smith et al. (2019)", "doi": None, "status": "VERIFIED", "checked_by": "TOOL",
                   "registry": None, "note": None})
    out["citation_checks"] = checks
    out["strengths"] = ["The text states its aim early and keeps a clear order of sections."]
    out["summary"] = (f"Fake review: {len(issues)} issue(s) proposed. I recommend acceptance after minor revisions. "
                      f"{FAKE_NOTICE}")
    return out


ENRICHERS["AcademicWritingOutput"] = writing_enrich
ENRICHERS["CriticalReviewerOutput"] = review_enrich
TOOL_PLANS["CriticalReviewerOutput"] = review_plan
