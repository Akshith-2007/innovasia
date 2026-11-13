"""Raithanna mobile endpoints (ADR-030). Series and lots are TEST VALUES in temp dirs; Bedrock/Azure are faked."""

import pandas as pd
import pytest
from fastapi.testclient import TestClient

from app.core.config import get_settings
from app.main import app
from app.ml import training
from app.services import advisory_script as S
from app.services import mobile_service, narration, tts
from tests.conftest import make_test_series

def legacy_mandi(lot_id):
    """Simulate a lot saved before ADR-032 that still lists a mandi without data."""
    from app.services import lot_service
    lots = lot_service._load()
    for x in lots:
        if x["id"] == lot_id:
            x["mandis"].append({"market": "Nowhere", "district": None, "state": None, "distance_km": 5})
    lot_service._save(lots)


ADM = {"X-Admin-Password": "admin-secret"}
LOT = {
    "farmer_name": "Test Farmer", "phone": "+91 98480 12345", "village": "Test Village", "state": "Test State",
    "commodity": "Onion", "quantity_quintals": 10, "total_cost": 15000, "transport_rate_per_quintal_km": 2,
    "market_fee_pct": 2, "storage_option": "home_ambient",
    "mandis": [{"market": "A", "distance_km": 10}, {"market": "B", "distance_km": 100},
               ],
}


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setenv("ADMIN_PASSWORD", "admin-secret")
    monkeypatch.setenv("LOT_COMMODITIES", "Onion")  # the TEST series crop
    monkeypatch.setenv("MOBILE_LINK_SECRET", "test-secret")
    get_settings.cache_clear()
    mobile_service._compare_cache.clear()
    s = get_settings()
    s.processed_dir.mkdir(parents=True)
    a = make_test_series(420, market="A", commodity="Onion")
    b = make_test_series(420, market="B", commodity="Onion")
    for col in ("modal_price", "min_price", "max_price"):
        b[col] += 100
    pd.concat([a, b]).to_parquet(s.market_prices_path, index=False)
    training.train(s.market_prices_path, s.models_dir, ("random_forest",))
    c = TestClient(app)
    r = c.post("/api/v1/admin/lots", json=LOT, headers=ADM)
    r.raise_for_status()
    legacy_mandi(r.json()["data"]["id"])
    return c


def _identify(c, name="Test Farmer", phone="9848012345"):
    return c.post("/api/v1/mobile/identify", json={"name": name, "phone": phone})


def _auth(c):
    lot = _identify(c).json()["data"][0]
    return lot["lot_id"], {"X-Farmer-Token": lot["token"]}


def test_identify_needs_name_and_phone(client):
    r = _identify(client, phone="+91-98480-12345").json()["data"]
    assert len(r) == 1 and r[0]["commodity"] == "Onion" and r[0]["crop_te"] == "ఉల్లిపాయ" and r[0]["token"]
    assert "phone" not in r[0]
    for name, phone in [("Someone Else", "9848012345"), ("Test Farmer", "9000000000")]:
        bad = _identify(client, name, phone)
        assert bad.status_code == 404 and bad.json()["error"]["code"] == "farmer_not_registered"
        assert bad.json()["error"]["message"] == S.not_registered("te")


def test_disabled_without_secret(client, monkeypatch):
    monkeypatch.setenv("MOBILE_LINK_SECRET", "")
    get_settings.cache_clear()
    assert _identify(client).json()["error"]["code"] == "not_configured"


def test_token_required_and_bound_to_lot(client):
    lot_id, h = _auth(client)
    assert client.get(f"/api/v1/mobile/lots/{lot_id}").status_code == 401
    assert client.get(f"/api/v1/mobile/lots/{lot_id}", headers={"X-Farmer-Token": "0" * 40}).status_code == 401
    other = client.post("/api/v1/admin/lots", json={**LOT, "phone": "9000000001"}, headers=ADM).json()["data"]
    assert client.get(f"/api/v1/mobile/lots/{other['id']}", headers=h).status_code == 401  # my token, their lot


