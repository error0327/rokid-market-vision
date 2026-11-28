import json
import sqlite3
from contextlib import closing
from datetime import UTC, datetime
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
            db.execute("INSERT OR REPLACE INTO snapshots VALUES (?, ?, ?, ?, ?, ?, ?)",
                       (branch_key, *metadata, published_at))
            db.execute("DELETE FROM prices WHERE branch_key=?", (branch_key,))
            db.executemany("INSERT INTO prices VALUES (?, ?, ?, ?)",
                           ((branch_key, row["barcode"], int(Decimal(row["price"]) * 100),
                             json.dumps(row, ensure_ascii=False)) for row in rows))

    def coverage(self):
        if not self.path.exists():
            return []
        with closing(self.connect()) as db:
            return [dict(row) for row in db.execute("SELECT * FROM snapshots ORDER BY chain, branch")]

    def lookup(self, code, city):
        if not self.path.exists():
            return []
        with closing(self.connect()) as db:
            rows = db.execute("""
                SELECT s.*, p.cents, p.payload FROM prices p JOIN snapshots s USING(branch_key)
                WHERE p.barcode=? AND (?='' OR s.city=? COLLATE NOCASE)
                ORDER BY p.cents, s.branch_key
            """, (code, city, city)).fetchall()
        return [json.loads(row["payload"]) | {
            "chain": row["chain"], "branch": row["branch"], "branch_id": row["branch_key"],
            "city": row["city"], "address": row["address"], "source_url": row["source_url"],
            "published_at": row["published_at"], "price": money(Decimal(row["cents"]) / 100),
        } for row in rows]
