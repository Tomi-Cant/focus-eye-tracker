import os
import time
import math
import threading
import socket
import json
import hmac
import qrcode
from qrcode.constants import ERROR_CORRECT_M
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qs, urlparse
import cv2
import numpy as np
import mediapipe as mp
from mediapipe.tasks import python as mp_python
from mediapipe.tasks.python import vision
# next is like a pomodoro timer or sum like that, but it doesn't work well with the eye tracker because
# it needs to run in the same thread as the camera capture. So we just use a simple time-based approach instead.
MODEL_PATH = os.path.join(os.path.dirname(
    os.path.abspath(__file__)), "face_landmarker.task")

options = vision.FaceLandmarkerOptions(
    base_options=mp_python.BaseOptions(model_asset_path=MODEL_PATH),
    running_mode=vision.RunningMode.VIDEO,
    num_faces=1,
    output_facial_transformation_matrixes=True,
    min_face_detection_confidence=0.3,
    min_face_presence_confidence=0.3,
    min_tracking_confidence=0.3,
)
DETECTOR_PATH = os.path.join(os.path.dirname(os.path.dirname(os.path.dirname(
    os.path.abspath(__file__)))), "efficientdet_lite0.tflite")

det_options = vision.ObjectDetectorOptions(
    base_options=mp_python.BaseOptions(model_asset_path=DETECTOR_PATH),
    running_mode=vision.RunningMode.VIDEO,
    score_threshold=0.5,
    category_allowlist=["cell phone"],
    max_results=3,
)
POSE_PATH = os.path.join(os.path.dirname(
    os.path.abspath(__file__)), "pose_landmarker_lite.task")
pose = vision.PoseLandmarker.create_from_options(
    vision.PoseLandmarkerOptions(
        base_options=mp_python.BaseOptions(model_asset_path=POSE_PATH),
        running_mode=vision.RunningMode.VIDEO,
        num_poses=1,
    )
)

NECK_DROP = 0.75      # below 75% of your normal nose-to-shoulder distance = head down
POSE_EVERY = 2        # run pose every Nth frame
neck_baseline = None
neck_ratio = None
neck_down = False
last_neck_time = 0.0
PHONE_CONF = 0.45            # "high confidence" cutoff
PHONE_DETECT_EVERY = 3      # run the detector every Nth frame to save CPU
# keep the flag on briefly so detection flicker doesn't toggle it
PHONE_HOLD_SEC = 2.0
PORT = 3000
PAIR_FILE = os.path.join(os.path.dirname(
    os.path.abspath(__file__)), "pairing.json")
PHONE_APP_HOLD_SEC = 60
phone_app_until = 0.0
phone_app_name = None


def local_ip():
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("10.255.255.255", 1))
        return sock.getsockname()[0]
    except Exception:
        return "127.0.0.1"
    finally:
        sock.close()


# NOTE: the "secret" token below is a TESTING PLACEHOLDER only.
# It will be replaced by a token read from a local environment variable (or a
# passcode entered in the companion app) once that app exists. Do not rely on
# it for real security, and keep port 3000 on a trusted network until then.
def load_token():
    try:
        with open(PAIR_FILE) as pairing_file:
            return json.load(pairing_file)["token"]
    except Exception:
        token = "secret"
        with open(PAIR_FILE, "w") as pairing_file:
            json.dump({"token": token}, pairing_file)
        return token


TOKEN = load_token()


def show_pair_qr():
    url = f"http://{local_ip()}:{PORT}/hook?token={TOKEN}&event="
    qr = qrcode.QRCode(
        border=4,
        error_correction=qrcode.ERROR_CORRECT_M,
    )
    qr.add_data(url)
    qr.make(fit=True)
    matrix = np.array(qr.get_matrix(), dtype=np.uint8)
    img = np.asarray(np.where(matrix, 0, 255), dtype=np.uint8)
    scale = 10
    img = cv2.resize(
        img,
        (img.shape[1] * scale, img.shape[0] * scale),
        interpolation=cv2.INTER_NEAREST,
    )
    cv2.imshow("Pair QR", img)
    print("Pair URL:", url)


