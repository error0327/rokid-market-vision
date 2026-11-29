import json
import sqlite3
from contextlib import closing
from datetime import UTC, datetime, timedelta
from decimal import Decimal

from backend.domain import money


class MarketStore:
    def __init__(self, path):
        self.path = path

    def connect(self):
        self.path.parent.mkdir(parents=True, exist_ok=True)
        db = sqlite3.connect(self.path, timeout=15)
        db.row_factory = sqlite3.Row
        return db

    def initialize(self):
        with closing(self.connect()) as db, db:
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS snapshots (
                    branch_key TEXT PRIMARY KEY, chain TEXT, branch TEXT, city TEXT,
                    address TEXT, source_url TEXT, published_at TEXT);
                CREATE TABLE IF NOT EXISTS prices (
                    branch_key TEXT, barcode TEXT, cents INTEGER, payload TEXT,
                    PRIMARY KEY(branch_key, barcode));
                CREATE INDEX IF NOT EXISTS prices_barcode ON prices(barcode);
                CREATE TABLE IF NOT EXISTS price_history (
                    branch_key TEXT NOT NULL, barcode TEXT NOT NULL, published_at TEXT NOT NULL,
                    cents INTEGER NOT NULL, PRIMARY KEY (branch_key, barcode, published_at));
                CREATE INDEX IF NOT EXISTS history_barcode ON price_history(barcode, published_at DESC);
                CREATE TABLE IF NOT EXISTS promo_snapshots (branch_key TEXT PRIMARY KEY, published_at TEXT NOT NULL);
                CREATE TABLE IF NOT EXISTS promotions (
                    branch_key TEXT NOT NULL, barcode TEXT NOT NULL, promotion_id TEXT NOT NULL,
                    starts TEXT NOT NULL, ends TEXT NOT NULL, payload TEXT NOT NULL,
                    PRIMARY KEY (branch_key, barcode, promotion_id));
            """)

    def replace(self, branch, metadata, published_at, rows):
        self.initialize()
        branch_key = ":".join(branch)
        published_at = datetime.fromisoformat(published_at).astimezone(UTC).isoformat()
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            previous = db.execute("SELECT published_at FROM snapshots WHERE branch_key=?", (branch_key,)).fetchone()
            if previous and previous[0] > published_at:
                return
            db.execute("""INSERT OR IGNORE INTO price_history
                SELECT p.branch_key, p.barcode, s.published_at, p.cents
                FROM prices p JOIN snapshots s USING(branch_key)
                WHERE p.branch_key=? AND NOT EXISTS
                    (SELECT 1 FROM price_history h WHERE h.branch_key=p.branch_key AND h.barcode=p.barcode)
                """, (branch_key,))
            db.execute("INSERT OR REPLACE INTO snapshots VALUES (?, ?, ?, ?, ?, ?, ?)",
                       (branch_key, *metadata, published_at))
            db.execute("DELETE FROM prices WHERE branch_key=?", (branch_key,))
            db.executemany("INSERT INTO prices VALUES (?, ?, ?, ?)",
                           ((branch_key, row["barcode"], int(Decimal(row["price"]) * 100),
                             json.dumps(row, ensure_ascii=False)) for row in rows))
            db.execute("""INSERT INTO price_history
                SELECT p.branch_key, p.barcode, ?, p.cents FROM prices p WHERE p.branch_key=?
                AND p.cents IS NOT (SELECT h.cents FROM price_history h
                    WHERE h.branch_key=p.branch_key AND h.barcode=p.barcode
                    ORDER BY h.published_at DESC LIMIT 1)
                ON CONFLICT (branch_key, barcode, published_at) DO UPDATE SET cents=excluded.cents
                """, (published_at, branch_key))

    def coverage(self):
        if not self.path.exists():
            return []
        with closing(self.connect()) as db:
            return [dict(row) for row in db.execute("SELECT * FROM snapshots ORDER BY chain, branch")]

    def replace_promotions(self, branch, published_at, rows):
        branch_key = ":".join(branch)
        published_at = datetime.fromisoformat(published_at).astimezone(UTC).isoformat()
        self.initialize()
        with closing(self.connect()) as db, db:
            db.execute("BEGIN IMMEDIATE")
            before = db.execute("SELECT published_at FROM promo_snapshots WHERE branch_key=?", (branch_key,)).fetchone()
            if before and before[0] > published_at:
                return
            db.execute("INSERT OR REPLACE INTO promo_snapshots VALUES (?, ?)", (branch_key, published_at))
            db.execute("DELETE FROM promotions WHERE branch_key=?", (branch_key,))
            db.executemany("INSERT INTO promotions VALUES (?, ?, ?, ?, ?, ?)",
                           ((branch_key, row["barcode"], row["id"], row["start"], row["end"],
                             json.dumps(row, ensure_ascii=False)) for row in rows))

    def lookup(self, code, city):
        return self.lookup_many((code,), city)

    def lookup_many(self, codes, city):
        if not self.path.exists():
            return []
        with closing(self.connect()) as db:
            promotions = db.execute("SELECT 1 FROM sqlite_schema WHERE name='promotions' AND type='table'").fetchone()
            now = datetime.now(UTC)
            promo = """(SELECT deal.payload FROM promotions deal JOIN promo_snapshots version USING(branch_key)
                WHERE deal.branch_key=p.branch_key AND deal.barcode=p.barcode AND deal.starts<=:now AND deal.ends>=:now
                AND version.published_at BETWEEN :earliest AND :latest
                ORDER BY deal.ends, deal.promotion_id LIMIT 1)""" if promotions else "NULL"
            codes_sql = ",".join(f":code_{index}" for index, _ in enumerate(codes))
            arguments = {f"code_{index}": value for index, value in enumerate(codes)}
            arguments |= {"city": city, "now": now.isoformat(), "earliest": (now - timedelta(hours=36)).isoformat(),
                          "latest": (now + timedelta(minutes=10)).isoformat()}
            rows = db.execute(f"""
                SELECT s.*, p.cents, p.payload, {promo} AS promo FROM prices p JOIN snapshots s USING(branch_key)
                WHERE p.barcode IN ({codes_sql}) AND (:city='' OR s.city=:city COLLATE NOCASE)
                ORDER BY p.cents, s.branch_key
            """, arguments).fetchall()
        return [json.loads(row["payload"]) | self.promotion_fields(row["promo"]) | {
            "chain": row["chain"], "branch": row["branch"], "branch_id": row["branch_key"],
            "city": row["city"], "address": row["address"], "source_url": row["source_url"],
            "published_at": row["published_at"], "price": money(Decimal(row["cents"]) / 100),
        } for row in rows]

    @staticmethod
    def promotion_fields(payload):
        if not payload:
            return {}
        return {key: value for key, value in json.loads(payload).items() if key.startswith("promotion")}

    def history(self, code, city):
        if not self.path.exists():
            return []
        with closing(self.connect()) as db:
            history_exists = db.execute(
                "SELECT 1 FROM sqlite_schema WHERE name='price_history' AND type='table'").fetchone()
            current = """SELECT p.branch_key, p.cents, s.published_at
                FROM prices p JOIN snapshots s USING(branch_key) WHERE p.barcode=:code"""
            stored = "SELECT branch_key, cents, published_at FROM price_history WHERE barcode=:code"
            entries = f"{current} UNION {stored}" if history_exists else current
            rows = db.execute(f"""SELECT h.*, s.chain, s.branch, s.city, s.source_url
                FROM ({entries}) h JOIN snapshots s USING(branch_key)
                WHERE (:city='' OR s.city=:city COLLATE NOCASE)
                ORDER BY h.published_at DESC, h.branch_key LIMIT 160
                """, {"code": code, "city": city}).fetchall()
        return [dict(row) | {"price": money(Decimal(row["cents"]) / 100)} for row in rows]