def test_lot_view_uses_backend_figures(client):
    lot_id, h = _auth(client)
    v = client.get(f"/api/v1/mobile/lots/{lot_id}", headers=h).json()["data"]
    assert "phone" not in v["lot"]
    rows = {m["market"]: m for m in v["comparison"]["mandis"]}
    assert rows["Nowhere"]["available"] is False
    assert v["market"]["A"]["min_price"] is not None and v["market"]["A"]["live"] is False
    assert v["comparison"]["recommendation"]["market"] in {"A", "B"}


def test_greeting_report_goodbye(client):
    lot_id, h = _auth(client)
    post = lambda stage, lang="te": client.post(  # noqa: E731
        f"/api/v1/mobile/lots/{lot_id}/advisory", json={"stage": stage, "language": lang}, headers=h).json()["data"]
    g = post("greeting")
    assert g["script"].startswith("బాబాయ్... శుభోదయం! నేను రైతన్నను మాట్లాడుతున్నాను.")
    assert "మీ ఉల్లిపాయ పంట ధరలు" in g["script"] and "టమాటా" not in g["script"]
    assert "Test Farmer" not in g["script"]
    assert g["audio"] is None and g["tts_error"]["code"] == "not_configured"  # text still returned
    assert "Onion" in post("greeting", "en")["script"]

    r = post("report")
    v = client.get(f"/api/v1/mobile/lots/{lot_id}", headers=h).json()["data"]
    rec = v["comparison"]["recommendation"]
    assert r["script"].startswith(S.report_intro("te")) and r["narration"] == "template"
    assert S.money(rec["option"]["net_revenue"]) in r["script"]
    assert "Nowhere మండికి సరిపడా ధరల సమాచారం లేదు" in r["script"]
    assert "చివరి నిర్ణయం మీదే బాబాయ్" in r["script"] and "Test Farmer" not in r["script"]
    assert post("goodbye")["script"] == S.goodbye("te")


class FakeTts:
    name = "fake"

    def __init__(self):
        self.calls = 0

    def voice(self, lang):
        return f"fake-{lang}"

    def synthesize(self, text, lang):
        self.calls += 1
        return b"ID3-fake-mp3"


def test_tts_cached_and_served_with_token(client, monkeypatch):
    fake = FakeTts()
    monkeypatch.setattr(tts, "provider", lambda: fake)
    lot_id, h = _auth(client)
    body = {"stage": "greeting", "language": "te"}
    a1 = client.post(f"/api/v1/mobile/lots/{lot_id}/advisory", json=body, headers=h).json()["data"]["audio"]
    a2 = client.post(f"/api/v1/mobile/lots/{lot_id}/advisory", json=body, headers=h).json()["data"]["audio"]
    assert a1 == a2 and fake.calls == 1  # identical script is not synthesized twice
    assert client.get(f"/api/v1{a1['path']}").status_code == 401
    got = client.get(f"/api/v1{a1['path']}", headers=h)
    assert got.status_code == 200 and got.content == b"ID3-fake-mp3"


def test_tts_failure_keeps_text(client, monkeypatch):
    class Broken(FakeTts):
        def synthesize(self, text, lang):
            raise tts.TtsError("Azure Speech timed out.")
    monkeypatch.setattr(tts, "provider", lambda: Broken())
    lot_id, h = _auth(client)
    d = client.post(f"/api/v1/mobile/lots/{lot_id}/advisory", json={"stage": "goodbye"}, headers=h).json()["data"]
    assert d["script"] == S.goodbye("te") and d["audio"] is None and d["tts_error"]["code"] == "tts_failed"


TEMPLATE = "బాబాయ్, నీ దగ్గర 10 క్వింటాళ్ల ఉల్లిపాయ ఉంది. A మండిలో మిగిలేది 1,17,389 రూపాయలు."


def test_narration_validation():
    ok = "బాబాయ్, మీ దగ్గర 10 క్వింటాళ్ల ఉల్లిపాయ ఉంది కదా. A మండిలో 1,17,389 రూపాయలు మిగులుతాయి."
    assert narration.validate(TEMPLATE, ok, "te", ["Test Farmer"]) is None
    assert narration.validate(TEMPLATE, ok.replace("1,17,389", "1,20,000"), "te", []) == "numbers changed"
    assert narration.validate(TEMPLATE, ok + " ఇంకా 5 రూపాయలు.", "te", []) == "numbers changed"
    assert narration.validate(TEMPLATE, ok.replace("బాబాయ్", "Test Farmer"), "te", ["Test Farmer"]) is not None
    assert narration.validate(TEMPLATE, ok + " నువ్వు ఏమంటావో", "te", []) == "invites a spoken reply"


