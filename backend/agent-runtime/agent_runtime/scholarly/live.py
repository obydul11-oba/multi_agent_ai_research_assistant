"""Live scholarly sources (blueprint Ch.16.2-16.3, Ch.24.4).

- OpenAlex: search (paid per call beyond the free allowance: a daily budget is kept) and free single-record lookups.
- Crossref: search (1/s public, 3/s polite) when OpenAlex fails or finds little; DOI records with retraction data.
- DataCite: DOI records Crossref does not hold.
- doi.org: which registration agency holds a DOI, so "not in Crossref" is never read as "does not exist".

Every call goes through the shared limiter. A network error, 429 or 5xx raises ScholarlyUnavailable.
The contact address for Crossref's polite pool is sent only when ``CROSSREF_MAILTO`` is set.
"""
import re
from typing import Any
from urllib.parse import quote

import httpx

from agent_runtime.resilience import CircuitOpen, breaker, get_with_retry

from agent_runtime.scholarly.base import (Limiter, MemoryLimiter, ScholarlyUnavailable, TtlCache, Work,
                                          normalise_doi)

OPENALEX = "https://api.openalex.org"
CROSSREF = "https://api.crossref.org"
DATACITE = "https://api.datacite.org"
DOI_ORG = "https://doi.org"
_TAGS = re.compile(r"<[^>]+>")
RETRACTION_TYPES = {"retraction", "removal", "withdrawal"}


def _doi_path(doi: str) -> str:
    return quote(doi, safe="/:;()._-")


def _abstract(inverted: dict[str, list[int]] | None) -> str | None:
    if not inverted:
        return None
    words = sorted((pos, w) for w, positions in inverted.items() for pos in positions)
    return " ".join(w for _, w in words) or None


def openalex_work(w: dict[str, Any]) -> Work:
    loc = w.get("primary_location") or {}
    source = loc.get("source") or {}
    ids = {k: str(v) for k, v in (w.get("ids") or {}).items() if v and k in ("openalex", "pmid", "pmcid", "mag")}
    oa = w.get("open_access") or {}
    return Work(provider="openalex", record_id=str(w.get("id", "")).rsplit("/", 1)[-1],
                title=w.get("display_name") or w.get("title") or "",
                authors=[a["author"]["display_name"] for a in w.get("authorships") or []
                         if (a.get("author") or {}).get("display_name")],
                year=w.get("publication_year"), venue=source.get("display_name"), doi=normalise_doi(w.get("doi")),
                url=oa.get("oa_url") or loc.get("landing_page_url"), abstract=_abstract(w.get("abstract_inverted_index")),
                open_access=oa.get("is_oa"), citation_count=w.get("cited_by_count"), external_ids=ids,
                retracted=w.get("is_retracted"))


def crossref_work(m: dict[str, Any]) -> Work:
    parts = ((m.get("issued") or m.get("published") or {}).get("date-parts") or [[None]])[0]
    authors = []
    for a in m.get("author") or []:
        name = " ".join(x for x in (a.get("given"), a.get("family")) if x) or a.get("name")
        if name:
            authors.append(name)
    updates = {(u.get("type") or "").lower() for u in m.get("updated-by") or []}
    abstract = _TAGS.sub(" ", m["abstract"]).strip() if m.get("abstract") else None
    return Work(provider="crossref", record_id=normalise_doi(m.get("DOI")) or "", title=(m.get("title") or [""])[0],
                authors=authors, year=parts[0] if parts else None, venue=(m.get("container-title") or [None])[0],
                doi=normalise_doi(m.get("DOI")), url=m.get("URL"),
                abstract=" ".join(abstract.split()) if abstract else None,
                citation_count=m.get("is-referenced-by-count"), retracted=bool(updates & RETRACTION_TYPES))


def datacite_work(d: dict[str, Any]) -> Work:
    a = d.get("attributes") or {}
    publisher = a.get("publisher")
    abstract = next((x.get("description") for x in a.get("descriptions") or []
                     if x.get("descriptionType") == "Abstract"), None)
    return Work(provider="datacite", record_id=normalise_doi(a.get("doi") or d.get("id")) or "",
                title=((a.get("titles") or [{}])[0]).get("title") or "",
                authors=[c["name"] for c in a.get("creators") or [] if c.get("name")],
                year=a.get("publicationYear"),
                venue=publisher.get("name") if isinstance(publisher, dict) else publisher,
                doi=normalise_doi(a.get("doi") or d.get("id")), url=a.get("url"), abstract=abstract)


