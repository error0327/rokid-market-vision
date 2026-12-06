import hashlib
import json
import re
import secrets
import time
from contextlib import closing
from typing import Literal

from fastapi import HTTPException
from pydantic import BaseModel, Field


ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ"
PAIR_SECONDS = 300
SESSION_SECONDS = 30 * 24 * 3600


class ShoppingContext(BaseModel):
    city: str = Field(default="", max_length=80)
    language: Literal["en", "he", "ar", "ru"] = "en"


class PairClaim(ShoppingContext):
    code: str = Field(min_length=10, max_length=10)


class DisplayEvent(BaseModel):
    id: str = Field(pattern=r"^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$")
    revision: int = Field(ge=1, le=10000)
    shown_at: int = Field(gt=0, lt=4102444800000)
    name: str = Field(min_length=1, max_length=240)
    primary: str = Field(default="", max_length=400)
    secondary: str = Field(default="", max_length=240)
    footnote: str = Field(default="", max_length=400)
    has_price: bool = False
    code: str | None = Field(default=None, pattern=r"^[0-9]{8,14}$")
    chain: str | None = Field(default=None, max_length=120)
    branch: str | None = Field(default=None, max_length=200)
    provider: str | None = Field(default=None, max_length=120)
    published_at: str | None = Field(default=None, max_length=80)
    web_source: str | None = Field(default=None, max_length=255)
    web_url: str | None = Field(default=None, max_length=1000)
    catalog_url: str | None = Field(default=None, max_length=300)
    image_url: str | None = Field(default=None, max_length=350)


class DisplayBatch(BaseModel):
    events: list[DisplayEvent] = Field(max_length=6)


def digest(value):
    return hashlib.sha256(value.encode("ascii")).hexdigest()


def credential(header, required=True):
    match = re.fullmatch(r"Bearer ([A-Za-z0-9_-]{43})", header or "")
    if match:
        return digest(match[1])
    if header or required:
        raise HTTPException(401, "Wearable credential required")
    return None


