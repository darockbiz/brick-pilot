# BrickPilot - Google Play listing

All store texts are in English only.

Files in this folder:
- `icon-512.png` - app icon (512x512)
- `feature-graphic-1024x500.png` - feature graphic (rebuild with `make-graphics.ps1`)
- `screenshots/` - store images, 1920x1080, a headline over real app captures
  (rebuild with `py play-store/make-promo.py play-store/captures play-store/captures play-store/screenshots`)
- `captures/` - raw phone captures the store images are made from
- `privacy-policy.html` - privacy policy, published at https://silentvalet.github.io/brick-pilot/privacy-policy.html
- Signed AAB: `app/build/outputs/bundle/release/app-release.aab`

App details:
- Package: `ro.awebdesign.brickpilot` (cannot change after the first upload)
- Version: 1.5.1 (versionCode 7)
- Price: free, no ads, no in-app purchases
- Category: Tools
- Suggested tags: Robotics, Education, Hobby

---

## English (en-US)

### Title (max 30)
BrickPilot: Robot Autopilot

### Short description (max 80)
Free autopilot and remote for LEGO® and CaDA robots. Your phone drives!

### Full description (max 4000)
Your robot already has motors. BrickPilot gives it eyes and a brain.

Put your Android phone on the robot, tap START and watch it follow a black line on the floor all by itself, through curves and around corners. Want to take over? Switch to remote control and drive it with your thumbs like an RC car.

100% FREE. No ads, no account, no internet, no in-app purchases.

★ AUTOPILOT: LINE FOLLOWING
Stick black electrical tape on the floor and make any track you like. The phone's camera finds the line, plans a smooth path ahead and steers the robot along it.
• Sees the line through curves, U-turns and right angles
• Ignores parquet seams, shadows, stains and other lines at the side
• Lost the line? The robot backs up along its own path and finds it again
• Slows down in sharp curves and speeds up on the straights
• Steering cars learn from their own wobbles and drive smoother every lap

★ REMOTE CONTROL
Turn the phone into a two-thumb remote. One slider per motor for tracked and wheeled robots, a drive slider and a steering slider for cars with real steering. Let go and the robot stops.

★ WORKS WITH THE ROBOT YOU ALREADY HAVE
• LEGO® Technic Hub 88012 (Control+), tested on real cars
• LEGO® Powered Up Hub 88009 and LEGO® BOOST Move Hub 88006 (same protocol)
• CaDA C83001, C83002 and C83003 tracked robots: the phone replaces the original remote

★ ANY BUILD
• Differential: two motors on the rear wheels, turns by speed difference and can spin in place
• Real steering: a steering motor in front and a drive motor. The app calibrates the steering by itself on every connect and never forces it against the end stops
• Tracks: CaDA robots turn on the spot like a tank

★ SEE WHAT THE ROBOT SEES
The camera view shows the line the robot found and the point it is aiming at, so you know exactly what it is thinking.

★ TUNE IT WITHOUT WRITING CODE
Speed, turning and steering sliders. Reverse any motor with one tap to match your build. Landscape or portrait: the screen follows however the phone is mounted.

★ SAFE BY DESIGN
A big STOP button, and a tap on the camera view stops too. The motors brake on their own if the app stops sending commands or you leave the app.

PERFECT FOR
Kids and parents building together, robotics clubs, STEM classes, and anyone with a LEGO® Technic or CaDA set who wants it to do more than sit on a shelf.

WHAT YOU NEED
• A compatible hub with two motors (LEGO®: ports A and B)
• A holder that keeps the phone on the robot, rear camera looking forward and a little down
• Android 8.0 or newer with Bluetooth Low Energy

PRIVACY
The app has no internet access. Camera frames are analysed only in the phone's memory and are never saved or sent anywhere.

LEGO®, Powered Up, BOOST and Control+ are trademarks of the LEGO Group, which does not sponsor, authorize or endorse this app. CaDA is a trademark of its owner, which does not sponsor or endorse this app. BrickPilot is an independent app.

---

## Answers for the Play Console forms

### Data safety
- Does the app collect or share any of the required user data types? **No.**
- Reason: the app has no INTERNET permission, so it cannot send data. Camera frames are processed on the device only and are not stored. Location (Android 11 and older only) is required by the system for Bluetooth scanning and is never read.
- Encryption in transit / data deletion: not applicable, no data is collected.

### App access
- All features are available without restrictions (no account, no login).
- Note for the reviewer: the app needs a Bluetooth hub (LEGO® Wireless Protocol or CaDA) to move the motors; without a hub the camera and the line detection still work and are shown on screen.

### Ads
- Does the app contain ads? **No.**

### Content rating (IARC questionnaire)
- Category: All Other App Types (Utility).
- Violence, sexuality, language, drugs, gambling, user interaction, location sharing, digital purchases: **No** to all.
- Expected result: PEGI 3 / Everyone.

### Target audience
- Recommended: 13+ (13-15, 16-17, 18+). The app is a hobby robotics tool, not made specifically for children.
- Choosing age groups under 13 puts the app in the Families program, with extra requirements.

### Declarations
- News app: No. Health app: No. Government app: No. Financial services: No.
- Sensitive permissions: CAMERA (reason: the robot sees the floor), BLUETOOTH_SCAN/CONNECT (reason: talking to the robot's hub). Location only on Android 11 and older, for Bluetooth scanning.
