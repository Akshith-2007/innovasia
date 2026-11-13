"""Farmer lots and best-mandi comparison (ADR-026).

An admin records a farmer's lot (location, produce, quantity) and the road distance to each nearby
mandi. For every mandi the storage planner (ADR-023) is run with that mandi's own price series and
transport = distance_km x rate (INR per quintal per km). The option with the highest net receipts wins.
Distances and the fare rate are entered by the admin; nothing is looked up or assumed.

Files only: data/lots/lots.json (atomic replace). shortcut: whole-file rewrite; fine for hundreds of lots.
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
from app.core.exceptions import AppError, InputRequiredError, NotFoundError
from app.services import storage_planner

_lock = Lock()


def _path() -> Path:
    d = get_settings().data_dir / "lots"
    d.mkdir(parents=True, exist_ok=True)
    return d / "lots.json"


def _load() -> list[dict[str, Any]]:
    p = _path()
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else []


def _save(lots: list[dict[str, Any]]) -> None:
    p = _path()
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(lots, indent=2), encoding="utf-8")
    os.replace(tmp, p)


def list_lots() -> list[dict[str, Any]]:
    return sorted(_load(), key=lambda x: x["created_at"], reverse=True)


def list_lots_with_alerts() -> list[dict[str, Any]]:
    alerts = _load_alerts()
    return [{**lot, "alert": _fresh(alerts.get(lot["id"]))} for lot in list_lots()]


def get_lot(lot_id: str) -> dict[str, Any]:
    lot = next((x for x in _load() if x["id"] == lot_id), None)
    if not lot:
        raise NotFoundError(f"No lot with id '{lot_id}'.")
    return lot


RECENT_DAYS = 180  # a mandi must have a price within this many days of the model's data cutoff
_supported_cache: dict[str, Any] = {}


def supported_series() -> list[dict[str, Any]]:
    """Series a lot can use (ADR-032): trained by the current model, the only variety/grade of that crop at that
    mandi (so no variety choice is needed), and priced within RECENT_DAYS of the data cutoff. Cached per model."""
    import pandas as pd

    from app.ml import features as F
    from app.ml.model_loader import get_model
    from app.services import data_service

    model = get_model()
    if _supported_cache.get("version") == model.version:
        return _supported_cache["rows"]
    df = data_service.market_prices()
    keys = F.SERIES_KEYS
    df = df.assign(**{k: df[k].fillna("").astype(str) for k in keys})
    last = df.groupby(keys).arrival_date.max().reset_index()
    count = df.groupby(["state", "market", "commodity"])[["variety", "grade"]].apply(
        lambda x: len(x.drop_duplicates())).rename("series_at_mandi").reset_index()
    el = pd.DataFrame(list(model.eligible_keys), columns=keys).merge(last, on=keys).merge(
        count, on=["state", "market", "commodity"])
    cutoff = pd.Timestamp(model.metadata["data_cutoff"])
    ok = el[(el.series_at_mandi == 1) & (pd.to_datetime(el.arrival_date) >= cutoff - pd.Timedelta(days=RECENT_DAYS))]
    rows = [{"state": r.state, "district": r.district, "market": r.market, "commodity": r.commodity,
             "last_observation": str(r.arrival_date)[:10]} for r in ok.itertuples()]
    _supported_cache.update(version=model.version, rows=rows)
    return rows


def lot_options() -> dict[str, Any]:
    """Crops (LOT_COMMODITIES) -> farmer districts with >= 2 supported mandis -> supported mandis in that state."""
    wanted = [c.strip() for c in get_settings().lot_commodities.split(",") if c.strip()]
    rows = supported_series()
    out = []
    for crop in wanted:
        crop_rows = [r for r in rows if r["commodity"].casefold() == crop.casefold()]
        per_district: dict[tuple[str, str], int] = {}
        for r in crop_rows:
            per_district[(r["state"], r["district"])] = per_district.get((r["state"], r["district"]), 0) + 1
        districts = []
        for (state, district), n in sorted(per_district.items()):
            if n < 2:
                continue
            mandis = sorted((r for r in crop_rows if r["state"] == state),
                            key=lambda r: (r["district"] != district, r["district"], r["market"]))
            districts.append({"state": state, "district": district, "mandis_in_district": n,
                              "mandis": [{k: m[k] for k in ("market", "district", "last_observation")} for m in mandis]})
        if districts:
            out.append({"commodity": crop_rows[0]["commodity"], "districts": districts})
    return {"commodities": out, "recent_days": RECENT_DAYS}


def _validate(data: dict[str, Any]) -> None:
    """Reject crops and mandis that cannot get a forecast, instead of showing 'no figure' later."""
    opts = {c["commodity"].casefold(): c for c in lot_options()["commodities"]}
    crop = opts.get(data["commodity"].casefold())
    if not crop:
        raise InputRequiredError(f"Lots can be added only for: {', '.join(c['commodity'] for c in opts.values())}.",
                                 {"field": "commodity"})
    ok = {(d["state"].casefold(), m["market"].casefold()) for d in crop["districts"] for m in d["mandis"]}
    bad = [m["market"] for m in data["mandis"]
           if ((m.get("state") or data["state"]).casefold(), m["market"].casefold()) not in ok]
    if bad:
        raise InputRequiredError(f"No forecast is available for {data['commodity']} at: {', '.join(bad)}.",
                                 {"field": "mandis", "unsupported": bad})


def add_lot(data: dict[str, Any]) -> dict[str, Any]:
    _validate(data)
    lot = {**data, "id": uuid.uuid4().hex[:12], "created_at": datetime.now(timezone.utc).isoformat()}
    with _lock:
        lots = _load()
        lots.append(lot)
        _save(lots)
    return lot


def delete_lot(lot_id: str) -> None:
    with _lock:
        lots = _load()
        kept = [x for x in lots if x["id"] != lot_id]
        if len(kept) == len(lots):
            raise NotFoundError(f"No lot with id '{lot_id}'.")
        _save(kept)
    delete_alert(lot_id)


def _options(plan: dict[str, Any]) -> list[dict[str, Any]]:
    """Sell-now plus every possible storage scenario of one planner result."""
    out = [{**plan["sell_now"], "days": 0, "label": "Sell now"}]
    for s in plan["scenarios"]:
        if s.get("possible"):
            out.append({**s, "label": f"Store {s['days']} days, then sell"})
    return out


LIVE_WAIT_SECONDS = 6   # never let a slow data.gov.in hold a screen; the fetch keeps warming the cache
ESTIMATE_WINDOW = 7     # observations averaged for "estimate from recent prices" (the moving-average baseline)
_live_pool = None
_last_live: dict[str, tuple[str, dict]] = {}  # state -> (UTC date, today's live prices)


def live_today(state: str) -> dict[tuple[str, str], list[dict[str, Any]]]:
    """Today's published prices for a state from data.gov.in, keyed by (market, commodity). Empty if not live.

    Waits at most LIVE_WAIT_SECONDS; market_service caches the response for 15 min so later calls are instant.
    """
    global _live_pool
    from concurrent.futures import ThreadPoolExecutor

    from app.services import market_service

    if not get_settings().has_api_key:
        return {}
    _live_pool = _live_pool or ThreadPoolExecutor(max_workers=2)
    fut = _live_pool.submit(market_service.latest_prices, state, None, None, None, True)
    today = datetime.now(timezone.utc).date().isoformat()
    try:
        records, source, _meta = fut.result(timeout=LIVE_WAIT_SECONDS)
    except Exception:  # timeout or upstream error
        records, source = None, None
    if not source or not source.live:
        # A slow lookup must not flip prices back to older stored ones (that caused false "changes"):
        # reuse today's last successful live response for this state.
        last = _last_live.get(state)
        return last[1] if last and last[0] == today else {}
    out: dict[tuple[str, str], list[dict[str, Any]]] = {}
    for r in records:
        out.setdefault((str(r["market"]).casefold(), str(r["commodity"]).casefold()), []).append(r)
    _last_live[state] = (today, out)
    return out


def _live_for(live: dict, market: str, commodity: str, variety: str | None) -> dict[str, Any] | None:
    recs = live.get((market.casefold(), commodity.casefold())) or []
    exact = [r for r in recs if variety and str(r.get("variety") or "").casefold() == variety.casefold()]
    pick = exact or (recs if len(recs) == 1 else [])
    return pick[0] if pick else None


def _recent_series(query: dict[str, Any]) -> tuple[dict[str, str], list[float], str] | None:
    """The mandi's own series: (series key, last modal prices, last date). None if it has no observations."""
    from app.core.exceptions import AmbiguousSeriesError
    from app.ml import features as F
    from app.ml import predictor
    from app.services import data_service

    prices = data_service.market_prices()
    try:
        key = predictor.resolve_series(prices, query)
    except (NotFoundError, AmbiguousSeriesError):
        return None
    mask = None
    for k, v in zip(F.SERIES_KEYS, key):
        m = prices[k].fillna("").astype(str) == v
        mask = m if mask is None else mask & m
    rows = prices[mask & (prices["modal_price"] > 0)].sort_values("arrival_date")
    if rows.empty:
        return None
    return dict(zip(F.SERIES_KEYS, key)), [float(x) for x in rows["modal_price"].tail(ESTIMATE_WINDOW)], str(rows["arrival_date"].iat[-1])[:10]


