import unittest
from datetime import UTC, datetime, timedelta
from decimal import Decimal
from tempfile import TemporaryDirectory
from pathlib import Path
from unittest.mock import patch

import httpx
from fastapi.testclient import TestClient

from backend.domain import barcode, amounts, parse_price_file
from backend.store import MarketStore
from backend import main


XML = b"""<Root><ChainID>7290027600007</ChainID><SubChainID>001</SubChainID><StoreID>2</StoreID>
<Items><Item><ItemCode>3017620422003</ItemCode><ItemType>1</ItemType><ItemName>Example</ItemName>
<ItemPrice>8.00</ItemPrice><QtyInPackage>1</QtyInPackage><UnitQty>g</UnitQty><Quantity>400</Quantity>
<bIsWeighted>0</bIsWeighted><PriceUpdateTime>2025-03-01T10:00:00</PriceUpdateTime>
</Item><Item><ItemCode>7290000000064</ItemCode><ItemType>0</ItemType><ItemPrice>1</ItemPrice></Item></Items></Root>"""


class MarketTest(unittest.TestCase):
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
