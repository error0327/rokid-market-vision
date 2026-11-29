"""Refresh branch snapshots from official publisher file indexes."""
import argparse
import gzip
import io
import json
import re
import sys
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from html.parser import HTMLParser
from pathlib import Path
from urllib.parse import urljoin, urlparse

import httpx
from defusedxml.ElementTree import fromstring

from backend.domain import ISRAEL, field, parse_price_file
from backend.promotions import parse_promotions
from backend.store import MarketStore

SHUFERSAL = "https://prices.shufersal.co.il"
CARREFOUR = "https://prices.carrefour.co.il"
SUPER_PHARM = "https://prices.super-pharm.co.il"
FILE_NAME = re.compile(r"PriceFull(\d+)-(\d+)-(\d+)-(\d{8})-?(\d{4,6})\.(?:gz|xml)", re.I)
PROMO_FILE = re.compile(FILE_NAME.pattern.replace("PriceFull", "PromoFull"), re.I)
RETAILERS = {
    "shufersal": "Shufersal", "carrefour": "Carrefour", "super-pharm": "Super-Pharm",
    "rami-levy": "Rami Levy", "victory": "Victory", "yohananof": "Yohananof",
    "osher-ad": "Osher Ad", "keshet-teamim": "Keshet Teamim", "tiv-taam": "Tiv Taam",
}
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


class SuperPharmLinks(HTMLParser):
    def __init__(self, page):
        super().__init__()
        self.links = []
        self.feed(page)

    def handle_starttag(self, tag, attrs):
        if tag != "a":
            return
        href = dict(attrs).get("href") or ""
        if re.fullmatch(r"/Download/(?:Stores|PriceFull|PromoFull)[\d-]+\.gz\?bucketName=sp_transparency_output_prod_v2",
                        href, re.I):
            self.links.append(urljoin(SUPER_PHARM, href))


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
        return expand_xml(buffer)


def expand_xml(buffer):
    buffer.seek(0)
    if buffer.read(2) != b"\x1f\x8b":
        return buffer.getvalue()
    buffer.seek(0)
    try:
        with gzip.GzipFile(fileobj=buffer) as archive:
            result = archive.read(MAX_XML + 1)
    except (OSError, EOFError):
        raise ValueError("Invalid compressed XML") from None
    if len(result) > MAX_XML:
        raise ValueError("Expanded XML exceeds size limit")
    return result


def local_xml(path):
    with path.open("rb") as file:
        data = file.read(MAX_XML + 1)
    if len(data) > MAX_XML:
        raise ValueError("Local file exceeds size limit")
    return expand_xml(io.BytesIO(data))


def discover(client, retailer, store_ids):
    if retailer == "shufersal":
        index = SHUFERSAL + "/FileObject/UpdateCategory"
        links = FileLinks(request(client, index, {"catID": 5, "storeId": 0}).text).links
        stores_url = max(url for url in links if "/stores/" in url)
        for_id = (FileLinks(request(client, index, {"catID": 2, "storeId": store_id}).text).links
                  for store_id in store_ids)
        return SHUFERSAL, "Shufersal", stores_url, [url for links in for_id for url in links]

    if retailer == "super-pharm":
        stores = SuperPharmLinks(request(client, SUPER_PHARM, {"Category-equals": "Stores"}).text).links
        if not stores:
            raise ValueError("Super-Pharm Stores file unavailable")
        stores_url = max(stores)
        branches = branch_directory(read_xml(client, stores_url))
        names = [name for (_, store), (name, _, _) in branches.items() if store in store_ids]
        links = []
        for name in names:
            for category in ("PriceFull", "PromoFull"):
                page = request(client, SUPER_PHARM, {"Category-equals": category, "BranchName-equals": name})
                links.extend(SuperPharmLinks(page.text).links)
        return SUPER_PHARM, RETAILERS[retailer], stores_url, links

    if retailer != "carrefour":
        raise ValueError("This retailer requires downloaded official files and --from-directory")
    page = request(client, CARREFOUR).text
    directory = re.search(r"const path = '(\d{8})';", page)
    listing = re.search(r"const files = (\[.*?\]);", page, re.S)
    if not directory or not listing:
        raise ValueError("Carrefour file index layout changed")
    names = [entry["name"] for entry in json.loads(listing[1])
             if re.fullmatch(r"[A-Za-z0-9-]+\.(?:gz|xml)", entry.get("name", ""), re.I)]
    base = f"{CARREFOUR}/{directory[1]}/"
    stores_url = base + max(name for name in names if name.lower().startswith("stores"))
    return CARREFOUR, "Carrefour", stores_url, [
        base + name for name in names if FILE_NAME.fullmatch(name) or PROMO_FILE.fullmatch(name)]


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


