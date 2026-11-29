"""Verifica un modelo .tflite exportado replicando el pre/post-proceso de la app Android.

Uso:  python verify_tflite.py modelo.tflite [imagen.jpg]
Imprime la forma de entrada/salida, si las coordenadas vienen normalizadas y las personas detectadas.
"""
import sys
from pathlib import Path

import numpy as np
from PIL import Image

try:
    from ai_edge_litert.interpreter import Interpreter
except ImportError:  # pragma: no cover
    from tensorflow.lite.python.interpreter import Interpreter


def letterbox(img: Image.Image, s: int):
    w, h = img.size
    r = min(s / w, s / h)
    nw, nh = w * r, h * r
    px, py = (s - nw) / 2, (s - nh) / 2
    canvas = Image.new("RGB", (s, s), (114, 114, 114))
    canvas.paste(img.resize((round(nw), round(nh)), Image.BILINEAR), (round(px), round(py)))
    return np.asarray(canvas, dtype=np.float32)[None] / 255.0, r, px, py, nw, nh


def nms(boxes, scores, thr=0.5):
    order = scores.argsort()[::-1]
    keep = []
    while order.size:
        i = order[0]
        keep.append(i)
        xx1 = np.maximum(boxes[i, 0], boxes[order[1:], 0])
        yy1 = np.maximum(boxes[i, 1], boxes[order[1:], 1])
        xx2 = np.minimum(boxes[i, 2], boxes[order[1:], 2])
        yy2 = np.minimum(boxes[i, 3], boxes[order[1:], 3])
        inter = np.clip(xx2 - xx1, 0, None) * np.clip(yy2 - yy1, 0, None)
        a = (boxes[i, 2] - boxes[i, 0]) * (boxes[i, 3] - boxes[i, 1])
        b = (boxes[order[1:], 2] - boxes[order[1:], 0]) * (boxes[order[1:], 3] - boxes[order[1:], 1])
        iou = inter / (a + b - inter + 1e-9)
        order = order[1:][iou <= thr]
    return keep


def main():
    model = sys.argv[1]
    img_path = sys.argv[2] if len(sys.argv) > 2 else None
    if img_path is None:
        import ultralytics
        img_path = str(Path(ultralytics.__file__).parent / "assets" / "bus.jpg")
    it = Interpreter(model_path=model)
    it.allocate_tensors()
    inp = it.get_input_details()[0]
    out = it.get_output_details()[0]
    print("input", inp["shape"], inp["dtype"], "output", out["shape"])
    s = int(inp["shape"][1])
    img = Image.open(img_path).convert("RGB")
    x, r, px, py, nw, nh = letterbox(img, s)
    it.set_tensor(inp["index"], x.astype(inp["dtype"]))
    it.invoke()
    y = it.get_tensor(out["index"])[0]
    if y.shape[0] < y.shape[1]:
        y = y.T  # -> [N, 84]
    print("max cx:", float(y[:, 0].max()), "(<=2 => normalizado)")
    scale = s if y[:, 0].max() <= 2 else 1.0
    sc = y[:, 4]
    m = sc > 0.3
    cx, cy, w, h = (y[m, :4] * scale).T
    boxes = np.stack([cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2], 1)
    keep = nms(boxes, sc[m])
    W, H = img.size
    print(f"personas detectadas: {len(keep)}")
    for k in keep:
        b = boxes[k]
        x1, y1, x2, y2 = (b[0] - px) / nw * W, (b[1] - py) / nh * H, (b[2] - px) / nw * W, (b[3] - py) / nh * H
        print(f"  score={sc[m][k]:.2f} box=({x1:.0f},{y1:.0f},{x2:.0f},{y2:.0f})")


if __name__ == "__main__":
    main()
