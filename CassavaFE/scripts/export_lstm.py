"""Export Keras 3 LSTM inference weights for the weather page (requires h5py and numpy)."""
import argparse
import json
from pathlib import Path

import h5py
import numpy as np

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("weights", type=Path)
parser.add_argument("config", type=Path)
parser.add_argument("calibration", type=Path)
args = parser.parse_args()
config = json.loads(args.config.read_text(encoding="utf-8-sig"))
calibration = json.loads(args.calibration.read_text(encoding="utf-8-sig"))
features = ["Temperature", "RH", "Rain", "Radiation", "Wind"]
if config["features"] != features or config["horizon"] != 1 or config["lookback"] < 1:
    raise ValueError("Expected hourly, one-step weather model in the KB3 feature order")
if config["best_strategy"] != calibration["model"]:
    raise ValueError("Calibration and model strategies differ")
for vector in (config["mean_nasa"], config["std_nasa"], calibration["sigma"],
               [calibration["k_by_feature"][f] for f in features]):
    if len(vector) != len(features) or not np.isfinite(vector).all():
        raise ValueError("Invalid scaling or calibration parameters")
    if vector is not config["mean_nasa"] and min(vector) <= 0:
        raise ValueError("Expected positive standard deviations and thresholds")

# Store only kernel, recurrent kernel and bias in Keras order. Skip optimizer state.
n = len(features)
a, b = config["units"]
layers = {
    "lstm/cell": [(n, 4*a), (a, 4*a), (4*a,)],
    "lstm_1/cell": [(a, 4*b), (b, 4*b), (4*b,)],
    "dense": [(b, n), (n,)],
}
payload = bytearray()
with h5py.File(args.weights) as model:
    for layer, shapes in layers.items():
        for i, shape in enumerate(shapes):
            weights = model[f"layers/{layer}/vars/{i}"][:]
            if weights.shape != shape or not np.isfinite(weights).all():
                raise ValueError(f"Invalid weights for {layer} tensor {i}")
            payload.extend(weights.astype("<f4").tobytes())

dest = Path(__file__).resolve().parents[1] / "src/pages/Weather/lstm"
(dest / "finetuned_best.bin").write_bytes(payload)
for name, data in [("scaler_and_config", config), ("best_k", calibration)]:
    (dest / f"{name}.json").write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
