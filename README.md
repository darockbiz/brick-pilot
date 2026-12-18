# BrickPilot

**Your robot already has motors. BrickPilot gives it eyes and a brain.**

Put an Android phone on your LEGO® Technic or CaDA robot, tap START and watch it follow a black line
on the floor all by itself. Want to take over? Switch to remote control and drive it with your thumbs
like an RC car. Free, no ads, no account, no internet.

<a href="https://play.google.com/store/apps/details?id=ro.awebdesign.brickpilot">Get it on Google Play</a>

![Line following](play-store/screenshots/01-line.png)

| | |
|---|---|
| ![Remote control](play-store/screenshots/02-remote.png) | ![LEGO and CaDA](play-store/screenshots/03-controllers.png) |

- **Autopilot: line following.** Black tape on the floor becomes a race track. The camera finds the
  line, plans a smooth path ahead and steers along it, through curves and right angles. Lost the line?
  The robot backs up along its own path and finds it again.
- **Remote control.** One slider per motor for tracked and wheeled robots, drive + steering sliders for
  cars with real steering. Let go and it stops.
- **Works with the robot you already have.** LEGO® Technic Hub 88012 (tested), Powered Up Hub 88009 and
  BOOST Move Hub 88006 (same protocol, not tried yet), and the **CaDA C83001 / C83002 / C83003** tracked
  robots, where the phone replaces the original remote.
- **Any build.** Differential drive, real steering (calibrated automatically on every connect) or tracks.
- **Safe.** Big STOP button, and the motors brake on their own if the commands stop.

Current version: **1.5.1** (versionCode 7).

Under the hood the phone looks at the floor through its rear camera, finds the line with OpenCV and
drives the motors of the hub over Bluetooth LE. Three kinds of vehicle are supported:

- **Type 1, differential**: two motors on the rear wheels, steering by speed difference.
- **Type 2, steering**: a front steering motor (A) and a drive motor (B).
- **CaDA tracked**: the two motors inside the CaDA hub drive the tracks; it turns by spinning in place.

The obstacle avoidance and object following modes are switched off for now (see *Remote mode* below);
their code is still in `pilot/avoid` and `pilot/target`.

LEGO®, Powered Up, BOOST and Control+ are trademarks of the LEGO Group, which does not sponsor,
authorize or endorse this project. CaDA is a trademark of its owner. BrickPilot is independent.

## Code layout

The code is split into Gradle libraries. Each one has a single job and depends only on the
libraries below it; the app (`:app`) only wires them together.

```
app
├── pilot:avoid   → drive
├── pilot:line    → drive, vision:line → vision:common (OpenCV, CameraX)
├── pilot:target  → drive, vision:target → vision:floor → vision:common
├── hub:lego      → hub:api
└── hub:cada      → hub:api, drive
```

| Library | Package | Contents |
|---|---|---|
| `drive` | `…drive` | Common driving types, pure Kotlin. `Drive` (forward/turn command every behaviour produces), `Drivetrain` (differential mixing, steering + drive ports), `SteeringCalibrator` (type 2 end stops and center), `LineRecovery` (line lost: redo the last steps backwards, then search) |
| `hub/api` | `…hub` | The standard every motor controller follows: `MotorHub` (connect, arm, setMotors, brake, LED, states and events), `HubType` (how a hub is recognised in a BLE scan and created), `HubFinder` (scan for a given `HubType`) |
| `hub/lego` | `…hub.lego` | `LegoHubController` (LEGO Technic Hub 88012, LWP: GATT, write queue, watchdog, encoder, steering motor) and `LegoHubType` |
| `hub/cada` | `…hub.cada` | `CadaHubController` (CaDA hub, FFF0/FFF2 motor and light frames, watchdog), `CadaHubType`, `TrackMixer` (tracked vehicle: straight or spin in place, tuned to CaDA motor power) |
| `vision/common` | `…vision` | `GroundView`: perspective transform to a top-down view of the floor |
| `vision/line` | `…vision.line` | `LineDetector` / `LineResult`: finds the black line, rejects seams, shadows and stains |
| `vision/floor` | `…vision.floor` | `FloorAnalyzer` / `FloorResult`: cleaned 9x7 grid in YUV, floor reference, free[3], distance to the wall ahead |
| `vision/target` | `…vision.target` | `ObjectTracker` / `TrackedTarget`: recognises the target by its colour and tracks it |
| `pilot/avoid` | `…pilot.avoid` | `Avoider`: drive, slow down, spin in place, escape corners (pure Kotlin) |
| `pilot/line` | `…pilot.line` | `PurePursuit`, `LineFollower` (type 1), `LineSteerController` (type 2) |
| `pilot/target` | `…pilot.target` | `ObjectFollower`: turns towards the closest object, keeps the distance |
| `test-support` | `…testing` | `OpenCvForTests`: loads the desktop OpenCV for host unit tests |
| `app` | `ro.awebdesign.brickpilot` | `MainActivity` (UI, permissions, camera, car type), `GridOverlayView` |