def _estimate_option(days: int, price: float, common: dict[str, Any], cost: float | None, loss: float | None) -> dict[str, Any] | None:
    """Store-later figure priced at the recent average, labelled as an estimate (no trained forecast for it)."""
    if cost is None or loss is None:
        return None
    s = storage_planner.scenario(days=days, price=price, low=None, high=None, storage_per_q_month=cost,
                                 loss_pct_per_30=loss, **common)
    s.update({"possible": True, "estimate": True, "label": f"Store {days} days, then sell (estimate from recent prices)"})
    return s


def compare(lot_id: str) -> dict[str, Any]:
    """Per mandi: sell now vs store and sell on each of the next 7 days (ADR-037), after transport/fees/storage."""
    from app.ml import predictor

    lot = get_lot(lot_id)
    rate = lot["transport_rate_per_quintal_km"]
    storage_id = lot.get("storage_option") or "sell_now"
    opt = {o["id"]: o for o in storage_planner.options_for(lot["commodity"])["options"]}.get(storage_id) or {}
    cost = lot.get("storage_cost_per_quintal_per_month")
    cost = opt.get("default_cost_per_quintal_per_month") if cost is None else cost
    loss = lot.get("loss_pct_per_30_days")
    loss = opt.get("default_loss_pct_per_30_days") if loss is None else loss
    max_days = lot.get("max_storage_days")
    if max_days is None:  # crop-specific shelf life first (ADR-041), then the planner's category limit
        from app.services import shelf_life
        life = shelf_life.days(lot["commodity"], storage_id)
        max_days = int(life) if life is not None else opt.get("default_max_days")
    storage = {"id": storage_id, "name": opt.get("name") or "Sell now", "used_cost_per_quintal_per_month": cost,
               "used_loss_pct_per_30_days": loss, "used_max_days": max_days}
    rows = []
    live_by_state: dict[str, dict] = {}
    for m in lot["mandis"]:
        transport_per_q = round(m["distance_km"] * rate, 2)
        state = m.get("state") or lot["state"]
        common = dict(quantity=lot["quantity_quintals"], total_cost=lot.get("total_cost"),
                      transport_per_q=transport_per_q, fee_pct=lot.get("market_fee_pct") or 0.0)
        if state not in live_by_state:
            live_by_state[state] = live_today(state)
        row: dict[str, Any] = {"market": m["market"], "district": m.get("district"), "distance_km": m["distance_km"],
                               "transport_cost_per_quintal": transport_per_q,
                               "distance_estimated": bool(m.get("distance_estimated"))}
        query = {"state": state, "district": m.get("district"), "market": m["market"], "commodity": lot["commodity"],
                 "variety": lot.get("variety"), "grade": lot.get("grade")}
        try:
            fc = predictor.daily_forecast(query)
            live_rec = _live_for(live_by_state[state], m["market"], lot["commodity"], fc["series"].get("variety"))
            if live_rec:  # forecast from today's live price when published (ADR-041)
                fc = predictor.daily_forecast(query, live={"date": live_rec.get("arrival_date"), "modal_price": live_rec["modal_price"],
                                                           "min_price": live_rec.get("min_price"), "max_price": live_rec.get("max_price")})
        except AppError as e:  # no observations, or too few to forecast: reported, never filled in
            row.update({"available": False, "error": {"code": e.code, "message": e.message}})
            rows.append(row)
            continue
        latest = fc["latest_observation"]
        now = storage_planner.scenario(days=0, price=latest["modal_price"], low=None, high=None,
                                       storage_per_q_month=0, loss_pct_per_30=0, **common)
        now.update({"days": 0, "label": "Sell now (latest recorded price)"})
        opts, unavailable = [now], []
        mape = (fc.get("one_step_test_metrics") or {}).get("mape")
        if storage_id != "sell_now":
            if cost is None or loss is None:
                unavailable.append({"days": 1, "reason": "Enter storage rent and expected loss to compare storing."})
            for d in fc["days"] if cost is not None and loss is not None else []:
                if max_days is not None and d["day"] > max_days:
                    unavailable.append({"days": d["day"], "reason": f"{storage['name']} keeps this produce about {max_days} days."})
                    break
                sc = storage_planner.scenario(days=d["day"], price=d["modal_price"], low=d.get("lower"), high=d.get("upper"),
                                              storage_per_q_month=cost, loss_pct_per_30=loss, **common)
                sc.update({"possible": True, "date": d["date"], "estimate": fc["estimate"], "forecast_test_mape": mape,
                           "vs_sell_now": round(sc["net_revenue"] - now["net_revenue"], 2),
                           "label": f"Store {d['day']} days, sell on {d['date']}" + (" (estimate)" if fc["estimate"] else "")})
                opts.append(sc)
        row.update({
            "available": True, "estimate_only": fc["estimate"], "latest_observation": latest, "options": opts,
            "best": max(opts, key=lambda o: o["net_revenue"]), "unavailable_horizons": unavailable,
            "storage_option": storage, "series": fc["series"], "model_version": fc["model_version"],
            "forecast_days": fc["days"], "forecast_starts": fc["starts"],
        })
        _apply_live(row, fc["series"].get("variety"), lot["commodity"], live_by_state[state], common)
        rows.append(row)

    ok = [r for r in rows if r["available"]]
    best = max(ok, key=lambda r: r["best"]["net_revenue"]) if ok else None
    return {
        "lot": lot,
        "mandis": rows,
        "recommendation": None if not best else {
            "market": best["market"], "distance_km": best["distance_km"], "option": best["best"],
            "margin_over_next_best": _margin(ok, best),
        },
        "cold_storage_suggestion": cold_storage_suggestion(lot, rows),
        "assumptions": [
            "Transport = road distance entered by the admin x the fare rate (INR per quintal per km), one way.",
            "Storage periods stop at the crop's typical shelf life for that storage (approximate).",
            "Sell-now uses today's price published on data.gov.in when available (marked live), otherwise the "
            "mandi's latest recorded price with its date.",
            "Next-7-day prices come from the trained model run one day at a time; mandis it was not trained on are "
            "marked estimate. Forecasts are not guarantees.",
        ] + (["Some distances are estimates for a lot added in the app (ADR-042), not admin-entered road distances."]
             if any(m.get("distance_estimated") for m in lot["mandis"]) else []),
    }


