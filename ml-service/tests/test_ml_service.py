import os
import sys
from pathlib import Path

from fastapi.testclient import TestClient

os.environ["EUREKA_ENABLED"] = "false"
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.main import app  # noqa: E402

client = TestClient(app)


def test_health_and_prometheus_metrics():
    res = client.get("/health", headers={"X-Correlation-ID": "trace-health-123"})
    assert res.status_code == 200
    assert res.headers["X-Correlation-ID"] == "trace-health-123"
    body = res.json()
    assert body["status"] == "UP"
    assert body["provider"] == "CPUExecutionProvider"
    assert "onnx" in body["nlp_model"]

    m = client.get("/metrics")
    assert m.status_code == 200
    assert "ml_inference_requests_total" in m.text


def test_predict_pricing_surge_vs_early_bird():
    peak = client.post("/predict/pricing", json={
        "room_type": "SUITE",
        "base_price": 45000,
        "lead_time_days": 2,
        "stay_nights": 2,
        "guests": 2,
        "arrival_month": 12,
        "is_weekend": True,
        "occupancy_ratio": 0.94,
        "has_promo": False,
        "previous_cancellations": 0,
    })
    assert peak.status_code == 200
    p_data = peak.json()
    assert 0.75 <= p_data["multiplier"] <= 1.50
    assert p_data["final_price"] == round(45000 * p_data["multiplier"])
    assert len(p_data["top_features"]) == 3
    assert p_data["model_engine"] == "lightgbm-onnx-cpu"

    early = client.post("/predict/pricing", json={
        "room_type": "SUITE",
        "base_price": 45000,
        "lead_time_days": 120,
        "stay_nights": 6,
        "guests": 2,
        "arrival_month": 4,
        "is_weekend": False,
        "occupancy_ratio": 0.30,
        "has_promo": True,
        "previous_cancellations": 0,
    })
    assert early.status_code == 200
    assert p_data["multiplier"] > early.json()["multiplier"]


def test_predict_cancellation_risk_tiers():
    low = client.post("/predict/cancellation-risk", json={
        "room_type": "VILLA",
        "base_price": 55000,
        "lead_time_days": 3,
        "stay_nights": 2,
        "guests": 2,
        "arrival_month": 5,
        "is_weekend": True,
        "occupancy_ratio": 0.45,
        "has_promo": True,
        "previous_cancellations": 0,
    })
    high = client.post("/predict/cancellation-risk", json={
        "room_type": "DELUXE",
        "base_price": 18500,
        "lead_time_days": 260,
        "stay_nights": 7,
        "guests": 2,
        "arrival_month": 12,
        "is_weekend": False,
        "occupancy_ratio": 0.92,
        "has_promo": False,
        "previous_cancellations": 3,
    })
    assert low.status_code == 200
    assert high.status_code == 200
    assert high.json()["risk_score_pct"] > low.json()["risk_score_pct"]
    assert high.json()["risk_tier"] in ("MEDIUM", "HIGH")
    assert low.json()["risk_tier"] in ("LOW", "MEDIUM")


def test_analyze_review_aspects_and_spam():
    good = client.post("/analyze/review", json={
        "title": "Pristine oceanfront villa",
        "comment": "Spotless rooms, attentive concierge staff, breathtaking beach location, and outstanding value for the luxury amenities.",
    })
    assert good.status_code == 200
    g = good.json()
    assert g["is_spam"] is False
    assert g["cleanliness"] >= 3.5
    assert g["service"] >= 3.5
    assert g["overall_sentiment"] == "POSITIVE"

    spam = client.post("/analyze/review", json={
        "title": "FREE CRYPTO",
        "comment": "BUY CHEAP FOLLOWERS NOW!!! Visit http://promo-spam-deals.biz/win $$$ FREE GIFT CARD ACT NOW",
    })
    assert spam.status_code == 200
    assert spam.json()["is_spam"] is True
    assert spam.json()["spam_probability"] >= 0.5


def test_malformed_inputs_return_422():
    assert client.post("/predict/pricing", json={"base_price": -100, "occupancy_ratio": 2.5}).status_code == 422
    assert client.post("/predict/cancellation-risk", json={"lead_time_days": -5}).status_code == 422
    assert client.post("/analyze/review", json={"comment": ""}).status_code == 422
