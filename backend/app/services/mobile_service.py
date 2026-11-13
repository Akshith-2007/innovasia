"""Raithanna Android app support (ADR-030): farmer identification, lot views and advisory audio.

Farmers read the admin's lots (ADR-026) and, once signed in, may add more lots for themselves (ADR-042). Identification is a demo flow, not OTP:
the name AND mobile number must both match an admin-created lot. The reply carries one token per lot,
HMAC(MOBILE_LINK_SECRET, lot id + phone), which every later request must present, so knowing a phone
number alone does not open anyone's records. Mismatches return the same "not registered" error whether
or not the number exists.
"""

from __future__ import annotations

import hashlib
import hmac
import re
import time
from datetime import date
from threading import Lock
from typing import Any

import pandas as pd

from app.core.config import get_settings
from app.core.exceptions import AppError, InputRequiredError, NotConfiguredError, NotFoundError
from app.ml import features as F
from app.services import advisory_script as S
from app.services import data_service, lot_service, market_service, narration, tts

COMPARE_TTL_SECONDS = 1800  # also invalidated whenever the price table is rebuilt (ADR-038)
_compare_cache: dict[str, tuple[float, dict[str, Any], str]] = {}
_cache_lock = Lock()


class FarmerUnauthorized(AppError):
    status_code = 401
    code = "unauthorized"


class FarmerNotRegistered(AppError):
    status_code = 404
    code = "farmer_not_registered"


def phone_key(phone: str | None) -> str:
    """Last 10 digits, so '+91 98480 12345' and '9848012345' match."""
    return re.sub(r"\D", "", phone or "")[-10:]


def _name_key(name: str) -> str:
    return " ".join(name.casefold().split())


def _secret() -> bytes:
    s = get_settings().mobile_link_secret.strip()
    if not s:
        raise NotConfiguredError("MOBILE_LINK_SECRET is not configured in backend/.env.")
    return s.encode()


def lot_token(lot: dict[str, Any]) -> str:
    return hmac.new(_secret(), f"{lot['id']}:{phone_key(lot.get('phone'))}".encode(), hashlib.sha256).hexdigest()[:40]


def _summary(lot: dict[str, Any], lang: S.Language = "te") -> dict[str, Any]:
    return {
        "lot_id": lot["id"], "farmer_name": lot["farmer_name"], "village": lot.get("village"),
        "state": lot["state"], "district": lot.get("district"), "commodity": lot["commodity"],
        "crop_te": S.crop_name(lot["commodity"], "te"), "crop_en": S.crop_name(lot["commodity"], "en"),
        "quantity_quintals": lot["quantity_quintals"], "storage_option": lot.get("storage_option") or "sell_now",
        "mandi_count": len(lot["mandis"]), "created_at": lot["created_at"],
    }


def identify(name: str, phone: str) -> list[dict[str, Any]]:
    _secret()  # fail closed when the feature is not configured
    pk, nk = phone_key(phone), _name_key(name)
    if len(pk) != 10 or not nk:
        raise FarmerNotRegistered(S.not_registered("te"))
    lots = [lot for lot in lot_service.list_lots()
            if phone_key(lot.get("phone")) == pk and _name_key(lot["farmer_name"]) == nk]
    if not lots:
        raise FarmerNotRegistered(S.not_registered("te"))
    return [{**_summary(lot), "token": lot_token(lot)} for lot in lots]


def authorize(lot_id: str, token: str | None) -> dict[str, Any]:
    try:
        lot = lot_service.get_lot(lot_id)
    except NotFoundError as exc:
        raise FarmerUnauthorized("This lot is not available.") from exc
    if not token or not hmac.compare_digest(token, lot_token(lot)):
        raise FarmerUnauthorized("This lot is not available.")
    return lot


def _comparison(lot: dict[str, Any]) -> dict[str, Any]:
    version = _data_version()
    with _cache_lock:
        hit = _compare_cache.get(lot["id"])
    if hit and hit[2] == version and time.time() - hit[0] < COMPARE_TTL_SECONDS:
        return hit[1]
    c = lot_service.compare(lot["id"])
    with _cache_lock:
        _compare_cache[lot["id"]] = (time.time(), c, version)
    return c


