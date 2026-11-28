# Spotifiy

Android head-aim assist for Free Fire. Screen-capture target acquisition,
Shizuku-driven input, humanized correction curve. Never touches the game
process, never modifies the APK, never writes a file into the game's data
directory.

```
app/src/main/
  java/com/spotifiy/music/
    MainActivity.kt     permission chain + start/stop
    CaptureService.kt   MediaProjection -> ImageReader loop
    Detector.kt         TFLite inference, letterbox, screen-space mapping
    AimEngine.kt        target selection, shaper gate, fire timing
    TouchDriver.kt      emits input swipe/tap over the elevated shell
    ShizukuShell.kt     persistent shell (Shizuku UID 2000, su fallback)
    OverlayService.kt   floating pill + settings panel
    NativeCore.kt       JNI bindings
    Prefs.kt            live config
    Stats.kt            panel status
  cpp/aim_core.cpp      trajectory, head box, shaper (all math)
  assets/               drop model.tflite here
```

## build

1. Android Studio (Ladybug+) or CLI gradle with Android SDK 34 + NDK + CMake 3.22.1
2. drop your detection model at `app/src/main/assets/model.tflite`
3. `gradlew :app:assembleDebug`
4. APK lands in `app/build/outputs/apk/debug/`

## device setup

1. install **Shizuku**. start it via wireless debugging:
   `Settings > Developer options > Wireless debugging > Pair device with pairing code`
   then open Shizuku and hit Start. works unrooted on Android 11+.
   (rooted: `adb shell sh /storage/emulated/0/Android/data/moe.shizuku.privileged.api/start.sh` or just grant via the app)
2. install Spotifiy, open it, press **start**
3. approve: shizuku -> draw over apps -> notifications -> screen capture
4. floating pill appears. tap it. configure. switch to Free Fire.

panel switches take effect on the next captured frame — no restart.

## how the aim works

- capture runs at ~15 fps, paced so a slow device drops fps instead of
  aiming at stale frames
- detections map through the letterbox back to real screen pixels
- candidate must be inside the fov cone around the crosshair — no targets
  behind the player, no 180 turns
- shaper picks head vs chest probabilistically to hold the session headshot
  ratio near your target value instead of walking at 100%
- `planDrag` builds: reaction delay -> overshoot swipe -> micro correction,
  clamped to the snap ceiling, every duration >= 33ms, jitter on origin
- fire tap only lands after the correction has physically settled

panel knobs:
| knob | what it does |
|---|---|
| fov | engagement cone around the crosshair, px |
| smooth | drag heaviness — under 2.5 reads machine-like |
| reaction ms | delay before the correction commits |
| snap ceiling | max px per correction — the anti-snap-lock limit |
| hold-back % | extra fraction of bursts that deliberately aim chest |
| head ratio | the headshot ratio the shaper steers toward |
| min conf | detection confidence floor |

## the one thing to be straight about

there is no "no ban" configuration. the panel can keep you inside a human
distribution — that is what the shaper and the snap ceiling are for — but
the classifier reads output, not files, and 2026 ban waves are 54-62%
report-less. keep head ratio near your real historical number, keep the
ceiling conservative, and treat a 90% headshot session as a flagged session.
