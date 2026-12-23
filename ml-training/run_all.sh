#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

if [ ! -x ".venv/bin/python" ]; then
  python3 -m venv .venv
  .venv/bin/pip install --upgrade pip
  .venv/bin/pip install torch --index-url https://download.pytorch.org/whl/cu124
  .venv/bin/pip install -r requirements.txt
fi

.venv/bin/python train_tabular.py
.venv/bin/python train_nlp.py
.venv/bin/python benchmark.py