def close_pair_qr():
    global qr_open, qr_until
    try:
        if cv2.getWindowProperty(
                "Pair QR", cv2.WND_PROP_VISIBLE) >= 1:
            cv2.destroyWindow("Pair QR")
    except cv2.error:
        pass
    qr_open = False
    qr_until = 0.0


class PhoneHook(BaseHTTPRequestHandler):
    def do_GET(self):
        global phone_app_until, phone_app_name
        url = urlparse(self.path)
        query = parse_qs(url.query)
        token = query.get("token", [""])[0]
        if url.path != "/hook" or not hmac.compare_digest(
                token.encode(), TOKEN.encode()):
            self.send_response(403)
            self.end_headers()
            return
        event = query.get("event", [""])[0]
        if event == "open":
            phone_app_name = query.get("app", ["?"])[0]
            phone_app_until = time.time() + PHONE_APP_HOLD_SEC
        elif event == "close":
            phone_app_until = 0.0
        self.send_response(200)
        self.end_headers()

    def log_message(self, fmt, *args):
        print("hook:", self.path.split("token=")[0], flush=True)


threading.Thread(
    target=lambda: HTTPServer(
        ("0.0.0.0", PORT), PhoneHook).serve_forever(),
    daemon=True,
).start()

frame_i = 0
phone_seen_until = 0.0
detector = vision.ObjectDetector.create_from_options(det_options)
landmarker = vision.FaceLandmarker.create_from_options(options)
cap = cv2.VideoCapture(0)
cap.set(cv2.CAP_PROP_FRAME_WIDTH, 1280)
cap.set(cv2.CAP_PROP_FRAME_HEIGHT, 720)

# ---- settings -------------------------------------------------------
desk_work = True          # set from your app; press 'd' in the preview to toggle
# how long to assume "still looking down" after the face vanishes
LOST_HOLD_SEC = 20
last_face_time = 0.0
last_head_down = False
last_desk_focus = False
DOWN_SIGN = 1             # flip to -1 if "head down" shows a negative pitch
HEAD_DOWN_DEG = 20        # pitch beyond this counts as looking down
DESK_YAW_TARGET = 20      # degrees left or right
DESK_YAW_TOL = 6         # so roughly 23-47 degrees counts
PHONE_SEC = 6             # seconds of sustained looking down before flagging phone
OFFSCREEN_GRACE = 6.0
POSE_TURN_MIN, POSE_TURN_MAX = 0.25, 0.7
# ---------------------------------------------------------------------

# (iris center, outer corner, inner corner, upper lid, lower lid)
L = (468, 33, 133, 159, 145)
R = (473, 263, 362, 386, 374)


def P(lm, i, w, h):
    return np.array([lm[i].x * w, lm[i].y * h])


def eye_open_ratio(lm, idx, w, h):
    iris, a, b, up, lo = (P(lm, i, w, h) for i in idx)
    return np.linalg.norm(up - lo) / np.linalg.norm(b - a)


def head_pose(M):
    """Return (yaw, pitch) in degrees from the 4x4 facial transformation matrix."""
    R3 = np.array(M)[:3, :3]
    sy = math.hypot(R3[0, 0], R3[1, 0])
    pitch = math.degrees(math.atan2(R3[2, 1], R3[2, 2]))
    yaw = math.degrees(math.atan2(-R3[2, 0], sy))
    return yaw, pitch


last_on_screen = time.time()
down_since = None


def ip(lm, i, w, h):
    return (int(lm[i].x * w), int(lm[i].y * h))