Rules that keep it tidy:

- A behaviour (`pilot/*`) turns what a detector (`vision/*`) sees into a `Drive`; it never talks to a hub.
- A controller (`hub/*`) only knows `MotorHub`; it never sees the camera.
- A new controller is a new `hub/<name>` library with a `MotorHub` implementation and a `HubType` object;
  `HubFinder` and the app need no changes beyond offering it in the controller picker.
- Unit tests live next to the library they test; tests that combine several libraries (whole car
  simulations) stay in `app/src/test`.

## Build

```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n ro.awebdesign.brickpilot/.MainActivity
```

Needs JDK 17 and Android SDK 36 (`local.properties` points to the SDK). Vision uses OpenCV
(`org.opencv:opencv`, native libraries for ARM phones only); the host unit tests run the same vision
code with `org.openpnp:opencv`.

Tests: `./gradlew test` (every library). They cover the vision on synthetic images and on real frames from
a phone (`vision/line/src/test/resources/frames`), and the driving on simulated cars. They do not replace a
run on the real car: the camera perspective and the car geometry are estimates.

## Google Play

- Store build: `./gradlew bundleRelease`, output in `app/build/outputs/bundle/release/app-release.aab`.
- Signing uses `upload-keystore.jks` and `keystore.properties` in the project root. Both are kept out
  of git. **Back them up**: without them you cannot publish updates.
- For every new release raise `versionCode` (and `versionName`) in `app/build.gradle.kts`.
- Store texts, graphics and Play Console form answers: the `play-store/` folder.
- The store name does not contain "LEGO", which is a registered trademark. The brand only appears in
  the description, together with a note that the app is not official.

## All texts are in English

Buttons, dialogs and status messages are in English (`app/src/main/res/values/strings.xml` and the
status lines in the Kotlin code). Code comments stay in Romanian.

## Starting the robot

1. Fresh batteries in the hub. Plug the motors in as described for your car type below.
2. Phone in its holder, landscape or portrait, rear camera facing forward, tilted about 30 degrees
   down. The screen follows the phone's position (see "Screen orientation" below).
3. Start the app and accept the permissions (camera, Bluetooth).
4. On the first start, pick the car type (see below).
5. Tap **CONNECT**, then hold the green button on the hub until it blinks white.
   Once connected the button turns into **DISCONNECT**, the hub LED goes green and the ports with a
   motor are shown at the top. Tapping it again brakes the motors and closes the connection.
6. Type 2 only: wait for the steering calibration to finish (`steering ±N°` in the status).
7. Put the robot on free floor and check the grid: cells in front of the wheels should be green,
   obstacles red. The yellow box is the floor reference and must sit on clean floor.
8. Tap **START** (blue LED). **STOP** brakes at once and leaves autonomous mode.

## Screen orientation

