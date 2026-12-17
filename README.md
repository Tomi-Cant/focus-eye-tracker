# Focus Eye Tracker

A webcam-based focus tracker that is on its way to becoming a **Pomodoro-style work companion**: it watches for the moments you look away or get distracted, so you can stay on track during a work session.

> **Status: work in progress.** The detection prototype (`eye_tracker_test.py`) works today. The Pomodoro timer is planned but not built yet.

## What it does today

The script opens your webcam, runs several MediaPipe models on each frame, and combines their signals to decide whether you are focused, looking away, or on your phone. Everything is shown live in a debug preview window.

| Signal | How it is detected |
| --- | --- |
| **Looking at the screen** | Face landmarks give head yaw and pitch (from the facial transformation matrix) and an eye-openness ratio. Eyes open and head within 20 degrees of straight on counts as on-screen. |
| **Desk work** | Head down and turned slightly to one side counts as writing or reading at your desk rather than as a distraction. Toggle it with `d`. |
| **Posture** | Pose landmarks measure the nose-to-shoulder distance, normalized by shoulder width so camera distance cancels out. It learns your normal posture (a slow moving average, updated only while you face the screen) and flags a drop of more than 25%. |
| **Looking away** | You are marked as looking away after 6 seconds without being on-screen or in desk-work position. |
| **Phone use** | Any one of: head down outside the desk-work position for 6 seconds, a phone detected in frame (object detector, confidence of 0.45 or more), or a phone activity event from the pairing hook below. |

Hold timers and grace periods keep detections from flickering on and off.

## Controls

| Key | Action |
| --- | --- |
| `q` | Quit |
| `d` | Toggle desk-work mode |
| `m` | Toggle the face/pose/phone overlay |
| `p` | Show or hide the phone pairing QR code (closes itself after 15 seconds) |

The preview window also has brightness, contrast and hue sliders for difficult lighting.

## Setup

1. Install Python 3 and the dependencies:

   ```bash
   pip install opencv-python numpy mediapipe qrcode
   ```

2. Keep these model files in the same folder as the script (they are included in this repo):

   - `face_landmarker.task`
   - `pose_landmarker_lite.task`
   - `efficientdet_lite0.tflite`

3. Run it:

   ```bash
   python eye_tracker_test.py
   ```

   Allow the script to access your webcam and keep the tracker and preview window running. Use `q` to quit, `d` to toggle desk-work mode, `m` to show or hide the overlays, and `p` to show or hide the pairing QR code.

Your webcam is used for detection. Frames are processed locally on your machine and are not saved or uploaded.

## Phone activity hook

The tracker runs a small HTTP server on port `3000` so a phone can tell it when you open or close an app. Press `p` to show a QR code that encodes the hook URL for your computer's local network address:

```
http://<your-computer-ip>:3000/hook?token=<token>&event=
```

To connect the phone to the hook:

1. Start the tracker and make sure the phone and computer are on the same local network.
2. Install and run the iPhone **Scan Pairing (Standalone)** shortcut.
3. Press `p` in the tracker to display the QR code, then use the running scan shortcut to scan the QR code and pair the devices.

The phone (for example through a shortcut or automation) calls the same URL with:

iPhone Shortcuts:

- Scan Pairing (Standalone)

   <https://www.icloud.com/shortcuts/270ec44093774de2a30b282b4adfb627>
- Open (Add to App -> is Opened, Under Automations)

   <https://www.icloud.com/shortcuts/c084c89e53164353b72df2ffe20dfe68>
- Close (Add to App -> is Closed, Under Automations)

   <https://www.icloud.com/shortcuts/d211587f604745058b62410b25b81994>

Andriod Equivalents:

- Coming soon

Functions:

- `event=open&app=<name>`: marks the phone as in use for up to 60 seconds
- `event=close`: clears it immediately

Requests with a missing or wrong token get a `403`.

### Pairing token: testing placeholder

The pairing token is currently a **testing placeholder** (`secret`). On first run it is written to `pairing.json`, which is git-ignored. This is only meant for development and is **not secure**.

It will be replaced by a token read from a **local environment variable**, or by a **passcode entered in the companion app**, once that app is built. Until then, only run the tracker on a network you trust.

## Roadmap

- [ ] Pomodoro-style timer that works with the camera loop
- [ ] Alarm/Alert system to get you back on track
- [ ] Replace the placeholder token with an environment variable or passcode

## Tech

Python, OpenCV, MediaPipe (Face Landmarker, Pose Landmarker, EfficientDet-Lite object detection), NumPy, `qrcode`, iPhone shortcuts.
