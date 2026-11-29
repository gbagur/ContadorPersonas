"""Convierte el SavedModel (generado por onnx2tf) a variantes TFLite optimizadas para el celular.

  fp16acc : pesos FP16 + metadato reduced_precision_support → XNNPACK ejecuta en FP16 nativo
            en CPUs ARMv8.2+ (≈2× más rápido que FP32, sin pérdida apreciable de precisión).
  int8    : cuantización entera con entrada/salida float (requiere imágenes de calibración).

Uso: python convert_tflite.py sm_416 out.tflite fp16acc|int8 [carpeta_imagenes]
"""
import sys
from pathlib import Path

import numpy as np
import tensorflow as tf
from PIL import Image


def letterbox(path, s):
    img = Image.open(path).convert("RGB")
    w, h = img.size
    r = min(s / w, s / h)
    nw, nh = round(w * r), round(h * r)
    canvas = Image.new("RGB", (s, s), (114, 114, 114))
    canvas.paste(img.resize((nw, nh), Image.BILINEAR), ((s - nw) // 2, (s - nh) // 2))
    return np.asarray(canvas, dtype=np.float32)[None] / 255.0


def main():
    sm, out, mode = sys.argv[1], sys.argv[2], sys.argv[3]
    conv = tf.lite.TFLiteConverter.from_saved_model(sm)
    if mode == "fp16acc":
        conv.optimizations = [tf.lite.Optimize.DEFAULT]
        conv.target_spec.supported_types = [tf.float16]
        conv.target_spec._experimental_supported_accumulation_type = tf.dtypes.float16
    elif mode == "int8":
        imgs = sorted(Path(sys.argv[4]).rglob("*.jpg"))[:200]
        s = int(tf.saved_model.load(sm).signatures["serving_default"].inputs[0].shape[1])

        def rep():
            for p in imgs:
                yield [letterbox(p, s)]

        conv.optimizations = [tf.lite.Optimize.DEFAULT]
        conv.representative_dataset = rep
    else:
        raise SystemExit("modo desconocido")
    Path(out).write_bytes(conv.convert())
    print("ok", out, Path(out).stat().st_size)


if __name__ == "__main__":
    main()
