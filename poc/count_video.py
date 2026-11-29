"""Fase 0: cuenta peatones en un video grabado, con la misma lógica que la app Android.

  - YOLO11n + ByteTrack (Ultralytics) para detectar y seguir personas.
  - Línea fija en el centro de la imagen, horizontal o vertical, con banda de histéresis.
  - Cruces agregados en bloques de 5 s → CSV, y video anotado opcional para revisar a ojo.

Uso:
  python count_video.py ../videos/prueba1.mp4 --orientation horizontal --save-video
  python count_video.py video.mp4 --orientation vertical --conf 0.25 --imgsz 416

Salida en poc/output/<nombre>/: buckets_5s.csv, crossings.csv, resumen.txt y (opcional) anotado.mp4.
Para medir el error: contar a mano en un tramo del video y comparar con crossings.csv.
"""
import argparse
import csv
from collections import defaultdict
from pathlib import Path

import cv2
from ultralytics import YOLO


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("video")
    ap.add_argument("--orientation", choices=["horizontal", "vertical"], default="horizontal")
    ap.add_argument("--band", type=float, default=0.03, help="media banda de histéresis (fracción de la imagen)")
    ap.add_argument("--conf", type=float, default=0.30)
    ap.add_argument("--imgsz", type=int, default=640)
    ap.add_argument("--fps", type=float, default=15, help="cuadros por segundo a procesar (como en la app)")
    ap.add_argument("--model", default="yolo11n.pt")
    ap.add_argument("--save-video", action="store_true")
    a = ap.parse_args()

    src = Path(a.video)
    out_dir = Path(__file__).parent / "output" / src.stem
    out_dir.mkdir(parents=True, exist_ok=True)
    cap = cv2.VideoCapture(str(src))
    vfps = cap.get(cv2.CAP_PROP_FPS) or 30
    W, H = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)), int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    total = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    step = max(1, round(vfps / a.fps))
    print(f"{src.name}: {W}x{H} @ {vfps:.1f} fps, {total} cuadros; se procesa 1 de cada {step}")

    writer = None
    if a.save_video:
        writer = cv2.VideoWriter(str(out_dir / "anotado.mp4"), cv2.VideoWriter_fourcc(*"mp4v"), vfps / step, (W, H))

    model = YOLO(a.model)
    side, counted = {}, defaultdict(set)
    crossings = []
    buckets = defaultdict(lambda: [0, 0])
    horiz = a.orientation == "horizontal"
    idx = 0
    while True:
        ok, frame = cap.read()
        if not ok:
            break
        if idx % step:
            idx += 1
            continue
        t = idx / vfps
        bucket = int(t // 5) * 5
        buckets[bucket]  # bloque presente aunque esté en 0
        r = model.track(frame, persist=True, tracker="bytetrack.yaml", classes=[0], conf=0.10,
                        imgsz=a.imgsz, verbose=False)[0]
        if r.boxes.id is not None:
            for (x1, y1, x2, y2), tid, sc in zip(r.boxes.xyxy.tolist(), r.boxes.id.int().tolist(), r.boxes.conf.tolist()):
                fx, fy = (x1 + x2) / 2 / W, y2 / H
                c = fy if horiz else fx
                s = -1 if c < 0.5 - a.band else (1 if c > 0.5 + a.band else 0)
                if s and sc >= a.conf:
                    prev = side.get(tid)
                    side[tid] = s
                    if prev is not None and prev != s:
                        d = "A_TO_B" if prev == -1 else "B_TO_A"
                        if d not in counted[tid]:
                            counted[tid].add(d)
                            crossings.append((round(t, 2), d, tid))
                            buckets[bucket][0 if d == "A_TO_B" else 1] += 1
                if writer is not None:
                    col = (0, 200, 0) if sc >= a.conf else (160, 160, 160)
                    cv2.rectangle(frame, (int(x1), int(y1)), (int(x2), int(y2)), col, 2)
                    cv2.putText(frame, f"#{tid}", (int(x1), int(y1) + 18), cv2.FONT_HERSHEY_SIMPLEX, 0.6, col, 2)
        if writer is not None:
            if horiz:
                cv2.line(frame, (0, H // 2), (W, H // 2), (0, 220, 255), 2)
            else:
                cv2.line(frame, (W // 2, 0), (W // 2, H), (0, 220, 255), 2)
            ab = sum(1 for c in crossings if c[1] == "A_TO_B")
            ba = len(crossings) - ab
            cv2.putText(frame, f"A->B {ab}   B->A {ba}   t={t:6.1f}s", (12, 32), cv2.FONT_HERSHEY_SIMPLEX, 0.9, (255, 255, 255), 2)
            writer.write(frame)
        idx += 1
        if idx % (step * 300) == 0:
            print(f"  {idx}/{total} cuadros, cruces: {len(crossings)}")

    cap.release()
    if writer is not None:
        writer.release()
    with open(out_dir / "crossings.csv", "w", newline="") as f:
        w = csv.writer(f); w.writerow(["t_seg", "sentido", "track_id"]); w.writerows(crossings)
    with open(out_dir / "buckets_5s.csv", "w", newline="") as f:
        w = csv.writer(f); w.writerow(["inicio_seg", "a_to_b", "b_to_a"])
        for k in sorted(buckets):
            w.writerow([k, *buckets[k]])
    ab = sum(1 for c in crossings if c[1] == "A_TO_B")
    resumen = f"Video: {src.name}\nOrientación: {a.orientation}\nA→B: {ab}\nB→A: {len(crossings) - ab}\nTotal: {len(crossings)}\n"
    (out_dir / "resumen.txt").write_text(resumen, encoding="utf-8")
    print(resumen + f"Resultados en {out_dir}")


if __name__ == "__main__":
    main()
