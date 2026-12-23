#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mkdir -p "$SCRIPT_DIR/data"
kaggle datasets download -d jessemostipak/hotel-booking-demand -p "$SCRIPT_DIR/data" --unzip
kaggle datasets download -d andrewmvd/trip-advisor-hotel-reviews -p "$SCRIPT_DIR/data" --unzip
# Optional larger 515K review dataset:
# kaggle datasets download -d jiashenliu/515k-hotel-reviews-data-in-europe -p "$SCRIPT_DIR/data" --unzip
