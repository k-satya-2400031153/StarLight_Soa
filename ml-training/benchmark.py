"""Benchmark PyTorch (CPU & CUDA FP16) vs ONNX Runtime (CPU FP32 & INT8) and LightGBM vs ONNX Runtime.
Writes real measured p50/p95 latency, throughput, disk size, and RAM/VRAM to `ml-training/reports/benchmarks.md`.
"""

from __future__ import annotations

import os
import platform
import time
from datetime import datetime, timezone
from pathlib import Path

import lightgbm as lgb
import numpy as np
import onnxruntime as ort
import psutil
import torch
from transformers import AutoTokenizer

from train_nlp import MAX_LEN, MODEL_NAME, ReviewAspectMultiHeadModel

ROOT = Path(__file__).resolve().parent
ARTIFACTS_DIR = ROOT / "artifacts"
REPORTS_DIR = ROOT / "reports"


def measure(fn, warmup: int = 10, runs: int = 60, sync_cuda: bool = False) -> dict:
    for _ in range(warmup):
        fn()
        if sync_cuda:
            torch.cuda.synchronize()
    lat_ms = []
    for _ in range(runs):
        t0 = time.perf_counter()
        fn()
        if sync_cuda:
            torch.cuda.synchronize()
        lat_ms.append((time.perf_counter() - t0) * 1000.0)
    arr = np.array(lat_ms)
    return {
        "p50_ms": float(np.percentile(arr, 50)),
        "p95_ms": float(np.percentile(arr, 95)),
        "mean_ms": float(arr.mean()),
        "rps": float(1000.0 / max(arr.mean(), 1e-6)),
    }