The app rotates with the phone, in all four directions, based on the phone's own sensor. It follows
the phone's position even when auto-rotate is turned off in the system settings, so the phone can be
mounted lying down (landscape) or standing up (portrait).

- Rotating does not restart the app: the hub connection, the steering calibration and autonomous
  driving all continue.
- The camera image is analysed upright in both orientations. In portrait the vision works on a taller,
  narrower image, so the camera sees further ahead and less to the sides; check the
  tilt so the yellow floor box still sits right in front of the wheels.
- Landscape: buttons in the side columns, sliders in one row at the bottom.
- Portrait: CONNECT and MODE at the top left, the status under them, START and STOP side by side at
  the bottom, and one slider per row below them. The car type picker shows the two images one above
  the other.

## Car type

The app asks for the car type on the first start and remembers it. To change it later, tap the small
**TYPE** button in the bottom-left corner. It also works while connected: the car stops, and choosing
type 2 calibrates the steering right away. Each type keeps its own invert settings. If a steering car
does not calibrate on CONNECT or cannot turn, check first that this button says **TYPE 2**.

### Type 1, differential

- **A = rear left motor**, **B = rear right motor**. The car turns by driving the wheels at different
  speeds and spins in place when needed.
- Checkboxes **Inv. A left** (checked by default) and **Inv. B right** (unchecked by default).
- The **Speed** and **Turn** sliders go from 0 % (slowest) to 100 % (fastest).
- The **Turn** slider sets how hard the car turns, independently of the **Speed** slider, because the
  force a turn needs depends on the wheelbase. It applies to every type 1 car, whatever the controller.

### CaDA C83001 / C83002 / C83003 (tracked)

On the first start the app asks for the **controller** first: a LEGO hub or the CaDA hub. LEGO then asks
for the car type (type 1 differential or type 2 steering). CaDA has only one vehicle, the tracked
C8300x, so there is no second question; the corner button reads **CaDA · TRACKS** and opens the
controller picker again. (An earlier "CaDA on wheels" option was removed; `CadaWheelsTest.kt` still
covers the smooth wheel steering it used.)
On **CONNECT** the app searches only for the chosen controller: a LEGO hub by the LWP service it
announces, the CaDA hub by its name (`CaDA PAIR ...`).

- **Steering like a tracked vehicle** (`TrackMixer.kt`): it drives straight, and in a curve it spins in
  place with the tracks running in opposite directions: to the left the right track goes forward and the
  left one backward, to the right the other way round. It spins only when the turn it needs is at least
  as large as its forward motion, and goes back to straight below about a third of it; each state is held
  for at least 250 ms so the motors have time to start. Small and medium corrections stay straight:
  spinning for every correction (from a quarter, as before) made it zig-zag on a straight line. These
  thresholds were chosen with the closed-loop simulation in `TrackDriveTest.kt` (straight line, 25 cm and
  40 cm curves, slow and fast). After getting back to the line it drives at the lowest power for 3 s.
  The status shows the motion, for example `AUTO FOLLOW PIVOT_LEFT`.
- Turn the hub on and **switch off its remote**, then tap **CONNECT**. The phone takes the place of
  the remote.
- Motor 1 is the left wheel (A), motor 2 the right wheel (B). Both invert boxes start unchecked.
- The motors do not turn below about 60 % of their range, so every speed above zero starts there.
  On the tracked vehicle both sliders work the same way, each on its own motion: **Speed** on
  driving straight, **Turn** on spinning in place; neither changes the other. In the lower half of a
  slider the car uses the lowest power (`0xCC`) in pulses (0.4 s for driving, 0.3 s for spinning); the
  share of time it moves grows from 30 % just above 0 % to continuous at 50 %, and the pauses also let
  the camera see the effect of each pulse. The upper half raises the power, up to `0xFF` for driving
  and a little less for spinning. At 0 % that motion is not done at all.