def test_narration_fallbacks(monkeypatch):
    monkeypatch.setenv("BEDROCK_MODEL_ID", "test-model")
    get_settings.cache_clear()
    good = "బాబాయ్, మీ దగ్గర 10 క్వింటాళ్ల ఉల్లిపాయ ఉంది. A మండిలో 1,17,389 రూపాయలు మిగులుతాయి."
    monkeypatch.setattr(narration, "_invoke", lambda *a: '```json\n{"script": "%s"}\n```' % good)
    r = narration.narrate(TEMPLATE, "te", [])
    assert r["narration"] == "bedrock" and r["script"] == good
    monkeypatch.setattr(narration, "_invoke", lambda *a: (_ for _ in ()).throw(AssertionError("cached, not called")))
    assert narration.narrate(TEMPLATE, "te", [])["script"] == good  # cached by template hash

    other = TEMPLATE + " B మండి 20 కిలోమీటర్లు."
    monkeypatch.setattr(narration, "_invoke", lambda *a: '{"script": "బాబాయ్, ధర 999 రూపాయలు అనుకుంటా."}')
    r = narration.narrate(other, "te", [])
    assert r["narration"] == "template" and r["script"] == other and "numbers changed" in r["note"]

    def boom(*a):
        raise ConnectionError("no network")
    monkeypatch.setattr(narration, "_invoke", boom)
    r = narration.narrate(other + " 7", "te", [])
    assert r["narration"] == "template" and "unavailable" in r["note"]


def test_formatting_helpers():
    assert S.money(117389.4) == "1,17,389" and S.money(999) == "999" and S.money(-2500) == "2,500"
    assert S.crop_name("Paddy (Dhan)(Common)", "te") == "వరి"
    assert S.crop_name("Paddy (Dhan)(Common)", "en") == "Paddy"
    assert S.crop_name("Dragon Fruit", "te") == "Dragon Fruit"  # unknown crop keeps its name
    assert mobile_service.phone_key("+91 98480-12345") == "9848012345"


def test_provider_selection(monkeypatch):
    def pick(**env):
        for k in ("TTS_PROVIDER", "AZURE_SPEECH_KEY", "AZURE_SPEECH_REGION"):
            monkeypatch.setenv(k, env.get(k, ""))
        get_settings.cache_clear()
        return tts.provider()

    assert pick(TTS_PROVIDER="auto").name == "edge"  # no key: free Edge voices
    assert pick(TTS_PROVIDER="auto", AZURE_SPEECH_KEY="k", AZURE_SPEECH_REGION="centralindia").name == "azure"  # key wins
    assert pick(TTS_PROVIDER="edge", AZURE_SPEECH_KEY="k", AZURE_SPEECH_REGION="r").name == "edge"
    for env in ({"TTS_PROVIDER": "none"}, {"TTS_PROVIDER": "azure"}):
        with pytest.raises(Exception) as e:
            pick(**env)
        assert getattr(e.value, "code", "") == "not_configured"


def test_cache_key_differs_by_provider():
    assert tts.audio_key("lot", "greeting", "te", "edge:v", "x") != tts.audio_key("lot", "greeting", "te", "azure:v", "x")


def test_raithanna_alert_flow(client):
    lot_id, h = _auth(client)
    a = f"/api/v1/mobile/lots/{lot_id}/alert"
    assert client.get(a).status_code == 401  # needs the farmer token
    assert client.get(a, headers=h).json()["data"]["alert"] is None
    sent = client.post(f"/api/v1/admin/lots/{lot_id}/alert", headers=ADM).json()["data"]
    assert sent["status"] == "pending"
    assert client.post(f"/api/v1/admin/lots/{lot_id}/alert").status_code == 401  # admin only
    got = client.get(a, headers=h).json()["data"]["alert"]
    assert got["id"] == sent["id"]
    assert client.post(f"{a}/{sent['id']}", json={"status": "ringing"}, headers=h).json()["data"]["status"] == "ringing"
    assert client.post(f"{a}/{sent['id']}", json={"status": "answered"}, headers=h).json()["data"]["status"] == "answered"
    assert client.post(f"{a}/{sent['id']}", json={"status": "declined"}, headers=h).json()["data"]["status"] == "answered"
    assert client.post(f"{a}/wrongid", json={"status": "ringing"}, headers=h).status_code == 404
    listed = client.get("/api/v1/admin/lots", headers=ADM).json()["data"][0]
    assert listed["alert"]["status"] == "answered"


