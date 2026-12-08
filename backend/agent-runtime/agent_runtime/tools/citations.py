"""Citation verification (blueprint Ch.24.4) behind citation_lookup, doi_validator and the platform's own check of
every source an agent proposes.

=================================  ==============================================================================
Check                              Result
=================================  ==============================================================================
DOI held by no agency (doi.org)    NOT_FOUND
Registry marks it retracted        RETRACTED
Title, first author or year differ MISMATCH (title similarity < 0.9, family names differ, years > 1 apart)
No DOI                             title search in a second provider; VERIFIED only on a confident match
Network failure, quota, unknown    UNVERIFIED, never NOT_FOUND
=================================  ==============================================================================
"""
import asyncio
from datetime import UTC, datetime
from difflib import SequenceMatcher

from agent_runtime.scholarly.base import ScholarlyUnavailable, Work, family_name, fingerprint, normalise_doi
from agent_runtime.tools.catalog import (BibRecord, CitationLookupOutput, DoiValidatorOutput, VerificationStatus)

ABSTRACT_MAX = 600


def to_bib(w: Work) -> BibRecord:
    abstract = w.abstract[:ABSTRACT_MAX] if w.abstract else None
    return BibRecord(provider=w.provider, provider_record_id=w.record_id, title=w.title, authors=w.authors[:20],
                     year=w.year, venue=w.venue, doi=w.doi, url=w.url, abstract=abstract, open_access=w.open_access,
                     citation_count=w.citation_count, external_ids=w.external_ids)


def title_similarity(a: str | None, b: str | None) -> float:
    fa, fb = fingerprint(a), fingerprint(b)
    if not fa or not fb:
        return 0.0
    return SequenceMatcher(None, fa, fb).ratio()


def mismatches(work: Work, title: str | None, first_author: str | None, year: int | None) -> list[str]:
    out = []
    if title and title_similarity(title, work.title) < 0.9:
        out.append("title")
    if first_author and work.authors and family_name(first_author) != family_name(work.authors[0]):
        out.append("first_author")
    if year and work.year and abs(year - work.year) > 1:
        out.append("year")
    return out


def confident(work: Work, title: str, first_author: str | None, year: int | None) -> bool:
    return title_similarity(title, work.title) >= 0.95 and not mismatches(work, None, first_author, year)


async def validate_doi(scholarly, doi: str, expected_title: str | None = None,
                       expected_first_author: str | None = None, expected_year: int | None = None,
                       ) -> DoiValidatorOutput:
    d = normalise_doi(doi) or doi
    try:
        registry, work = await scholarly.by_doi(d)
    except ScholarlyUnavailable:
        return DoiValidatorOutput(doi=d, status=VerificationStatus.UNVERIFIED)
    if registry is None:
        return DoiValidatorOutput(doi=d, status=VerificationStatus.NOT_FOUND)
    if work is None:   # exists, but the agency's metadata could not be read
        expected = expected_title or expected_first_author or expected_year
        return DoiValidatorOutput(doi=d, registry=registry,
                                  status=VerificationStatus.UNVERIFIED if expected else VerificationStatus.VERIFIED)
    record = to_bib(work)
    if work.retracted:
        return DoiValidatorOutput(doi=d, registry=registry, record=record, status=VerificationStatus.RETRACTED)
    wrong = mismatches(work, expected_title, expected_first_author, expected_year)
    return DoiValidatorOutput(doi=d, registry=registry, record=record, mismatches=wrong,
                              status=VerificationStatus.MISMATCH if wrong else VerificationStatus.VERIFIED)


async def lookup(scholarly, doi: str | None = None, title: str | None = None, first_author: str | None = None,
                 year: int | None = None, providers: tuple[str, ...] = ("openalex", "crossref")
                 ) -> CitationLookupOutput:
    """By DOI, or by title in two providers; ``confident_match`` only for a close title with agreeing author/year."""
    if doi:
        try:
            _, work = await scholarly.by_doi(doi)
        except ScholarlyUnavailable:
            work = None
        return CitationLookupOutput(records=[to_bib(work)] if work else [], confident_match=work is not None)
    found: list[Work] = []
    for provider in providers:
        try:
            found += await scholarly.by_title(title or "", provider)
        except ScholarlyUnavailable:
            continue
    seen, unique = set(), []
    for w in sorted(found, key=lambda w: -title_similarity(title, w.title)):
        k = w.doi or (w.provider, w.record_id)
        if k not in seen:
            seen.add(k)
            unique.append(w)
    sure = any(confident(w, title or "", first_author, year) for w in unique)
    return CitationLookupOutput(records=[to_bib(w) for w in unique[:10]], confident_match=sure)


class SourceVerifier:
    """The platform's check of every candidate source in an output (Ch.24.4), independent of what the model did."""

    def __init__(self, scholarly, concurrency: int = 4, max_sources: int = 100):
        self.scholarly, self.max_sources = scholarly, max_sources
        self.gate = asyncio.Semaphore(concurrency)

    async def _one(self, index: int, c: dict) -> dict:
        async with self.gate:
            first = (c.get("authors") or [None])[0]
            if c.get("doi"):
                v = await validate_doi(self.scholarly, c["doi"], c.get("title"), first, c.get("year"))
                status, registry, wrong = v.status.value, v.registry, v.mismatches
            else:
                other = tuple(p for p in ("crossref", "openalex") if p != c.get("provider"))[:1]
                r = await lookup(self.scholarly, title=c.get("title"), first_author=first, year=c.get("year"),
                                 providers=other)
                status = "VERIFIED" if r.confident_match else "UNVERIFIED"
                registry, wrong = (other[0] if r.confident_match and other else None), []
        return {"candidateIndex": index, "status": status, "registry": registry, "mismatches": wrong,
                "checkedAt": datetime.now(UTC).isoformat().replace("+00:00", "Z")}

    async def check(self, candidates: list[dict]) -> list[dict]:
        return list(await asyncio.gather(*(self._one(i, c) for i, c in enumerate(candidates[:self.max_sources]))))
