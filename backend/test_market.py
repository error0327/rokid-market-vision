import unittest
from contextlib import closing
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from tempfile import TemporaryDirectory
from pathlib import Path
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

from backend.domain import barcode, amounts, parse_price_file
from backend.promotions import parse_promotions
from backend.store import MarketStore
from backend.research import product_results
from backend import main


XML = b"""<Root><ChainID>7290027600007</ChainID><SubChainID>001</SubChainID><StoreID>2</StoreID>
<Items><Item><ItemCode>3017620422003</ItemCode><ItemType>1</ItemType><ItemName>Example</ItemName>
<ItemPrice>8.00</ItemPrice><QtyInPackage>1</QtyInPackage><UnitQty>g</UnitQty><Quantity>400</Quantity>
<bIsWeighted>0</bIsWeighted><PriceUpdateTime>2025-03-01T10:00:00</PriceUpdateTime>
</Item><Item><ItemCode>7290000000064</ItemCode><ItemType>0</ItemType><ItemPrice>1</ItemPrice></Item></Items></Root>"""


class MarketTest(unittest.TestCase):
    def test_web_research_keeps_the_best_complete_source_for_the_exact_variant(self):
        name = "Example Cocoa 400 g"
        code = "3017620422003"

        def hit(slug, label, gtin, **fields):
            return {"url": f"https://example.org/{slug}", "schemas": [
                {"@type": "Product", "name": label, "gtin13": gtin, **fields},
            ]}

        hits = [
            hit("wrong-variant", name, "036000291452", description="Different barcode"),
            hit("name-only", name, code),
            hit("complete", name, code, description="Cocoa spread for toast",
                aggregateRating={"ratingValue": "4.2", "ratingCount": 37}),
        ]
        self.assertIsNone(product_results(name, hits))
        match = product_results(name, hits, code)
        self.assertEqual(match["code"], barcode(code))
        self.assertEqual(match["description"], "Cocoa spread for toast")
        self.assertEqual(match["rating"]["count"], 37)
        self.assertEqual(match["url"], "https://example.org/complete")
        self.assertEqual(product_results("", hits, code), match)
        self.assertEqual(product_results(name, hits[1:]), match)

    def test_web_rating_belongs_to_exact_product_and_keeps_source(self):
        name = "Xiaomi 212W HyperCharge Power Bank 25000"
        url = "https://example.org/25000"
        hits = [
            {"url": "https://example.org/other", "rating": {"ratingValue": 5},
             "schemas": [{"@type": "Product", "name": "Xiaomi Power Bank 20000"}]},
            {"url": url, "schemas": [
                {"@type": "Organization", "aggregateRating": {"ratingValue": "5"}},
                {"@type": "Product", "name": name, "description": "<b>USB-C power bank</b>",
                 "aggregateRating": {"ratingValue": "4.6", "reviewCount": 23}},
            ]},
        ]
        match = product_results(name, hits)
        self.assertEqual(match["url"], url)
        self.assertEqual(match["description"], "USB-C power bank")
        self.assertEqual(match["rating"], {"value": 4.6, "out_of": 5.0, "count": 23})
        self.assertIsNone(product_results("Xiaomi", hits))

    def test_research_route_is_authenticated_and_reports_unconfigured_provider(self):
        with TemporaryDirectory() as tmp, patch.object(
            main, "market", MarketStore(Path(tmp) / "research.sqlite")
        ), patch.dict("os.environ", {"MARKET_BRAVE_SEARCH_KEY": ""}), TestClient(main.app) as client:
            route = "/v1/wearable"
            query = {"title": "Example Cocoa"}
            self.assertEqual(client.post(route + "/research", json=query).status_code, 401)
            pairing = client.post(route + "/pairings").json()
            client.post(route + "/claim", json={"code": pairing["code"]}).raise_for_status()
            headers = {"Authorization": "Bearer " + pairing["token"]}
            result = client.post(route + "/research", json=query, headers=headers)
            self.assertEqual(result.headers["Cache-Control"], "no-store")
            self.assertEqual(result.json(), {"status": "unconfigured", "product": None})

    def test_wearable_research_can_resolve_a_name_to_a_sourced_branch_price(self):
        branch, rows = parse_price_file(XML)
        name = "Example Cocoa 400 g"
        publisher_url = "https://publisher.example/cocoa-400g"
        code = "3017620422003"
        response = httpx.Response(200, request=httpx.Request("GET", "https://api.search.brave.com"), json={
            "web": {"results": [{"url": publisher_url, "schemas": [{
                "@type": "Product", "name": name, "gtin13": code, "description": "Cocoa spread for toast",
                "aggregateRating": {"ratingValue": 4.2, "ratingCount": 37},
            }]}]}
        })
        with TemporaryDirectory() as tmp:
            market = MarketStore(Path(tmp) / "web-price.sqlite")
            published = datetime.now(UTC).isoformat()
            market.replace(branch, ("Example chain", "Example branch", "חיפה", "", "https://prices.example"),
                           published, rows)
            with patch.object(main, "market", market), patch.dict("os.environ", {
                "MARKET_BRAVE_SEARCH_KEY": "test-product-research", "CHEAPERSAL_API_KEY": "",
            }), patch("backend.research.httpx.get", return_value=response), TestClient(main.app) as client:
                route = "/v1/wearable"
                pending = client.post(route + "/pairings").json()
                client.post(route + "/claim", json={"code": pending["code"], "city": "חיפה"}).raise_for_status()
                headers = {"Authorization": "Bearer " + pending["token"]}
                self.assertEqual(client.post(route + "/identify", headers=headers, json={"names": [name]}).json(),
                                 {"matches": []})
                facts = client.post(route + "/research", headers=headers, json={"title": name}).json()["product"]
                self.assertEqual((facts["code"], facts["url"], facts["rating"]["count"]),
                                 (barcode(code), publisher_url, 37))
                self.assertEqual(client.post(route + "/research", headers=headers, json={"code": "12345678"}).status_code,
                                 422)
                result = client.get(f"{route}/lookup/{facts['code']}", headers=headers).json()
                offer = result["market"]["offers"][0]
                self.assertEqual((offer["price"], offer["branch"], offer["published_at"], offer["source"]),
                                 ("8.00", "Example branch", published, "official"))

    def test_normalizes_and_validates_gtin(self):
        self.assertEqual(barcode("036000291452"), "00036000291452")
        self.assertEqual(barcode("0036000291452"), barcode("036000291452"))
        self.assertIsNone(barcode("036000291453"))

    def test_unit_calculations_preserve_dimension(self):
        self.assertEqual(amounts(Decimal("8"), Decimal("400"), "g"), {"per_100g": "2.00", "per_kg": "20.00"})
        self.assertEqual(amounts(Decimal("9"), Decimal("1.5"), "l"), {"per_l": "6.00"})
        self.assertEqual(amounts(Decimal("8"), Decimal(0), "g"), {})

    def test_snapshot_replaces_older_rows_and_filters_city(self):
        branch, rows = parse_price_file(XML)
        self.assertEqual(branch, ("7290027600007", "1", "2"))
        self.assertEqual(len(rows), 1)
        with TemporaryDirectory() as tmp:
            market = MarketStore(Path(tmp) / "test.sqlite")
            meta = ("Example chain", "Example branch", "חיפה", "", "https://example.org")
            first = datetime(2026, 5, 1, tzinfo=UTC).isoformat()
            next_day = datetime(2026, 5, 2, tzinfo=UTC).isoformat()
            market.replace(branch, meta, first, rows)
            self.assertEqual(market.lookup(barcode("3017620422003"), "חיפה")[0]["price"], "8.00")
            self.assertEqual(market.lookup(barcode("3017620422003"), "תל אביב"), [])
            market.replace(branch, meta, next_day, [])
            market.replace(branch, meta, first, rows)
            self.assertEqual(market.lookup(barcode("3017620422003"), ""), [])


    def test_normalizes_explicit_publisher_unit_price_when_pack_count_is_unknown(self):
        item = XML.replace(b"<Quantity>400</Quantity>",
                           b"<Quantity>400</Quantity><UnitOfMeasure>100 g</UnitOfMeasure>"
                           b"<UnitOfMeasurePrice>2.00</UnitOfMeasurePrice>")
        item = item.replace(b"<QtyInPackage>1</QtyInPackage>", b"<QtyInPackage>0</QtyInPackage>")
        self.assertEqual(parse_price_file(item)[1][0]["unit_prices"], {"per_100g": "2.00", "per_kg": "20.00"})

    def test_api_filters_and_labels_prices_when_optional_provider_fails(self):
        branch, rows = parse_price_file(XML)
        with TemporaryDirectory() as tmp:
            market = MarketStore(Path(tmp) / "test.sqlite")
            recent = datetime.now(UTC)
            meta = ("Example chain", "Example branch", "חיפה", "", "https://example.org")
            market.replace(branch, meta, recent.isoformat(), rows)
            market.replace((branch[0], branch[1], "3"), meta,
                           (recent - timedelta(hours=48)).isoformat(),
                           [rows[0] | {"price": "6.00"}])
            with (
                patch.object(main, "market", market),
                patch.dict("os.environ", {"CHEAPERSAL_API_KEY": "test"}),
                patch.object(main, "cheapersal", side_effect=httpx.ConnectError("fixture")),
                TestClient(main.app) as client,
            ):
                response = client.get("/v1/prices/3017620422003", params={"city": "חיפה"})
                self.assertEqual(response.status_code, 200)
                self.assertEqual([(row["price"], row["freshness"]) for row in response.json()["offers"]],
                                 [("8.00", "fresh"), ("6.00", "stale")])
                self.assertEqual(client.get("/v1/prices/12345678").status_code, 422)
                self.assertEqual(client.get("/v1/prices/3017620422003", params={"city": "אשדוד"}).status_code, 503)

    def test_wearable_pairing_separates_phone_and_glasses_credentials(self):
        branch, rows = parse_price_file(XML)
        with TemporaryDirectory() as tmp:
            market = MarketStore(Path(tmp) / "wearable.sqlite")
            meta = ("Example chain", "Example branch", "חיפה", "", "https://example.org")
            market.replace(branch, meta, datetime.now(UTC).isoformat(), rows)
            with patch.object(main, "market", market), patch.dict(
                "os.environ", {"CHEAPERSAL_API_KEY": ""}
            ), TestClient(main.app) as client:
                route = "/v1/wearable"
                started = client.post(route + "/pairings")
                self.assertEqual(started.status_code, 201)
                self.assertEqual(started.headers["Cache-Control"], "no-store")
                pairing = started.json()
                glasses = {"Authorization": "Bearer " + pairing["token"]}
                self.assertFalse(client.get(route + "/session", headers=glasses).json()["paired"])
                self.assertEqual(client.get(route + "/lookup/3017620422003", headers=glasses).status_code, 401)
                claim = {"code": pairing["code"], "city": "חיפה", "language": "he"}
                claimed = client.post(route + "/claim", json=claim)
                self.assertEqual(claimed.status_code, 200)
                self.assertEqual(client.post(route + "/claim", json=claim).status_code, 404)
                phone = {"Authorization": "Bearer " + claimed.json()["token"]}
                self.assertEqual(client.get(route + "/lookup/3017620422003", headers=phone).status_code, 401)
                self.assertTrue(client.get(route + "/session", headers=glasses).json()["paired"])
                lookup = client.get(route + "/lookup/3017620422003", headers=glasses).json()
                self.assertEqual((lookup["city"], lookup["market"]["offers"][0]["price"]), ("חיפה", "8.00"))
                self.assertEqual(client.put(route + "/context", headers=glasses, json={"city": ""}).status_code, 401)
                self.assertEqual(client.put(route + "/context", headers=phone,
                                            json={"city": "תל אביב", "language": "he"}).status_code, 204)
                self.assertEqual(client.get(route + "/lookup/3017620422003",
                                            headers=glasses).json()["market"]["offers"], [])
                self.assertEqual(client.delete(route + "/session", headers=phone).status_code, 204)
                self.assertEqual(client.get(route + "/session", headers=glasses).status_code, 401)

    def test_wearable_activity_upserts_rendered_revisions_and_scopes_them_to_the_pair(self):
        with TemporaryDirectory() as tmp:
            market = MarketStore(Path(tmp) / "activity.sqlite")
            with patch.object(main, "market", market), TestClient(main.app) as client:
                route = "/v1/wearable"
                path = route + "/activity"
                def pair():
                    offer = client.post(route + "/pairings").json()
                    glasses = {"Authorization": "Bearer " + offer["token"]}
                    phone = client.post(route + "/claim", json={"code": offer["code"]}).json()
                    return glasses, {"Authorization": "Bearer " + phone["token"]}

                glasses, phone = pair()
                other_glasses, other_phone = pair()
                at = int(datetime.now(UTC).timestamp() * 1000)
                first = {"id": "3ad9d5f7-2942-49bc-811d-957b36ce38b7", "revision": 1,
                         "shown_at": at, "name": "Test pasta", "primary": "500 g"}
                updated = first | {"revision": 2, "primary": "₪7.90", "has_price": True,
                                   "code": "3017620422003", "branch": "Test branch", "provider": "official"}
                self.assertEqual(client.post(path, headers=phone, json={"events": [first]}).status_code, 401)
                self.assertEqual(client.get(path, headers=glasses).status_code, 401)
                self.assertEqual(client.post(path, headers=glasses, json={"events": [first]}).status_code, 204)
                self.assertEqual(client.get(path, headers=phone).json()["events"][0]["primary"], "500 g")
                for event in (updated, first, updated | {"revision": 3, "shown_at": at + 1}):
                    self.assertEqual(client.post(path, headers=glasses, json={"events": [event]}).status_code, 204)
                history = client.get(path, headers=phone).json()
                self.assertIsNotNone(history["last_seen"])
                self.assertEqual(len(history["events"]), 1)
                self.assertEqual(history["events"][0]["primary"], "₪7.90")
                self.assertEqual(history["events"][0]["shown_at"], at)
                self.assertEqual(client.get(path, headers=other_phone).json()["events"], [])
                self.assertEqual(client.post(path, headers=other_glasses, json={"events": [first] * 7}).status_code, 422)
                self.assertEqual(client.delete(route + "/session", headers=phone).status_code, 204)
                self.assertEqual(client.get(path, headers=phone).status_code, 401)
                with closing(market.connect()) as db:
                    self.assertEqual(db.execute("SELECT COUNT(*) FROM wearable_activity").fetchone()[0], 0)

    def test_wearable_resolves_only_unambiguous_visible_product_names(self):
        branch, rows = parse_price_file(XML)
        with TemporaryDirectory() as tmp:
            market = MarketStore(Path(tmp) / "recognition.sqlite")
            meta = ("Example chain", "Example branch", "", "", "https://example.org")
            now = datetime.now(UTC)
            market.replace(branch, meta, now.isoformat(), [
                rows[0] | {"name": "Example Cocoa 400g"},
                rows[0] | {"name": "Example Tea", "barcode": barcode("036000291452")},
                rows[0] | {"name": "Example Tea", "barcode": barcode("7290000072753")},
            ])
            with patch.object(main, "market", market), TestClient(main.app) as client:
                route = "/v1/wearable"
                pending = client.post(route + "/pairings").json()
                headers = {"Authorization": "Bearer " + pending["token"]}
                names = {"names": ["EXAMPLE Cocoa-400g", "Example Tea", "Cocoa"]}
                self.assertEqual(client.post(route + "/identify", headers=headers, json=names).status_code, 401)
                claim = client.post(route + "/claim", json={"code": pending["code"]})
                self.assertEqual(claim.status_code, 200)
                result = client.post(route + "/identify", headers=headers, json=names)
                self.assertEqual(result.json(), {"matches": [
                    {"index": 0, "code": barcode("3017620422003"), "name": "Example Cocoa 400g"}
                ], "ambiguous": [1]})
                market.replace(branch, meta, (now + timedelta(seconds=1)).isoformat(), [])
                self.assertEqual(client.post(route + "/identify", headers=headers, json=names).json(),
                                 {"matches": []})

    def test_basket_prices_only_use_fresh_snapshots_and_history_keeps_changes(self):
        branch, rows = parse_price_file(XML)
        with TemporaryDirectory() as tmp:
            market = MarketStore(Path(tmp) / "basket.sqlite")
            now = datetime.now(UTC)
            meta = ("Example chain", "Example branch", "חיפה", "", "https://example.org")
            market.replace(branch, meta, (now - timedelta(hours=12)).isoformat(), rows)
            market.replace(branch, meta, now.isoformat(), [rows[0] | {"price": "7.50"}])
            market.replace((*branch[:2], "3"), meta, (now - timedelta(days=3)).isoformat(),
                           [rows[0] | {"price": "1.00"}])
            with patch.object(main, "market", market), TestClient(main.app) as client:
                basket = {"city": "חיפה", "items": [{"code": "3017620422003", "quantity": 2},
                                                      {"code": "036000291452", "quantity": 1}]}
                quotes = client.post("/v1/basket/quote", json=basket).json()["branches"]
                self.assertEqual(len(quotes), 1)
                self.assertEqual(quotes[0]["total"], "15.00")
                self.assertEqual(quotes[0]["missing"], ["00036000291452"])
                prices = client.get("/v1/history/3017620422003", params={"city": "חיפה"}).json()["entries"]
                self.assertEqual([point["price"] for point in prices], ["7.50", "8.00", "1.00"])

    def test_location_filters_official_offers_by_verified_branch_coordinates(self):
        branch, rows = parse_price_file(XML)
        with TemporaryDirectory() as tmp:
            market = MarketStore(Path(tmp) / "location.sqlite")
            location_file = Path(tmp) / "branches.csv"
            location_file.write_text(
                "branch_id,latitude,longitude,source_url\n"
                f"{':'.join(branch)},32.8,34.98,https://example.org/branch\n",
                encoding="utf-8",
            )
            meta = ("Example chain", "Example branch", "חיפה", "", "https://example.org")
            market.replace(branch, meta, datetime.now(UTC).isoformat(), rows)
            with patch.object(main, "market", market), patch.dict(
                "os.environ", {"MARKET_BRANCH_COORDINATES": str(location_file)}
            ), TestClient(main.app) as client:
                close = {"code": "3017620422003", "latitude": 32.8, "longitude": 34.98}
                exact = client.post("/v1/prices/nearby", json=close).json()
                self.assertEqual(exact["offers"][0]["distance_km"], 0)
                self.assertEqual(client.post("/v1/prices/nearby", json=close | {"latitude": 31}).json()["offers"], [])

    def test_official_promotion_terms_do_not_replace_regular_price(self):
        _, rows = parse_price_file(XML)
        now = datetime.now(UTC)
        promo = f"""<Root><ChainID>7290027600007</ChainID><SubChainID>001</SubChainID><StoreID>2</StoreID>
        <Promotions><Promotion><PromotionID>7</PromotionID><PromotionDescription>Member bundle</PromotionDescription>
        <PromotionStartDateTime>{(now - timedelta(days=1)).isoformat()}</PromotionStartDateTime>
        <PromotionEndDateTime>{(now + timedelta(days=1)).isoformat()}</PromotionEndDateTime>
        <ClubID>5</ClubID><PromotionItems><PromotionItem><ItemCode>3017620422003</ItemCode>
        <ItemType>1</ItemType><MinQty>2</MinQty></PromotionItem></PromotionItems></Promotion></Promotions>
        </Root>""".encode()
        branch, promotions = parse_promotions(promo)
        with TemporaryDirectory() as tmp:
            market = MarketStore(Path(tmp) / "promo.sqlite")
            meta = ("Example", "Branch", "חיפה", "", "https://example.org")
            market.replace(branch, meta, now.isoformat(), rows)
            market.replace_promotions(branch, now.isoformat(), promotions)
            offer = market.lookup(barcode("3017620422003"), "")[0]
            self.assertEqual(offer["price"], "8.00")
            self.assertEqual(offer["promotion"], "Member bundle")
            self.assertTrue(offer["promotion_requires_club"])
            self.assertEqual(offer["promotion_min_quantity"], "2")
