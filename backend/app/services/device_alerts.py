"""Critical cold-storage alerts for the storage admin (ADR-034).

Rules (evaluated on every ESP32 reading, and "offline" on every admin poll):
- chamber_hot:   chamber temperature above the admin's upper limit.
- cooling_fault: pump ON (as reported by the device) while the cooling-system (DS18B20) water is not colder than
                 the chamber, so pumping only moves heat in.
- offline:       no reading for more than OFFLINE_AFTER_SECONDS.
- failsafe:      the device reports it ran its own fail-safe cycle while the backend was unreachable (notice).

An alert opens once per problem, stays open until acknowledged, and is marked cleared when the reading returns to
normal. Files only: data/device/alerts.json.
"""

from __future__ import annotations

import json
import os
import uuid
from datetime import datetime, timezone
from pathlib import Path
from threading import Lock
from typing import Any

from app.core.config import get_settings
from app.core.exceptions import NotFoundError

OFFLINE_AFTER_SECONDS = 60
KEEP = 50  # alerts kept in history
_lock = Lock()


def _path() -> Path:
    d = get_settings().data_dir / "device"
    d.mkdir(parents=True, exist_ok=True)
    return d / "alerts.json"


def _load() -> list[dict[str, Any]]:
    p = _path()
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else []


def _save(alerts: list[dict[str, Any]]) -> None:
    p = _path()
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(alerts[-KEEP:], indent=2), encoding="utf-8")
    os.replace(tmp, p)


def _now() -> datetime:
    return datetime.now(timezone.utc)


def conditions(state: dict[str, Any], now: datetime) -> dict[str, dict[str, Any] | None]:
    """Which alert conditions are active right now, with the values that triggered them."""
    r = state.get("last_reading") or {}
    chamber, coil, pump = r.get("chamber_temp_c"), r.get("coil_temp_c"), bool(r.get("pump_on"))
    upper = (state.get("auto") or {}).get("upper_c")
    last = state.get("last_seen")
    age = (now - datetime.fromisoformat(last)).total_seconds() if last else None
    vals = {"chamber_temp_c": chamber, "coil_temp_c": coil, "pump_on": pump, "upper_c": upper}
    offline = age is not None and age > OFFLINE_AFTER_SECONDS
    return {
        "offline": {**vals, "seconds_since_seen": round(age)} if offline else None,
        # Readings older than the offline limit are stale: don't keep alarming on them.
        "chamber_hot": vals if not offline and chamber is not None and upper is not None and chamber > upper else None,
        "cooling_fault": vals if not offline and pump and chamber is not None and coil is not None and coil >= chamber else None,
    }


def evaluate(state: dict[str, Any], now: datetime | None = None) -> None:
    """Open, update or clear condition-based alerts."""
    now = now or _now()
    active = conditions(state, now)
    with _lock:
        alerts = _load()
        changed = False
        for kind, values in active.items():
            current = next((a for a in reversed(alerts) if a["kind"] == kind and not a.get("cleared_at")), None)
            if values and not current:
                alerts.append({"id": uuid.uuid4().hex[:12], "kind": kind, "status": "open", "created_at": now.isoformat(),
                               "acknowledged_at": None, "cleared_at": None, "values": values})
                changed = True
            elif values and current:
                current["values"] = values
                changed = True
            elif not values and current:
                current["cleared_at"] = now.isoformat()  # problem gone; stays in history
                changed = True
        if changed:
            _save(alerts)


def record_failsafe(seconds: int, now: datetime | None = None) -> None:
    """The device ran its own pump cycle for `seconds` while the backend was unreachable."""
    now = now or _now()
    with _lock:
        alerts = _load()
        alerts.append({"id": uuid.uuid4().hex[:12], "kind": "failsafe", "status": "open", "created_at": now.isoformat(),
                       "acknowledged_at": None, "cleared_at": None, "values": {"failsafe_seconds": seconds}})
        _save(alerts)


def list_alerts(state: dict[str, Any]) -> dict[str, Any]:
    evaluate(state)  # "offline" can only be noticed by looking, not by a reading
    alerts = _load()
    active = [a for a in alerts if a["status"] == "open" and not (a.get("cleared_at") and a["kind"] != "failsafe")]
    return {"active": list(reversed(active)), "history": list(reversed(alerts[-20:]))}


def acknowledge(alert_id: str) -> dict[str, Any]:
    with _lock:
        alerts = _load()
        a = next((x for x in alerts if x["id"] == alert_id), None)
        if not a:
            raise NotFoundError("No such alert.")
        if a["status"] != "acknowledged":
            a["status"] = "acknowledged"
            a["acknowledged_at"] = _now().isoformat()
            _save(alerts)
        return a
