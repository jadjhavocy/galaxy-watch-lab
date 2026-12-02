# Galaxy Watch Lab

Wear OS sensor exploration, 3D wrist tracking and gesture control for Galaxy Watch5 Pro (SM-R920).

## Current: v0.8 — music control by gestures

The watch recognizes wrist/forearm gestures on-device and sends commands to a phone companion that controls
whatever is playing (Yandex Music, SoundCloud, ...): double twist = play/pause, swing away/toward = next/previous,
flick up/down = volume. See [Gestures v0.8](docs/GESTURES_V08.md).

Modules: `gesture-core` (pure Kotlin detector, tests, replay tool), `wear` (Galaxy Watch app), `mobile` (phone companion).
`index.html` + `tools/receiver.py` remain the desktop lab: 3D wrist view, raw IMU stream and labelled recordings.

## Roadmap

1. Browser-based 3D motion simulator (done).
2. Wear OS accelerometer/gyroscope logger (done: JSONL recordings, screen-off experiments).
3. Watch-to-desktop stream, timestamping (done over ADB; reconnect/LAN pending).
4. Orientation fusion and wrist-axis calibration.
5. Gesture classification and false-positive tests (v0.8: rule-based detector; tuning on real recordings pending).
6. Android media controller for Yandex Music and SoundCloud (v0.8: phone companion, media keys).

Single wrist IMU does not reconstruct finger joint poses or absolute hand position. These need additional instrumentation or validated inference.


## Sensor Bridge v0.4

Open the repo in Android Studio to sync the `wear` module. See [Sensor Bridge docs](docs/SENSOR_BRIDGE.md).
