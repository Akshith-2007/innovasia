"""Shelf life per crop and storage type (ADR-041).

Typical post-harvest storage life, approximate (ripeness, variety and handling change it):
- cold storage: USDA Agriculture Handbook 66, "The Commercial Storage of Fruits, Vegetables, and Florist and Nursery
  Stocks" (recommended temperature and approximate storage life);
- room temperature and Zero Energy Cool Chamber: ICAR / National Horticulture Board guidance and the ICAR ZECC studies
  already cited by the storage planner (ADR-023).
Shown with this label wherever used. Crops not listed fall back to the storage planner's category limits.
"""

from __future__ import annotations

SOURCE = ("Typical storage life, approximate: USDA Agriculture Handbook 66 (cold storage); ICAR/NHB guidance and "
          "ICAR ZECC studies (room temperature, cool chamber).")

# crop -> days at room temperature (no cooling), in a Zero Energy Cool Chamber, in a cold storage; cold-store temperature
SHELF_LIFE: dict[str, dict[str, float]] = {
    "tomato":       {"home_ambient": 5,   "zecc": 10,  "cold_storage": 21,  "cold_temp_c": 12},
    "green chilli": {"home_ambient": 4,   "zecc": 7,   "cold_storage": 21,  "cold_temp_c": 8},
    "brinjal":      {"home_ambient": 3,   "zecc": 6,   "cold_storage": 14,  "cold_temp_c": 11},
    "cabbage":      {"home_ambient": 7,   "zecc": 14,  "cold_storage": 42,  "cold_temp_c": 1},
    "carrot":       {"home_ambient": 4,   "zecc": 10,  "cold_storage": 120, "cold_temp_c": 1},
    "maize":        {"home_ambient": 180, "zecc": 180, "cold_storage": 365, "cold_temp_c": 10},
}
NO_COOLING = ("sell_now", "home_ambient")


def lookup(commodity: str) -> dict[str, float] | None:
    name = commodity.casefold()
    return next((v for k, v in SHELF_LIFE.items() if k in name), None)


def days(commodity: str, storage_id: str) -> float | None:
    entry = lookup(commodity)
    if not entry:
        return None
    return entry.get("home_ambient" if storage_id == "sell_now" else storage_id)
