# StarLight SOA — Local ML Inference Benchmarks

- **Generated (UTC):** `2026-12-23T14:36:12.271071+00:00`
- **Host OS / CPU:** `Windows 10` · `AMD64 Family 25 Model 116 Stepping 1, AuthenticAMD` (16 logical cores)
- **Training GPU:** `NVIDIA GeForce RTX 4050 Laptop GPU`
- **Runtime Engine:** `onnxruntime==1.32.0` (CPUExecutionProvider) vs `torch==2.6.0+cu124`

## 1. NLP Aspect-Based Review Analyzer (`distilbert-base-uncased`, single-review latency)

| Runtime | p50 (ms) | p95 (ms) | Mean (ms) | Throughput (req/s) | Artifact Size | Memory / VRAM |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| PyTorch FP32 (CPU) | 59.59 | 60.94 | 59.49 | 16.8 | 253.2 MB | 1249 MB RAM |
| PyTorch FP16 (NVIDIA GeForce RTX 4050 Laptop GPU) | 10.14 | 11.73 | 10.12 | 98.9 | 253.2 MB | 356 MB VRAM |
| ONNX Runtime FP32 (CPU) | 48.06 | 49.12 | 47.72 | 21.0 | 253.3 MB | 1936 MB RAM |
| ONNX Runtime INT8 (CPU) | 30.60 | 31.91 | 30.53 | 32.8 | 63.7 MB | 2020 MB RAM |

- **INT8 CPU Speedup vs PyTorch CPU FP32:** **1.95x** lower p50 latency
- **INT8 Quantization Size Reduction vs FP32 ONNX:** **74.9%** smaller artifact

## 2. Tabular Models (LightGBM Native vs ONNX Runtime CPU, single-request latency)

| Model | Runtime | p50 (ms) | p95 (ms) | Mean (ms) | Throughput (req/s) | Artifact Size |
| --- | --- | ---: | ---: | ---: | ---: | ---: |
| Cancellation Risk | LightGBM Native (CPU) | 0.068 | 0.122 | 0.082 | 12179 | 735.6 KB |
| Cancellation Risk | ONNX Runtime (CPU) | 0.040 | 0.056 | 0.042 | 23853 | 488.0 KB |
| Dynamic Pricing | LightGBM Native (CPU) | 0.067 | 0.098 | 0.070 | 14224 | 650.7 KB |
| Dynamic Pricing | ONNX Runtime (CPU) | 0.028 | 0.040 | 0.038 | 26245 | 487.8 KB |