def _apply_live(row: dict[str, Any], variety: str | None, commodity: str, live: dict, common: dict[str, Any]) -> None:
    """Re-price "sell now" with today's live price when data.gov.in has published one for this exact mandi/crop."""
    rec = _live_for(live, row["market"], commodity, variety)
    if not rec or not rec.get("modal_price"):
        return
    now = storage_planner.scenario(days=0, price=float(rec["modal_price"]), low=None, high=None,
                                   storage_per_q_month=0, loss_pct_per_30=0, **common)
    now.update({"days": 0, "label": "Sell now (today's live price)", "live": True})
    row["options"][0] = now
    for o in row["options"][1:]:
        o["vs_sell_now"] = round(o["net_revenue"] - now["net_revenue"], 2)
    row["best"] = max(row["options"], key=lambda o: o["net_revenue"])
    row["live_observation"] = {"date": rec.get("arrival_date"), "modal_price": float(rec["modal_price"]),
                               "min_price": rec.get("min_price"), "max_price": rec.get("max_price")}


def _estimate_row(req: dict[str, Any], common: dict[str, Any], live: dict) -> dict[str, Any] | None:
    recent = _recent_series(req)
    if not recent:
        return None
    series, prices, last_date = recent
    now = storage_planner.scenario(days=0, price=prices[-1], low=None, high=None, storage_per_q_month=0,
                                   loss_pct_per_30=0, **common)
    now.update({"days": 0, "label": "Sell now (latest recorded price)"})
    opts = [now]
    storage_id = req.get("storage_option") or "sell_now"
    if storage_id != "sell_now":
        opt = {o["id"]: o for o in storage_planner.options_for(req["commodity"])["options"]}.get(storage_id) or {}
        cost = req.get("storage_cost_per_quintal_per_month")
        cost = opt.get("default_cost_per_quintal_per_month") if cost is None else cost
        loss = req.get("loss_pct_per_30_days")
        loss = opt.get("default_loss_pct_per_30_days") if loss is None else loss
        max_days = req.get("max_storage_days")
        max_days = opt.get("default_max_days") if max_days is None else max_days
        for days in (7, 14, 30):
            if max_days is not None and days > max_days:
                continue
            e = _estimate_option(days, sum(prices) / len(prices), common, cost, loss)
            if e:
                e["vs_sell_now"] = round(e["net_revenue"] - now["net_revenue"], 2)
                opts.append(e)
        storage = {"id": storage_id, "name": opt.get("name"), "used_cost_per_quintal_per_month": cost,
                   "used_loss_pct_per_30_days": loss, "used_max_days": max_days}
    else:
        storage = {"id": "sell_now", "name": "Sell now"}
    row = {"market": req["market"], "available": True, "estimate_only": True, "latest_observation": {"date": last_date, "modal_price": prices[-1]},
           "options": opts, "best": max(opts, key=lambda o: o["net_revenue"]), "unavailable_horizons": [],
           "storage_option": storage, "series": series, "model_version": None}
    _apply_live(row, series.get("variety"), req["commodity"], live, common)
    return row


