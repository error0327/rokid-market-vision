import re
import time
from contextlib import closing
from functools import lru_cache
from typing import Annotated
from unicodedata import normalize

from pydantic import BaseModel, Field, StringConstraints

from backend.domain import barcode


class PackageNames(BaseModel):
    names: Annotated[list[Annotated[str, StringConstraints(min_length=1, max_length=96)]],
                     Field(min_length=1, max_length=8)]


def name_key(name):
    words = re.findall(r"[^\W_]+", normalize("NFKC", name).casefold())
    return " ".join(words) if len(words) >= 2 and sum(map(len, words)) >= 6 else ""


@lru_cache(maxsize=4)
def catalog(market, snapshots, minute):
    if not snapshots:
        return {}
    names = {}
    with closing(market.connect()) as db:
        rows = db.execute("""
            SELECT DISTINCT barcode, json_extract(payload, '$.name') AS name FROM prices
            WHERE name IS NOT NULL
        """)
        for code, name in rows:
            key = name_key(name)
            if key and (identity := barcode(code)):
                names.setdefault(key, {})[identity] = name
    return names


def identify(market, names):
    snapshots = tuple((row["branch_key"], row["published_at"]) for row in market.coverage())
    items = catalog(market, snapshots, int(time.monotonic() // 60))
    matches = []
    ambiguous = []
    for index, text in enumerate(names):
        products = items.get(name_key(text), {})
        if len(products) == 1:
            code, name = next(iter(products.items()))
            matches.append({"index": index, "code": code, "name": name})
        elif products:
            ambiguous.append(index)
    result = {"matches": matches}
    if ambiguous:
        result["ambiguous"] = ambiguous
    return result
