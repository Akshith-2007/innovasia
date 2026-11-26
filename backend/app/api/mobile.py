"""Raithanna Android app endpoints (ADR-030). Read-only over admin-created lots; no farmer can create lots."""

from typing import Literal

from fastapi import APIRouter, Header
from fastapi.responses import FileResponse
from pydantic import BaseModel, Field

from app.schemas.common import Envelope
from app.services import lot_service, mobile_service

router = APIRouter(prefix="/mobile", tags=["raithanna mobile"])


class IdentifyRequest(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    phone: str = Field(min_length=10, max_length=20, pattern=r"^\+?[0-9 -]+$")


class AlertUpdate(BaseModel):
    status: Literal["ringing", "answered", "declined"]


class AdvisoryRequest(BaseModel):
    stage: Literal["greeting", "summary", "market", "markets", "report", "goodbye"]
    language: Literal["te", "en", "kn", "hi"] = "te"
    audio: bool = True
    market: str | None = Field(None, max_length=120, description="Level 2: which mandi")
    offset: int = Field(0, ge=0, le=1000, description="Level 3: first mandi of the next chunk")


@router.post("/identify", response_model=Envelope[list[dict]])
def identify(req: IdentifyRequest):
    """Demo identification (not OTP): name and number must both match an admin-created lot."""
    return Envelope(data=mobile_service.identify(req.name, req.phone),
                    meta={"verification": "none (demo identification, number not verified)"})


@router.get("/lots/{lot_id}", response_model=Envelope[dict])
def lot(lot_id: str, x_farmer_token: str | None = Header(None)):
    lot = mobile_service.authorize(lot_id, x_farmer_token)
    view = mobile_service.lot_view(lot)
    mobile_service.prewarm(lot)  # level audio ready before the farmer presses a button
    return Envelope(data=view)


@router.get("/lots/{lot_id}/market", response_model=Envelope[dict])
def market(lot_id: str, mandi: str, x_farmer_token: str | None = Header(None)):
    return Envelope(data=mobile_service.live_market(mobile_service.authorize(lot_id, x_farmer_token), mandi))


@router.post("/lots/{lot_id}/advisory", response_model=Envelope[dict])
def advisory(lot_id: str, req: AdvisoryRequest, x_farmer_token: str | None = Header(None)):
    lot = mobile_service.authorize(lot_id, x_farmer_token)
    return Envelope(data=mobile_service.advisory(lot, req.stage, req.language, req.audio, req.market, req.offset))


@router.get("/lots/{lot_id}/audio/{key}")
def audio(lot_id: str, key: str, x_farmer_token: str | None = Header(None)):
    mobile_service.authorize(lot_id, x_farmer_token)
    return FileResponse(mobile_service.audio_file(key), media_type="audio/mpeg",
                        headers={"Cache-Control": "private, max-age=86400"})


@router.get("/lots/{lot_id}/alert", response_model=Envelope[dict])
def alert(lot_id: str, x_farmer_token: str | None = Header(None)):
    """Polled by the app's background service: the admin's latest Raithanna alert for this lot, if any."""
    mobile_service.authorize(lot_id, x_farmer_token)
    return Envelope(data={"alert": lot_service.get_alert(lot_id)})


@router.post("/lots/{lot_id}/alert/{alert_id}", response_model=Envelope[dict])
def update_alert(lot_id: str, alert_id: str, req: AlertUpdate, x_farmer_token: str | None = Header(None)):
    mobile_service.authorize(lot_id, x_farmer_token)
    return Envelope(data=lot_service.update_alert(lot_id, alert_id, req.status))