- **Line lost**: see *Getting back to the line* below.
- The hub has no colored LED: its lights turn on while the car drives on its own (START) and off on STOP.
- Protocol, captured from the official CaDA app: frames are written without response to
  characteristic `FFF2` of service `FFF0`. Motors: `33 49 F0 <m1> F0 <m2> FF×8 <sum> CC` with
  `0x80` = stop, `0xFF` / `0x00` = full forward / reverse. Lights:
  `33 50 03 01 00 <0|1> 04 01 00 <0|1> <sum> CC`. `<sum>` is the sum of the bytes between `33` and it.
  The tools in `tools/` (`cada_discover.py`, `cada_protocol.py`, `btsnoop_parse.py`) were used to find it.

### Type 2, steering

- **A = front steering motor**, **B = drive motor**.
- **Steering calibration runs on every CONNECT**, for type 2 only:
  1. motor A turns the wheels all the way left until the end stop,
  2. then all the way right until the other end stop,
  3. the middle of the two ends is stored as the straight-ahead reference and the wheels go there.

  The ends are detected from the motor encoder. The app asks for the position on every step
  (every 50 ms) and keeps the furthest point reached, so a slow or stiff mechanism is followed all the
  way to the stop. An end counts as reached when the motor moves less than 6° in 400 ms. While
  driving, the wheels use 95% of the half travel and always stay at least 3° away from the stops, so
  the mechanism is never forced.
- **START** is enabled only after a successful calibration. If it fails, a dialog offers **Retry**.
  The steering needs physical left and right end stops; without them calibration gives up after
  8 seconds.
- **Steer** slider (50..150%, default 100%, only on type 2): how hard the wheels turn for the same
  command. Raise it if the car does not turn enough, lower it if it weaves on a straight line.
- The steering motor runs at full speed and power while driving, so it reaches the requested angle
  even with the wheels pressed on the floor.
- The car cannot spin in place, so the spins of the autonomous modes become reversing with the
  wheels turned the opposite way, like a three-point turn. The camera does not see behind the car
  during those manoeuvres.
- If the car turns the wrong way, check **Inv. A steer**; if it drives backwards, check
  **Inv. B drive**.

## Reaction time

The time from the camera seeing something to the motors reacting is kept short:

- The Bluetooth connection asks for the high priority interval (7.5..15 ms instead of 30..50 ms).
- Only commands that change are sent; the same speed is not resent on every frame.
- An unconfirmed write waits at most 25 ms before the next one goes out.
- The camera is locked at 30 frames per second, so it does not drop to 15 fps in dim rooms.
- In line mode the car aims further ahead at higher speed and predicts where the aim point will be
  when the command reaches the motors, so it starts a curve before it reaches it. The aim point is
  averaged and the prediction is limited, so detection noise does not jerk the steering.

To measure it on a phone, read the log while driving:

```bash
adb logcat -s BrickPilot
```

It prints the camera frame rate, how old a frame is when it is analysed, the average Bluetooth write
time and the steering calibration results.

## Line mode (follows a black line)

## Remote mode (test the motors)

**MODE: REMOTE** turns the phone into a remote control, to check each motor on its own. The camera is
closed and the screen stays in landscape. Each slider sends its value (-100..100) straight to its motor,
with the invert boxes applied and no pulses or controller in between; let go and it springs back to 0 and
the motor stops. The command is resent every 100 ms while a slider is held, so the hub's 400 ms watchdog
does not brake.

- Tracked vehicle (CaDA) and type 1: two vertical sliders, left screen edge = left track / wheel (A),
  right screen edge = right track / wheel (B).
- Type 2: vertical slider on the left = drive (B), horizontal slider on the right = steering (A), at the
  height of the drive slider's zero. Steering works once it is calibrated; until then only the drive does.

For now line mode and remote mode are the only modes: the obstacle and follow modes are switched off (`ENABLED_MODES`
in `MainActivity.kt`; add `DriveMode.AVOID` and `DriveMode.FOLLOW` back to bring them back, and the
purple button under CONNECT cycles through them again).

