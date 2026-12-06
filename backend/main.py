import os
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from pathlib import Path

import httpx
from fastapi import FastAPI, Header, HTTPException, Query, Request, Response

from backend.basket import Basket, quote
from backend.catalog import PackageNames, identify
from backend.domain import barcode
from backend.geography import Near, distance, stations
from backend.providers import cache_window, cheapersal, food_facts
from backend.research import ResearchQuery, research
from backend.store import MarketStore
from backend.vision import analyze, image_request
from backend.wearable import DisplayBatch, PairClaim, ShoppingContext, WearableStore, credential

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

    result = fresh_offers(offers, source)
    if upstream_failed and not result:
        raise HTTPException(503, "Price provider unavailable")
    covered = {row["branch_key"] for row in market.coverage() if not city or row["city"] == city}
    return {"offers": result[:50], "matched_branches": len(result), "coverage": len(covered), "source": source}


def fresh_offers(offers, source):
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
    return result


@app.middleware("http")
async def prevent_wearable_caching(request, call_next):
    response = await call_next(request)
    if request.url.path.startswith("/v1/wearable/") or request.url.path in (
            "/v1/packaging/analyze", "/v1/prices/nearby"):
        response.headers["Cache-Control"] = "no-store"
    return response


@app.post("/v1/wearable/pairings", status_code=201)
def create_pairing():
    return WearableStore(market).start()


@app.post("/v1/wearable/claim")
def claim_pairing(pairing: PairClaim, authorization: str | None = Header(None)):
    return WearableStore(market).claim(pairing, credential(authorization, required=False))


@app.get("/v1/wearable/session")
def wearable_session(authorization: str | None = Header(None)):
    context = WearableStore(market).context(credential(authorization), allow_pending=True)
    return {"paired": context is not None}


@app.put("/v1/wearable/context", status_code=204)
def update_context(context: ShoppingContext, authorization: str | None = Header(None)):
    WearableStore(market).update(credential(authorization), context)
    return Response(status_code=204)


@app.delete("/v1/wearable/session", status_code=204)
def revoke_session(authorization: str | None = Header(None)):
    WearableStore(market).revoke(credential(authorization))
    return Response(status_code=204)


@app.post("/v1/wearable/activity", status_code=204)
def save_wearable_activity(batch: DisplayBatch, authorization: str | None = Header(None)):
    WearableStore(market).save_activity(credential(authorization), batch.events)
    return Response(status_code=204)


@app.get("/v1/wearable/activity")
def wearable_activity(authorization: str | None = Header(None)):
    return WearableStore(market).activity(credential(authorization))


@app.post("/v1/wearable/identify")
def identify_packages(package: PackageNames, authorization: str | None = Header(None)):
    WearableStore(market).context(credential(authorization))
    return identify(market, package.names)


@app.post("/v1/wearable/research")
def research_package(package: ResearchQuery, authorization: str | None = Header(None)):
    WearableStore(market).context(credential(authorization))
    if package.code is not None:
        verified_code(package.code)
    return research(package.title, package.code)


@app.get("/v1/wearable/lookup/{code}")
def wearable_lookup(code: str, details: bool = False, authorization: str | None = Header(None)):
    context = WearableStore(market).context(credential(authorization))
    verified_code(code)
    try:
        market_result = prices(code, context.city)
    except HTTPException as error:
        if error.status_code != 503:
            raise
        market_result = None
    facts = None
    facts_status = "skipped"
    if details:
        try:
            facts = product(code, context.language)
            facts_status = "found"
        except HTTPException as error:
            if error.status_code not in (404, 503):
                raise
            facts_status = "missing" if error.status_code == 404 else "unavailable"
    if market_result is not None:
        market_result["offers"] = market_result["offers"][:8]
    return {"code": code, "city": context.city, "market": market_result,
            "product": facts, "product_status": facts_status}


@app.get("/v1/history/{code}")
def price_history(code: str, city: str = Query("", max_length=80)):
    return {"entries": market.history(verified_code(code), city.strip()), "source": "official"}


@app.post("/v1/basket/quote")
def basket_quote(basket: Basket):
    items = {}
    for item in basket.items:
        code = verified_code(item.code)
        if code in items:
            raise HTTPException(422, "Duplicate basket GTIN")
        items[code] = item.quantity
    return quote(market, items, basket.city.strip(), FRESH_FOR)


@app.post("/v1/packaging/analyze")
async def package_analysis(request: Request):
    return await analyze(await image_request(request))


@app.post("/v1/prices/nearby")
def nearby_prices(search: Near):
    code = verified_code(search.code)
    try:
        coordinates = stations()
    except (OSError, ValueError, KeyError):
        raise HTTPException(503, "Branch coordinates unavailable") from None
    if not coordinates:
        raise HTTPException(503, "Branch coordinates unavailable")
    distances = {}
    for row in market.coverage():
        branch = row["branch_key"]
        if branch in coordinates:
            km = distance(search.latitude, search.longitude, *coordinates[branch])
            if km <= search.radius_km:
                distances[branch] = km
    offers = [offer | {"distance_km": round(distances[offer["branch_id"]], 2)}
              for offer in fresh_offers(market.lookup(code, ""), "official")
              if offer["branch_id"] in distances]
    return {"offers": offers[:50], "coverage": len(distances), "matched_branches": len(offers), "source": "official"}