def _data_version() -> str:
    """Changes when the price table is rebuilt or the model is retrained."""
    s = get_settings()
    p = s.market_prices_path
    cur = s.models_dir / "current.json"
    return f"{p.stat().st_mtime if p.exists() else 0}-{cur.stat().st_mtime if cur.exists() else 0}"


def _stored_latest(m: dict[str, Any]) -> dict[str, Any] | None:
    """Latest stored observation (with min/max) of the exact series the comparison used."""
    series = m.get("series")
    if not series:
        return None
    df = data_service.market_prices()
    mask = pd.Series(True, index=df.index)
    for k in F.SERIES_KEYS:
        mask &= df[k].fillna("").astype(str) == str(series.get(k) or "")
    rows = df[mask]
    if rows.empty:
        return None
    r = rows.sort_values("arrival_date").iloc[-1]
    num = lambda v: None if pd.isna(v) else float(v)  # noqa: E731
    return {"arrival_date": str(r["arrival_date"])[:10], "min_price": num(r["min_price"]),
            "max_price": num(r["max_price"]), "modal_price": float(r["modal_price"]),
            "price_unit": r.get("price_unit") or "INR/quintal", "source_kind": r.get("source_kind"),
            "live": False}


_view_cache: dict[str, tuple[int, dict[str, Any]]] = {}


def lot_view(lot: dict[str, Any]) -> dict[str, Any]:
    """Lot, its full comparison and the stored market snapshot per mandi. All numbers come from the backend.

    Cached together with the comparison (same lifetime), so repeated level requests skip the price-table scan.
    """
    cmp = _comparison(lot)
    with _cache_lock:
        hit = _view_cache.get(lot["id"])
    if hit and hit[0] == id(cmp):
        return hit[1]
    view = _build_view(lot, cmp)
    with _cache_lock:
        _view_cache[lot["id"]] = (id(cmp), view)
    return view


def _build_view(lot: dict[str, Any], cmp: dict[str, Any]) -> dict[str, Any]:
    market = {}
    for m in cmp["mandis"]:
        if not m["available"]:
            continue
        live = m.get("live_observation")
        if live:  # today's price published on data.gov.in
            market[m["market"]] = {"arrival_date": str(live["date"])[:10], "min_price": live.get("min_price"),
                                   "max_price": live.get("max_price"), "modal_price": live["modal_price"],
                                   "price_unit": "INR/quintal", "source_kind": "official", "live": True}
        elif (snap := _stored_latest(m)):
            market[m["market"]] = snap
    safe_lot = {k: v for k, v in lot.items() if k != "phone"}
    return {"lot": safe_lot, "summary": _summary(lot), "comparison": cmp, "market": market,
            "source": market_service.local_source().model_dump()}


def live_market(lot: dict[str, Any], market: str) -> dict[str, Any]:
    """Today's price for one of the lot's mandis from data.gov.in, or the stored one, always labelled."""
    if market not in {m["market"] for m in lot["mandis"]}:
        raise NotFoundError("That mandi is not part of this lot.")
    try:
        records, source, meta = market_service.latest_prices(lot["state"], None, market, lot["commodity"])
    except NotFoundError as exc:
        return {"records": [], "source": None, "meta": {"error": exc.message}}
    return {"records": records, "source": source.model_dump(), "meta": meta}


STAGES = ("greeting", "report", "goodbye")


