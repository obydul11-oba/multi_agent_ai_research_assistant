"""Embedding benchmark (blueprint Ch.23.2: "decide by benchmark, not public leaderboards").

Scores one or more embedding providers on labelled query-passage pairs from your own corpus and prints recall@20,
nDCG@10, latency and cost. The blueprint asks for 200 pairs; ``benchmarks/sample-pairs.jsonl`` is a small sample
that shows the format and checks the harness. Vectors are unit length, so cosine similarity is a dot product.

Input: JSON Lines, one object per line, ``{"query": "...", "passage": "...", "id": "optional"}``. Every distinct
passage joins the search corpus; a query's relevant passage is the one on its line. Add distractor passages as lines
with ``"query": null``.

Usage (from backend/agent-runtime)::

    uv run python -m agent_runtime.embeddings.benchmark benchmarks/sample-pairs.jsonl --provider fake
    uv run python -m agent_runtime.embeddings.benchmark my-200-pairs.jsonl --provider fake --provider bge-m3

Self-hosted providers cost nothing per call; record a hosted provider's price per million tokens with ``--price``.
"""
import argparse
import asyncio
import json
import math
import statistics
import sys
import time
from dataclasses import dataclass
from pathlib import Path

from agent_runtime.embeddings.base import Embedder


@dataclass
class Report:
    provider: str
    model: str
    queries: int
    corpus: int
    recall_at_20: float
    ndcg_at_10: float
    query_ms_p50: float
    query_ms_p95: float
    corpus_s: float
    cost_usd: float


def load(path: Path) -> tuple[list[tuple[str, int]], list[str]]:
    """Returns (query, index of its relevant passage) pairs and the deduplicated corpus."""
    corpus: list[str] = []
    index: dict[str, int] = {}
    pairs: list[tuple[str, int]] = []
    for n, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if not line.strip():
            continue
        row = json.loads(line)
        passage = (row.get("passage") or "").strip()
        if not passage:
            raise ValueError(f"line {n}: passage is required")
        if passage not in index:
            index[passage] = len(corpus)
            corpus.append(passage)
        if row.get("query"):
            pairs.append((row["query"].strip(), index[passage]))
    if not pairs:
        raise ValueError("no labelled queries")
    return pairs, corpus


def rank_of(query: list[float], corpus: list[list[float]], relevant: int) -> int:
    """1-based rank of the relevant passage by dot product (ties broken by corpus order)."""
    target = sum(a * b for a, b in zip(query, corpus[relevant]))
    better = sum(1 for i, v in enumerate(corpus)
                 if (s := sum(a * b for a, b in zip(query, v))) > target or (s == target and i < relevant))
    return better + 1


def tokens(texts: list[str]) -> int:
    return sum(len(t) // 4 + 1 for t in texts)


async def evaluate(embedder: Embedder, provider: str, pairs: list[tuple[str, int]], corpus: list[str],
                   price_per_million: float = 0.0, batch: int = 32) -> Report:
    started = time.monotonic()
    vectors: list[list[float]] = []
    for i in range(0, len(corpus), batch):
        vectors += await embedder.embed(corpus[i:i + batch])
    corpus_s = time.monotonic() - started
    latencies, hits, gains = [], 0, 0.0
    for query, relevant in pairs:
        t0 = time.monotonic()
        [qv] = await embedder.embed([query])
        latencies.append((time.monotonic() - t0) * 1000)
        rank = rank_of(qv, vectors, relevant)
        hits += rank <= 20
        gains += 1 / math.log2(rank + 1) if rank <= 10 else 0.0   # one relevant passage: ideal DCG is 1
    latencies.sort()
    used = tokens(corpus) + tokens([q for q, _ in pairs])
    return Report(provider, embedder.model, len(pairs), len(corpus), hits / len(pairs), gains / len(pairs),
                  statistics.median(latencies), latencies[min(len(latencies) - 1, int(0.95 * len(latencies)))],
                  corpus_s, used / 1_000_000 * price_per_million)


def build(provider: str) -> Embedder:
    from agent_runtime.embeddings.factory import create_embedder
    from agent_runtime.settings import get_settings
    return create_embedder(get_settings().model_copy(update={"embedding_provider": provider}))


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__.split("\n\n")[0])
    ap.add_argument("pairs", type=Path)
    ap.add_argument("--provider", action="append", choices=["fake", "bge-m3"], default=None)
    ap.add_argument("--price", type=float, default=0.0, help="USD per million tokens (hosted providers)")
    args = ap.parse_args(argv)
    pairs, corpus = load(args.pairs)
    if len(pairs) < 200:
        print(f"note: {len(pairs)} labelled queries; Ch.23.2 asks for 200 before choosing a model", file=sys.stderr)
    rows = [asyncio.run(evaluate(build(p), p, pairs, corpus, args.price)) for p in args.provider or ["fake"]]
    print(f"{'provider':<10} {'model':<22} {'queries':>7} {'corpus':>6} {'recall@20':>9} {'nDCG@10':>8} "
          f"{'p50 ms':>7} {'p95 ms':>7} {'corpus s':>8} {'cost $':>7}")
    for r in rows:
        print(f"{r.provider:<10} {r.model[:22]:<22} {r.queries:>7} {r.corpus:>6} {r.recall_at_20:>9.3f} "
              f"{r.ndcg_at_10:>8.3f} {r.query_ms_p50:>7.1f} {r.query_ms_p95:>7.1f} {r.corpus_s:>8.2f} "
              f"{r.cost_usd:>7.4f}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