def draw_face(img, lm, M, w, h, dense=True):
    # all 478 points as faint dots
    if dense:
        for i in range(len(lm)):
            cv2.circle(img, ip(lm, i, w, h), 1, (110, 110, 110), -1)

    # optional face outline, skipped silently if this MediaPipe version names it differently
    try:
        conns = vision.FaceLandmarksConnections.FACE_LANDMARKS_FACE_OVAL
        for c in conns:
            cv2.line(img, ip(lm, c.start, w, h), ip(
                lm, c.end, w, h), (160, 160, 160), 1)
    except Exception:
        pass

    # eye geometry used for the gaze ratios
    for idx in (L, R):
        iris, a, b, up, lo = (ip(lm, i, w, h) for i in idx)
        # eye width (corner to corner)
        cv2.line(img, a, b, (255, 200, 0), 1)
        cv2.line(img, up, lo, (0, 200, 255), 1)     # openness (lid to lid)
        for pt in (a, b, up, lo):
            cv2.circle(img, pt, 3, (0, 0, 255), -1)
        cv2.circle(img, iris, 3, (0, 255, 0), -1)
    for i in range(468, 478):                        # iris rings
        cv2.circle(img, ip(lm, i, w, h), 1, (0, 255, 0), -1)

    # head pose reference points: nose, cheeks, forehead, chin
    nose, lc, rc = ip(lm, 1, w, h), ip(lm, 234, w, h), ip(lm, 454, w, h)
    top, chin = ip(lm, 10, w, h), ip(lm, 152, w, h)
    cv2.line(img, lc, rc, (255, 255, 0), 1)
    cv2.line(img, top, chin, (255, 255, 0), 1)
    for pt in (nose, lc, rc, top, chin):
        cv2.circle(img, pt, 4, (255, 0, 255), -1)

    # head orientation axes from the transformation matrix (red=x, green=y, blue=z)
    if M is not None:
        R3 = np.array(M)[:3, :3]
        R3 = R3 / np.linalg.norm(R3[:, 0])
        for col, color in ((0, (0, 0, 255)), (1, (0, 255, 0)), (2, (255, 0, 0))):
            # flip these signs if the axes look mirrored
            dx, dy = R3[0, col], -R3[1, col]
            cv2.line(
                img, nose, (int(nose[0] + dx * 80), int(nose[1] + dy * 80)), color, 2)


