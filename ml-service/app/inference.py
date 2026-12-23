"""CPU-only ONNX Runtime inference engine for StarLight ML Service.

Loads exported LightGBM ONNX models (Dynamic Pricing + Cancellation Risk) and
auto-selects DistilBERT INT8/FP32 ONNX (via fast Rust `tokenizers`) or the
compact TF-IDF ONNX fallback when large transformer weights are absent.
"""

from __future__ import annotations

import json
import math
import time
from pathlib import Path
from typing import Any, Dict, List, Tuple

import numpy as np
import onnxruntime as ort
from tokenizers import Tokenizer

from .schemas import (
    ROOM_TIER_MAP,
    CancellationRiskRequest,
    FeatureContribution,
    PricingRequest,
)

FEATURE_LABELS = {
    "lead_time_days": "Booking Lead Time",
    "stay_nights": "Length of Stay",
    "guests": "Guest Count",
    "arrival_month": "Seasonal Demand",
    "is_weekend": "Weekend Premium",
    "occupancy_ratio": "Property Occupancy",
    "room_tier": "Room Category Tier",
    "base_price_inr": "Base Nightly Rate",
    "has_promo": "Promo Code Applied",
    "previous_cancellations": "Guest Cancellation History",
}


class ONNXModelEngine:
    def __init__(self, models_dir: Path | None = None):
        self.models_dir = models_dir or (Path(__file__).resolve().parent.parent / "models")
        self.schema: Dict[str, Any] = {}
        self.pricing_sess: ort.InferenceSession | None = None
        self.cancel_sess: ort.InferenceSession | None = None

        self.nlp_mode: str = "unloaded"
        self.nlp_sess: ort.InferenceSession | None = None
        self.nlp_tokenizer: Tokenizer | None = None
        self.lite_aspect_sess: ort.InferenceSession | None = None
        self.lite_spam_sess: ort.InferenceSession | None = None

        self._load_models()

    def _session_opts(self) -> ort.SessionOptions:
        opts = ort.SessionOptions()
        opts.intra_op_num_threads = 2
        opts.inter_op_num_threads = 1
        opts.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
        return opts

    def _load_models(self) -> None:
        schema_path = self.models_dir / "feature_schema.json"
        if not schema_path.exists():
            raise RuntimeError(f"Missing feature_schema.json in {self.models_dir}")
        self.schema = json.loads(schema_path.read_text(encoding="utf-8"))

        opts = self._session_opts()
        pricing_path = self.models_dir / "pricing_regressor.onnx"
        cancel_path = self.models_dir / "cancellation_classifier.onnx"
        if not pricing_path.exists() or not cancel_path.exists():
            raise RuntimeError(f"Missing tabular ONNX models in {self.models_dir}")

        self.pricing_sess = ort.InferenceSession(str(pricing_path), sess_options=opts, providers=["CPUExecutionProvider"])
        self.cancel_sess = ort.InferenceSession(str(cancel_path), sess_options=opts, providers=["CPUExecutionProvider"])

        # Prefer quantized DistilBERT INT8 -> DistilBERT FP32 -> compact TF-IDF ONNX fallback
        tok_path = self.models_dir / "tokenizer" / "tokenizer.json"
        int8_path = self.models_dir / "review_aspect_int8.onnx"
        fp32_path = self.models_dir / "review_aspect_fp32.onnx"
        lite_asp_path = self.models_dir / "review_aspect_lite.onnx"
        lite_spam_path = self.models_dir / "review_spam_lite.onnx"

        if tok_path.exists() and (int8_path.exists() or fp32_path.exists()):
            chosen = int8_path if int8_path.exists() else fp32_path
            self.nlp_tokenizer = Tokenizer.from_file(str(tok_path))
            self.nlp_tokenizer.enable_truncation(max_length=128)
            self.nlp_tokenizer.enable_padding(length=128, pad_id=0, pad_token="[PAD]")
            self.nlp_sess = ort.InferenceSession(str(chosen), sess_options=opts, providers=["CPUExecutionProvider"])
            self.nlp_mode = "distilbert-onnx-int8-cpu" if chosen == int8_path else "distilbert-onnx-fp32-cpu"
        elif lite_asp_path.exists() and lite_spam_path.exists():
            self.lite_aspect_sess = ort.InferenceSession(str(lite_asp_path), sess_options=opts, providers=["CPUExecutionProvider"])
            self.lite_spam_sess = ort.InferenceSession(str(lite_spam_path), sess_options=opts, providers=["CPUExecutionProvider"])
            self.nlp_mode = "tfidf-onnx-lite-cpu"
        else:
            raise RuntimeError(f"No NLP ONNX review model found in {self.models_dir}")

    def health_info(self) -> Dict[str, Any]:
        return {
            "status": "UP",
            "provider": "CPUExecutionProvider",
            "tabular_models": {
                "pricing": "lightgbm-onnx-cpu" if self.pricing_sess else "missing",
                "cancellation_risk": "lightgbm-onnx-cpu" if self.cancel_sess else "missing",
            },
            "nlp_model": self.nlp_mode,
            "data_source": self.schema.get("data_source", "UNKNOWN"),
        }

    def _build_feature_vector(self, req: PricingRequest | CancellationRiskRequest) -> Tuple[np.ndarray, Dict[str, float]]:
        tier = float(ROOM_TIER_MAP.get(req.room_type.strip().upper(), 1))
        values = {
            "lead_time_days": float(req.lead_time_days),
            "stay_nights": float(req.stay_nights),
            "guests": float(req.guests),
            "arrival_month": float(req.arrival_month),
            "is_weekend": 1.0 if req.is_weekend else 0.0,
            "occupancy_ratio": float(req.occupancy_ratio),
            "room_tier": tier,
            "base_price_inr": float(req.base_price),
            "has_promo": 1.0 if req.has_promo else 0.0,
            "previous_cancellations": float(req.previous_cancellations),
        }
        ordered = [values[f] for f in self.schema["features"]]
        return np.array([ordered], dtype=np.float32), values

    def _top_contributions(self, values: Dict[str, float], importance_key: str, top_k: int = 3) -> List[FeatureContribution]:
        means = self.schema.get("feature_means", {})
        stds = self.schema.get("feature_stds", {})
        imps = self.schema.get(importance_key, {})
        scored = []
        for feat, val in values.items():
            z = (val - float(means.get(feat, 0.0))) / max(float(stds.get(feat, 1.0)), 1e-5)
            impact = float(imps.get(feat, 0.0)) * float(np.clip(z, -2.5, 2.5))
            scored.append((abs(impact), feat, round(impact, 4)))
        scored.sort(key=lambda item: item[0], reverse=True)
        return [
            FeatureContribution(feature=f, impact=imp, label=FEATURE_LABELS.get(f, f))
            for _, f, imp in scored[:top_k]
        ]

    def _pricing_reason_tag(self, req: PricingRequest, multiplier: float) -> str:
        if req.occupancy_ratio >= 0.80 and multiplier >= 1.12:
            return "PEAK_DEMAND_SURGE"
        if req.lead_time_days <= 5 and multiplier >= 1.08:
            return "LAST_MINUTE_PREMIUM"
        if req.is_weekend and multiplier >= 1.05:
            return "WEEKEND_DEMAND"
        if req.lead_time_days >= 45 and multiplier <= 0.97:
            return "EARLY_BIRD_VALUE"
        if multiplier <= 0.96:
            return "OFF_PEAK_VALUE"
        return "STANDARD_DYNAMIC_RATE"

    def predict_pricing(self, req: PricingRequest) -> Dict[str, Any]:
        t0 = time.perf_counter()
        vec, values = self._build_feature_vector(req)
        raw_mult = float(self.pricing_sess.run(None, {"float_input": vec})[0].reshape(-1)[0])
        multiplier = round(float(np.clip(raw_mult, 0.75, 1.50)), 3)
        final_price = int(round(req.base_price * multiplier))
        latency_ms = round((time.perf_counter() - t0) * 1000.0, 3)

        return {
            "multiplier": multiplier,
            "base_price": req.base_price,
            "final_price": final_price,
            "reason_tag": self._pricing_reason_tag(req, multiplier),
            "top_features": self._top_contributions(values, "pricing_feature_importances", top_k=3),
            "model_engine": "lightgbm-onnx-cpu",
            "data_source": self.schema.get("data_source", "UNKNOWN"),
            "latency_ms": latency_ms,
        }

    def predict_cancellation_risk(self, req: CancellationRiskRequest) -> Dict[str, Any]:
        t0 = time.perf_counter()
        vec, values = self._build_feature_vector(req)
        probs = self.cancel_sess.run(None, {"float_input": vec})[1]
        prob = float(np.clip(probs[0, 1], 0.0, 1.0))
        risk_pct = round(prob * 100.0, 1)
        if risk_pct >= 65.0:
            tier = "HIGH"
        elif risk_pct >= 35.0:
            tier = "MEDIUM"
        else:
            tier = "LOW"
        latency_ms = round((time.perf_counter() - t0) * 1000.0, 3)

        return {
            "risk_score_pct": risk_pct,
            "risk_tier": tier,
            "top_factors": self._top_contributions(values, "cancellation_feature_importances", top_k=3),
            "model_engine": "lightgbm-onnx-cpu",
            "data_source": self.schema.get("data_source", "UNKNOWN"),
            "latency_ms": latency_ms,
        }

    def analyze_review(self, title: str, comment: str) -> Dict[str, Any]:
        t0 = time.perf_counter()
        combined = f"{(title or '').strip()}. {comment.strip()}".strip(". ")

        if self.nlp_sess is not None and self.nlp_tokenizer is not None:
            enc = self.nlp_tokenizer.encode(combined)
            ids = np.array([enc.ids], dtype=np.int64)
            mask = np.array([enc.attention_mask], dtype=np.int64)
            out = self.nlp_sess.run(None, {"input_ids": ids, "attention_mask": mask})[0][0]
            aspects = np.clip(out[:4], 1.0, 5.0)
            spam_prob = 1.0 / (1.0 + math.exp(-float(np.clip(out[4], -20.0, 20.0))))
        else:
            str_in = np.array([[combined]], dtype=object)
            aspects = np.clip(self.lite_aspect_sess.run(None, {"string_input": str_in})[0][0], 1.0, 5.0)
            spam_prob = float(np.clip(self.lite_spam_sess.run(None, {"string_input": str_in})[1][0, 1], 0.0, 1.0))

        cleanliness, service, location, value = [round(float(x), 2) for x in aspects]
        avg_score = (cleanliness + service + location + value) / 4.0
        if avg_score >= 3.8:
            sentiment = "POSITIVE"
        elif avg_score >= 2.7:
            sentiment = "NEUTRAL"
        else:
            sentiment = "NEGATIVE"

        latency_ms = round((time.perf_counter() - t0) * 1000.0, 3)
        return {
            "cleanliness": cleanliness,
            "service": service,
            "location": location,
            "value": value,
            "overall_sentiment": sentiment,
            "spam_probability": round(spam_prob, 4),
            "is_spam": spam_prob >= 0.5,
            "model_engine": self.nlp_mode,
            "latency_ms": latency_ms,
        }
