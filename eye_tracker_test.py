import os
import time
import math
import cv2
import numpy as np
import mediapipe as mp
from mediapipe.tasks import python as mp_python
from mediapipe.tasks.python import vision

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
DETECTOR_PATH = os.path.join(os.path.dirname(
    os.path.abspath(__file__)), "efficientdet_lite0.tflite")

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
PHONE_CONF = 0.6            # "high confidence" cutoff
PHONE_DETECT_EVERY = 3      # run the detector every Nth frame to save CPU
# keep the flag on briefly so detection flicker doesn't toggle it
PHONE_HOLD_SEC = 2.0

frame_i = 0
phone_seen_until = 0.0
detector = vision.ObjectDetector.create_from_options(det_options)
landmarker = vision.FaceLandmarker.create_from_options(options)
cap = cv2.VideoCapture(0)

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

while True:
    ok, frame = cap.read()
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
        pr = pose.detect_for_video(mp_image, int(now * 1000) + 1)
        neck_ratio = None
        if pr.pose_landmarks:
            pl = pr.pose_landmarks[0]
            nose, ls, rs = pl[0], pl[11], pl[12]
            if min(ls.visibility, rs.visibility) > 0.5:
                shoulder_w = math.hypot((ls.x - rs.x) * w, (ls.y - rs.y) * h)
                mid_y = (ls.y + rs.y) / 2 * h
                # normalized, so distance from camera cancels out
                neck_ratio = (mid_y - nose.y * h) / shoulder_w
                last_neck_time = now
    if frame_i % PHONE_DETECT_EVERY == 0:
        det = detector.detect_for_video(mp_image, int(now * 1000))
        for d in det.detections:
            c = d.categories[0]
            if c.category_name == "cell phone" and c.score >= PHONE_CONF:
                phone_seen_until = now + PHONE_HOLD_SEC
                break
    phone_detected = now < phone_seen_until
    on_screen = desk_focus = False
    head_down = False
    yaw = pitch = 0.0

    if res.face_landmarks and res.facial_transformation_matrixes:
        lm = res.face_landmarks[0]
        yaw, pitch = head_pose(res.facial_transformation_matrixes[0])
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
    if res.face_landmarks and res.facial_transformation_matrixes:
        last_face_time = now
        last_head_down, last_desk_focus = head_down, desk_focus
    elif last_head_down and (now - last_face_time) < LOST_HOLD_SEC:
        # face lost while the head was last seen tilting down: assume still down
        head_down, desk_focus = True, last_desk_focus
    if neck_ratio is not None:
        if on_screen:   # learn your "normal" posture only while you're facing the screen
            neck_baseline = neck_ratio if neck_baseline is None else 0.98 * neck_baseline + 0.02 * neck_ratio
        if neck_baseline:
            neck_down = neck_ratio < NECK_DROP * neck_baseline
    if now - last_neck_time > 2.0:
        neck_down = False   # pose lost, don't hold a stale value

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
    phone = (phone_by_pose or phone_detected) and not desk_focus 

    print(f"focused={focused} desk_focus={desk_focus} phone={phone} "
          f"looking_away={looking_away} yaw={yaw:6.1f} pitch={pitch:6.1f}")

    cv2.imshow("preview", frame)
    key = cv2.waitKey(1) & 0xFF
    if key == ord("q"):
        break
    if key == ord("d"):
        desk_work = not desk_work

cap.release()
cv2.destroyAllWindows()