- The line: a **black band**, on a lighter floor. The reference is
  `vision/line/src/test/resources/frames/black_band_reference.jpg`: about 6.5% of the frame width at
  the bottom of the picture (`BAND_WIDTH`). A band down to 70% of that is still accepted
  (`MIN_BAND_RATIO`); thin tape, parquet joints and scratches are not. It must be really dark: under 55%
  of the floor brightness, with glare on the band allowed down to 80% next to the black part.
- On screen the line found is drawn in yellow from the bottom up; below the thin horizontal line is
  the area that is analysed. While driving, a cyan circle marks the point on the line the car is
  aiming at. A red frame around the image means the line is not visible.
- How the line is recognised (`LineDetector.kt`, with OpenCV):
  - **two darkness checks**: a pixel counts as line when it is darker than the floor right around it
    (adaptive threshold) and also really black, under 55% of the floor brightness. Parquet joints,
    shadows and grey planks fail this, so they do not merge with the line even when it crosses them;
  - **only band-wide areas survive**: in horizontal strips, a dark area is kept only where an ellipse
    of 70% of the band width fits in it. The ellipse shrinks towards the top with the perspective and
    fits the band whichever way it turns, so curves stay whole, while parquet joints (even one touching
    the band), scratches and small spots disappear;
  - **it must look like a band**: on every row the width across the band is measured, corrected for
    how much the band leans there. The median must be the band width (70% .. 3.5×) and most rows must
    agree with it, i.e. the two edges run parallel, also around a curve;
  - **connected components**: stains and short pieces (less than a fifth of the analysed height),
    thick blobs (shadows, furniture) and the edge of a shadow coming into the picture (dark on one
    side only) are rejected;
  - once a line is followed its thickness is remembered, so a much thinner seam cannot replace it
    when the line leaves the picture;
  - among the candidates, the one that starts right in front of the robot and is closest to where the
    line was in the previous frame wins, so a second line at the side does not steal the robot;
  - the chosen line is turned into a **top-down view** of the floor (perspective transform,
    `GroundView.kt`), so the controller knows its real shape, not the one squeezed by perspective.
  - the band is **followed along its length**, not read row by row: starting where it enters at the
    bottom, it steps along the middle of the band in whatever direction it goes, also around a right
    angle or a U-turn, and never walks back over itself. The positions the controllers use are taken
    along this path, so a band that turns hard to the left shows up as moving to the left. (Read row by
    row, an almost horizontal band gave the middle of the horizontal piece on every row: the line looked
    centred or even on the wrong side, and the car drove on, lost it, backed up and did it again.)
    `SharpTurnTest.kt` checks this on a real screenshot of such a corner.
- **Pure pursuit** (`PurePursuit.kt`): the car aims at the point on the line that lies a certain
  distance ahead and drives the circular arc through it. The distance grows with speed, so at high
  speed the car aims further and turns more smoothly; in a curve the point is to the side, so the car
  turns exactly as much as the curve needs. The aim point is predicted 0.35 s ahead to cover the
  camera, Bluetooth and motor delay. Both car types use it; type 1 turns the arc into a difference in
  wheel speeds, type 2 into a wheel angle. Without a top-down line (no line, or only a very short
  piece) the previous position-based controller takes over. The car also slows down in curves.
- **If the line leaves the image, the robot goes back the way it came**: it replays its last
  2.5 seconds of commands backwards (same arc, reversed), until the line is in view again. Only if it
  still does not see it does it turn towards the side where it saw the line last, for at most
  2 seconds, then it stops. If it does not see the line at START, it stays put.
- The threshold slider is hidden in line mode, where it has no effect; the speed slider applies.
  Start with 60..80% speed.

### Line mode on a type 2 car

A steering car follows the line with its own controller (`LineSteerController.kt`). A plain
proportional controller works at low speed but at high speed it over-corrects: the same wheel angle
turns the car faster the faster it goes, and the command reaches the wheels late (camera, Bluetooth,
steering motor, play in the mechanism). On top of pure pursuit, the controller:

