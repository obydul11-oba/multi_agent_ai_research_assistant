"""dataset_search providers (blueprint Ch.12.8, Ch.16.2; ``DATASET_PROVIDER``: ``fake`` or ``live``).

Records carry only what the repository states: a licence, size, modality or access condition the record does not
give stays null, and the Dataset Discovery Agent reports it as UNKNOWN. Nothing is downloaded.

Live: DataCite (resource type Dataset), Zenodo (type dataset) and the Hugging Face Hub, queried in parallel without
keys. A repository that fails is listed in ``repositories_failed`` and the others still answer.
"""
import asyncio
import html
import logging
import re
from typing import Protocol

import httpx

from agent_runtime.resilience import breaker, get_with_retry

from agent_runtime.tools.catalog import DatasetRecord

log = logging.getLogger(__name__)
_TAGS = re.compile(r"<[^>]+>")
_WORDS = re.compile(r"[a-z0-9]+")


class DatasetSource(Protocol):
    async def search(self, query: str, modality: str | None, licence: str | None, limit: int
                     ) -> tuple[list[DatasetRecord], list[str], list[str]]: ...
    async def aclose(self) -> None: ...


def _text(s: str | None, limit: int = 600) -> str | None:
    if not s:
        return None
    s = re.sub(r"\s+", " ", html.unescape(_TAGS.sub(" ", s))).strip()
    return s[:limit] or None


def _keep(r: DatasetRecord, modality: str | None, licence: str | None) -> bool:
    """A known value that contradicts the filter excludes the record; an unknown one keeps it (flagged later)."""
    if modality and r.modality and modality.lower() not in r.modality.lower():
        return False
    if licence and r.licence and licence.lower() not in r.licence.lower():
        return False
    return True


# ---- fake -------------------------------------------------------------------------------------------------------

FAKE_RECORDS: tuple[DatasetRecord, ...] = (
    DatasetRecord(repository="zenodo", identifier="10.5281/zenodo.900001", name="Rice Leaf Disease Images",
                  description="12,000 field photographs of rice leaves labelled healthy, blast, brown spot and "
                              "bacterial blight.", url="https://zenodo.org/records/900001", licence="cc-by-4.0",
                  size="2.1 GB", modality="image", access_conditions="open"),
    DatasetRecord(repository="huggingface", identifier="example/rice-blast-field", name="Rice blast field survey",
                  description="Plot-level rice blast severity scores with weather covariates from three seasons.",
                  url="https://huggingface.co/datasets/example/rice-blast-field", licence="cc0-1.0",
                  size="1K<n<10K", modality="tabular", access_conditions="open"),
    DatasetRecord(repository="datacite", identifier="10.1234/fake.crop.yield", name="Smallholder crop yield trials",
                  description="Yield of rice and maize varieties in on-farm trials, with treatment and plot ids.",
                  url="https://doi.org/10.1234/fake.crop.yield", licence=None, size=None, modality="tabular",
                  access_conditions=None),
    DatasetRecord(repository="huggingface", identifier="example/plant-disease-gated", name="Plant disease images",
                  description="Leaf images of 38 crop-disease classes for image classification.",
                  url="https://huggingface.co/datasets/example/plant-disease-gated", licence="other", size=None,
                  modality="image", access_conditions="gated: request access on the repository"),
    DatasetRecord(repository="zenodo", identifier="10.5281/zenodo.900002", name="Crop disease detection benchmark",
                  description="Bounding-box annotations for disease detection on rice and wheat leaves.",
                  url="https://zenodo.org/records/900002", licence="cc-by-nc-4.0", size="850 MB",
                  modality="image", access_conditions="restricted"),
    DatasetRecord(repository="datacite", identifier="10.1234/fake.survey.text", name="Farmer interview transcripts",
                  description="Anonymised interviews with rice farmers about disease management practices.",
                  url="https://doi.org/10.1234/fake.survey.text", licence="cc-by-4.0", size="320 transcripts",
                  modality="text", access_conditions="embargoed until 2027-01-01"),
)


class FakeDatasets:
    """Deterministic records for tests and offline development."""

    async def search(self, query, modality=None, licence=None, limit=20):
        words = set(_WORDS.findall(query.lower())) - {"the", "of", "and", "for", "a", "in", "on", "data", "dataset"}
        scored = []
        for r in FAKE_RECORDS:
            text = f"{r.name} {r.description} {r.modality or ''}".lower()
            score = sum(1 for w in words if w in text)
            if score and _keep(r, modality, licence):
                scored.append((-score, r.identifier, r))
        return [r for _, _, r in sorted(scored)][:limit], ["fake"], []

    async def aclose(self):
        return None


# ---- live -------------------------------------------------------------------------------------------------------

