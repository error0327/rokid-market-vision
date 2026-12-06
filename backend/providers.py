import os
from datetime import UTC, datetime
from decimal import Decimal
from functools import lru_cache
from time import monotonic

import httpx

from backend.domain import barcode, money, number, timestamp

OFF = "https://world.openfoodfacts.org"
CHEAPERSAL = "https://api.cheapersal.co.il/api/v1"
NUTRIENTS = {
    "energy-kcal_100g": "kcal", "proteins_100g": "protein",
    "carbohydrates_100g": "carbs", "sugars_100g": "sugar", "fat_100g": "fat", "salt_100g": "salt",
}


def lookup_codes(code):
    lengths = (len(code), 13, 12, 8, 14)
    canonical = barcode(code)
    return list(dict.fromkeys(canonical[-length:] for length in lengths
                              if not canonical[:-length].strip("0")))


def text(value):
    return value.strip() if isinstance(value, str) and value.strip() else None


def tags(value):
    return [name for label in value if (name := text(label))] if isinstance(value, list) else []


@lru_cache(maxsize=512)
def food_facts(code, language, time_bucket):
    fields = ["code", "product_name", f"product_name_{language}", "brands", "quantity", "ingredients_text",
              f"ingredients_text_{language}", "allergens_tags", "traces_tags", "nutriments", "last_modified_t",
              "image_front_small_url"]
    agent = os.getenv("MARKET_OFF_USER_AGENT", "MarketVisionAI/0.1 (https://github.com/error0327)")
    with httpx.Client(timeout=5, headers={"User-Agent": agent}) as client:
        for candidate in lookup_codes(code):
            # OFF's v2 API uses standard retail codes, including leading zeros where stored.
            response = client.get(f"{OFF}/api/v2/product/{candidate}.json", params={"fields": ",".join(fields)})
            if response.status_code == 404:
                continue
            response.raise_for_status()
            record = response.json().get("product")
            if not isinstance(record, dict) or barcode(record.get("code")) != barcode(code):
                continue
            nutriments = record.get("nutriments") or {}
            nutrition = {}
            for key, label in NUTRIENTS.items():
                value = nutriments.get(key)
                if type(value) in (int, float) and 0 <= value <= 100_000:
                    nutrition[label] = str(value)
            modified = record.get("last_modified_t")
            return {
                "name": text(record.get(f"product_name_{language}")) or text(record.get("product_name")),
                "brand": text(record.get("brands")), "quantity": text(record.get("quantity")),
                "ingredients": text(record.get(f"ingredients_text_{language}")) or text(record.get("ingredients_text")),
                "allergens": tags(record.get("allergens_tags")), "traces": tags(record.get("traces_tags")),
                "nutrition": nutrition,
                "source_url": f"{OFF}/product/{candidate}",
                "image_url": text(record.get("image_front_small_url")),
                "updated_at": datetime.fromtimestamp(modified, UTC).isoformat()
                if type(modified) is int and 0 < modified < 4_102_444_800 else None,
            }
    return None


@lru_cache(maxsize=512)
def cheapersal(code, city, time_bucket):
    with httpx.Client(timeout=5, headers={"X-API-Key": os.environ["CHEAPERSAL_API_KEY"]}) as client:
        # Cheapersal documents one prices endpoint per barcode. Preserve the scanned format.
        response = client.get(f"{CHEAPERSAL}/products/{code}/prices", params={"city": city} if city else {})
        if response.status_code == 404:
            return []
        response.raise_for_status()
        body = response.json()
        data = body.get("data")
        if body.get("success") is not True or not isinstance(data, dict) or not isinstance(data.get("prices"), list):
            raise ValueError("Invalid Cheapersal response")
        product = data.get("product") or {}
        if barcode(product.get("barcode")) != barcode(code):
            raise ValueError("Cheapersal returned a different product")
        offers = []
        for row in data["prices"]:
            price = number(row.get("price"))
            branch = row.get("branch") or {}
            chain = row.get("chain") or {}
            if not price or price != price.quantize(Decimal(".01")) or branch.get("isOnline") is not False:
                continue
            if not all(text(v) for v in (branch.get("id"), branch.get("name"), chain.get("name"))):
                continue
            promo = row.get("promo") or {}
            offers.append({
                "name": text(product.get("name")), "price": money(price), "city": text(branch.get("city")),
                "chain": chain["name"], "branch": branch["name"], "branch_id": branch["id"],
                "address": text(branch.get("address")), "source_url": "https://cheapersal.co.il/",
                "published_at": None, "price_updated_at": timestamp(row.get("lastUpdated")),
                "unit_prices": {}, "promotion": text(promo.get("description")),
                "promotion_valid_until": timestamp(promo.get("validUntil")),
                "promotion_requires_club": promo.get("requiresClub") is True,
            })
        return offers


def cache_window():
    return int(monotonic() // 900)
