# StarLight SOA — Local ML Inference Benchmarks

- **Generated (UTC):** `2026-12-23T15:07:27.493345+00:00`
- **Host OS / CPU:** `Windows 10` · `AMD64 Family 25 Model 116 Stepping 1, AuthenticAMD` (16 logical cores)
- **Training GPU:** `NVIDIA GeForce RTX 4050 Laptop GPU`
- **Runtime Engine:** `onnxruntime==1.32.0` (CPUExecutionProvider) vs `torch==2.6.0+cu124`

## 1. NLP Aspect-Based Review Analyzer (`distilbert-base-uncased`, single-review latency)

| Runtime | p50 (ms) | p95 (ms) | Mean (ms) | Throughput (req/s) | Artifact Size | Memory / VRAM |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| PyTorch FP32 (CPU) | 53.34 | 67.92 | 54.17 | 18.5 | 253.2 MB | 1262 MB RAM |
| PyTorch FP16 (NVIDIA GeForce RTX 4050 Laptop GPU) | 8.89 | 11.31 | 9.15 | 109.3 | 253.2 MB | 356 MB VRAM |
| ONNX Runtime FP32 (CPU) | 37.27 | 38.83 | 37.32 | 26.8 | 253.3 MB | 1949 MB RAM |
| ONNX Runtime INT8 (CPU) | 23.33 | 52.97 | 28.30 | 35.3 | 63.7 MB | 2033 MB RAM |

- **INT8 CPU Speedup vs PyTorch CPU FP32:** **2.29x** lower p50 latency
- **INT8 Quantization Size Reduction vs FP32 ONNX:** **74.9%** smaller artifact

## 2. Tabular Models (LightGBM Native vs ONNX Runtime CPU, single-request latency)

| Model | Runtime | p50 (ms) | p95 (ms) | Mean (ms) | Throughput (req/s) | Artifact Size |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Cancellation Risk | LightGBM Native (CPU) | 0.068 | 0.258 | 0.676 | 1480 | 743.4 KB |
| Cancellation Risk | ONNX Runtime (CPU) | 0.038 | 0.062 | 0.039 | 25509 | 488.0 KB |
| Dynamic Pricing | LightGBM Native (CPU) | 0.070 | 0.866 | 0.166 | 6034 | 643.7 KB |
| Dynamic Pricing | ONNX Runtime (CPU) | 0.027 | 0.053 | 0.034 | 29347 | 487.8 KB |