def import_files(market, source, chain, stores, candidates, store_ids, name_of, read):
    root = fromstring(stores)
    chain_id = next((child.text for child in root
                     if child.tag.rsplit("}", 1)[-1].casefold() == "chainid"), "")
    if not chain_id or not chain_id.strip().isdigit():
        raise ValueError("Stores file is missing its chain ID")
    directory = branch_directory(stores)
    files = {}
    promos = {}
    for item in candidates:
        name = name_of(item)
        price = FILE_NAME.fullmatch(name)
        match = price or PROMO_FILE.fullmatch(name)
        if not match:
            continue
        key = tuple(str(int(part)) for part in match.groups()[:3])
        if key[0] != str(int(chain_id)) or key[2] not in store_ids:
            continue
        published = datetime.strptime(match[4] + match[5].ljust(6, "0"), "%Y%m%d%H%M%S").replace(tzinfo=ISRAEL)
        selection = files if price else promos
        if key not in selection or selection[key][0] < published:
            selection[key] = (published, item)
    missing = store_ids - {key[2] for key in files}
    if not files:
        raise ValueError(f"No PriceFull for stores {', '.join(sorted(missing))}")
    if missing:
        print(f"No new {chain} PriceFull for stores {', '.join(sorted(missing))}; keeping existing snapshots",
              file=sys.stderr)

    def import_one(entry):
        key, (published, item) = entry
        if key[1:] not in directory:
            raise ValueError(f"No physical branch metadata for {key}")
        actual, rows = parse_price_file(read(item))
        if actual != key or not rows:
            raise ValueError(f"Empty or inconsistent PriceFull for {key}")
        market.replace(actual, (chain, *directory[key[1:]], source), published.isoformat(), rows)
        print(f"{chain} {key[2]}: {len(rows):,} barcodes from {published.isoformat()}")
        if key in promos:
            stamp, promo_file = promos[key]
            promo_branch, deals = parse_promotions(read(promo_file))
            if promo_branch != key:
                raise ValueError(f"Inconsistent PromoFull for {key}")
            market.replace_promotions(key, stamp.isoformat(), deals)

    with ThreadPoolExecutor(max_workers=3) as executor:
        list(executor.map(import_one, files.items()))


def refresh(market, retailer, store_ids):
    with httpx.Client(timeout=20, headers={"User-Agent": "MarketVisionAI/0.2"}) as client:
        source, chain, stores_url, links = discover(client, retailer, store_ids)
        import_files(market, source, chain, read_xml(client, stores_url), links, store_ids,
                     lambda url: Path(urlparse(url).path).name, lambda url: read_xml(client, url))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--db", type=Path, default=Path("var/market.sqlite"))
    parser.add_argument("--from-directory", type=Path)
    parser.add_argument("--source")
    parser.add_argument("retailer", choices=RETAILERS)
    parser.add_argument("stores", nargs="+", type=int)
    args = parser.parse_args()
    market = MarketStore(args.db)
    store_ids = {str(store) for store in args.stores}
    if args.from_directory is None:
        refresh(market, args.retailer, store_ids)
    else:
        source = urlparse(args.source or "")
        if source.scheme != "https" or not source.hostname or source.username or source.password or source.query:
            parser.error("--from-directory requires an HTTPS --source portal URL without credentials or query")
        names = list(args.from_directory.iterdir())
        stores = [path for path in names if path.is_file() and path.name.casefold().startswith("stores")]
        if len(stores) != 1:
            parser.error("--from-directory requires exactly one official Stores file")
        import_files(market, args.source, RETAILERS[args.retailer], local_xml(stores[0]),
                     [path for path in names if path.is_file()], store_ids, lambda path: path.name, local_xml)


if __name__ == "__main__":
    main()
