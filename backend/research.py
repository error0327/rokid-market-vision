import os
import time
from functools import lru_cache
from html.parser import HTMLParser
from threading import Lock
from urllib.parse import urlsplit

import httpx
from pydantic import BaseModel, Field

from backend.catalog import name_key
from backend.domain import barcode


class ResearchQuery(BaseModel):
    title: str = Field(default="", max_length=96)
    code: str | None = Field(default=None, pattern=r"^[0-9]{8,14}$")


class PlainText(HTMLParser):
    def __init__(self, value):
        super().__init__()
        self.parts = []
        self.feed(value)

    def handle_data(self, data):
        self.parts.append(data)


def text(value, limit):
    if not isinstance(value, str):
        return ""
    return " ".join(" ".join(PlainText(value[:2000]).parts).split())[:limit]


def aggregate_rating(value):
    if not isinstance(value, dict):
        return None
    try:
        score = float(value["ratingValue"])
        scale = float(value.get("bestRating", 5))
        count = int(value.get("reviewCount") or value.get("ratingCount") or 0)
    except (KeyError, TypeError, ValueError, OverflowError):
        return None
    if not (0 < score <= scale <= 100 and count > 0):
        return None
    return {"value": score, "out_of": scale, "count": count}


def schemas(hit):
    for entry in hit.get("schemas") or ():
        if not isinstance(entry, dict):
            continue
        yield entry
        graph = entry.get("@graph")
        if isinstance(graph, list):
            yield from (item for item in graph if isinstance(item, dict))


def product_results(query, hits, code=None):
    exact = name_key(query)
    identity = barcode(code) if code else None
    if not exact and not identity:
        return None
    matches = []
    for hit in hits:
        if not isinstance(hit, dict) or not isinstance(hit.get("url"), str):
            continue
        try:
            page = urlsplit(hit["url"])
        except ValueError:
            continue
        if page.scheme != "https" or not page.hostname or page.username or len(hit["url"]) > 1000:
            continue
        for product in schemas(hit):
            kind = product.get("@type")
            if kind != "Product" and not (isinstance(kind, list) and "Product" in kind):
                continue
            name = text(product.get("name"), 160)
            if not name:
                continue
            codes = {found for field in ("gtin", "gtin8", "gtin12", "gtin13", "gtin14")
                     if (found := barcode(str(product.get(field, ""))))}
            matches_code = identity is not None and codes == {identity}
            if identity and codes and not matches_code:
                continue
            if not matches_code and (not exact or name_key(name) != exact):
                continue
            matches.append((codes, {"name": name, "description": text(product.get("description"), 230),
                                    "url": hit["url"], "source": page.hostname,
                                    "rating": aggregate_rating(product.get("aggregateRating"))}))
    if not matches:
        return None
    candidates = set().union(*(codes for codes, _ in matches))
    if len(candidates) > 1:
        return None
    codes, best = max(matches, key=lambda match: (bool(match[0]),
                   bool(match[1]["description"]) + bool(match[1]["rating"])))
    return {**best, "code": next(iter(codes), None)}


request_lock = Lock()
next_request = 0.0


@lru_cache(maxsize=192)
def search_brave(title, code, key, cache_period):
    global next_request
    if not request_lock.acquire(timeout=1):
        raise httpx.RequestError("Product search is busy")
    try:
        now = time.monotonic()
        time.sleep(max(0, next_request - now))
        next_request = time.monotonic() + .95
    finally:
        request_lock.release()
    response = httpx.get(
        "https://api.search.brave.com/res/v1/web/search",
        params={"q": f'"{title or code}"', "country": "IL", "result_filter": "web", "count": 5, "safesearch": "strict"},
        headers={"Accept": "application/json", "X-Subscription-Token": key},
        timeout=5,
    )
    response.raise_for_status()
    return product_results(title, response.json().get("web", {}).get("results", []), code)


def research(title, code=None):
    key = os.getenv("MARKET_BRAVE_SEARCH_KEY")
    if not key:
        return {"status": "unconfigured", "product": None}
    query = name_key(title)
    if not query and not (code and barcode(code)):
        return {"status": "no_match", "product": None}
    try:
        product = search_brave(query, code, key, int(time.monotonic() // 600))
    except (httpx.HTTPError, ValueError, TypeError, AttributeError):
        return {"status": "unavailable", "product": None}
    return {"status": "found" if product else "no_match", "product": product}