def main() -> None:
    REPORTS_DIR.mkdir(parents=True, exist_ok=True)
    proc = psutil.Process(os.getpid())

    # ---------- 1. Tabular Benchmarks (LightGBM vs ONNX Runtime CPU) ----------
    sample_x = np.array([[21.0, 3.0, 2.0, 12.0, 1.0, 0.85, 2.0, 45000.0, 1.0, 0.0]], dtype=np.float32)

    lgb_clf = lgb.Booster(model_file=str(ARTIFACTS_DIR / "cancellation_lgb.txt"))
    lgb_reg = lgb.Booster(model_file=str(ARTIFACTS_DIR / "pricing_lgb.txt"))
    ort_clf = ort.InferenceSession(str(ARTIFACTS_DIR / "cancellation_classifier.onnx"), providers=["CPUExecutionProvider"])
    ort_reg = ort.InferenceSession(str(ARTIFACTS_DIR / "pricing_regressor.onnx"), providers=["CPUExecutionProvider"])

    tab_results = [
        ("Cancellation Risk", "LightGBM Native (CPU)", measure(lambda: lgb_clf.predict(sample_x), warmup=30, runs=300), (ARTIFACTS_DIR / "cancellation_lgb.txt").stat().st_size / 1024),
        ("Cancellation Risk", "ONNX Runtime (CPU)", measure(lambda: ort_clf.run(None, {"float_input": sample_x}), warmup=30, runs=300), (ARTIFACTS_DIR / "cancellation_classifier.onnx").stat().st_size / 1024),
        ("Dynamic Pricing", "LightGBM Native (CPU)", measure(lambda: lgb_reg.predict(sample_x), warmup=30, runs=300), (ARTIFACTS_DIR / "pricing_lgb.txt").stat().st_size / 1024),
        ("Dynamic Pricing", "ONNX Runtime (CPU)", measure(lambda: ort_reg.run(None, {"float_input": sample_x}), warmup=30, runs=300), (ARTIFACTS_DIR / "pricing_regressor.onnx").stat().st_size / 1024),
    ]

    # ---------- 2. NLP Benchmarks (PyTorch CPU/GPU vs ONNX FP32/INT8 CPU) ----------
    tokenizer = AutoTokenizer.from_pretrained(str(ARTIFACTS_DIR / "tokenizer"))
    sample_text = "Spotless oceanfront suite with attentive butler service, stunning sunset views, and fair resort pricing."
    enc = tokenizer(sample_text, return_tensors="pt", max_length=MAX_LEN, padding="max_length", truncation=True)
    np_inputs = {"input_ids": enc["input_ids"].numpy(), "attention_mask": enc["attention_mask"].numpy()}

    pt_model = ReviewAspectMultiHeadModel(MODEL_NAME)
    pt_model.load_state_dict(torch.load(ARTIFACTS_DIR / "review_aspect_distilbert.pt", map_location="cpu", weights_only=True))
    pt_model.eval()
    pt_size_mb = (ARTIFACTS_DIR / "review_aspect_distilbert.pt").stat().st_size / (1024 ** 2)

    nlp_results = []

    with torch.no_grad():
        m_pt_cpu = measure(lambda: pt_model(enc["input_ids"], enc["attention_mask"]), warmup=5, runs=30)
    rss_pt_cpu = proc.memory_info().rss / (1024 ** 2)
    nlp_results.append(("PyTorch FP32 (CPU)", m_pt_cpu, pt_size_mb, f"{rss_pt_cpu:.0f} MB RAM"))

    gpu_name = "N/A"
    if torch.cuda.is_available():
        gpu_name = torch.cuda.get_device_name(0)
        torch.cuda.reset_peak_memory_stats()
        pt_gpu = pt_model.to("cuda")
        gpu_ids = enc["input_ids"].to("cuda")
        gpu_mask = enc["attention_mask"].to("cuda")
        with torch.no_grad(), torch.amp.autocast("cuda", dtype=torch.float16):
            m_pt_gpu = measure(lambda: pt_gpu(gpu_ids, gpu_mask), warmup=10, runs=60, sync_cuda=True)
        vram_mb = torch.cuda.max_memory_allocated() / (1024 ** 2)
        nlp_results.append((f"PyTorch FP16 ({gpu_name})", m_pt_gpu, pt_size_mb, f"{vram_mb:.0f} MB VRAM"))
        del pt_gpu, gpu_ids, gpu_mask
        torch.cuda.empty_cache()

    fp32_path = ARTIFACTS_DIR / "review_aspect_fp32.onnx"
    int8_path = ARTIFACTS_DIR / "review_aspect_int8.onnx"

    sess_fp32 = ort.InferenceSession(str(fp32_path), providers=["CPUExecutionProvider"])
    m_ort_fp32 = measure(lambda: sess_fp32.run(None, np_inputs), warmup=8, runs=40)
    rss_fp32 = proc.memory_info().rss / (1024 ** 2)
    nlp_results.append(("ONNX Runtime FP32 (CPU)", m_ort_fp32, fp32_path.stat().st_size / (1024 ** 2), f"{rss_fp32:.0f} MB RAM"))

    sess_int8 = ort.InferenceSession(str(int8_path), providers=["CPUExecutionProvider"])
    m_ort_int8 = measure(lambda: sess_int8.run(None, np_inputs), warmup=8, runs=40)
    rss_int8 = proc.memory_info().rss / (1024 ** 2)
    nlp_results.append(("ONNX Runtime INT8 (CPU)", m_ort_int8, int8_path.stat().st_size / (1024 ** 2), f"{rss_int8:.0f} MB RAM"))

    speedup_int8 = m_pt_cpu["p50_ms"] / max(m_ort_int8["p50_ms"], 1e-6)
    size_reduction = (1.0 - (int8_path.stat().st_size / fp32_path.stat().st_size)) * 100.0

    lines = [
        "# StarLight SOA — Local ML Inference Benchmarks",
        "",
        f"- **Generated (UTC):** `{datetime.now(timezone.utc).isoformat()}`",
        f"- **Host OS / CPU:** `{platform.system()} {platform.release()}` · `{platform.processor() or 'x86_64'}` ({os.cpu_count()} logical cores)",
        f"- **Training GPU:** `{gpu_name}`",
        f"- **Runtime Engine:** `onnxruntime=={ort.__version__}` (CPUExecutionProvider) vs `torch=={torch.__version__}`",
        "",
        "## 1. NLP Aspect-Based Review Analyzer (`distilbert-base-uncased`, single-review latency)",
        "",
        "| Runtime | p50 (ms) | p95 (ms) | Mean (ms) | Throughput (req/s) | Artifact Size | Memory / VRAM |",
        "| --- | ---: | ---: | ---: | ---: | ---: | --- |",
    ]
    for name, m, size_mb, mem in nlp_results:
        lines.append(
            f"| {name} | {m['p50_ms']:.2f} | {m['p95_ms']:.2f} | {m['mean_ms']:.2f} | {m['rps']:.1f} | {size_mb:.1f} MB | {mem} |"
        )

    lines += [
        "",
        f"- **INT8 CPU Speedup vs PyTorch CPU FP32:** **{speedup_int8:.2f}x** lower p50 latency",
        f"- **INT8 Quantization Size Reduction vs FP32 ONNX:** **{size_reduction:.1f}%** smaller artifact",
        "",
        "## 2. Tabular Models (LightGBM Native vs ONNX Runtime CPU, single-request latency)",
        "",
        "| Model | Runtime | p50 (ms) | p95 (ms) | Mean (ms) | Throughput (req/s) | Artifact Size |",
        "| --- | --- | ---: | ---: | ---: | ---: | ---: |",
    ]
    for task, rt, m, size_kb in tab_results:
        lines.append(
            f"| {task} | {rt} | {m['p50_ms']:.3f} | {m['p95_ms']:.3f} | {m['mean_ms']:.3f} | {m['rps']:.0f} | {size_kb:.1f} KB |"
        )

    out_path = REPORTS_DIR / "benchmarks.md"
    out_path.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"Benchmark report written to {out_path}")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
