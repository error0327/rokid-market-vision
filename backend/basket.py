from datetime import UTC, datetime, timedelta
from decimal import Decimal

from pydantic import BaseModel, Field

from backend.domain import money


class BasketItem(BaseModel):
    code: str = Field(min_length=8, max_length=14)
    quantity: int = Field(ge=1, le=99)


class Basket(BaseModel):
    city: str = Field(default="", max_length=80)
    items: list[BasketItem] = Field(min_length=1, max_length=25)


def quote(market, items, city, fresh_for):
    now = datetime.now(UTC)
    rows = market.lookup_many(tuple(items), city)
    grouped = {}
    for row in rows:
        if not row["published_at"]:
            continue
        age = now - datetime.fromisoformat(row["published_at"])
        if age < -timedelta(minutes=10) or age > fresh_for:
            continue
        branch = grouped.setdefault(row["branch_id"], {
            "chain": row["chain"], "branch": row["branch"], "city": row["city"],
            "source_url": row["source_url"], "published_at": row["published_at"], "lines": [],
        })
        quantity = items[row["barcode"]]
        branch["lines"].append({"code": row["barcode"], "name": row["name"], "quantity": quantity,
                                "price": row["price"], "subtotal": money(Decimal(row["price"]) * quantity)})

    comparisons = []
    for branch in grouped.values():
        observed = {line["code"] for line in branch["lines"]}
        total = sum(Decimal(line["subtotal"]) for line in branch["lines"])
        comparisons.append(branch | {"total": money(total), "missing": sorted(items.keys() - observed)})
    comparisons.sort(key=lambda branch: (len(branch["missing"]), Decimal(branch["total"]),
                                         branch["chain"], branch["branch"]))
    return {"branches": comparisons[:50], "source": "official"}