- **slows down** in curves and when the wheels are turned hard, to have time to correct;
- **falls back to a position controller** when there is no usable top-down line. It predicts the
  line about 0.3 s ahead and turns the wheels less at higher speed;
- **learns**: if the car swings across the line twice within 2.5 s, it lowers its speed by 10%. With
  the position controller it also lowers its steering strength by 15%, and steers harder if it stays
  on one side of the line for long. After 3 s steady on the line it slowly returns towards the speed
  you set;
- **remembers** what it learned: the values are saved when you press STOP and loaded on the next
  start. The status line shows `learned steer N% speed N%`. **Long-press the "Steer" label** to reset
  them to 100%.
- when the line leaves the image, it gets back to it as described in *Getting back to the line*.

### Getting back to the line

All cars use the same logic (`LineRecovery.kt` in the `drive` library):

- While it sees the line, the robot remembers its last `MAX_STEPS` (12) **steps**. A step is one
  maneuver with its duration: forward, back, spin left or right, arc left or right (type 2: wheels left,
  straight or right, forward or back). Small corrections within one maneuver do not make new steps, and
  the pauses between the tracked vehicle's pulses do not count.
- When the line is lost it stops for 0.4 s (`PAUSE`), then **redoes the steps backwards, newest first,
  for the same time** (`RETRACE`):
  - tracked vehicle and type 1: every step reversed, so *forward, right, forward* becomes
    *back, left, back*;
  - type 2: the same wheel angle with the speed reversed, so *forward, right, forward* becomes
    *back, back with the wheels right, back*: the car reverses along the same arc.
- As soon as the line is seen in two frames in a row it follows again. The steps already redone are
  used up, the rest stays, so if it loses the line again it carries on from there. A single false frame
  does not end the retrace. The steps are redone exactly as they were driven, pulses and pauses
  included: squeezed into one continuous move, the tracks would turn much further than on the way out.
- If the steps run out without the line (`SEARCH`): it turns in short pulses towards the side where
  the line was last, then twice as far to the other side, then back, with a short stop after each pulse
  so the camera can look. Then it tries short random moves (spin left or right, a little forward or back), each followed by
  a stop. Type 2 cannot spin, so it turns by reversing with the wheels the other way.
- After 15 s of searching (`SEARCH_MS`) it stops (`LOST`).

The status shows `AUTO PAUSE`, `AUTO RETRACE`, `AUTO SEARCH` or `AUTO LOST`.

The **Speed** and **Steer** sliders still apply. At 100% Speed the drive motor runs at full power on
a straight line (less in curves, and less if the car has learned to slow down: check `learned speed`
in the status). Start with Speed at 60..80% and Steer at 100%, then raise the speed step by step; if it
still swings, lower Steer.

These behaviours are checked by simulations in `pilot/line/src/test/.../LineSteerTest.kt` and
`DiffPursuitTest.kt`: car models with the real delay, a rate-limited steering motor, play in the
mechanism (type 2) or motors that need time to reach speed (type 1), on a straight line and on a
1 m radius curve, with and without detection noise. In those models pure pursuit stays within about
3 cm of the line up to 167% speed and 5-6 cm at 200% in a curve, and the old proportional controller
loses the line at high speed. These models are approximations: they do not prove how a given car
behaves, so check on the real car and tune below if needed.

Tuning:
- `PurePursuit.kt`: `LOOKAHEAD_MIN` and `LOOKAHEAD_PER_SPEED` (how far ahead it aims; further =
  smoother but cuts corners), `LATENCY_S` (how far ahead it predicts; raise it if it still overshoots);
- `GroundView.kt`: `TOP_HALF_WIDTH`, the perspective of the top-down view. It depends on the camera
  tilt; the default fits a phone tilted about 30 degrees down;
- `LineSteerController.kt` (type 2): `K_PURSUIT` (arc to wheel angle), `SLOWDOWN`, `STEER_SLOWDOWN`,
  and the learning limits `MIN_LEARNED_GAIN`, `MIN_LEARNED_SPEED`;