def advisory(lot: dict[str, Any], stage: str, lang: str, with_audio: bool = True,
             market: str | None = None, offset: int = 0) -> dict[str, Any]:
    """Raithanna's words for one stage. Kannada/Hindi (ADR-040): built in English, then translated (numbers checked)."""
    target = lang
    lang = lang if lang in ("te", "en") else "en"
    crop = S.crop_name(lot["commodity"], lang)
    narration_info: dict[str, Any] = {"narration": "fixed", "note": "fixed wording"}
    segment: dict[str, Any] | None = None
    if stage == "greeting":
        script = S.greeting(crop, lang)
    elif stage == "goodbye":
        script = S.goodbye(lang)
    elif stage in ("summary", "market", "markets"):
        # Progressive delivery (ADR-038): short deterministic scripts from the backend figures, no Bedrock call.
        script, segment = _segment(lot, stage, lang, market, offset)
        narration_info = {"narration": "template", "note": "progressive level"}
    else:
        view = lot_view(lot)
        body = S.report_body(view, lang, today=date.today())
        narration_info = narration.narrate(body, lang, forbidden=[lot["farmer_name"]])
        script = f"{S.report_intro(lang)} {narration_info['script']}"
    if stage == "summary":
        current = (lot_view(lot)["comparison"].get("recommendation") or {}).get("market")
        reason = lot_service.recent_change_reason(lot["id"], lang, current)  # auto-call: say what changed (ADR-040)
        if reason:
            script = f"{reason} {script}"
    if target != lang:
        tr = narration.translate(script, target)
        script = tr["script"]
        narration_info = {**narration_info, "note": tr.get("note")}
        lang = target if tr.get("translated") else lang
    out: dict[str, Any] = {
        "stage": stage, "language": lang, "script": script, "crop": crop,
        "narration": narration_info["narration"], "narration_note": narration_info.get("note"),
        "audio": None, "tts_error": None, "segment": segment,
    }
    if with_audio:
        try:
            key, voice = tts.synthesize_cached(lot["id"], stage, lang, script)
            out["audio"] = {"key": key, "voice": voice, "format": "audio/mpeg",
                            "path": f"/mobile/lots/{lot['id']}/audio/{key}"}
        except AppError as exc:  # not configured, timeout, upstream error: text still shown, retry allowed
            out["tts_error"] = {"code": exc.code, "message": exc.message}
    return out


def _segment(lot: dict[str, Any], stage: str, lang: S.Language, market: str | None, offset: int) -> tuple[str, dict[str, Any]]:
    view = lot_view(lot)
    rows, missing = S.market_rows(view)
    focus = (view["comparison"].get("recommendation") or {}).get("market") or (rows[0]["name"] if rows else None)
    seg: dict[str, Any] = {"focus_market": focus, "market_count": len(rows) + len(missing), "next_offset": None, "markets": []}
    if stage == "summary":
        script, focus = S.level1(view, lang)
        seg.update(level=1, focus_market=focus)
    elif stage == "market":
        name = market or focus or ""
        script = S.level2(view, name, lang)
        seg.update(level=2, markets=[name])
    else:
        script, nxt, names = S.level3(view, max(0, offset), lang)
        seg.update(level=3, next_offset=nxt, markets=names)
    return script, seg


_warming: set[str] = set()


def prewarm(lot: dict[str, Any]) -> None:
    """Generate the level audio in the background so the farmer's button presses play at once (ADR-038).

    Audio is cached by script hash, so this is a no-op when nothing changed. Skipped when TTS is not configured.
    """
    import threading

    try:
        tts.provider()
    except AppError:
        return
    key = f"{lot['id']}:{_data_version()}"
    with _cache_lock:
        if key in _warming:
            return
        _warming.add(key)

    def run() -> None:
        for lang in ("te", "en", "kn", "hi"):
            try:
                advisory(lot, "greeting", lang)
                first = advisory(lot, "summary", lang)
                focus = (first.get("segment") or {}).get("focus_market")
                if focus:
                    advisory(lot, "market", lang, market=focus)
                offset: int | None = 0
                while offset is not None:
                    seg = advisory(lot, "markets", lang, offset=offset).get("segment") or {}
                    offset = seg.get("next_offset")
                advisory(lot, "goodbye", lang)
            except Exception:  # best effort; the request path generates on demand anyway
                pass

    threading.Thread(target=run, daemon=True).start()


def audio_file(key: str):
    if not re.fullmatch(r"[0-9a-f]{40}", key):
        raise NotFoundError("Unknown audio.")
    path = tts.audio_dir() / f"{key}.mp3"
    if not path.exists():
        raise NotFoundError("Audio not generated yet.")
    return path


