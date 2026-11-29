import hashlib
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

    @staticmethod
    def table_exists(db):
        return db.execute("SELECT 1 FROM sqlite_schema WHERE type='table' AND name='wearable_sessions'").fetchone()
