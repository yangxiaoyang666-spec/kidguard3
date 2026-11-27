# KidGuard – too-close-to-screen lock (Windows + Android)

Behaviour: camera estimates the child's distance from face size. Closer than the threshold for ~0.8 s ->
fullscreen top-most English warning that blocks the screen. Back at threshold+5 cm for 1 s -> auto-unlock.
Parent password protects settings, quitting and the "Parent unlock" button (10-minute pause).

## Windows
1. Install Python 3.9+ (64-bit). `pip install "opencv-python>=4.8,<5"` (OpenCV 5 no longer ships the face model files)
2. Run: `python kidguard.py` (first run asks you to set the parent password)
3. Make an .exe: double-click `build_exe.bat` -> `dist\KidGuard.exe`
4. Parent Settings: threshold (cm), Calibrate (child sits at a known distance, enter it, click), start with Windows.
Tips: run the child's session under a standard (non-admin) account and disable Task Manager
(Group Policy / Family Safety) so the app cannot be killed.

## Android (Android 8.0+)
1. Open the `android` folder in Android Studio (Hedgehog or newer), let Gradle sync.
2. Build > Build APK(s), or Run on a phone/tablet.
3. In the app: Start protection -> set password -> allow "Display over other apps" -> allow camera.
4. Parent settings: threshold, calibration (protection must be running), stop protection.
Tips: disable uninstall via Family Link / a device-admin or kiosk tool; lock the app's battery setting to "Unrestricted".

## Accuracy
Distance = k / (face width ÷ image width). Defaults are rough guesses for each camera; calibrate once per device.
Face must face the camera (Haar on Windows detects frontal faces only).

## Cloud build (no local setup)
1. Create a GitHub repo and upload the CONTENTS of this folder (the `.github` folder must be at the repo root).
2. Open the repo's Actions tab -> "Build KidGuard" -> wait ~5-10 min (or click "Run workflow").
3. Open the finished run, scroll to Artifacts, download KidGuard-Windows-exe and KidGuard-Android-apk.
