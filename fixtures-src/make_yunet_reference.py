"""Reference outputs for the Kotlin YuNet decoder.

Letterboxes crew_nasa_pd.jpg (NASA, public domain) to 640x640 the same way FaceDetector.kt does,
saves that 640x640 input, runs the raw model with OpenCV DNN, dumps every output tensor, and records what OpenCV's own
FaceDetectorYN finds on the same input. The Kotlin test decodes the raw tensors and must agree.
Usage: fixtures-src/.venv/bin/python -I fixtures-src/make_yunet_reference.py
"""
import json
import os

import cv2
import numpy as np

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
FIX = os.path.join(ROOT, "app/src/test/resources/fixtures")
MODEL = os.path.join(ROOT, "app/src/main/assets/face_detection_yunet_2023mar.onnx")
OUT = os.path.join(FIX, "yunet")
os.makedirs(OUT, exist_ok=True)

img = cv2.imread(os.path.join(FIX, "crew_nasa_pd.jpg"))
h, w = img.shape[:2]
scale = 640 / max(h, w)
canvas = np.zeros((640, 640, 3), np.uint8)
small = cv2.resize(img, (int(w * scale), int(h * scale)), interpolation=cv2.INTER_LINEAR)
canvas[: small.shape[0], : small.shape[1]] = small
cv2.imwrite(os.path.join(OUT, "input.png"), canvas)  # lossless: the Kotlin forward pass runs on these exact pixels

net = cv2.dnn.readNet(MODEL)
net.setInput(cv2.dnn.blobFromImage(canvas))  # BGR, no mean/scale: what YuNet expects
names = [f"{k}_{s}" for k in ("cls", "obj", "bbox") for s in (8, 16, 32)]
for name, arr in zip(names, net.forward(names)):
    arr.astype("<f4").tofile(os.path.join(OUT, name + ".bin"))

det = cv2.FaceDetectorYN.create(MODEL, "", (640, 640), score_threshold=0.85, nms_threshold=0.3)
_, faces = det.detect(canvas)
ref = [[float(v) for v in f[:4]] + [float(f[-1])] for f in (faces if faces is not None else [])]
json.dump(ref, open(os.path.join(OUT, "reference.json"), "w"), indent=1)
print(len(ref), "faces:", [[round(v) for v in r[:4]] for r in ref])
