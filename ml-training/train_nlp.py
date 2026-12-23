"""Fine-tune distilbert-base-uncased with PyTorch FP16 mixed precision on RTX 4050 (<5GB VRAM)
for Aspect-Based Guest Review Analysis (Cleanliness, Service, Location, Value + Spam Flag),
export to FP32 and INT8-quantized ONNX, and also export a compact TF-IDF ONNX fallback for CI.
"""

from __future__ import annotations

import json
import shutil
from datetime import datetime, timezone
from pathlib import Path

import numpy as np
import onnxruntime as ort
import torch
import torch.nn as nn
from onnxruntime.quantization import QuantType, quantize_dynamic
from skl2onnx import convert_sklearn
from skl2onnx.common.data_types import StringTensorType
from sklearn.feature_extraction.text import TfidfVectorizer
from sklearn.linear_model import LogisticRegression, Ridge
from sklearn.metrics import f1_score, mean_absolute_error, roc_auc_score, root_mean_squared_error
from sklearn.model_selection import train_test_split
from sklearn.pipeline import Pipeline
from torch.utils.data import DataLoader, Dataset
from transformers import AutoModel, AutoTokenizer

from data_loader import load_reviews_data

ROOT = Path(__file__).resolve().parent
DATA_DIR = ROOT / "data"
ARTIFACTS_DIR = ROOT / "artifacts"
REPORTS_DIR = ROOT / "reports"
ML_SERVICE_MODELS_DIR = ROOT.parent / "ml-service" / "models"

MODEL_NAME = "distilbert-base-uncased"
ASPECTS = ["cleanliness", "service", "location", "value"]
MAX_LEN = 128
BATCH_SIZE = 16
EPOCHS = 3
LR = 3e-5


class ReviewDataset(Dataset):
    def __init__(self, texts, aspects, spam, tokenizer):
        self.enc = tokenizer(
            list(texts),
            truncation=True,
            padding="max_length",
            max_length=MAX_LEN,
            return_tensors="pt",
        )
        self.aspects = torch.tensor(aspects, dtype=torch.float32)
        self.spam = torch.tensor(spam, dtype=torch.float32)

    def __len__(self):
        return len(self.spam)

    def __getitem__(self, idx):
        return {
            "input_ids": self.enc["input_ids"][idx],
            "attention_mask": self.enc["attention_mask"][idx],
            "aspects": self.aspects[idx],
            "spam": self.spam[idx],
        }


class ReviewAspectMultiHeadModel(nn.Module):
    """DistilBERT encoder with unified 5-dim head: 4 bounded aspect scores [1..5] + 1 spam logit."""

    def __init__(self, model_name: str = MODEL_NAME):
        super().__init__()
        self.encoder = AutoModel.from_pretrained(model_name)
        hidden = self.encoder.config.hidden_size
        self.dropout = nn.Dropout(0.2)
        self.head = nn.Linear(hidden, 5)

    def forward(self, input_ids: torch.Tensor, attention_mask: torch.Tensor) -> torch.Tensor:
        out = self.encoder(input_ids=input_ids, attention_mask=attention_mask)
        mask = attention_mask.unsqueeze(-1).float()
        pooled = (out.last_hidden_state * mask).sum(dim=1) / mask.sum(dim=1).clamp(min=1e-6)
        raw = self.head(self.dropout(pooled))
        aspects = 1.0 + 4.0 * torch.sigmoid(raw[:, :4])
        spam_logit = raw[:, 4:5]
        return torch.cat([aspects, spam_logit], dim=1)


def update_metrics_json(section_key: str, payload: dict) -> None:
    REPORTS_DIR.mkdir(parents=True, exist_ok=True)
    metrics_path = REPORTS_DIR / "metrics.json"
    existing = json.loads(metrics_path.read_text(encoding="utf-8")) if metrics_path.exists() else {}
    existing["generated_at_utc"] = datetime.now(timezone.utc).isoformat()
    existing[section_key] = payload
    metrics_path.write_text(json.dumps(existing, indent=2), encoding="utf-8")