def _margin(ok: list[dict[str, Any]], best: dict[str, Any]) -> float | None:
    others = [r["best"]["net_revenue"] for r in ok if r is not best]
    return round(best["best"]["net_revenue"] - max(others), 2) if others else None


# --- Raithanna call alerts (ADR-033) ---------------------------------------------------------------
ALERT_TTL_MINUTES = 60  # an unanswered alert stops ringing after this
ALERT_STATUSES = ("pending", "ringing", "answered", "declined", "expired")


def _alerts_path() -> Path:
    return _path().parent / "alerts.json"


def _load_alerts() -> dict[str, dict[str, Any]]:
    p = _alerts_path()
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else {}


def _save_alerts(alerts: dict[str, dict[str, Any]]) -> None:
    p = _alerts_path()
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(alerts, indent=2), encoding="utf-8")
    os.replace(tmp, p)


def _fresh(alert: dict[str, Any] | None) -> dict[str, Any] | None:
    """Mark an alert expired once it has been open longer than ALERT_TTL_MINUTES without an answer."""
    if alert and alert["status"] in ("pending", "ringing"):
        age = datetime.now(timezone.utc) - datetime.fromisoformat(alert["created_at"])
        if age.total_seconds() > ALERT_TTL_MINUTES * 60:
            alert = {**alert, "status": "expired"}
    return alert


