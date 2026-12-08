"""Deterministic scholarly source (``SCHOLARLY_PROVIDER=fake``, the default): no network, no key.

Search returns made-up but well-formed records built from the query, flagged as fake in the venue and under the
DOI prefix 10.5555 (Crossref's test prefix). The second record is a preprint of the first, so de-duplication has
something to do. Only DOIs this fake produced can be looked up; any other DOI raises ScholarlyUnavailable, so a real
reference is left UNVERIFIED rather than called NOT_FOUND (Ch.24.4).
"""
import hashlib
import re

from agent_runtime.scholarly.base import ScholarlyUnavailable, Work, normalise_doi

FAKE_PREFIX = "10.5555/fake."
_WORD = re.compile(r"[A-Za-z][A-Za-z-]{2,}")
STOP = {"the", "and", "for", "with", "from", "into", "about", "what", "which", "how", "does", "are", "this", "that"}


def _key(text: str) -> str:
    return hashlib.sha256(text.casefold().encode()).hexdigest()[:10]


def _topic(query: str) -> str:
    words = [w for w in _WORD.findall(query) if w.casefold() not in STOP][:6]
    return " ".join(words).title() or "Research Topic"


class FakeScholarly:
    COUNT = 8

    def __init__(self):
        self.by_id: dict[str, Work] = {}

    def _records(self, query: str, from_year: int | None, to_year: int | None) -> list[Work]:
        topic, key = _topic(query), _key(query)
        low = from_year or 2016
        high = max(low, to_year or 2025)
        out = []
        for i in range(self.COUNT):
            year = low + (i * 3) % (high - low + 1)
            title = f"{topic}: evidence from study {i}" if i > 1 else f"{topic}: a field study"
            preprint = i == 1
            doi = f"10.48550/fake.{key}.{i}" if preprint else f"{FAKE_PREFIX}{key}.{i}"
            w = Work(provider="fake", record_id=f"F{key}{i}", title=title,
                     authors=[f"Author{i} Alpha", f"Coauthor{i} Beta"] if i > 1 else ["Ada Fieldworker", "B. Second"],
                     year=year - 1 if preprint else year,
                     venue="FakeRxiv (preprint)" if preprint else f"Journal of Fake {topic.split()[0]} Studies",
                     doi=doi, url=f"https://example.org/fake/{key}/{i}",
                     abstract=f"Fake abstract (SCHOLARLY_PROVIDER=fake) about {query[:200]}.",
                     open_access=i % 2 == 0, citation_count=40 - i, external_ids={"fake": f"F{key}{i}"},
                     retracted=i == 7)
            out.append(w)
            self.by_id[w.doi] = w
        return out

    async def search(self, query: str, from_year: int | None = None, to_year: int | None = None,
                     open_access_only: bool = False, limit: int = 20) -> tuple[list[Work], list[str]]:
        works = self._records(query, from_year, to_year)
        if open_access_only:
            works = [w for w in works if w.open_access]
        return works[:limit], ["fake"]

    async def by_doi(self, doi: str) -> tuple[str | None, Work | None]:
        d = normalise_doi(doi) or ""
        if d in self.by_id:
            return "Crossref", self.by_id[d]
        if d.startswith((FAKE_PREFIX, "10.48550/fake.")):
            return None, None                      # a fake-looking DOI this fake never issued does not exist
        raise ScholarlyUnavailable("fake provider cannot check real DOIs")

    async def by_title(self, title: str, provider: str, limit: int = 5) -> list[Work]:
        return [w for w in self.by_id.values() if w.title.casefold() == title.casefold()][:limit]

    async def aclose(self) -> None:
        pass
