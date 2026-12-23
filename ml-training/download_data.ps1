# Download real Kaggle datasets into ml-training/data/
# Requires Kaggle CLI (`pip install kaggle`) and ~/.kaggle/kaggle.json
New-Item -ItemType Directory -Force -Path "$PSScriptRoot\data" | Out-Null
kaggle datasets download -d jessemostipak/hotel-booking-demand -p "$PSScriptRoot\data" --unzip
kaggle datasets download -d andrewmvd/trip-advisor-hotel-reviews -p "$PSScriptRoot\data" --unzip
# Optional larger 515K review dataset:
# kaggle datasets download -d jiashenliu/515k-hotel-reviews-data-in-europe -p "$PSScriptRoot\data" --unzip