def get_alert(lot_id: str) -> dict[str, Any] | None:
    return _fresh(_load_alerts().get(lot_id))


def send_alert(lot_id: str, reason: dict[str, Any] | None = None) -> dict[str, Any]:
    """Raithanna calls this farmer (admin button, or automatic on a change: `reason`). Replaces any earlier alert."""
    get_lot(lot_id)
    now = datetime.now(timezone.utc).isoformat()
    alert = {"id": uuid.uuid4().hex[:12], "lot_id": lot_id, "status": "pending", "created_at": now, "updated_at": now,
             "source": "auto" if reason else "admin", "reason": reason}
    with _lock:
        alerts = _load_alerts()
        alerts[lot_id] = alert
        _save_alerts(alerts)
    return alert


def update_alert(lot_id: str, alert_id: str, status: str) -> dict[str, Any]:
    """The app reports ringing / answered / declined. Stale or unknown alert ids are rejected."""
    if status not in ("ringing", "answered", "declined"):
        raise InputRequiredError("Status must be ringing, answered or declined.", {"field": "status"})
    with _lock:
        alerts = _load_alerts()
        alert = _fresh(alerts.get(lot_id))
        if not alert or alert["id"] != alert_id:
            raise NotFoundError("This alert is no longer active.")
        if alert["status"] in ("answered", "declined", "expired"):
            return alert
        alert = {**alert, "status": status, "updated_at": datetime.now(timezone.utc).isoformat()}
        alerts[lot_id] = alert
        _save_alerts(alerts)
    return alert


