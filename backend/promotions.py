from datetime import UTC, datetime

from defusedxml.ElementTree import fromstring

from backend.domain import ISRAEL, barcode, field, number, timestamp


def parse_promotions(xml):
    root = fromstring(xml)
    for element in root.iter():
        element.tag = element.tag.rsplit("}", 1)[-1].casefold()
    raw_branch = tuple(field(root, name) for name in ("chainid", "subchainid", "storeid"))
    if (not all(value.isascii() and value.isdecimal() for value in raw_branch)
            or root.find("promotions") is None):
        raise ValueError("Invalid branch or missing Promotions in PromoFull")
    branch = tuple(str(int(value)) for value in raw_branch)
    records = {}
    for promotion in root.iter("promotion"):
        identity = field(promotion, "promotionid")
        description = field(promotion, "promotiondescription")
        start = boundary(promotion, "start")
        end = boundary(promotion, "end")
        if not identity or not description or not start or not end or end < start:
            continue
        club = field(promotion, "clubid").split("=", 1)[0].strip()
        remarks = field(promotion, "remarks")
        items = [item for item in promotion.iter() if item.tag in ("promotionitem", "item")]
        for item in items:
            code = barcode(field(item, "itemcode"))
            if not code or field(item, "itemtype") not in ("", "1"):
                continue
            minimum = number(field(item, "minqty") or field(promotion, "minnoofitemoffered"))
            records[(code, identity)] = {
                "barcode": code, "id": identity, "start": start, "end": end,
                "promotion": description[:500], "promotion_valid_until": end,
                "promotion_requires_club": bool(club and club != "0"),
                "promotion_min_quantity": format(minimum.normalize(), "f") if minimum and minimum > 1 else None,
                "promotion_terms": remarks[:800] or None,
            }
    return branch, list(records.values())


def boundary(promotion, side):
    raw = field(promotion, f"promotion{side}datetime")
    if not raw:
        day = field(promotion, f"promotion{side}date")
        clock = field(promotion, f"promotion{side}hour")
        if day and clock:
            raw = f"{day}T{clock}"
    aware = timestamp(raw, ISRAEL)
    return datetime.fromisoformat(aware).astimezone(UTC).isoformat() if aware else None
