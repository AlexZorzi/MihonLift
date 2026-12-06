"""Calibration and test tiles for the INT8 (W8A8) Qualcomm models.

    python scripts/calibration.py OUT_DIR SIZE COUNT IMAGE...

Cuts COUNT tiles of SIZE x SIZE from each image at fixed, seeded positions and writes them the way
the app feeds the NPU: RGB, 0..1, float32, NHWC (raw files), plus input-list.txt for
qairt-quantizer / qnn-net-run. The same images always give the same tiles.
"""
import os, random, sys

import numpy as np
from PIL import Image

out, size, count, images = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), sys.argv[4:]
os.makedirs(out, exist_ok=True)
rng = random.Random(0)
names = []
for path in images:
    img = np.asarray(Image.open(path).convert('RGB'), dtype=np.float32) / 255.0
    h, w, _ = img.shape
    for _ in range(count):
        y, x = rng.randrange(0, max(1, h - size + 1)), rng.randrange(0, max(1, w - size + 1))
        tile = np.zeros((size, size, 3), np.float32)  # smaller images: padded with black
        crop = img[y:y + size, x:x + size]
        tile[:crop.shape[0], :crop.shape[1]] = crop
        name = os.path.abspath(os.path.join(out, f'{len(names):03d}.raw'))
        tile.tofile(name)
        names.append(name)
with open(os.path.join(out, 'input-list.txt'), 'w') as f:
    f.writelines(f'input:={n}\n' for n in names)
print(f'{out}: {len(names)} tiles of {size}x{size}')