def delete_alert(lot_id: str) -> None:
    with _lock:
        alerts = _load_alerts()
        if alerts.pop(lot_id, None) is not None:
            _save_alerts(alerts)


# --- Automatic calls when a farmer's best option changes (ADR-040) --------------------------------------------------
REASON_FRESH_MINUTES = 60
MIN_MINUTES_BETWEEN_AUTO_CALLS = 60


def _watch_path() -> Path:
    return _path().parent / "watch.json"


def auto_call_commodities() -> set[str]:
    return {c.strip().casefold() for c in get_settings().auto_call_commodities.split(",") if c.strip()}


def check_price_changes() -> list[dict[str, Any]]:
    """Compare each eligible lot's best option with the last check; call the farmer when it changed.

    Change = best mandi differs, best selling day differs, or money left moved by AUTO_CALL_CHANGE_PCT or more.
    The first check of a lot only records the baseline. At most one automatic call per lot per hour.
    """
    s = get_settings()
    crops = auto_call_commodities()
    p = _watch_path()
    watch = json.loads(p.read_text(encoding="utf-8")) if p.exists() else {}
    now = datetime.now(timezone.utc)
    results = []
    for lot in list_lots():
        if lot["commodity"].casefold() not in crops:
            continue
        try:
            rec = compare(lot["id"]).get("recommendation")
        except AppError as e:
            results.append({"lot_id": lot["id"], "farmer": lot["farmer_name"], "status": "error", "detail": e.message})
            continue
        if not rec:
            results.append({"lot_id": lot["id"], "farmer": lot["farmer_name"], "status": "no recommendation"})
            continue
        new = {"market": rec["market"], "days": rec["option"]["days"], "net": round(rec["option"]["net_revenue"], 2)}
        old = watch.get(lot["id"])
        entry = {**new, "checked_at": now.isoformat(), "last_call_at": (old or {}).get("last_call_at")}
        status = "baseline recorded"
        if old:
            pct = abs(new["net"] - old["net"]) / max(abs(old["net"]), 1) * 100
            changed = old["market"] != new["market"] or old["days"] != new["days"] or pct >= s.auto_call_change_pct
            last = old.get("last_call_at")
            recent = last and (now - datetime.fromisoformat(last)).total_seconds() < MIN_MINUTES_BETWEEN_AUTO_CALLS * 60
            if not changed:
                status = "no change"
            elif recent:
                status = "changed, already called within the hour"
            else:
                send_alert(lot["id"], reason={"old": {k: old[k] for k in ("market", "days", "net")}, "new": new})
                from app.services import mobile_service  # same numbers in the call as in the check
                mobile_service._compare_cache.pop(lot["id"], None)
                entry["last_call_at"] = now.isoformat()
                status = "called"
        watch[lot["id"]] = entry
        results.append({"lot_id": lot["id"], "farmer": lot["farmer_name"], "commodity": lot["commodity"],
                        "status": status, "best": new, "previous": (old or {}).get("market") and {k: old[k] for k in ("market", "days", "net")}})
    with _lock:
        tmp = p.with_suffix(".tmp")
        tmp.write_text(json.dumps(watch, indent=2), encoding="utf-8")
        os.replace(tmp, p)
    return results


