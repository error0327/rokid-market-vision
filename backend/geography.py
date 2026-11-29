import csv
import os
from functools import lru_cache
from math import asin, cos, radians, sin, sqrt
from pathlib import Path
from urllib.parse import urlparse

from pydantic import BaseModel, Field


class Near(BaseModel):
    code: str = Field(min_length=8, max_length=14)
    latitude: float = Field(ge=-90, le=90)
    longitude: float = Field(ge=-180, le=180)
    radius_km: float = Field(default=5, ge=0.5, le=50)


def stations():
    source = os.getenv("MARKET_BRANCH_COORDINATES")
    if not source:
        return {}
    path = Path(source)
    return read_coordinates(path, path.stat().st_mtime_ns)


@lru_cache(maxsize=2)
def read_coordinates(path, _modified):
    result = {}
    with path.open(encoding="utf-8-sig", newline="") as file:
        for row in csv.DictReader(file):
            branch = row["branch_id"].strip()
            latitude, longitude = float(row["latitude"]), float(row["longitude"])
            source = urlparse(row["source_url"])
            if (not branch or branch in result or not (-90 <= latitude <= 90 and -180 <= longitude <= 180)
                    or source.scheme != "https" or not source.hostname or source.username or source.password):
                raise ValueError("Invalid verified branch coordinates")
            result[branch] = latitude, longitude
    return result


def distance(from_latitude, from_longitude, to_latitude, to_longitude):
    start, end = radians(from_latitude), radians(to_latitude)
    arc = sin((end - start) / 2) ** 2 + cos(start) * cos(end) * sin(radians(to_longitude - from_longitude) / 2) ** 2
    return 6371.0088 * 2 * asin(sqrt(min(1.0, arc)))