def draw_pose(img, pl, w, h):
    nose, ls, rs = pl[0], pl[11], pl[12]
    n = (int(nose.x * w), int(nose.y * h))
    l = (int(ls.x * w), int(ls.y * h))
    r = (int(rs.x * w), int(rs.y * h))
    mid = ((l[0] + r[0]) // 2, (l[1] + r[1]) // 2)
    cv2.line(img, l, r, (0, 165, 255), 2)            # shoulder line
    # the "neck" the ratio measures
    cv2.line(img, mid, n, (0, 165, 255), 2)
    for pt in (n, l, r, mid):
        cv2.circle(img, pt, 5, (0, 165, 255), -1)


def draw_hud(img, lines):
    for k, (text, color) in enumerate(lines):
        cv2.putText(img, text, (10, 22 + 22 * k),
                    cv2.FONT_HERSHEY_SIMPLEX, 0.55, color, 1, cv2.LINE_AA)


cv2.namedWindow("preview")
cv2.createTrackbar("brightness", "preview", 100, 200,
                   lambda v: None)  # 100 = unchanged
cv2.createTrackbar("contrast",   "preview", 100, 300,
                   lambda v: None)  # 100 = unchanged
cv2.createTrackbar("hue",        "preview", 0,   179,
                   lambda v: None)  # 0 = unchanged
show_mesh = True
last_pose_lm = None
phone_boxes = []
last_yaw, last_pitch = 0.0, 0.0
turn_ratio = None
qr_open = False
qr_until = 0.0
while True:
    ok, frame = cap.read()
    alpha = cv2.getTrackbarPos("contrast", "preview") / 100
    beta = cv2.getTrackbarPos("brightness", "preview") - 100
    frame = cv2.convertScaleAbs(frame, alpha=alpha, beta=beta)
    if not ok:
        break
    h, w = frame.shape[:2]

    rgb = np.ascontiguousarray(cv2.cvtColor(frame, cv2.COLOR_BGR2RGB))
    mp_image = mp.Image(image_format=mp.ImageFormat.SRGB, data=rgb)
    now = time.time()
    res = landmarker.detect_for_video(mp_image, int(now * 1000))
    frame_i += 1
    if frame_i % POSE_EVERY == 0:
        # +1: its own timestamp stream
        pose_frame = cv2.resize(frame, (h, h), interpolation=cv2.INTER_AREA)
        pose_rgb = np.ascontiguousarray(
            cv2.cvtColor(pose_frame, cv2.COLOR_BGR2RGB))
        pose_image = mp.Image(
            image_format=mp.ImageFormat.SRGB, data=pose_rgb)
        pr = pose.detect_for_video(pose_image, int(now * 1000) + 1)
        neck_ratio = None
        turn_ratio = None
        last_pose_lm = None
        if pr.pose_landmarks:
            pl = pr.pose_landmarks[0]
            nose, ls, rs = pl[0], pl[11], pl[12]
            if min(ls.visibility, rs.visibility) > 0.5:
                last_pose_lm = pl
                shoulder_w = math.hypot((ls.x - rs.x) * w, (ls.y - rs.y) * h)
                if shoulder_w > 0:
                    mid_x = (ls.x + rs.x) / 2 * w
                    turn_ratio = (nose.x * w - mid_x) / shoulder_w
                    mid_y = (ls.y + rs.y) / 2 * h
                    # normalized, so distance from camera cancels out
                    neck_ratio = (mid_y - nose.y * h) / shoulder_w
                last_neck_time = now
    if frame_i % PHONE_DETECT_EVERY == 0:
        det = detector.detect_for_video(mp_image, int(now * 1000))
        phone_boxes = []
        for d in det.detections:
            c = d.categories[0]
            bb = d.bounding_box
            phone_boxes.append(
                (bb.origin_x, bb.origin_y, bb.width, bb.height, c.score))
            if c.category_name == "cell phone" and c.score >= PHONE_CONF:
                phone_seen_until = now + PHONE_HOLD_SEC
    phone_detected = now < phone_seen_until
    on_screen = desk_focus = False
    head_down = False
    yaw = pitch = 0.0

    if res.face_landmarks and res.facial_transformation_matrixes:
        lm = res.face_landmarks[0]
        yaw, pitch = head_pose(res.facial_transformation_matrixes[0])
        last_yaw, last_pitch = yaw, pitch
        pitch_down = pitch * DOWN_SIGN

        ear = (eye_open_ratio(lm, L, w, h) + eye_open_ratio(lm, R, w, h)) / 2
        eyes_open = ear > 0.12

        head_down = pitch_down > HEAD_DOWN_DEG
        facing = abs(yaw) < 20 and abs(pitch) < 20
        on_screen = eyes_open and facing

        desk_focus = (
            desk_work
            and head_down
            and abs(abs(yaw) - DESK_YAW_TARGET) < DESK_YAW_TOL
        )
    if not res.face_landmarks and abs(last_yaw) > 10:
        print(
            f"face lost at yaw ~{last_yaw:.0f}, pitch ~{last_pitch:.0f}")
    if res.face_landmarks and res.facial_transformation_matrixes:
        last_face_time = now
        last_head_down, last_desk_focus = head_down, desk_focus
    elif (now - last_face_time) < LOST_HOLD_SEC and (
            last_head_down or abs(last_yaw) > 15):
        head_down, desk_focus = True, last_desk_focus
    if neck_ratio is not None:
        if on_screen:   # learn your "normal" posture only while you're facing the screen
            neck_baseline = neck_ratio if neck_baseline is None else 0.98 * \
                neck_baseline + 0.02 * neck_ratio
        if neck_baseline:
            neck_down = neck_ratio < NECK_DROP * neck_baseline
    if now - last_neck_time > 2.0:
        neck_down = False   # pose lost, don't hold a stale value
    if not res.face_landmarks and turn_ratio is not None:
        desk_focus = (
            desk_work
            and neck_down
            and POSE_TURN_MIN < abs(turn_ratio) < POSE_TURN_MAX
        )

    head_down = head_down or neck_down
    focused = on_screen or desk_focus

    if focused:
        last_on_screen = now
    looking_away = (now - last_on_screen) > OFFSCREEN_GRACE

    # phone: head down, but not in the desk-work position, held for a while
    phone_pose = head_down and not desk_focus
    if phone_pose:
        if down_since is None:
            down_since = now
    else:
        down_since = None
    phone_by_pose = down_since is not None and (now - down_since) > PHONE_SEC
    phone_app_open = now < phone_app_until
    phone = phone_by_pose or phone_detected or phone_app_open


    vis = frame.copy()
    if show_mesh:
        if res.face_landmarks:
            M = res.facial_transformation_matrixes[0] if res.facial_transformation_matrixes else None
            draw_face(vis, res.face_landmarks[0], M, w, h)
        if last_pose_lm is not None:
            draw_pose(vis, last_pose_lm, w, h)
        for (bx, by, bw, bh, sc) in phone_boxes:
            cv2.rectangle(vis, (bx, by), (bx + bw, by + bh), (0, 0, 255), 2)
            cv2.putText(vis, f"phone {sc:.2f}", (bx, by - 6),
                        cv2.FONT_HERSHEY_SIMPLEX, 0.5, (0, 0, 255), 1)
        ok_c, bad_c = (0, 220, 0), (0, 0, 255)
        nr = f"{neck_ratio:.2f}" if neck_ratio is not None else "--"
        nb = f"{neck_baseline:.2f}" if neck_baseline else "--"
        draw_hud(vis, [
                (f"yaw {yaw:6.1f}  pitch {pitch:6.1f}", (255, 255, 255)),
                (f"neck ratio {nr} / baseline {nb}", (255, 255, 255)),
                (f"turn ratio {turn_ratio:.2f}" if turn_ratio is not None else
                 "turn ratio --", (255, 255, 255)),
                (f"focused {focused}", ok_c if focused else bad_c),
                (f"desk_focus {desk_focus}  desk_work {desk_work}",
                 ok_c if desk_focus else (200, 200, 200)),
                (f"head_down {head_down}  neck_down {neck_down}",
                 bad_c if head_down else (200, 200, 200)),
                (f"phone {phone}  (pose {phone_by_pose}, detect {phone_detected})",
                 bad_c if phone else (200, 200, 200)),
        ])
    hue = cv2.getTrackbarPos("hue", "preview")
    if hue:
        hsv = cv2.cvtColor(vis, cv2.COLOR_BGR2HSV)
        hsv[..., 0] = (hsv[..., 0].astype(int) + hue) % 180
        vis = cv2.cvtColor(hsv, cv2.COLOR_HSV2BGR)
    # cap = cv2.VideoCapture(0, cv2.CAP_DSHOW)
    cap.set(cv2.CAP_PROP_BRIGHTNESS, 128)
    cap.set(cv2.CAP_PROP_CONTRAST, 128)
    cap.set(cv2.CAP_PROP_AUTO_EXPOSURE, 0.75)   # 0.75 = auto, 0.25 = manual on many DirectShow cameras
    cv2.imshow("preview", vis)
    key = cv2.waitKey(1) & 0xFF
    if qr_open:
        try:
            qr_visible = cv2.getWindowProperty(
                "Pair QR", cv2.WND_PROP_VISIBLE) >= 1
        except cv2.error:
            qr_visible = False
        if not qr_visible:
            qr_open = False
            qr_until = 0.0
    if qr_open and time.time() >= qr_until:
        close_pair_qr()
    if key == ord("q") or key== ord("Q"):
        break
    if key == ord("d") or key == ord("D"):
        desk_work = not desk_work
    if key == ord("m") or key== ord("M"):
        show_mesh = not show_mesh
    if key == ord("p") or key==ord ("P"):
        if qr_open:
            close_pair_qr()
        else:
            show_pair_qr()
            qr_until = time.time() + 15
            qr_open = True
cap.release()
cv2.destroyAllWindows()