class WearableStore:
    def __init__(self, market):
        self.market = market

    def start(self):
        token = secrets.token_urlsafe(32)
        code = "".join(secrets.choice(ALPHABET) for _ in range(10))
        now = int(time.time())
        self.market.initialize()
        with closing(self.market.connect()) as db, db:
            db.execute("""CREATE TABLE IF NOT EXISTS wearable_sessions (
                glasses TEXT PRIMARY KEY, code TEXT UNIQUE, phone TEXT UNIQUE,
                until INTEGER NOT NULL, city TEXT, language TEXT
            )""")
            db.execute("DELETE FROM wearable_sessions WHERE until <= ?", (now,))
            pending = db.execute("SELECT COUNT(*) FROM wearable_sessions WHERE phone IS NULL").fetchone()[0]
            if pending >= 2000:
                raise HTTPException(429, "Pairing temporarily busy")
            db.execute("INSERT INTO wearable_sessions (glasses, code, until) VALUES (?, ?, ?)",
                       (digest(token), digest(code), now + PAIR_SECONDS))
        return {"code": code, "token": token, "expires_in": PAIR_SECONDS}

    def claim(self, pairing, previous_phone):
        code = pairing.code.upper()
        if any(char not in ALPHABET for char in code):
            raise HTTPException(422, "Invalid pairing code")
        phone = secrets.token_urlsafe(32)
        now = int(time.time())
        with closing(self.market.connect()) as db, db:
            if not self.table_exists(db):
                raise HTTPException(404, "Pairing code unavailable")
            changed = db.execute("""UPDATE wearable_sessions
                SET phone=?, code=NULL, city=?, language=?, until=?
                WHERE code=? AND phone IS NULL AND until>?""",
                (digest(phone), pairing.city.strip(), pairing.language, now + SESSION_SECONDS,
                 digest(code), now)).rowcount
            if not changed:
                raise HTTPException(404, "Pairing code unavailable")
            if previous_phone:
                db.execute("DELETE FROM wearable_sessions WHERE phone=?", (previous_phone,))
        return {"token": phone}

    def context(self, glasses, *, allow_pending=False):
        now = int(time.time())
        with closing(self.market.connect()) as db:
            row = db.execute("""SELECT phone, city, language FROM wearable_sessions
                WHERE glasses=? AND until>?""", (glasses, now)).fetchone() if self.table_exists(db) else None
        if row is None:
            raise HTTPException(401, "Glasses session expired")
        if row["phone"] is None:
            if allow_pending:
                return None
            raise HTTPException(401, "Glasses are waiting to be paired")
        return ShoppingContext(city=row["city"], language=row["language"])

    def update(self, phone, context):
        with closing(self.market.connect()) as db, db:
            changed = db.execute("""UPDATE wearable_sessions SET city=?, language=?
                WHERE phone=? AND until>?""",
                (context.city.strip(), context.language, phone, int(time.time()))).rowcount if self.table_exists(db) else 0
            if not changed:
                raise HTTPException(401, "Phone session expired")

    def revoke(self, token):
        with closing(self.market.connect()) as db, db:
            if self.table_exists(db):
                db.execute("DELETE FROM wearable_sessions WHERE phone=? OR glasses=?", (token, token))

    def save_activity(self, glasses, events):
        now = int(time.time())
        with closing(self.market.connect()) as db, db:
            self.prepare_activity(db)
            db.execute("BEGIN IMMEDIATE")
            scope = self.activity_owner(db, "glasses", glasses, now)
            for event in events:
                db.execute("""INSERT INTO wearable_activity VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT(owner, event_id) DO UPDATE SET revision=excluded.revision, payload=excluded.payload
                    WHERE excluded.revision > wearable_activity.revision
                      AND wearable_activity.shown_at=excluded.shown_at""",
                    (scope, event.id, event.revision, event.shown_at, event.model_dump_json(exclude_none=True)))
            if events:
                db.execute("""DELETE FROM wearable_activity WHERE owner=? AND event_id NOT IN
                    (SELECT event_id FROM wearable_activity WHERE owner=? ORDER BY shown_at DESC, event_id LIMIT 100)""",
                    (scope, scope))
            db.execute("""INSERT INTO wearable_presence VALUES (?, ?)
                ON CONFLICT(owner) DO UPDATE SET seen_at=excluded.seen_at""", (scope, now * 1000))

    def activity(self, phone):
        with closing(self.market.connect()) as db, db:
            self.prepare_activity(db)
            db.execute("BEGIN")
            scope = self.activity_owner(db, "phone", phone, int(time.time()))
            rows = db.execute("""SELECT payload FROM wearable_activity WHERE owner=?
                ORDER BY shown_at DESC, event_id LIMIT 100""", (scope,))
            presence = db.execute("SELECT seen_at FROM wearable_presence WHERE owner=?", (scope,)).fetchone()
            return {"events": [json.loads(row[0]) for row in rows], "last_seen": presence[0] if presence else None}

    def prepare_activity(self, db):
        if not self.table_exists(db):
            raise HTTPException(401, "Wearable session expired")
        db.executescript("""
            CREATE TABLE IF NOT EXISTS wearable_activity (
                owner TEXT NOT NULL, event_id TEXT NOT NULL, revision INTEGER NOT NULL,
                shown_at INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(owner, event_id));
            CREATE TABLE IF NOT EXISTS wearable_presence (owner TEXT PRIMARY KEY, seen_at INTEGER NOT NULL);
            CREATE TRIGGER IF NOT EXISTS delete_wearable_activity AFTER DELETE ON wearable_sessions
            BEGIN
                DELETE FROM wearable_activity WHERE owner=OLD.glasses;
                DELETE FROM wearable_presence WHERE owner=OLD.glasses;
            END;
        """)

    @staticmethod
    def activity_owner(db, role, token, now):
        column = "phone" if role == "phone" else "glasses"
        row = db.execute(f"""SELECT glasses FROM wearable_sessions
            WHERE {column}=? AND phone IS NOT NULL AND until>?""", (token, now)).fetchone()
        if row is None:
            raise HTTPException(401, "Wearable session expired")
        return row[0]

    @staticmethod
    def table_exists(db):
        return db.execute("SELECT 1 FROM sqlite_schema WHERE type='table' AND name='wearable_sessions'").fetchone()
