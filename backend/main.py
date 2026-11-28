import os
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from pathlib import Path

import httpx
from fastapi import FastAPI, HTTPException, Query

from backend.domain import barcode
from backend.providers import cache_window, cheapersal, food_facts
from backend.store import MarketStore

app = FastAPI(title="Market Vision API", version="0.1.0")
market = MarketStore(Path(os.getenv("MARKET_DB", "var/market.sqlite")))
FRESH_FOR = timedelta(hours=36)


def verified_code(code):
    normalized = barcode(code)
    if not normalized:
        raise HTTPException(422, "Invalid GTIN")
    return normalized


@app.get("/health")
def health():
    return {"status": "ok", "branch_snapshots": len(market.coverage()),
            "price_provider": "cheapersal" if os.getenv("CHEAPERSAL_API_KEY") else "official"}


@app.get("/v1/cities")
def cities():
    return sorted({row["city"] for row in market.coverage() if row["city"]})


@app.get("/v1/products/{code}")
def product(code: str, lang: str = Query("en", pattern="^(en|he|ar|ru)$")):
    verified_code(code)
    try:
        result = food_facts(code, lang, cache_window())
    except (httpx.HTTPError, ValueError, TypeError, AttributeError):
        raise HTTPException(503, "Product information provider unavailable") from None
    if result is None:
        raise HTTPException(404, "Product information not found")
    return result


@app.get("/v1/prices/{code}")
def prices(code: str, city: str = Query("", max_length=80)):
    normalized = verified_code(code)
    city = city.strip()
    source = "official"
    upstream_failed = False
    offers = []
    if os.getenv("CHEAPERSAL_API_KEY"):
        try:
            offers = cheapersal(code, city, cache_window())
            if offers:
                source = "cheapersal"
        except (httpx.HTTPError, ValueError, TypeError, AttributeError, KeyError):
            upstream_failed = True
    if source == "official":
        offers = market.lookup(normalized, city)

    now = datetime.now(UTC)
    result = []
    for offer in offers:
        freshness_time = offer["published_at"] if source == "official" else offer["price_updated_at"]
        freshness = "unknown"
        if freshness_time:
            age = now - datetime.fromisoformat(freshness_time)
            freshness = "fresh" if -timedelta(minutes=10) <= age <= FRESH_FOR else "stale"
        result.append(offer | {"freshness": freshness, "source": source})
    result.sort(key=lambda row: ({"fresh": 0, "unknown": 1, "stale": 2}[row["freshness"]],
                                 Decimal(row["price"]), row["branch_id"]))
    if upstream_failed and not result:
        raise HTTPException(503, "Price provider unavailable")
    covered = {row["branch_key"] for row in market.coverage() if not city or row["city"] == city}
    return {"offers": result[:50], "matched_branches": len(result), "coverage": len(covered), "source": source}
