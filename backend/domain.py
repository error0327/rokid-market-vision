import re
from datetime import datetime
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from zoneinfo import ZoneInfo

from defusedxml.ElementTree import fromstring

ISRAEL = ZoneInfo("Asia/Jerusalem")
UNITS = {
    "g": ("g", 1), "גרם": ("g", 1), "גרמים": ("g", 1),
    "kg": ("g", 1000), "קג": ("g", 1000), "קילוגרם": ("g", 1000),
    "ml": ("ml", 1), "מל": ("ml", 1), "מיליליטר": ("ml", 1),
    "l": ("ml", 1000), "ליטר": ("ml", 1000), "ליטרים": ("ml", 1000),
}


def barcode(value):
    if not isinstance(value, str) or not re.fullmatch(r"(?:[0-9]{8}|[0-9]{12,14})", value) or int(value) == 0:
        return None
    check = sum(int(digit) * (3 if index % 2 == 0 else 1)
                for index, digit in enumerate(reversed(value[:-1])))
    return value.zfill(14) if (check + int(value[-1])) % 10 == 0 else None


def number(value):
    try:
        parsed = Decimal(str(value))
        return parsed if parsed.is_finite() and 0 < parsed <= 1_000_000 else None
    except InvalidOperation:
        return None


def package_amount(raw):
    match = re.fullmatch(r"\s*(\d+(?:[.,]\d+)?)\s*([\w\"׳״']+)\s*", raw or "")
    return (number(match[1].replace(",", ".")), match[2]) if match else (None, "")


def money(value):
    return str(value.quantize(Decimal(".01"), rounding=ROUND_HALF_UP))


def standard_unit(raw):
    return UNITS.get(re.sub(r'["׳״\']', "", raw.casefold().strip()))


def amounts(price, quantity, unit):
    unit = standard_unit(unit)
    if not unit or not quantity:
        return {}
    base, factor = unit
    per_thousand = price * 1000 / (quantity * factor)
    return {"per_100g": money(per_thousand / 10), "per_kg": money(per_thousand)} if base == "g" else {
        "per_l": money(per_thousand)
    }


def published_amounts(item, price):
    unit = field(item, "unitqty")
    quantity = number(field(item, "quantity"))
    basis_text = field(item, "unitofmeasure")
    basis_price = number(field(item, "unitofmeasureprice"))
    if not basis_text and number(field(item, "qtyinpackage")) == 1:
        return amounts(price, quantity, unit)
    basis, basis_unit = package_amount(basis_text)
    if not basis and standard_unit(basis_text):
        basis, basis_unit = Decimal(1), basis_text
    from_unit, to_unit = standard_unit(unit), standard_unit(basis_unit)
    if not (basis and basis_price and to_unit):
        return {}
    if quantity and from_unit and from_unit[0] == to_unit[0]:
        ratio_price = price * basis * to_unit[1] / (quantity * from_unit[1])
        if money(ratio_price) == money(basis_price):
            return amounts(price, quantity, unit)
    return amounts(basis_price, basis, basis_unit)


def timestamp(value, default_zone=None):
    try:
        parsed = datetime.fromisoformat(value)
        if parsed.tzinfo is None:
            if default_zone is None:
                return None
            parsed = parsed.replace(tzinfo=default_zone)
        return parsed.isoformat()
    except (TypeError, ValueError):
        return None


def field(node, name):
    return next(((child.text or "").strip() for child in node if child.tag.casefold() == name.casefold()), "")


def parse_price_file(xml):
    root = fromstring(xml)
    for elem in root.iter():
        elem.tag = elem.tag.rsplit("}", 1)[-1].casefold()
    branch = tuple(field(root, name) for name in ("chainid", "subchainid", "storeid"))
    if not all(part.isascii() and part.isdecimal() for part in branch) or root.find("items") is None:
        raise ValueError("Invalid branch or missing Items in PriceFull")
    items = {}
    conflicting = set()
    for item in root.iter("item"):
        code = barcode(field(item, "itemcode"))
        price = number(field(item, "itemprice"))
        if (not code or not price or price != price.quantize(Decimal(".01"))
                or field(item, "itemtype") not in ("", "1")
                or field(item, "bisweighted") not in ("0", "false", "False")
                or field(item, "itemstatus") not in ("", "1")):
            continue
        value = {
            "barcode": code, "name": field(item, "itemname") or None, "price": money(price),
            "price_updated_at": timestamp(field(item, "priceupdatetime"), ISRAEL),
            "unit_prices": published_amounts(item, price),
        }
        if code in items and items[code] != value:
            conflicting.add(code)
        items[code] = value
    return tuple(str(int(part)) for part in branch), [row for code, row in items.items() if code not in conflicting]