def test_alert_expires(client, monkeypatch):
    from datetime import datetime, timedelta, timezone

    from app.services import lot_service
    lot_id, h = _auth(client)
    client.post(f"/api/v1/admin/lots/{lot_id}/alert", headers=ADM)
    old = (datetime.now(timezone.utc) - timedelta(minutes=lot_service.ALERT_TTL_MINUTES + 1)).isoformat()
    alerts = lot_service._load_alerts(); alerts[lot_id]["created_at"] = old; lot_service._save_alerts(alerts)
    assert client.get(f"/api/v1/mobile/lots/{lot_id}/alert", headers=h).json()["data"]["alert"]["status"] == "expired"


def test_progressive_levels(client):
    lot_id, h = _auth(client)
    post = lambda **b: client.post(f"/api/v1/mobile/lots/{lot_id}/advisory", json={"language": "te", **b}, headers=h).json()["data"]  # noqa: E731
    s = post(stage="summary")
    assert s["segment"]["level"] == 1 and s["segment"]["focus_market"] in {"A", "B"}
    assert "ఒకటి" in s["script"] and "మూడు" in s["script"]  # spoken button menu
    m = post(stage="market", market="A")
    assert m["segment"]["level"] == 2 and "క్వింటాల్" in m["script"] and "A మార్కెట్‌లో" in m["script"]
    first = post(stage="markets", offset=0)["segment"]
    assert first["level"] == 3 and len(first["markets"]) == 2 and first["next_offset"] is None  # 2 mandis fit one chunk
    allm = post(stage="markets", offset=0)
    assert "Nowhere" in allm["script"]  # mandi without data is named, not dropped


def test_auto_call_on_change(client, monkeypatch):
    import json

    from app.services import lot_service
    monkeypatch.setenv("AUTO_CALL_COMMODITIES", "Onion")
    get_settings.cache_clear()
    lot_id, h = _auth(client)
    first = client.post("/api/v1/admin/lots/auto-call/check", headers=ADM).json()["data"]
    assert first[0]["status"] == "baseline recorded"
    assert client.post("/api/v1/admin/lots/auto-call/check", headers=ADM).json()["data"][0]["status"] == "no change"
    # Simulate that the previous check had a different best mandi.
    p = lot_service._watch_path()
    w = json.loads(p.read_text()); w[lot_id]["market"] = "Somewhere else"; p.write_text(json.dumps(w))
    assert client.post("/api/v1/admin/lots/auto-call/check", headers=ADM).json()["data"][0]["status"] == "called"
    alert = client.get(f"/api/v1/mobile/lots/{lot_id}/alert", headers=h).json()["data"]["alert"]
    assert alert["status"] == "pending" and alert["source"] == "auto"
    s = client.post(f"/api/v1/mobile/lots/{lot_id}/advisory", json={"stage": "summary", "language": "te"}, headers=h).json()["data"]
    assert s["script"].startswith("బాబాయ్, ధరల్లో మార్పు వచ్చింది")
    # Not called again within the hour even if it changes again.
    w = json.loads(p.read_text()); w[lot_id]["market"] = "Another"; p.write_text(json.dumps(w))
    assert "already called" in client.post("/api/v1/admin/lots/auto-call/check", headers=ADM).json()["data"][0]["status"]


def test_other_crops_never_auto_called(client, monkeypatch):
    monkeypatch.setenv("AUTO_CALL_COMMODITIES", "Tomato")
    get_settings.cache_clear()
    assert client.post("/api/v1/admin/lots/auto-call/check", headers=ADM).json()["data"] == []