def train_and_export_lite_onnx(train_df, val_df) -> dict:
    """Compact (<2 MB) real ONNX fallback models trained on the exact same split for lightweight Git/CI runs."""
    X_tr = train_df["text"].to_numpy().reshape(-1, 1)
    X_va = val_df["text"].to_numpy().reshape(-1, 1)

    aspect_pipe = Pipeline([
        ("tfidf", TfidfVectorizer(max_features=3500, ngram_range=(1, 2))),
        ("ridge", Ridge(alpha=1.5)),
    ])
    aspect_pipe.fit(train_df["text"], train_df[ASPECTS].to_numpy(dtype=np.float32))
    aspect_preds = np.clip(aspect_pipe.predict(val_df["text"]), 1.0, 5.0)
    lite_mae = float(mean_absolute_error(val_df[ASPECTS].to_numpy(), aspect_preds))

    spam_pipe = Pipeline([
        ("tfidf", TfidfVectorizer(max_features=2500, ngram_range=(1, 2))),
        ("clf", LogisticRegression(class_weight="balanced", max_iter=500)),
    ])
    spam_pipe.fit(train_df["text"], train_df["is_spam"].to_numpy(dtype=np.int64))
    spam_probs = spam_pipe.predict_proba(val_df["text"])[:, 1]
    lite_spam_f1 = float(f1_score(val_df["is_spam"], (spam_probs >= 0.5).astype(int)))

    asp_onnx = convert_sklearn(aspect_pipe, initial_types=[("string_input", StringTensorType([None, 1]))], target_opset=15)
    spam_onnx = convert_sklearn(
        spam_pipe,
        initial_types=[("string_input", StringTensorType([None, 1]))],
        target_opset=15,
        options={id(spam_pipe.named_steps["clf"]): {"zipmap": False}},
    )

    asp_path = ML_SERVICE_MODELS_DIR / "review_aspect_lite.onnx"
    spam_path = ML_SERVICE_MODELS_DIR / "review_spam_lite.onnx"
    asp_path.write_bytes(asp_onnx.SerializeToString())
    spam_path.write_bytes(spam_onnx.SerializeToString())

    # Sanity-check ONNX CPU execution
    s1 = ort.InferenceSession(str(asp_path), providers=["CPUExecutionProvider"])
    s2 = ort.InferenceSession(str(spam_path), providers=["CPUExecutionProvider"])
    _ = s1.run(None, {"string_input": np.array([["Clean spotless room and friendly staff"]], dtype=object)})
    _ = s2.run(None, {"string_input": np.array([["BUY FREE CRYPTO NOW!!!"]], dtype=object)})

    return {
        "aspect_mae": round(lite_mae, 4),
        "spam_f1": round(lite_spam_f1, 4),
        "aspect_onnx_kb": round(asp_path.stat().st_size / 1024.0, 2),
        "spam_onnx_kb": round(spam_path.stat().st_size / 1024.0, 2),
    }


