# One-command Windows ML training + ONNX export + benchmark pipeline (RTX 4050 CUDA)
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

if (-not (Test-Path ".venv\Scripts\python.exe")) {
  Write-Host "Creating Python 3.11 virtual environment..." -ForegroundColor Cyan
  py -3.11 -m venv .venv
  .\.venv\Scripts\python.exe -m pip install --upgrade pip
  .\.venv\Scripts\pip.exe install torch --index-url https://download.pytorch.org/whl/cu124
  .\.venv\Scripts\pip.exe install -r requirements.txt
}

Write-Host "=== 1/3 Training Tabular LightGBM Models -> ONNX ===" -ForegroundColor Yellow
.\.venv\Scripts\python.exe train_tabular.py
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "=== 2/3 Fine-Tuning DistilBERT (FP16 CUDA) -> FP32 & INT8 ONNX ===" -ForegroundColor Yellow
.\.venv\Scripts\python.exe train_nlp.py
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host "=== 3/3 Running PyTorch vs ONNX Runtime Benchmarks ===" -ForegroundColor Yellow
.\.venv\Scripts\python.exe benchmark.py
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
