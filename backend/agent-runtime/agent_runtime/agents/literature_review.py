"""Literature Review Agent schemas (blueprint Ch.11.5, Ch.12.4, Appendix E).

The input model and the matrix models are the blueprint's tested models. The output adds the Ch.12.4 fields
(per-paper summaries, common findings, disagreements) as optional lists so Appendix E's schema stays valid.
Governing rule: per document first, then synthesise; "not reported" rather than inferring.
"""
from pydantic import Field

from agent_runtime.agents.base import BaseAgent
from agent_runtime.schemas.common import AgentOutput, Strict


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


class LiteratureReviewAgent(BaseAgent):
    """Blueprint Ch.11.5 (tested). Retrieval per dimension; matrix rows only for documents actually retrieved."""
    input_model = LiteratureReviewInput
    output_model = LiteratureReviewOutput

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
