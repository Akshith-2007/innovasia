from fastapi import APIRouter
from pydantic import BaseModel, Field

from app.core.exceptions import InsufficientDataError
from app.ml import predictor
from app.schemas.common import Envelope, PredictRequest
from app.services import market_service, storage_planner

router = APIRouter(prefix="/decision", tags=["storage planner"])


class PlanRequest(BaseModel):
    state: str
    district: str | None = None
    market: str
    commodity: str
    variety: str | None = None
    grade: str | None = None
    quantity_quintals: float = Field(gt=0, le=100_000)
    total_cost: float | None = Field(None, ge=0, description="Total cost of production for this quantity (INR)")
    transport_cost_per_quintal: float | None = Field(None, ge=0, le=100_000)
    market_fee_pct: float | None = Field(None, ge=0, le=50, description="Commission + market fee, % of sale value")
    storage_option: str
    storage_cost_per_quintal_per_month: float | None = Field(None, ge=0, le=100_000)
    loss_pct_per_30_days: float | None = Field(None, ge=0, le=100)
    max_storage_days: int | None = Field(None, ge=0, le=730)


@router.get("/storage-options", response_model=Envelope[dict])
def storage_options(commodity: str):
    return Envelope(data=storage_planner.options_for(commodity))


@router.post("/forecast-horizons", response_model=Envelope[dict])
def forecast_horizons(req: PredictRequest):
    try:
        data = predictor.forecast_horizons(req.model_dump())
    except InsufficientDataError:
        # No trained forecast for this mandi (ADR-035): estimates from its own recent prices, labelled as such.
        data = _estimate_horizons(req.model_dump())
        if data is None:
            raise
    return Envelope(data=data, source=market_service.local_source())


def _estimate_horizons(query: dict) -> dict | None:
    from datetime import date, timedelta

    from app.services import lot_service

    recent = lot_service._recent_series(query)
    if not recent:
        return None
    series, prices, last = recent
    avg = round(sum(prices) / len(prices), 2)
    start = date.fromisoformat(last)
    return {
        "series": series,
        "latest_observation": {"date": last, "modal_price": prices[-1]},
        "horizons": [{
            "horizon_days": h, "available": True, "estimate": True, "modal_price": avg, "interval": None,
            "target_date_window": [str(start + timedelta(days=h)), str(start + timedelta(days=h + 3))],
            "basis": f"average of the last {len(prices)} recorded prices",
        } for h in (7, 14, 30)],
        "model_version": "estimate (recent average)",
        "data_cutoff": last,
        "estimate": True,
    }


@router.post("/plan", response_model=Envelope[dict])
def plan(req: PlanRequest):
    return Envelope(data=storage_planner.plan(req.model_dump()), source=market_service.local_source())


@router.post("/forecast-daily", response_model=Envelope[dict])
def forecast_daily(req: PredictRequest):
    """Prices for each of the next 7 days (ADR-037)."""
    return Envelope(data=predictor.daily_forecast(req.model_dump()), source=market_service.local_source())