class LiveScholarly:
    def __init__(self, http: httpx.AsyncClient | None = None, limiter: Limiter | None = None,
                 openalex_key: str | None = None, mailto: str | None = None, openalex_daily_searches: int = 1000,
                 cache: TtlCache | None = None):
        agent = "research-workspace/1.0" + (f" (mailto:{mailto})" if mailto else "")
        self.http = http or httpx.AsyncClient(timeout=httpx.Timeout(8.0, connect=4.0), follow_redirects=True,
                                              headers={"User-Agent": agent})
        self.limiter = limiter or MemoryLimiter()
        self.openalex_key, self.mailto = openalex_key, mailto
        self.openalex_daily_searches = openalex_daily_searches
        self.cache = cache or TtlCache()

    async def aclose(self) -> None:
        await self.http.aclose()

    async def _get(self, url: str, params: dict | None, limit_key: str, per_second: int) -> dict | list | None:
        """JSON body, None on 404; ScholarlyUnavailable on anything that does not tell us the answer."""
        await self.limiter.acquire(limit_key, per_second)
        try:
            # Ch.26.2: two retries with jitter on 429/5xx; a provider that keeps failing opens its circuit.
            r = await get_with_retry(self.http, url, params=params, circuit=breaker(f"scholarly:{limit_key}"))
        except CircuitOpen as e:
            raise ScholarlyUnavailable(str(e)) from e
        except httpx.HTTPError as e:
            raise ScholarlyUnavailable(f"{limit_key}: {type(e).__name__}") from e
        if r.status_code == 404:
            return None
        if r.status_code != 200:
            raise ScholarlyUnavailable(f"{limit_key}: HTTP {r.status_code}")
        try:
            return r.json()
        except ValueError as e:
            raise ScholarlyUnavailable(f"{limit_key}: not JSON") from e

    # ---- search ---------------------------------------------------------------------------------------------------

    async def search(self, query: str, from_year: int | None = None, to_year: int | None = None,
                     open_access_only: bool = False, limit: int = 20) -> tuple[list[Work], list[str]]:
        """OpenAlex first; Crossref when OpenAlex fails or returns fewer than half of ``limit``."""
        key = ("search", query.casefold(), from_year, to_year, open_access_only, limit)
        if (hit := self.cache.get(key)) is not None:
            return hit
        works: list[Work] = []
        queried: list[str] = []
        errors: list[str] = []
        try:
            works = await self.search_openalex(query, from_year, to_year, open_access_only, limit)
            queried.append("openalex")
        except ScholarlyUnavailable as e:
            errors.append(str(e))
        if len(works) < max(1, limit // 2):
            try:
                more = await self.search_crossref(query, from_year, to_year, limit)
                queried.append("crossref")
                seen = {w.doi for w in works if w.doi}
                works += [w for w in more if not w.doi or w.doi not in seen]
            except ScholarlyUnavailable as e:
                errors.append(str(e))
        if not queried:
            raise ScholarlyUnavailable("; ".join(errors))
        self.cache.put(key, (works[:limit], queried))
        return works[:limit], queried

    async def search_openalex(self, query: str, from_year: int | None, to_year: int | None, open_access_only: bool,
                              limit: int) -> list[Work]:
        if not await self.limiter.spend("openalex-search", self.openalex_daily_searches):
            raise ScholarlyUnavailable("openalex: daily search budget spent")
        filters = []
        if from_year:
            filters.append(f"from_publication_date:{from_year}-01-01")
        if to_year:
            filters.append(f"to_publication_date:{to_year}-12-31")
        if open_access_only:
            filters.append("open_access.is_oa:true")
        params: dict[str, Any] = {"search": query, "per_page": limit}
        if filters:
            params["filter"] = ",".join(filters)
        if self.openalex_key:
            params["api_key"] = self.openalex_key
        body = await self._get(f"{OPENALEX}/works", params, "openalex", 10)
        return [openalex_work(w) for w in (body or {}).get("results", [])]

    async def search_crossref(self, query: str, from_year: int | None, to_year: int | None, limit: int,
                              ) -> list[Work]:
        params: dict[str, Any] = {"query.bibliographic": query, "rows": limit}
        filters = [f"from-pub-date:{from_year}"] if from_year else []
        filters += [f"until-pub-date:{to_year}"] if to_year else []
        if filters:
            params["filter"] = ",".join(filters)
        if self.mailto:
            params["mailto"] = self.mailto
        body = await self._get(f"{CROSSREF}/works", params, "crossref-list", 3 if self.mailto else 1)
        return [crossref_work(m) for m in ((body or {}).get("message") or {}).get("items", [])]

    # ---- single records -------------------------------------------------------------------------------------------

    async def registration_agency(self, doi: str) -> str | None:
        """The agency holding the DOI (Crossref, DataCite, mEDRA, ...), or None if doi.org has no such DOI."""
        body = await self._get(f"{DOI_ORG}/doiRA/{_doi_path(doi)}", None, "doi.org", 10)
        if not body:
            return None
        first = body[0] if isinstance(body, list) else body
        return first.get("RA") or None

    async def by_doi(self, doi: str) -> tuple[str | None, Work | None]:
        """(registry, record). (None, None): the DOI does not exist. (agency, None): exists, metadata not readable."""
        d = normalise_doi(doi) or ""
        if (hit := self.cache.get(("doi", d))) is not None:
            return hit
        agency = await self.registration_agency(d)
        work = None
        if agency == "Crossref":
            body = await self._get(f"{CROSSREF}/works/{_doi_path(d)}",
                                   {"mailto": self.mailto} if self.mailto else None, "crossref-single",
                                   10 if self.mailto else 5)
            work = crossref_work(body["message"]) if body and body.get("message") else None
        elif agency == "DataCite":
            body = await self._get(f"{DATACITE}/dois/{_doi_path(d)}", None, "datacite", 5)
            work = datacite_work(body["data"]) if body and body.get("data") else None
        self.cache.put(("doi", d), (agency, work))
        return agency, work

    async def by_title(self, title: str, provider: str, limit: int = 5) -> list[Work]:
        """Candidates for a title from one provider (citation lookup without a DOI)."""
        if provider == "openalex":
            params: dict[str, Any] = {"filter": f"title.search:{title.replace(',', ' ')}", "per_page": limit}
            if self.openalex_key:
                params["api_key"] = self.openalex_key
            body = await self._get(f"{OPENALEX}/works", params, "openalex", 10)
            return [openalex_work(w) for w in (body or {}).get("results", [])]
        return await self.search_crossref(title, None, None, limit)
