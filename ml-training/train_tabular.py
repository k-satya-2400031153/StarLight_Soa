"""Train LightGBM Cancellation Risk Classifier & Dynamic Price Multiplier Regressor,
export both to ONNX (CPU inference), verify parity, and write metrics.json.
"""

from __future__ import annotations

import json
import shutil
from datetime import datetime, timezone
from pathlib import Path

import lightgbm as lgb
import numpy as np
import onnxruntime as ort
from onnxmltools import convert_lightgbm
from onnxmltools.convert.common.data_types import FloatTensorType
from sklearn.metrics import (
    f1_score,
    mean_absolute_error,
    precision_score,
    r2_score,
    recall_score,
    roc_auc_score,
    root_mean_squared_error,
)
from sklearn.model_selection import train_test_split

from data_loader import TABULAR_FEATURES, load_booking_demand_data

ROOT = Path(__file__).resolve().parent
DATA_DIR = ROOT / "data"
ARTIFACTS_DIR = ROOT / "artifacts"
REPORTS_DIR = ROOT / "reports"
ML_SERVICE_MODELS_DIR = ROOT.parent / "ml-service" / "models"


def update_metrics_json(section_key: str, payload: dict) -> None:
    REPORTS_DIR.mkdir(parents=True, exist_ok=True)
    metrics_path = REPORTS_DIR / "metrics.json"
    existing = {}
    if metrics_path.exists():
        existing = json.loads(metrics_path.read_text(encoding="utf-8"))
    existing["generated_at_utc"] = datetime.now(timezone.utc).isoformat()
    existing[section_key] = payload
    metrics_path.write_text(json.dumps(existing, indent=2), encoding="utf-8")


