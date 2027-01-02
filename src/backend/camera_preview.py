"""Lightweight webcam preview script for Focus Eye Tracker.

Usage:
    python src/backend/camera_preview.py            # Opens an OpenCV preview window (press 'q' to quit)
    python src/backend/camera_preview.py --stream   # Streams length-prefixed JPEG frames to stdout for JavaFX
"""

import argparse
import signal
import struct
import sys
import time
import cv2


running = True


def _handle_stop(signum, frame):
    global running
    running = False


def parse_args():
    parser = argparse.ArgumentParser(description="Webcam preview for Focus Eye Tracker")
    parser.add_argument(
        "--stream",
        action="store_true",
        help="Write length-prefixed JPEG frames to stdout instead of opening a window.",
    )
    parser.add_argument("--camera", type=int, default=0, help="Camera index (default: 0)")
    parser.add_argument("--width", type=int, default=640, help="Capture width (default: 640)")
    parser.add_argument("--height", type=int, default=480, help="Capture height (default: 480)")
    parser.add_argument("--fps", type=float, default=20.0, help="Target frame rate (default: 20)")
    parser.add_argument("--quality", type=int, default=75, help="JPEG quality 1-100 (default: 75)")
    return parser.parse_args()


def open_camera(index, width, height):
    candidates = [index] + [i for i in range(3) if i != index]
    backends = [
        getattr(cv2, "CAP_DSHOW", cv2.CAP_ANY),
        getattr(cv2, "CAP_MSMF", cv2.CAP_ANY),
        cv2.CAP_ANY,
    ]

    for camera_index in candidates:
        for backend in dict.fromkeys(backends):
            cap = cv2.VideoCapture(camera_index, backend)
            if not cap.isOpened():
                cap.release()
                continue

            cap.set(cv2.CAP_PROP_FRAME_WIDTH, width)
            cap.set(cv2.CAP_PROP_FRAME_HEIGHT, height)
            ok, _ = cap.read()
            if ok:
                return cap
            cap.release()

    return None


def main():
    signal.signal(signal.SIGTERM, _handle_stop)
    signal.signal(signal.SIGINT, _handle_stop)

    args = parse_args()
    cap = open_camera(args.camera, args.width, args.height)
    if cap is None:
        print(f"Error: could not open camera {args.camera}", file=sys.stderr, flush=True)
        return 1

    frame_interval = 1.0 / max(args.fps, 1.0)
    encode_params = [int(cv2.IMWRITE_JPEG_QUALITY), max(1, min(100, args.quality))]
    stdout_buf = sys.stdout.buffer

    try:
        if not args.stream:
            cv2.namedWindow("Camera Preview")

        while running:
            loop_start = time.monotonic()
            ok, frame = cap.read()
            if not ok:
                print("Error: failed to read frame from camera", file=sys.stderr, flush=True)
                time.sleep(0.05)
                continue

            if args.stream:
                encoded_ok, buf = cv2.imencode(".jpg", frame, encode_params)
                if not encoded_ok:
                    continue
                payload = buf.tobytes()
                try:
                    stdout_buf.write(struct.pack(">I", len(payload)))
                    stdout_buf.write(payload)
                    stdout_buf.flush()
                except (BrokenPipeError, OSError):
                    break
            else:
                cv2.imshow("Camera Preview", frame)
                key = cv2.waitKey(1) & 0xFF
                if key in (ord("q"), ord("Q")):
                    break

            elapsed = time.monotonic() - loop_start
            sleep_time = frame_interval - elapsed
            if sleep_time > 0:
                time.sleep(sleep_time)
    finally:
        cap.release()
        if not args.stream:
            cv2.destroyAllWindows()

    return 0


if __name__ == "__main__":
    sys.exit(main())