def test_kannada_hindi_fall_back_to_english_without_bedrock(client):
    lot_id, h = _auth(client)
    d = client.post(f"/api/v1/mobile/lots/{lot_id}/advisory", json={"stage": "greeting", "language": "kn"}, headers=h).json()["data"]
    assert d["language"] == "en" and d["script"].startswith("Good morning, Babai")  # never a broken translation


def test_cold_storage_suggestion_for_no_cooling(client):
    from app.services import lot_service, shelf_life
    monkey_life = {"home_ambient": 1, "zecc": 3, "cold_storage": 21, "cold_temp_c": 2}
    shelf_life.SHELF_LIFE["onion"] = monkey_life  # TEST VALUE: make Onion perishable for this test
    try:
        client.post("/api/v1/admin/cold-storages", json={"name": "Test Cold Store", "state": "Test State", "distance_km": 1,
                                                         "rent_per_quintal_month": 0, "loss_pct_per_30_days": 0}, headers=ADM)
        lot = client.post("/api/v1/admin/lots", json={**LOT, "phone": "9000000002", "storage_option": "home_ambient"}, headers=ADM).json()["data"]
        c = lot_service.compare(lot["id"])
        s = c["cold_storage_suggestion"]
        # Only suggested if it leaves more money than the best option without cooling (which stops at 1 day).
        if s:
            assert s["gain"] > 0 and s["shelf_life_days_without"] == 1 and s["shelf_life_days_cold"] == 21
            assert s["net_revenue"] == pytest.approx(s["net_without"] + s["gain"])
        assert all(o["days"] <= 1 for m in c["mandis"] if m["available"] for o in m["options"])  # shelf life respected
    finally:
        shelf_life.SHELF_LIFE.pop("onion", None)


def test_farmer_adds_lot_in_app(client):
    lot_id, h = _auth(client)
    r = client.get(f"/api/v1/mobile/lots/{lot_id}/farmer", headers=h)
    assert r.status_code == 200
    body = r.json()["data"]
    assert [x["lot_id"] for x in body["lots"]] == [lot_id]
    crop = body["add_options"]["commodities"][0]
    assert crop["commodity"] == "Onion"
    # Mandis already on the farmer's lot keep the admin's distance; nothing is marked estimated here.
    assert {m["market"]: m["distance_km"] for m in crop["mandis"]} == {"A": 10, "B": 100}
    assert not any(m["distance_estimated"] for m in crop["mandis"])

    new = client.post(f"/api/v1/mobile/lots/{lot_id}/new-lot", headers=h,
                      json={"commodity": "Onion", "quantity_quintals": 4, "storage_option": "sell_now"})
    assert new.status_code == 201, new.text
    n = new.json()["data"]
    assert n["quantity_quintals"] == 4 and n["token"] and n["added_by"] == "farmer_app"
    # The new lot opens with its own token only, and identify now returns both lots.
    assert client.get(f"/api/v1/mobile/lots/{n['lot_id']}", headers=h).status_code == 401
    assert client.get(f"/api/v1/mobile/lots/{n['lot_id']}", headers={"X-Farmer-Token": n["token"]}).status_code == 200
    assert len(_identify(client).json()["data"]) == 2
    # Unknown crops and storage ids are refused, and a token is required.
    assert client.post(f"/api/v1/mobile/lots/{lot_id}/new-lot", headers=h,
                       json={"commodity": "Gold", "quantity_quintals": 1}).status_code == 422
    assert client.post(f"/api/v1/mobile/lots/{lot_id}/new-lot", headers=h,
                       json={"commodity": "Onion", "quantity_quintals": 1, "storage_option": "freezer"}).status_code == 422
    assert client.post(f"/api/v1/mobile/lots/{lot_id}/new-lot",
                       json={"commodity": "Onion", "quantity_quintals": 1}).status_code == 401


def test_cold_storage_register(client):
    rows = client.get("/api/v1/admin/cold-storages", headers=ADM).json()["data"]
    assert rows and all(r["name"].startswith("Demo ") for r in rows)  # demo entries are clearly named
    new = client.post("/api/v1/admin/cold-storages", json={"name": "Real Store", "state": "Test State", "distance_km": 5,
                                                            "rent_per_quintal_month": 90}, headers=ADM).json()["data"]
    assert client.delete(f"/api/v1/admin/cold-storages/{new['id']}", headers=ADM).status_code == 200