def main() -> None:
    ARTIFACTS_DIR.mkdir(parents=True, exist_ok=True)
    ML_SERVICE_MODELS_DIR.mkdir(parents=True, exist_ok=True)

    df, data_source = load_booking_demand_data(DATA_DIR)
    X = df[TABULAR_FEATURES].to_numpy(dtype=np.float32)
    y_cancel = df["is_canceled"].to_numpy(dtype=np.int64)
    y_price = df["price_multiplier"].to_numpy(dtype=np.float32)

    X_train, X_test, yc_train, yc_test, yp_train, yp_test = train_test_split(
        X, y_cancel, y_price, test_size=0.2, random_state=42, stratify=y_cancel
    )

    pos_rate = float(yc_train.mean())
    scale_pos_weight = float((1.0 - pos_rate) / max(pos_rate, 1e-6))
    print(f"Training rows: {len(X_train)} | Test rows: {len(X_test)} | Cancel positive rate: {pos_rate:.3f} (scale_pos_weight={scale_pos_weight:.2f})")

    # 1. Cancellation Probability Classifier (imbalance-handled via scale_pos_weight)
    clf = lgb.LGBMClassifier(
        n_estimators=220,
        learning_rate=0.05,
        num_leaves=31,
        subsample=0.85,
        colsample_bytree=0.85,
        scale_pos_weight=scale_pos_weight,
        random_state=42,
        verbosity=-1,
    )
    clf.fit(X_train, yc_train)
    probs = clf.predict_proba(X_test)[:, 1]
    preds = (probs >= 0.5).astype(int)

    roc_auc = float(roc_auc_score(yc_test, probs))
    f1 = float(f1_score(yc_test, preds))
    precision = float(precision_score(yc_test, preds))
    recall = float(recall_score(yc_test, preds))
    print(f"[Cancellation Classifier] ROC-AUC={roc_auc:.4f} | F1={f1:.4f} | Precision={precision:.4f} | Recall={recall:.4f}")

    # 2. Dynamic Price Multiplier Regressor
    reg = lgb.LGBMRegressor(
        n_estimators=220,
        learning_rate=0.05,
        num_leaves=31,
        subsample=0.85,
        colsample_bytree=0.85,
        random_state=42,
        verbosity=-1,
    )
    reg.fit(X_train, yp_train)
    price_preds = reg.predict(X_test)
    rmse = float(root_mean_squared_error(yp_test, price_preds))
    mae = float(mean_absolute_error(yp_test, price_preds))
    r2 = float(r2_score(yp_test, price_preds))
    print(f"[Dynamic Pricing Regressor] RMSE={rmse:.4f} | MAE={mae:.4f} | R2={r2:.4f}")

    # 3. Export both models to ONNX (zipmap=False for clean [N,2] float32 tensor output)
    initial_type = [("float_input", FloatTensorType([None, len(TABULAR_FEATURES)]))]

    clf_onnx = convert_lightgbm(
        clf,
        initial_types=initial_type,
        target_opset=15,
        zipmap=False,
    )
    clf_path = ARTIFACTS_DIR / "cancellation_classifier.onnx"
    clf_path.write_bytes(clf_onnx.SerializeToString())

    reg_onnx = convert_lightgbm(
        reg,
        initial_types=initial_type,
        target_opset=15,
    )
    reg_path = ARTIFACTS_DIR / "pricing_regressor.onnx"
    reg_path.write_bytes(reg_onnx.SerializeToString())

    # 4. Verify ONNX Runtime CPU parity
    sample = X_test[:64]
    clf_sess = ort.InferenceSession(str(clf_path), providers=["CPUExecutionProvider"])
    onnx_probs = clf_sess.run(None, {"float_input": sample})[1][:, 1]
    clf_diff = float(np.max(np.abs(onnx_probs - clf.predict_proba(sample)[:, 1])))

    reg_sess = ort.InferenceSession(str(reg_path), providers=["CPUExecutionProvider"])
    onnx_prices = reg_sess.run(None, {"float_input": sample})[0].reshape(-1)
    reg_diff = float(np.max(np.abs(onnx_prices - reg.predict(sample))))
    print(f"[ONNX Parity] Classifier max_abs_diff={clf_diff:.6f} | Regressor max_abs_diff={reg_diff:.6f}")
    assert clf_diff < 1e-3, f"Classifier ONNX drift too high: {clf_diff}"
    assert reg_diff < 1e-3, f"Regressor ONNX drift too high: {reg_diff}"

    # 5. Persist feature schema + baseline stats for explainable top-contributing features in ml-service
    def norm_imp(model) -> dict[str, float]:
        raw_imp = model.feature_importances_.astype(float)
        total = max(float(raw_imp.sum()), 1.0)
        pairs = sorted(
            ((f, round(float(v / total), 4)) for f, v in zip(TABULAR_FEATURES, raw_imp)),
            key=lambda kv: kv[1],
            reverse=True,
        )
        return dict(pairs)

    clf_imp = norm_imp(clf)
    reg_imp = norm_imp(reg)

    schema = {
        "features": TABULAR_FEATURES,
        "feature_means": {f: round(float(X_train[:, i].mean()), 4) for i, f in enumerate(TABULAR_FEATURES)},
        "feature_stds": {f: round(float(max(X_train[:, i].std(), 1e-5)), 4) for i, f in enumerate(TABULAR_FEATURES)},
        "pricing_feature_importances": reg_imp,
        "cancellation_feature_importances": clf_imp,
        "data_source": data_source,
    }
    schema_path = ARTIFACTS_DIR / "feature_schema.json"
    schema_path.write_text(json.dumps(schema, indent=2), encoding="utf-8")

    # Copy artifacts to ml-service/models/
    for src in (clf_path, reg_path, schema_path):
        shutil.copy2(src, ML_SERVICE_MODELS_DIR / src.name)

    # Save native LightGBM models for latency benchmarking in benchmark.py
    clf.booster_.save_model(str(ARTIFACTS_DIR / "cancellation_lgb.txt"))
    reg.booster_.save_model(str(ARTIFACTS_DIR / "pricing_lgb.txt"))

    update_metrics_json("tabular", {
        "data_source": data_source,
        "train_rows": int(len(X_train)),
        "test_rows": int(len(X_test)),
        "cancellation_classifier": {
            "algorithm": "LightGBM (scale_pos_weight balanced)",
            "positive_class_rate": round(pos_rate, 4),
            "roc_auc": round(roc_auc, 4),
            "f1_score": round(f1, 4),
            "precision": round(precision, 4),
            "recall": round(recall, 4),
            "onnx_max_abs_diff": round(clf_diff, 6),
            "onnx_size_kb": round(clf_path.stat().st_size / 1024.0, 2),
            "top_feature_importances": clf_imp,
        },
        "dynamic_pricing_regressor": {
            "algorithm": "LightGBM Regressor",
            "rmse": round(rmse, 4),
            "mae": round(mae, 4),
            "r2_score": round(r2, 4),
            "onnx_max_abs_diff": round(reg_diff, 6),
            "onnx_size_kb": round(reg_path.stat().st_size / 1024.0, 2),
            "top_feature_importances": reg_imp,
        },
    })
    print(f"Saved tabular ONNX models to {ML_SERVICE_MODELS_DIR} and metrics to {REPORTS_DIR / 'metrics.json'}")


if __name__ == "__main__":
    main()