# --- Farmer-added lots (ADR-042) ---------------------------------------------------------------------------------
# The farmer signs in with a lot the admin created; the app may then add more lots for the same farmer. Farmer
# details, transport fare and fee are copied from that lot. Mandis are those the model can forecast for the new crop
# in the farmer's state (ADR-032). A mandi already on the farmer's lots keeps its admin-entered distance; others get
# an ESTIMATED distance (median of the farmer's known distances, +15 km outside their district), always labelled.

ADD_STORAGE_OPTIONS = ("sell_now", "home_ambient", "zecc", "cold_storage")
MAX_NEW_LOT_MANDIS = 5
OTHER_DISTRICT_EXTRA_KM = 15


def _same_farmer(a: dict[str, Any], b: dict[str, Any]) -> bool:
    return phone_key(a.get("phone")) == phone_key(b.get("phone")) and _name_key(a["farmer_name"]) == _name_key(b["farmer_name"])


def farmer_lots(lot: dict[str, Any]) -> list[dict[str, Any]]:
    """Every lot of the signed-in farmer, each with its own token, for the app's lot drop-down."""
    return [{**_summary(x), "token": lot_token(x), "added_by": x.get("added_by", "admin")}
            for x in lot_service.list_lots() if _same_farmer(x, lot)]


def _known_distances(lot: dict[str, Any]) -> dict[str, float]:
    out: dict[str, float] = {}
    for x in lot_service.list_lots():
        if _same_farmer(x, lot):
            for m in x["mandis"]:
                if not m.get("distance_estimated"):
                    out.setdefault(m["market"].casefold(), m["distance_km"])
    return out


def _mandis_for(lot: dict[str, Any], crop: dict[str, Any]) -> list[dict[str, Any]]:
    known = _known_distances(lot)
    median = sorted(known.values())[len(known) // 2] if known else 25.0
    seen: set[str] = set()
    out: list[dict[str, Any]] = []
    for d in crop["districts"]:
        if d["state"].casefold() != lot["state"].casefold():
            continue
        for m in d["mandis"]:
            key = m["market"].casefold()
            if key in seen:
                continue
            seen.add(key)
            km = known.get(key)
            estimated = km is None
            if km is None:
                same = (m.get("district") or "").casefold() == (lot.get("district") or "").casefold()
                km = median + (0 if same else OTHER_DISTRICT_EXTRA_KM)
            out.append({"market": m["market"], "district": m.get("district"), "state": None,
                        "distance_km": round(km, 1), "distance_estimated": estimated})
    out.sort(key=lambda m: (m["distance_estimated"], m["distance_km"]))
    return out[:MAX_NEW_LOT_MANDIS]


def add_options(lot: dict[str, Any]) -> dict[str, Any]:
    """Crops the farmer may add (only those with forecastable mandis in their state) and the cooling choices."""
    crops = []
    for c in lot_service.lot_options()["commodities"]:
        mandis = _mandis_for(lot, c)
        if mandis:
            crops.append({"commodity": c["commodity"], "crop_te": S.crop_name(c["commodity"], "te"),
                          "crop_en": S.crop_name(c["commodity"], "en"), "mandis": mandis})
    return {"commodities": crops, "storage_options": list(ADD_STORAGE_OPTIONS)}


def add_farmer_lot(parent: dict[str, Any], commodity: str, quantity: float, storage_option: str) -> dict[str, Any]:
    if storage_option not in ADD_STORAGE_OPTIONS:
        raise InputRequiredError(f"Storage must be one of: {', '.join(ADD_STORAGE_OPTIONS)}.", {"field": "storage_option"})
    crop = next((c for c in add_options(parent)["commodities"] if c["commodity"].casefold() == commodity.casefold()), None)
    if not crop:
        raise InputRequiredError("No forecast is available for this crop near you.", {"field": "commodity"})
    keep = ("farmer_name", "phone", "village", "state", "district", "latitude", "longitude",
            "transport_rate_per_quintal_km", "market_fee_pct")
    data = {k: parent.get(k) for k in keep}
    data.update(commodity=crop["commodity"], quantity_quintals=quantity, storage_option=storage_option,
                total_cost=None, mandis=crop["mandis"], added_by="farmer_app", parent_lot_id=parent["id"])
    new = lot_service.add_lot(data)
    return {**_summary(new), "token": lot_token(new), "added_by": "farmer_app"}