def datacite_record(d: dict) -> DatasetRecord:
    a = d.get("attributes", {})
    rights = a.get("rightsList") or []
    licence = next((r.get("rightsIdentifier") or r.get("rights") for r in rights
                    if r.get("rightsIdentifier") or (r.get("rights") and "semantics" not in r.get("rights", ""))),
                   None)
    access = next((r["rightsUri"].rsplit("/", 1)[-1] for r in rights
                   if "info:eu-repo/semantics" in (r.get("rightsUri") or "")), None)
    titles = a.get("titles") or [{}]
    desc = next((x.get("description") for x in a.get("descriptions") or [] if x.get("description")), None)
    return DatasetRecord(repository="datacite", identifier=a.get("doi") or d.get("id", ""),
                         name=_text(titles[0].get("title"), 300) or "(untitled)", description=_text(desc),
                         url=a.get("url"), licence=licence, size="; ".join(a.get("sizes") or []) or None,
                         modality=None, access_conditions=access)


def zenodo_record(h: dict) -> DatasetRecord:
    m = h.get("metadata", {})
    files = h.get("files") or []
    size = sum(f.get("size") or 0 for f in files)
    return DatasetRecord(repository="zenodo", identifier=h.get("doi") or str(h.get("id", "")),
                         name=_text(m.get("title"), 300) or "(untitled)", description=_text(m.get("description")),
                         url=(h.get("links") or {}).get("self_html") or (h.get("links") or {}).get("html"),
                         licence=(m.get("license") or {}).get("id"), size=_bytes(size) if size else None,
                         modality=None, access_conditions=m.get("access_right"))


def hf_record(x: dict) -> DatasetRecord:
    tags = x.get("tags") or []

    def tag(prefix: str) -> list[str]:
        return [t.split(":", 1)[1] for t in tags if t.startswith(prefix + ":")]
    gated = x.get("gated")
    return DatasetRecord(repository="huggingface", identifier=x.get("id", ""), name=x.get("id", ""),
                         description=_text(x.get("description")), url=f"https://huggingface.co/datasets/{x.get('id')}",
                         licence=(tag("license") or [None])[0], size=(tag("size_categories") or [None])[0],
                         modality=", ".join(tag("modality")) or None,
                         access_conditions=("gated: request access on the repository" if gated else "open")
                         if gated is not None else None)


def _bytes(n: int) -> str:
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if n < 1024 or unit == "TB":
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024
    return f"{n} B"


class LiveDatasets:
    def __init__(self, http: httpx.AsyncClient | None = None):
        # Reads up to 15 s (Zenodo search can be slow); the tool's own limit is 20 s.
        self.http = http or httpx.AsyncClient(timeout=httpx.Timeout(15.0, connect=4.0), follow_redirects=True,
                                              headers={"User-Agent": "research-workspace-agent-runtime"})

    async def aclose(self):
        await self.http.aclose()

    async def _get(self, repository: str, url: str, params: dict) -> httpx.Response:
        """Ch.26.2: retries with jitter on 429/5xx, and a circuit per repository."""
        return await get_with_retry(self.http, url, params=params, circuit=breaker(f"datasets:{repository}"))

    async def _datacite(self, q: str, n: int) -> list[DatasetRecord]:
        r = await self._get("datacite", "https://api.datacite.org/dois",
                            {"query": q, "resource-type-id": "dataset", "page[size]": n})
        r.raise_for_status()
        return [datacite_record(d) for d in r.json().get("data", [])]

    async def _zenodo(self, q: str, n: int) -> list[DatasetRecord]:
        r = await self._get("zenodo", "https://zenodo.org/api/records", {"q": q, "type": "dataset", "size": n})
        r.raise_for_status()
        return [zenodo_record(h) for h in r.json().get("hits", {}).get("hits", [])]

    async def _huggingface(self, q: str, n: int) -> list[DatasetRecord]:
        r = await self._get("huggingface", "https://huggingface.co/api/datasets",
                            {"search": q, "limit": n, "full": "true"})
        r.raise_for_status()
        return [hf_record(x) for x in r.json() if not x.get("private") and not x.get("disabled")]

    async def search(self, query, modality=None, licence=None, limit=20):
        per = max(3, -(-limit // 3))
        sources = {"datacite": self._datacite, "zenodo": self._zenodo, "huggingface": self._huggingface}
        results = await asyncio.gather(*(f(query, per) for f in sources.values()), return_exceptions=True)
        records, ok, failed = [], [], []
        for name, res in zip(sources, results, strict=True):
            if isinstance(res, BaseException):
                log.warning("dataset search on %s failed: %s", name, type(res).__name__)
                failed.append(name)
                continue
            ok.append(name)
            records += [r for r in res if _keep(r, modality, licence)]
        # Interleave repositories so one does not crowd out the others.
        by_repo: dict[str, list[DatasetRecord]] = {}
        for r in records:
            by_repo.setdefault(r.repository, []).append(r)
        mixed = [r for group in _zip_longest(list(by_repo.values())) for r in group]
        seen, out = set(), []
        for r in mixed:
            if r.identifier.lower() not in seen:
                seen.add(r.identifier.lower())
                out.append(r)
        return out[:limit], ok, failed


def _zip_longest(groups: list[list[DatasetRecord]]) -> list[list[DatasetRecord]]:
    out = []
    for i in range(max((len(g) for g in groups), default=0)):
        out.append([g[i] for g in groups if i < len(g)])
    return out


def create_datasets(settings) -> DatasetSource:
    if getattr(settings, "dataset_provider", "fake") == "live":
        return LiveDatasets()
    return FakeDatasets()
