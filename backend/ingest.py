"""Refresh branch snapshots from official publisher file indexes."""
import argparse
import gzip
import io
import json
import re
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urlparse

import httpx
from defusedxml.ElementTree import fromstring

from backend.domain import ISRAEL, field, parse_price_file
from backend.store import MarketStore

SHUFERSAL = "https://prices.shufersal.co.il"
CARREFOUR = "https://prices.carrefour.co.il"
FILE_NAME = re.compile(r"PriceFull(\d+)-(\d+)-(\d+)-(\d{8})-?(\d{4,6})\.gz", re.I)
CITIES = {"5000": "תל אביב", "4000": "חיפה", "3000": "ירושלים", "8300": "ראשון לציון",
          "70": "אשדוד", "8600": "רמת גן", "6400": "הרצליה", "7400": "נתניה", "9000": "באר שבע", "7100": "אשקלון"}
MAX_XML = 64 * 1024 * 1024


class FileLinks(HTMLParser):
    def __init__(self, page):
        super().__init__()
        self.links = []
        self.feed(page)

    def handle_starttag(self, tag, attrs):
        if tag == "a":
            href = dict(attrs).get("href") or ""
            parsed = urlparse(href)
            if parsed.scheme == "https" and parsed.netloc == "pricesprodpublic.blob.core.windows.net":
                self.links.append(href)


def request(client, url, params=None):
    response = client.get(url, params=params)
    if response.is_error:
        raise ValueError(f"HTTP {response.status_code} from {urlparse(url).hostname}")
    return response


def read_xml(client, url):
    with client.stream("GET", url) as response:
        if response.status_code != 200:
            raise ValueError(f"HTTP {response.status_code} downloading {Path(urlparse(url).path).name}")
        buffer = io.BytesIO()
        for chunk in response.iter_bytes(65536):
            buffer.write(chunk)
            if buffer.tell() > MAX_XML:
                raise ValueError("Download exceeds size limit")
        buffer.seek(0)
        if buffer.read(2) != b"\x1f\x8b":
            return buffer.getvalue()
        buffer.seek(0)
        with gzip.GzipFile(fileobj=buffer) as archive:
            result = archive.read(MAX_XML + 1)
        if len(result) > MAX_XML:
            raise ValueError("Expanded XML exceeds size limit")
        return result


def discover(client, retailer, store_ids):
    if retailer == "shufersal":
        index = SHUFERSAL + "/FileObject/UpdateCategory"
        links = FileLinks(request(client, index, {"catID": 5, "storeId": 0}).text).links
        stores_url = max(url for url in links if "/stores/" in url)
        for_id = (FileLinks(request(client, index, {"catID": 2, "storeId": store_id}).text).links
                  for store_id in store_ids)
        return SHUFERSAL, "Shufersal", stores_url, [url for links in for_id for url in links]

    page = request(client, CARREFOUR).text
    directory = re.search(r"const path = '(\d{8})';", page)
    listing = re.search(r"const files = (\[.*?\]);", page, re.S)
    if not directory or not listing:
        raise ValueError("Carrefour file index layout changed")
    names = [entry["name"] for entry in json.loads(listing[1])
             if re.fullmatch(r"[A-Za-z0-9-]+\.(?:gz|xml)", entry.get("name", ""), re.I)]
    base = f"{CARREFOUR}/{directory[1]}/"
    stores_url = base + max(name for name in names if name.lower().startswith("stores"))
    return CARREFOUR, "Carrefour", stores_url, [base + name for name in names if FILE_NAME.fullmatch(name)]


def cities(raw):
    if raw.isascii() and raw.isdecimal():
        return CITIES.get(str(int(raw)), "")
    return re.sub(r"^תל[ -]אביב(?:\s*-?\s*יפו)?$", "תל אביב", raw)


def branch_directory(xml):
    root = fromstring(xml)
    for elem in root.iter():
        elem.tag = elem.tag.rsplit("}", 1)[-1].casefold()
    return {
        (str(int(sub_id)), str(int(store_id))):
            (field(store, "storename"), cities(field(store, "city")), field(store, "address"))
        for sub in root.iter("subchain")
        if (sub_id := field(sub, "subchainid")).isdigit()
        for store in sub.iter("store")
        if (store_id := field(store, "storeid")).isdigit() and field(store, "storename")
        and field(store, "storetype") in ("", "1")
    }


def refresh(market, retailer, store_ids):
    with httpx.Client(timeout=20, headers={"User-Agent": "MarketVisionAI/0.1"}) as client:
        source, chain, stores_url, links = discover(client, retailer, store_ids)
        directory = branch_directory(read_xml(client, stores_url))
        files = {}
        for url in links:
            match = FILE_NAME.fullmatch(Path(urlparse(url).path).name)
            if not match:
                continue
            key = tuple(str(int(part)) for part in match.groups()[:3])
            if key[2] not in store_ids:
                continue
            published = datetime.strptime(match[4] + match[5].ljust(6, "0"), "%Y%m%d%H%M%S").replace(tzinfo=ISRAEL)
            if key not in files or files[key][0] < published:
                files[key] = (published, url)
        missing = store_ids - {key[2] for key in files}
        if missing:
            raise ValueError(f"No PriceFull for stores {', '.join(sorted(missing))}")

        def import_one(entry):
            key, (published, url) = entry
            if key[1:] not in directory:
                raise ValueError(f"No physical branch metadata for {key}")
            actual, rows = parse_price_file(read_xml(client, url))
            if actual != key or not rows:
                raise ValueError(f"Empty or inconsistent PriceFull for {key}")
            market.replace(actual, (chain, *directory[key[1:]], source), published.isoformat(), rows)
            print(f"{chain} {key[2]}: {len(rows):,} barcodes from {published.isoformat()}")

        with ThreadPoolExecutor(max_workers=3) as executor:
            list(executor.map(import_one, files.items()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db", type=Path, default=Path("var/market.sqlite"))
    parser.add_argument("retailer", choices=["shufersal", "carrefour"])
    parser.add_argument("stores", nargs="+", type=int)
    args = parser.parse_args()
    refresh(MarketStore(args.db), args.retailer, {str(store) for store in args.stores})


if __name__ == "__main__":
    main()
