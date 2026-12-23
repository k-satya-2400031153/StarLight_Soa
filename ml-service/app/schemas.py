from __future__ import annotations

from typing import List, Literal, Optional
from pydantic import BaseModel, Field


ROOM_TIER_MAP = {
    "DELUXE": 1,
    "SUITE": 2,
    "VILLA": 3,
    "PENTHOUSE": 4,
}


class FeatureContribution(BaseModel):
    feature: str
    impact: float = Field(..., description="Signed relative contribution score")
    label: str


class PricingRequest(BaseModel):
    room_type: str = Field(default="DELUXE", description="DELUXE | SUITE | VILLA | PENTHOUSE")
    base_price: float = Field(..., gt=0, le=5000000, description="Base nightly rate in INR")
    lead_time_days: int = Field(default=14, ge=0, le=730)
    stay_nights: int = Field(default=2, ge=1, le=90)
    guests: int = Field(default=2, ge=1, le=20)
    arrival_month: int = Field(default=6, ge=1, le=12)
    is_weekend: bool = Field(default=False)
    occupancy_ratio: float = Field(default=0.65, ge=0.0, le=1.0)
    has_promo: bool = Field(default=False)
    previous_cancellations: int = Field(default=0, ge=0, le=50)


class PricingResponse(BaseModel):
    multiplier: float
    base_price: float
    final_price: int
    reason_tag: str
    top_features: List[FeatureContribution]
    model_engine: str
    data_source: str
    latency_ms: float


class CancellationRiskRequest(BaseModel):
    room_type: str = Field(default="DELUXE")
    base_price: float = Field(default=18500.0, gt=0, le=5000000)
    lead_time_days: int = Field(..., ge=0, le=730)
    stay_nights: int = Field(default=2, ge=1, le=90)
    guests: int = Field(default=2, ge=1, le=20)
    arrival_month: int = Field(default=6, ge=1, le=12)
    is_weekend: bool = Field(default=False)
    occupancy_ratio: float = Field(default=0.65, ge=0.0, le=1.0)
    has_promo: bool = Field(default=False)
    previous_cancellations: int = Field(default=0, ge=0, le=50)


class CancellationRiskResponse(BaseModel):
    risk_score_pct: float = Field(..., ge=0.0, le=100.0)
    risk_tier: Literal["LOW", "MEDIUM", "HIGH"]
    top_factors: List[FeatureContribution]
    model_engine: str
    data_source: str
    latency_ms: float


class ReviewAnalyzeRequest(BaseModel):
    title: Optional[str] = Field(default="")
    comment: str = Field(..., min_length=2, max_length=4000)


class ReviewAnalyzeResponse(BaseModel):
    cleanliness: float = Field(..., ge=1.0, le=5.0)
    service: float = Field(..., ge=1.0, le=5.0)
    location: float = Field(..., ge=1.0, le=5.0)
    value: float = Field(..., ge=1.0, le=5.0)
    overall_sentiment: Literal["POSITIVE", "NEUTRAL", "NEGATIVE"]
    spam_probability: float = Field(..., ge=0.0, le=1.0)
    is_spam: bool
    model_engine: str
    latency_ms: float
