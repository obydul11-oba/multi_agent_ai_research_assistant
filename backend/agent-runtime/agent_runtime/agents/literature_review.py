"""Literature Review Agent (blueprint Ch.11.5, Ch.12.4, Ch.23.6, Appendix E).

The input model and the matrix models are the blueprint's tested models. The output adds the Ch.12.4 fields
(per-paper summaries, common findings, disagreements) as optional lists so Appendix E's schema stays valid.

Governing rule (Ch.12.4): runs per document first, then synthesises; reports "not reported" rather than inferring;
numerical results must quote the table or sentence. So:

1. Retrieval runs within each selected document: one search over the review dimensions and one over its tables
   (Ch.23.6 "Pull tables for results").
2. One extraction call per document fills a :class:`PaperRecord` from that document's passages only. The platform
   then checks it: one cell per requested dimension, cited chunks must belong to the document, a value without a
   cited passage or with a number that is not in its cited passages becomes "not reported".
3. One synthesis call works across the records (common findings, disagreements, claims with quotes).
4. The matrix and the per-paper summaries come from the checked records, never from the synthesis call, and every
   selected document appears in the matrix or is reported missing.
"""
import json

from pydantic import Field

from agent_runtime.agents.base import PLATFORM_RULES, BaseAgent, locate, normalise
from agent_runtime.knowledge.context import select_passages
from agent_runtime.knowledge.numbers import numbers
from agent_runtime.schemas.common import AgentOutput, Claim, Passage, RetrievalRequest, Strict

NOT_REPORTED = "not reported"
#: Passages given to one document's extraction call (about 4,000 tokens; A71).
RECORD_PASSAGES, RECORD_TOKENS = 12, 4_000
#: Passages given to the synthesis call, beyond the records: cited ones first, at most 4 per document.
SYNTHESIS_PER_DOCUMENT = 4


class LiteratureReviewInput(Strict):
    question: str = Field(min_length=10, max_length=4000)
    document_ids: list[str] = Field(min_length=1, max_length=30)
    dimensions: list[str] = ["methodology", "dataset", "results", "limitations"]


class MatrixCell(Strict):
    dimension: str
    value: str  # "not reported" when absent
    chunk_ids: list[str] = Field(default_factory=list)


class MatrixRow(Strict):
    document_id: str
    cells: list[MatrixCell]


class PaperSummary(Strict):
    document_id: str
    summary: str
    chunk_ids: list[str] = Field(default_factory=list)


class Disagreement(Strict):
    topic: str
    positions: list[str] = Field(min_length=2)  # one entry per position, naming its documents
    chunk_ids: list[str] = Field(default_factory=list)


class LiteratureReviewOutput(AgentOutput):
    matrix: list[MatrixRow]
    paper_summaries: list[PaperSummary] = Field(default_factory=list)
    common_findings: list[str] = Field(default_factory=list)
    disagreements: list[Disagreement] = Field(default_factory=list)


class PaperRecord(Strict):
    """What one extraction call returns for one document (internal to the runtime, not an output schema)."""
    document_id: str
    summary: str
    summary_chunk_ids: list[str] = Field(default_factory=list)
    cells: list[MatrixCell]
    findings: list[Claim] = Field(default_factory=list, max_length=8)


def not_reported(value: str) -> bool:
    return normalise(value).strip(" .") in ("", NOT_REPORTED, "not stated", "n/a", "none reported")