def recent_change_reason(lot_id: str, lang: str, current_market: str | None = None) -> str | None:
    """What changed, for Raithanna to say first after an automatic call (within REASON_FRESH_MINUTES).

    Skipped if it no longer matches the current recommendation, so Raithanna never contradicts himself.
    """
    a = _load_alerts().get(lot_id)
    if not a or not a.get("reason"):
        return None
    if (datetime.now(timezone.utc) - datetime.fromisoformat(a["created_at"])).total_seconds() > REASON_FRESH_MINUTES * 60:
        return None
    from app.services.advisory_script import money

    old, new = a["reason"]["old"], a["reason"]["new"]
    if current_market and new["market"] != current_market:
        return None
    te = lang == "te"
    if old["market"] != new["market"]:
        return (f"బాబాయ్, ధరల్లో మార్పు వచ్చింది. ఇప్పుడు {old['market']} కంటే {new['market']}లో ఎక్కువ మిగులుతుంది."
                if te else f"Babai, prices have changed. {new['market']} now leaves you more than {old['market']}.")
    if old["days"] != new["days"]:
        when = (lambda d: "ఇప్పుడే" if d == 0 else f"{d} రోజుల తర్వాత") if te else (lambda d: "now" if d == 0 else f"in {d} days")
        return (f"బాబాయ్, అమ్మడానికి మంచి సమయం మారింది: {when(old['days'])} కాదు, {when(new['days'])}."
                if te else f"Babai, the best time to sell has changed: {when(new['days'])}, not {when(old['days'])}.")
    return (f"బాబాయ్, మీకు మిగిలే మొత్తం {money(old['net'])} నుంచి {money(new['net'])} రూపాయలకు మారింది."
            if te else f"Babai, what you can keep has changed from {money(old['net'])} to {money(new['net'])} rupees.")


def start_auto_call_loop() -> None:
    """Background check every AUTO_CALL_CHECK_MINUTES (0 disables, e.g. in tests)."""
    import threading
    import time as _time

    minutes = get_settings().auto_call_check_minutes
    if minutes <= 0:
        return

    def run() -> None:
        while True:
            try:
                check_price_changes()
            except Exception:  # never let the loop die
                pass
            _time.sleep(minutes * 60)

    threading.Thread(target=run, daemon=True, name="auto-call").start()


# --- Cold storage register and suggestion (ADR-041) -------------------------------------------------------------------
# Demo entries are named "Demo ..." so nobody mistakes them for real facilities; admins add real ones the same way.
DEMO_COLD_STORAGES = [
    {"name": "Demo Cold Storage, Madanapalle", "state": "Andhra Pradesh", "district": "Annamayya", "distance_km": 12,
     "rent_per_quintal_month": 120, "loss_pct_per_30_days": 2, "demo": True},
    {"name": "Demo Cold Storage, Punganur", "state": "Andhra Pradesh", "district": "Chittoor", "distance_km": 28,
     "rent_per_quintal_month": 100, "loss_pct_per_30_days": 2, "demo": True},
    {"name": "Demo Cold Storage, Kolar", "state": "Karnataka", "district": "Kolar", "distance_km": 20,
     "rent_per_quintal_month": 110, "loss_pct_per_30_days": 2, "demo": True},
]


def _cold_path() -> Path:
    return _path().parent / "cold_storages.json"


def list_cold_storages() -> list[dict[str, Any]]:
    p = _cold_path()
    if not p.exists():
        rows = [{**c, "id": uuid.uuid4().hex[:10]} for c in DEMO_COLD_STORAGES]
        _save_cold(rows)
        return rows
    return json.loads(p.read_text(encoding="utf-8"))