def main() -> None:
    ARTIFACTS_DIR.mkdir(parents=True, exist_ok=True)
    ML_SERVICE_MODELS_DIR.mkdir(parents=True, exist_ok=True)
    (ARTIFACTS_DIR / "tokenizer").mkdir(parents=True, exist_ok=True)
    (ML_SERVICE_MODELS_DIR / "tokenizer").mkdir(parents=True, exist_ok=True)

    device = torch.device("cuda" if torch.cuda.is_available() else "cpu")
    use_amp = device.type == "cuda"
    print(f"[NLP Training] Device: {device} | AMP FP16: {use_amp}")
    if use_amp:
        print(f"[NLP Training] GPU: {torch.cuda.get_device_name(0)}")
        torch.cuda.reset_peak_memory_stats()

    df, data_source = load_reviews_data(DATA_DIR)
    train_df, val_df = train_test_split(df, test_size=0.2, random_state=42, stratify=df["is_spam"])

    # Always build compact ONNX lite models first
    lite_metrics = train_and_export_lite_onnx(train_df, val_df)
    print(f"[Lite ONNX] Aspect MAE={lite_metrics['aspect_mae']} | Spam F1={lite_metrics['spam_f1']}")

    tokenizer = AutoTokenizer.from_pretrained(MODEL_NAME)
    train_ds = ReviewDataset(train_df["text"], train_df[ASPECTS].to_numpy(), train_df["is_spam"].to_numpy(), tokenizer)
    val_ds = ReviewDataset(val_df["text"], val_df[ASPECTS].to_numpy(), val_df["is_spam"].to_numpy(), tokenizer)

    train_loader = DataLoader(train_ds, batch_size=BATCH_SIZE, shuffle=True, num_workers=0, pin_memory=use_amp)
    val_loader = DataLoader(val_ds, batch_size=BATCH_SIZE * 2, shuffle=False, num_workers=0, pin_memory=use_amp)

    model = ReviewAspectMultiHeadModel(MODEL_NAME).to(device)
    optimizer = torch.optim.AdamW(model.parameters(), lr=LR, weight_decay=0.01)
    scaler = torch.amp.GradScaler("cuda", enabled=use_amp)

    pos_weight_val = float((1.0 - train_df["is_spam"].mean()) / max(train_df["is_spam"].mean(), 1e-5))
    aspect_loss_fn = nn.SmoothL1Loss()
    spam_loss_fn = nn.BCEWithLogitsLoss(pos_weight=torch.tensor([pos_weight_val], device=device))

    for epoch in range(1, EPOCHS + 1):
        model.train()
        total_loss = 0.0
        for batch in train_loader:
            input_ids = batch["input_ids"].to(device, non_blocking=True)
            attention_mask = batch["attention_mask"].to(device, non_blocking=True)
            y_asp = batch["aspects"].to(device, non_blocking=True)
            y_spam = batch["spam"].to(device, non_blocking=True)

            optimizer.zero_grad(set_to_none=True)
            with torch.amp.autocast("cuda", dtype=torch.float16, enabled=use_amp):
                out = model(input_ids, attention_mask)
                # Compute aspect loss only on non-spam reviews so spam text doesn't bias aspect regression
                non_spam = (y_spam < 0.5)
                loss_asp = aspect_loss_fn(out[non_spam, :4], y_asp[non_spam]) if non_spam.any() else out.sum() * 0.0
                loss_spam = spam_loss_fn(out[:, 4], y_spam)
                loss = loss_asp + 0.6 * loss_spam

            scaler.scale(loss).backward()
            scaler.unscale_(optimizer)
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            scaler.step(optimizer)
            scaler.update()
            total_loss += float(loss.item())
        print(f"Epoch {epoch}/{EPOCHS} | Train Loss: {total_loss / len(train_loader):.4f}")

    peak_vram_mb = float(torch.cuda.max_memory_allocated() / (1024 ** 2)) if use_amp else 0.0
    print(f"[RTX 4050 VRAM] Peak allocated VRAM: {peak_vram_mb:.1f} MB (budget < 5120 MB)")

    # Evaluation
    model.eval()
    all_asp_preds, all_asp_true, all_spam_probs, all_spam_true = [], [], [], []
    with torch.no_grad():
        for batch in val_loader:
            input_ids = batch["input_ids"].to(device)
            attention_mask = batch["attention_mask"].to(device)
            with torch.amp.autocast("cuda", dtype=torch.float16, enabled=use_amp):
                out = model(input_ids, attention_mask)
            all_asp_preds.append(out[:, :4].float().cpu().numpy())
            all_asp_true.append(batch["aspects"].numpy())
            all_spam_probs.append(torch.sigmoid(out[:, 4]).float().cpu().numpy())
            all_spam_true.append(batch["spam"].numpy())

    asp_preds = np.vstack(all_asp_preds)
    asp_true = np.vstack(all_asp_true)
    spam_probs = np.concatenate(all_spam_probs)
    spam_true = np.concatenate(all_spam_true).astype(int)

    non_spam_mask = spam_true == 0
    per_aspect_mae = {
        a: round(float(mean_absolute_error(asp_true[non_spam_mask, i], asp_preds[non_spam_mask, i])), 4)
        for i, a in enumerate(ASPECTS)
    }
    overall_mae = float(mean_absolute_error(asp_true[non_spam_mask], asp_preds[non_spam_mask]))
    overall_rmse = float(root_mean_squared_error(asp_true[non_spam_mask], asp_preds[non_spam_mask]))
    spam_f1 = float(f1_score(spam_true, (spam_probs >= 0.5).astype(int)))
    spam_auc = float(roc_auc_score(spam_true, spam_probs))
    print(f"[DistilBERT Val] Aspect MAE={overall_mae:.4f} | RMSE={overall_rmse:.4f} | Spam F1={spam_f1:.4f} | Spam AUC={spam_auc:.4f}")

    # Save PyTorch checkpoint for benchmark.py
    model_cpu = model.to("cpu").eval()
    torch.save(model_cpu.state_dict(), ARTIFACTS_DIR / "review_aspect_distilbert.pt")

    # Save tokenizer files (fast Rust tokenizer.json for ml-service CPU runtime!)
    tokenizer.save_pretrained(ARTIFACTS_DIR / "tokenizer")
    for fname in ("tokenizer.json", "tokenizer_config.json", "vocab.txt", "special_tokens_map.json"):
        src = ARTIFACTS_DIR / "tokenizer" / fname
        if src.exists():
            shutil.copy2(src, ML_SERVICE_MODELS_DIR / "tokenizer" / fname)

    # Export FP32 ONNX (opset 17, dynamic batch & seq)
    fp32_path = ARTIFACTS_DIR / "review_aspect_fp32.onnx"
    dummy = tokenizer("Spotless room and friendly service near the beach.", return_tensors="pt", max_length=MAX_LEN, padding="max_length", truncation=True)
    with torch.no_grad():
        torch.onnx.export(
            model_cpu,
            (dummy["input_ids"], dummy["attention_mask"]),
            str(fp32_path),
            input_names=["input_ids", "attention_mask"],
            output_names=["outputs"],
            dynamic_axes={
                "input_ids": {0: "batch", 1: "seq"},
                "attention_mask": {0: "batch", 1: "seq"},
                "outputs": {0: "batch"},
            },
            opset_version=17,
            do_constant_folding=True,
            dynamo=False,
        )

    # Quantize to INT8 ONNX for fast CPU inference
    int8_path = ARTIFACTS_DIR / "review_aspect_int8.onnx"
    quantize_dynamic(str(fp32_path), str(int8_path), weight_type=QuantType.QUInt8)
    shutil.copy2(int8_path, ML_SERVICE_MODELS_DIR / "review_aspect_int8.onnx")

    # Verify ONNX Runtime CPU parity
    with torch.no_grad():
        pt_out = model_cpu(dummy["input_ids"], dummy["attention_mask"]).numpy()
    sess_fp32 = ort.InferenceSession(str(fp32_path), providers=["CPUExecutionProvider"])
    fp32_out = sess_fp32.run(None, {
        "input_ids": dummy["input_ids"].numpy(),
        "attention_mask": dummy["attention_mask"].numpy(),
    })[0]
    sess_int8 = ort.InferenceSession(str(int8_path), providers=["CPUExecutionProvider"])
    int8_out = sess_int8.run(None, {
        "input_ids": dummy["input_ids"].numpy(),
        "attention_mask": dummy["attention_mask"].numpy(),
    })[0]
    fp32_diff = float(np.max(np.abs(pt_out - fp32_out)))
    int8_diff = float(np.max(np.abs(pt_out - int8_out)))
    print(f"[ONNX Export] FP32 size={fp32_path.stat().st_size / 1024**2:.1f} MB (diff={fp32_diff:.5f}) | INT8 size={int8_path.stat().st_size / 1024**2:.1f} MB (diff={int8_diff:.4f})")

    update_metrics_json("nlp_review_analyzer", {
        "data_source": data_source,
        "base_model": MODEL_NAME,
        "precision": "FP16 AMP (CUDA)" if use_amp else "FP32 (CPU)",
        "batch_size": BATCH_SIZE,
        "max_length": MAX_LEN,
        "epochs": EPOCHS,
        "peak_gpu_vram_mb": round(peak_vram_mb, 2),
        "train_rows": int(len(train_df)),
        "val_rows": int(len(val_df)),
        "overall_aspect_mae": round(overall_mae, 4),
        "overall_aspect_rmse": round(overall_rmse, 4),
        "per_aspect_mae": per_aspect_mae,
        "spam_f1_score": round(spam_f1, 4),
        "spam_roc_auc": round(spam_auc, 4),
        "onnx_fp32_size_mb": round(fp32_path.stat().st_size / (1024 ** 2), 2),
        "onnx_int8_size_mb": round(int8_path.stat().st_size / (1024 ** 2), 2),
        "onnx_fp32_max_abs_diff": round(fp32_diff, 5),
        "onnx_int8_max_abs_diff": round(int8_diff, 4),
        "lite_fallback_onnx": lite_metrics,
    })
    print(f"NLP artifacts exported and metrics updated in {REPORTS_DIR / 'metrics.json'}")


if __name__ == "__main__":
    main()