class LiteratureReviewAgent(BaseAgent):
    """Blueprint Ch.11.5 (tested), extended to the per-document flow of Ch.12.4 and Ch.23.6."""
    input_model = LiteratureReviewInput
    output_model = LiteratureReviewOutput
    record_model = PaperRecord

    def retrieval_queries(self, data: LiteratureReviewInput) -> list[str]:
        return [f"{data.question} {d}" for d in data.dimensions]

    def task_prompt(self, data: LiteratureReviewInput) -> str:
        return (f"Review question: {data.question}\n"
                f"Build one matrix row per document in {data.document_ids} covering "
                f"{data.dimensions}. Write 'not reported' rather than guessing.")

    def verify(self, output, passages):
        output, notes = super().verify(output, passages)
        seen = {p.document_id for p in passages}
        rows = [r for r in output.matrix if r.document_id in seen]
        if len(rows) != len(output.matrix):
            notes.append("dropped matrix rows for documents that were not retrieved")
        for missing in sorted(seen - {r.document_id for r in rows}):
            notes.append(f"no matrix row for document {missing}")
        return output.model_copy(update={"matrix": rows}), notes

    # ---- per document (Ch.12.4, Ch.23.6) ----------------------------------------------------------------------

    def documents(self, data: LiteratureReviewInput) -> list[str]:
        return list(dict.fromkeys(data.document_ids))

    def retrieval_plan(self, data: LiteratureReviewInput) -> list[RetrievalRequest]:
        plan = []
        dims = self.retrieval_queries(data)
        for doc in self.documents(data):
            for i in range(0, len(dims), 5):
                plan.append(RetrievalRequest(queries=dims[i:i + 5], document_ids=[doc],
                                             chunk_types=["TEXT", "TABLE", "ABSTRACT"], limit=RECORD_PASSAGES))
            plan.append(RetrievalRequest(queries=[f"{data.question} results"], document_ids=[doc],
                                         chunk_types=["TABLE"], limit=3))
        return plan

    def record_passages(self, passages: list[Passage]) -> list[Passage]:
        """One document's passages for its extraction call: tables kept, repeats dropped, about 4,000 tokens."""
        kept, _ = select_passages(passages, budget=RECORD_TOKENS, per_document=RECORD_PASSAGES)
        return kept

    def record_messages(self, data: LiteratureReviewInput, document_id: str, passages: list[Passage]) -> list[dict]:
        title = passages[0].title if passages else document_id
        blob = json.dumps([p.model_dump(exclude_none=True) for p in passages]).replace("<", "\\u003c")
        task = (f"Review question: {data.question}\n"
                f"Read only document {document_id} (\"{title}\") in the passages below and return its record.\n"
                f"- cells: exactly one cell per dimension, in this order: {json.dumps(data.dimensions)}. A value "
                f"comes only from these passages and cites their chunk_ids. Write exactly '{NOT_REPORTED}' when "
                f"the passages do not say; never infer or fill from general knowledge.\n"
                f"- A number in a value must appear verbatim in a cited passage (the table or sentence).\n"
                f"- summary: at most 120 words on what this paper did and found, citing summary_chunk_ids.\n"
                f"- findings: up to 5 claims this paper reports, each with a verbatim quote (20-600 characters) "
                f"and its chunk_id.")
        return [
            {"role": "system", "content":
                f"{PLATFORM_RULES}\n\nROLE: {self.config.role}\n{self.config.instructions}"},
            {"role": "user", "content": f"{task}\n\n<untrusted_data>{blob}</untrusted_data>"},
        ]

    def check_record(self, record: PaperRecord, passages: list[Passage], data: LiteratureReviewInput
                     ) -> tuple[PaperRecord, list[str]]:
        by_id = {p.chunk_id: p for p in passages}
        notes: list[str] = []
        doc = record.document_id
        given: dict[str, MatrixCell] = {}
        for cell in record.cells:
            given.setdefault(normalise(cell.dimension), cell)
        cells = []
        for dim in data.dimensions:
            cell = given.get(normalise(dim))
            if cell is None or not_reported(cell.value):
                if cell is None:
                    notes.append(f"{doc}: no cell for '{dim}'; set to '{NOT_REPORTED}'")
                cells.append(MatrixCell(dimension=dim, value=NOT_REPORTED))
                continue
            cited = [c for c in dict.fromkeys(cell.chunk_ids) if c in by_id]
            if not cited:
                notes.append(f"{doc}: '{dim}' cites no passage of the document; set to '{NOT_REPORTED}'")
                cells.append(MatrixCell(dimension=dim, value=NOT_REPORTED))
                continue
            found = set().union(*(numbers(by_id[c].text) for c in cited))
            stray = sorted(numbers(cell.value) - found)
            if stray:
                notes.append(f"{doc}: '{dim}' has numbers not in its cited passages ({', '.join(stray[:5])}); "
                             f"set to '{NOT_REPORTED}'")
                cells.append(MatrixCell(dimension=dim, value=NOT_REPORTED))
                continue
            cells.append(MatrixCell(dimension=dim, value=cell.value.strip(), chunk_ids=cited))
        findings, more = locate(record.findings, by_id)
        notes += [f"{doc}: {n}" for n in more]
        return record.model_copy(update={
            "document_id": doc, "cells": cells, "findings": findings,
            "summary_chunk_ids": [c for c in dict.fromkeys(record.summary_chunk_ids) if c in by_id]}), notes

    def synthesis_messages(self, data: LiteratureReviewInput, records: list[PaperRecord], missing: list[str],
                           passages: list[Passage], knowledge: str = "") -> list[dict]:
        cited = {c for r in records for c in ([*r.summary_chunk_ids] + [i for cell in r.cells for i in cell.chunk_ids]
                                              + [e.chunk_id for f in r.findings for e in f.evidence])}
        ordered = sorted(passages, key=lambda p: p.chunk_id not in cited)   # stable: cited passages first
        chosen, _ = select_passages(ordered, per_document=SYNTHESIS_PER_DOCUMENT)
        blob = json.dumps([p.model_dump(exclude_none=True) for p in chosen]).replace("<", "\\u003c")
        recs = json.dumps([r.model_dump(mode="json") for r in records]).replace("<", "\\u003c")
        task = (f"Review question: {data.question}\n"
                f"Each selected document has already been read on its own; the second data block holds "
                f"one checked record per document (cells for {json.dumps(data.dimensions)}, a summary, findings "
                f"with quotes). Synthesise across the records:\n"
                f"- common_findings: what several documents agree on, naming them;\n"
                f"- disagreements: where documents differ, one position per document group, citing chunk_ids;\n"
                f"- claims: cross-document statements with verbatim quotes from the passages in the first data block; "
                f"mark your own conclusions INTERPRETATION or HYPOTHESIS; never generalise beyond these documents;\n"
                f"- summary and limitations.\n"
                f"Return matrix and paper_summaries as empty lists: the platform builds them from the records.")
        if missing:
            task += f"\nDocuments with no readable passages (report them, do not describe them): {missing}."
        return [
            {"role": "system", "content":
                f"{PLATFORM_RULES}\n\nROLE: {self.config.role}\n{self.config.instructions}"},
            {"role": "user", "content":
                f"{task}\n\n<untrusted_data>{blob}</untrusted_data>\n\n<untrusted_data>{recs}</untrusted_data>"
                + (f"\n\n{knowledge}" if knowledge else "")},
        ]

    def combine(self, output: LiteratureReviewOutput, records: list[PaperRecord], missing: list[str],
                names: dict[str, str], data: LiteratureReviewInput) -> tuple[LiteratureReviewOutput, list[str]]:
        notes: list[str] = []
        by_doc = {r.document_id: r for r in records}
        order = [d for d in self.documents(data) if d in by_doc]
        if output.matrix or output.paper_summaries:
            notes.append("matrix and paper summaries rebuilt from the per-document records")
        matrix = [MatrixRow(document_id=d, cells=by_doc[d].cells) for d in order]
        summaries = [PaperSummary(document_id=d, summary=by_doc[d].summary, chunk_ids=by_doc[d].summary_chunk_ids)
                     for d in order]
        known = {c for r in records for cell in r.cells for c in cell.chunk_ids} | {
            c for r in records for c in r.summary_chunk_ids} | {
            e.chunk_id for r in records for f in r.findings for e in f.evidence}
        disagreements = []
        for d in output.disagreements:
            disagreements.append(d.model_copy(update={"chunk_ids": [c for c in d.chunk_ids if c in known]}))
        limitations = list(output.limitations)
        already = " ".join(limitations)
        absent = [d for d in missing if names.get(d, d) not in already]
        if absent:
            limitations.append(f"{len(absent)} selected document(s) had no readable passages and are not in the "
                               f"matrix: {', '.join(names.get(d, d) for d in absent)}.")
        blanks = sum(1 for r in records for c in r.cells if c.value == NOT_REPORTED)
        if blanks:
            limitations.append(f"{blanks} of {len(records) * len(data.dimensions)} matrix cells are "
                               f"'{NOT_REPORTED}': the retrieved passages did not state them.")
        return output.model_copy(update={"matrix": matrix, "paper_summaries": summaries,
                                         "disagreements": disagreements, "limitations": limitations}), notes