def _save_cold(rows: list[dict[str, Any]]) -> None:
    p = _cold_path()
    tmp = p.with_suffix(".tmp")
    tmp.write_text(json.dumps(rows, indent=2), encoding="utf-8")
    os.replace(tmp, p)


def add_cold_storage(data: dict[str, Any]) -> dict[str, Any]:
    row = {**data, "id": uuid.uuid4().hex[:10], "demo": False}
    with _lock:
        rows = list_cold_storages()
        rows.append(row)
        _save_cold(rows)
    return row


def delete_cold_storage(cs_id: str) -> None:
    with _lock:
        rows = list_cold_storages()
        kept = [r for r in rows if r["id"] != cs_id]
        if len(kept) == len(rows):
            raise NotFoundError("No such cold storage.")
        _save_cold(kept)


def cold_storage_suggestion(lot: dict[str, Any], rows: list[dict[str, Any]]) -> dict[str, Any] | None:
    """For a perishable lot kept without cooling: would a nearby cold storage leave more money overall?

    Cost of the cold-storage route = transport farm -> cold storage (distance x the lot's fare) + rent for the days
    stored + loss at the storage's rate; then the produce goes to the mandi (same transport as from the farm, stated).
    Price = that mandi's forecast on the best day within the cold-storage shelf life (next 7 days). Compared with the
    best option without cooling, which is limited to the room-temperature shelf life. Suggested only if it gains.
    """
    from app.services import shelf_life

    storage_id = lot.get("storage_option") or "sell_now"
    life = shelf_life.lookup(lot["commodity"])
    if storage_id not in shelf_life.NO_COOLING or not life or life["home_ambient"] >= 30:
        return None  # already cooled, unknown crop, or not perishable
    stores = [c for c in list_cold_storages() if c["state"].casefold() == lot["state"].casefold()]
    avail = [r for r in rows if r.get("available") and r.get("forecast_days")]
    if not stores or not avail:
        return None
    ambient_days = int(life["home_ambient"])
    best_without = max((o for r in avail for o in r["options"] if o["days"] <= ambient_days), key=lambda o: o["net_revenue"])
    rate = lot["transport_rate_per_quintal_km"]
    q = lot["quantity_quintals"]
    best = None
    for cs in sorted(stores, key=lambda c: c["distance_km"]):
        to_store = round(cs["distance_km"] * rate * q, 2)
        for r in avail:
            common = dict(quantity=q, total_cost=lot.get("total_cost"), transport_per_q=r["transport_cost_per_quintal"],
                          fee_pct=lot.get("market_fee_pct") or 0.0)
            for d in r["forecast_days"]:
                if d["day"] > life["cold_storage"]:
                    break
                sc = storage_planner.scenario(days=d["day"], price=d["modal_price"], low=None, high=None,
                                              storage_per_q_month=cs["rent_per_quintal_month"],
                                              loss_pct_per_30=cs["loss_pct_per_30_days"], **common)
                net = round(sc["net_revenue"] - to_store, 2)
                if best is None or net > best["net_revenue"]:
                    best = {"cold_storage": {k: cs[k] for k in ("id", "name", "district", "distance_km", "rent_per_quintal_month", "demo")},
                            "market": r["market"], "days": d["day"], "date": d["date"], "price_per_quintal": d["modal_price"],
                            "transport_to_storage": to_store, "storage_cost": sc["storage_cost"],
                            "transport_to_market": sc["transport_cost"], "market_fee": sc["market_fee"],
                            "net_revenue": net, "estimate": r.get("estimate_only", False)}
    if not best or best["net_revenue"] <= best_without["net_revenue"]:
        return None
    best.update({
        "shelf_life_days_without": ambient_days, "shelf_life_days_cold": int(life["cold_storage"]),
        "cold_temp_c": life["cold_temp_c"], "net_without": best_without["net_revenue"],
        "gain": round(best["net_revenue"] - best_without["net_revenue"], 2), "source": shelf_life.SOURCE,
    })
    return best