- `LineFollower.kt` (type 1): `PURSUIT_TRACK` (arc to wheel speed difference), `SLOWDOWN`,
  `SEARCH_TURN`, `SEARCH_FORWARD`;
- `LineRecovery.kt`: `MAX_STEPS` (how many steps it redoes), `PAUSE_MS`, `SWEEP_MS`, `SEARCH_MS`;
- `LineDetector.kt`: `BAND_WIDTH` (band width at the bottom of the picture; it depends on how high
  the phone is mounted), `MIN_BAND_RATIO` (raise it if seams are still taken for the band, lower it if
  the band is lost), `DARK_RATIO` / `WEAK_RATIO` (how black the band and its glare must be),
  `ADAPTIVE_C` (how much darker than its surroundings a pixel must be), `MIN_SPAN` (shortest accepted
  piece of line), `MAX_THICKNESS`, `SIDE_CONTRAST`, `ROI_TOP`.

## Stopping

- The **STOP** button fills the right column in landscape and sits next to START in portrait.
- While the robot drives on its own, a touch anywhere on the camera image stops it just like STOP.
- STOP also stops a running steering calibration; the dialog then offers **Retry**.

## Safety

- Watchdog: with no new command for 400 ms, both motors brake.
- Leaving the app (onPause) brakes the robot.
- The BLE queue holds at most 8 messages; old ones are dropped, and a new command for a port replaces
  the one not yet sent.

## If it drives badly

**Type 1: the robot drives backwards or spins in place when it should go straight.**
The ports are fixed in code: **A = left motor**, **B = right motor** (looking in the direction the
camera faces). If your cables are swapped, swap them on the hub.

The two checkboxes at the top right are saved automatically on each phone:
- **Inv. A left** (checked by default) and **Inv. B right** (unchecked by default): the direction of
  each motor. The motors are mounted mirrored, so exactly one should be checked.
- spins in place at START on a free floor: both or neither are checked; leave one checked;
- drives backwards: move the check to the other motor.

The checkboxes only change the driving direction; steering follows from the ports. The directions are
covered by the unit tests in `app/src/test` (`./gradlew testDebugUnitTest`).

**Type 2: the car does not turn enough.** Check the `steering ±N°` value after calibration. If it is
small, the calibration did not reach the end stops: look at the "Steering end at" lines in the log.
If it is large and the car still turns too little, raise the **Steer** slider.

**Distance to the wall ahead.** Besides the grid, the free floor is filled pixel by pixel with
OpenCV (flood fill) starting right in front of the robot. On the middle third of the picture, the
first pixel that is no longer floor, turned into the top-down view, gives the distance to the
nearest obstacle or wall ahead. In OBSTACLES mode the robot slows down when it gets closer than about
a third of the visible floor (`SLOW_FRONT` in `Avoider.kt`) and turns away below about a seventh
(`STOP_FRONT`), even if the coarse grid still shows the cells as free. A wall of exactly the same
colour as the floor stays hard to see, as before.

**How it decides what is floor.** The picture is first cleaned with an OpenCV median filter (parquet
joints, texture, noise). The floor is traced starting from the yellow box: the bottom row
from the center outwards, then each column from the bottom up. A cell is floor if it looks like the
floor next to it, so reflections on glossy parquet and wide shadows (which change gradually) stay
floor, while object edges (sudden change) become obstacles. The number in a cell is the difference
compared with the threshold.

**Sees obstacles everywhere (too much red).** Raise the threshold slider (bottom). On patterned
carpets, 20..30.

**Parquet joints.** The picture goes through a median filter before the cells are compared, so a thin
line between boards does not count. A cell over the threshold with no neighbour over the threshold is ignored (stays green).
The number in a cell is the real distance, so it can exceed the threshold even when the cell is green.
If the boards have very different shades, raise the threshold.

**Drives into obstacles (too much green).** Lower the threshold. On even parquet 8..12 works too.
Obstacles of the same colour as the floor cannot be seen by the algorithm, however you tune it.

**Camera tilt.** The top 35% of the frame is ignored. The bottom row of the grid should be the floor
right in front of the wheels.
- If distant walls or furniture show up in the grid, tilt the camera further down.
- If the bottom row shows the robot's bumper, tilt the camera less or move it further forward.

**Speed.** The **Speed** slider (bottom, 40..200%) scales every movement in every mode: driving,
turning, reversing and spinning. It is saved automatically.

**What it does in front of an obstacle (OBSTACLES mode).**
1. Free road: drives forward and steers gently towards the freer side.
2. Obstacle at medium distance: slows down and turns towards the freer side.
3. Center blocked: spins in place for 0.8 s towards the freer side, without interruption (`AUTO SPIN`).
4. **Corner:** if it gets blocked again less than 2 s after a spin, it keeps the same direction
   instead of going left-right. On the third block in a row it reverses (`AUTO ESCAPE_BACK`) and makes
   a long spin, about half a turn (`AUTO ESCAPE_SPIN`).

Durations are for 100% speed. At other speeds they adjust automatically (at 50% they last twice as
long), so the spin angle and reversing distance stay the same.

**Obstacle tuning**, in `Avoider.kt`:
- turns too much or too little at an obstacle: `SPIN_MS`;
- does not get out of corners: raise `ESCAPE_SPIN_MS` or `ESCAPE_BACK_MS`;
- enters corner mode too soon: lower `CORNER_WINDOW_MS` or raise `ESCAPE_AFTER`;
- turns too sharply while driving: `CRUISE_GAIN`, `SLOW_TURN`.

## Follow mode (follows an object)

**How the target is recognised** (`ObjectTracker.kt`). When there is no target yet, the closest
object in the obstacle grid becomes the target and the robot remembers **its colour**. From then on
it searches the whole picture for an area of that colour that does not look like the floor, and picks
the one closest to where the target was a moment ago. Walls, furniture, shadows and other obstacles
no longer steal the target, even if they are closer. The remembered colour follows slow changes of
light. A cyan box on screen shows the recognised target, and the status says `locked target`.

- The target is kept after STOP/START, so you can show the object to the robot first, check the cyan
  box, and then press START.
- If the target is not seen for about 20 frames (under a second), it is forgotten and the closest
  object becomes the new target.
- **Long-press the camera image** (while stopped, in FOLLOW mode) to forget the target and pick the
  closest object again.
- A target that differs from the floor only by brightness (for example grey on grey) cannot be
  locked; the robot then follows the closest object as before (`nearest object` in the status).

The robot turns towards the target and keeps a distance of about 2 free grid rows: it drives forward
when the object moves away and stays put when it sees nothing.

**On a type 2 car** the front wheels always point at the target. A steering car cannot turn in place,
so when the target is at the right distance but off to the side, it creeps forward slowly to turn
towards it. When it has to back off it reverses straight. The **Inv. A steer** checkbox must be set
the same way as in the other modes; following no longer needs it inverted.

It reverses only if the object in the middle of the image comes towards it, for at most 1.5 seconds
in a row. Something close at the edge of the image (for example one of the robot's wheels) no longer
makes it reverse, only turn towards it.

- Works well with an object of a different colour than the floor (a ball, a box, someone's feet).
- Do not let the object reach the yellow box: that is the floor reference and detection breaks.
- The threshold and speed sliders apply here too.
- Tuning in `ObjectFollower.kt`: `TARGET_DISTANCE` (distance kept), `KF` (how fast it closes in),
  `KT` (how hard it turns towards the target), `MAX_FORWARD`, `MAX_BACK`, `MAX_BACK_MS` (how long it
  may reverse in a row), `BACK_MAX_BEARING` (how centered the target must be for it to reverse).

**Hub not found.** 
The hub is only visible while it blinks white. Tap CONNECT, then hold the green
button. Scanning stops after 20 seconds.
