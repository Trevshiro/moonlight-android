# Prime Moonlight Lab — E04

An unofficial experimental fork of [Moonlight Android](https://github.com/moonlight-stream/moonlight-android), based on v12.2 (upstream commit `b48494cb96bff23d8886c4775cc4f39a1075495d`). This branch investigates controller-related input stalls and video frame dropping on a TCL Android TV with a MediaTek video pipeline. It is a diagnostic build, not a general-purpose replacement for upstream Moonlight.

## Current findings and objectives

- **E01 — controller battery polling:** On the test television, standard Moonlight repeatedly exhibited temporary input freezes affecting both an Xbox Bluetooth controller and the TV remote. Remote-only streaming did not reproduce the fault. Disabling Moonlight's controller battery queries and reporting eliminated the observed freeze during an initial controlled streaming test. This supports the battery-query hypothesis but does not prove the underlying Android or firmware locking mechanism, nor guarantee a fix on every device.
- **E02 — video pipeline:** Previous tests found recurring vendor PqLink frame-drop messages with 1080p60 streaming, while 1080p120 avoided that pattern. The objective is to preserve a genuine 60 FPS host stream while independently testing the decoder and surface configuration. On the test TV, decoder and surface overrides independently improved subjective smoothness, with a repeated baseline comparison. The operating-rate override alone did not help; enabling all three appeared slightly smoother in one comparison. The internal 1:2 PqLink ratio remained. A vendor drop message is not by itself a measurement of the number of distinct frames physically displayed.

- **E03 — native decoder configuration:** The vendor discovery run on the test TV advertised the integer keys `vendor.mtk-codec2.force-frame-rate`, `vendor.mtk-codec2.game-mode` and `vendor.mtk-codec2.low-latency-mode`. E03 adds independent, opt-in MediaCodec configuration hints for these keys, plus optional timing diagnostics. Their effects are experimental; initial tests did not establish a reliable 1:1 conversion workaround.

- **E04 — session-dependent stutter:** On the test TV, ordinary reconnects sometimes retained severe stutter and audio backlog, while a TV restart or force-stopping the app restored good performance. This supports investigating persistent app or Android resources, but does not prove an audio or codec leak. The separate 1:2 PqLink conversion may persist even in good sessions.

## Prime Lab — Experimental Settings

Open Moonlight's streaming settings. The experimental section is at the top. The controls are independent and are read when starting a new stream; disconnect and reconnect after changing them.

| Control | Default | Actual implementation and purpose |
| --- | --- | --- |
| Disable controller battery polling | On | Skips Moonlight's initial and periodic battery-state queries and suppresses battery-capability reporting to the host. Does not disable Bluetooth, Android's own battery monitoring, rumble or normal controller inputs. Turn off only to reproduce the upstream behaviour for comparison. |
| E02-A: Decoder frame rate = 120 | Off | Sets `MediaFormat.KEY_FRAME_RATE` to 120 on Android 6 or newer. Does not change the host FPS request or Moonlight's internal frame-pacing target. Tests whether the vendor decoder selects a different internal frame-rate configuration. |
| E02-B: Surface frame rate = 120 | Off | Requests 120 through `Surface.setFrameRate()` on Android 11 or newer. This is a hint to the system, not a forced physical refresh rate. The TV may ignore it or change display behaviour. |
| E02-C: Decoder operating rate = 120 | Off | Sets `MediaFormat.KEY_OPERATING_RATE` to 120 on Android 6 or newer, after Moonlight's normal low-latency options are selected. This is a processing/resource hint, not a host FPS change. The codec may reject the configuration or behave differently. |
| E02-D: Log vendor decoder parameters | Off | On Android 12 or newer, queries the decoder's supported vendor parameter names and descriptor types before configuration. Read-only discovery; does not write vendor keys or system properties. An empty list does not establish that no proprietary features exist. |

### E03: MediaTek experiments

All new switches default to off. Existing E02 settings and pairing data are retained when upgrading the permanently signed E02 APK.

| Control | Default | Actual implementation and purpose |
| --- | --- | --- |
| E03-A: Native forced frame rate = 120000 | Off | Requests integer `vendor.mtk-codec2.force-frame-rate=120000` in the codec configuration. The observed internal display rate is expressed in millihertz; the vendor key's own units and accepted range are not independently established. This is a candidate value for testing, not a verified 120 Hz switch. |
| E03-B: Native decoder game mode | Off | Requests integer `vendor.mtk-codec2.game-mode=1`. This does not turn on HDMI Game Master. |
| E03-C: Native decoder low latency | Off | Requests integer `vendor.mtk-codec2.low-latency-mode=1`, independently of the normal Moonlight low-latency hints. |
| E03-D: Log rendered-frame timing | Off | On Android 6 or later, registers an optional MediaCodec rendered-frame callback and logs batches of 120 positive timestamp intervals, mean/max interval, gaps over 25/50 ms and non-increasing timestamps. Callbacks can be delayed or omitted, and this is not a physical display measurement. This diagnostic may add overhead. |

Native hints are added only on Android 12+ when the selected codec advertises the corresponding integer parameter. Unsupported keys are logged and skipped. Supported keys may still be rejected or ignored at configuration time; inspect codec input format and native logs. If a stream fails, disable the experimental hint and reconnect. No frame-drop threshold, system property or firmware changes are made.

With all video overrides off and battery polling disabled, the intended application behaviour is the E01 baseline, apart from additional diagnostics and the separate package identity. No root access, system property changes or firmware modifications are required.

### E04: Session diagnostics and isolation experiments

All four new controls default to off. They apply on the next stream; the existing controller battery workaround remains enabled by default. No native library or firmware changes are made.

| Control | Default | Actual implementation and purpose |
| --- | --- | --- |
| E04-A: Audio and resource diagnostics | Off | Aggregates audio callback counts/gaps, native pending audio duration, AudioTrack blocking write time, skip counts, short/error returns and cumulative underruns (API 24+), approximately every two seconds. Logs audio setup/session/buffer/performance mode and stop/pause/flush/release milestones. Also logs Game activity and connection start/stop, codec setup/release, renderer joins and batches of 120 samples of the existing decoder timestamp calculation, including negative, zero and >=1000 ms deltas. Does not change the overlay or intentionally alter playback; logging adds some overhead. |
| E04-B: Bypass local audio output | Off | Silent isolation run. Reports successful audio setup without creating an AudioTrack, continues to receive/decode audio callbacks, discards decoded PCM and skips audio effect session broadcasts. This is not the same as muting the TV. |
| E04-C: Standard audio mode | Off | Skips both low-latency AudioTrack candidates; standard small/large buffer fallback remains. Can increase audio latency. Bypass takes precedence. |
| E04-D: Clear surface frame-rate hint | Off | Calls Surface.setFrameRate(0, ...) on API 30+, clearing the app's frame-rate preference instead of requesting a rate. Overrides E02-B when both are enabled. Host request and decoder format are unchanged. No guarantee of 1:1 conversion. |

For initial testing, turn on E04-A only. Keep resolution, codec, bitrate, host optimisation, frame pacing and other overrides fixed. Record a good session and repeated ordinary disconnect/reconnect cycles. If stutter persists, capture it before force-stopping. Compare a clean-process run and an otherwise matched E04-B or E04-C run individually. Changing settings requires reconnecting, which may itself alter session state; repeat comparisons. Use E04-D separately with audio overrides off. No automatic cleanup changes are introduced: diagnose the existing lifecycle first. A force-stop may prevent final log messages from being emitted.

Native pending audio duration measures Moonlight's queue, not the local AudioTrack buffer. Write duration includes blocking and scheduling time; underruns are cumulative per AudioTrack and -1 means unavailable. A decoder timestamp sample is the existing Moonlight uptime-minus-PTS calculation, not an independent hardware decode or physical display measurement. The number of samples is not the total number of frames physically presented.

## Suggested test protocol

Use a repeatable scene and keep the host, game settings, codec, bitrate and frame pacing unchanged across comparisons. The previously satisfactory reference was 1080p120 HEVC, 25 Mbps, with the game capped at 60 FPS; the requested host streaming rate and actual delivered rate are different measurements.

1. Confirm the reference configuration works with all E02 video overrides off and battery polling disabled.
2. Select 1080p60, keeping the other settings unchanged. Record a no-override baseline.
3. Enable only E02-A, reconnect and record the result. Turn it off afterward.
4. Repeat with only E02-B, then only E02-C.
5. Use E02-D in a separate discovery run, or leave it enabled consistently across comparisons if needed.
6. Test combinations only after the individual tests. Repeat promising results against the baseline.
7. For E03, first confirm your saved E02 reference with E03-A–D off. Then test E03-A, B and C individually while holding the E02 baseline constant. If using E03-D, enable it consistently in the reference and comparison runs. Record actual decoder acceptance and subjective smoothness, not just the requested values.

Compare perceived smoothness, incoming/rendered FPS in the performance overlay, network loss, decoder latency, codec configuration errors and recurring vendor frame-drop messages. Look for `forceFrameRate`, `in_frame_rate` and `out_frame_rate` in device logs where available. Do not treat a reported decoder configuration or a 120 Hz hint as proof that every input frame reached the panel.

If an override causes a blank screen, instability or connection failure, disconnect and turn it off before retrying. The original Moonlight app and E01 are separate installations and can serve as fallbacks.

## Diagnostic logging

Look for `Prime Lab E02` and `Prime Moonlight Lab E02` in Android logcat. E02 records the host launch/requested FPS, configured bitrate (Kbps), frame-pacing mode, decoder name, decoder frame-rate hint, operating-rate override, surface request, battery polling state and optional vendor parameter names/types. Moonlight's normal codec configuration logs remain available.

E03 additionally logs native override selections, supported-key checks, requested values and optional rendered-frame timing summaries. The existing E02 log prefixes remain for comparison.

E04 uses the prefix `Prime Lab E04` with per-instance audio/video/session identifiers and activity process IDs. Keep complete logs around disconnect and reconnect to correlate setup/cleanup milestones.

Do not publish unredacted device logs, network details, pairing credentials or signing keys.

## Installing and updating

- Download the APK archive from the [GitHub Actions workflow runs](https://github.com/Trevshiro/moonlight-android/actions). Use a successful build from `prime-lab-e04` and verify its checksum if desired.
- Extract the APK. For an authorised ADB-connected device: `adb install -r Prime-Moonlight-Lab-E04.apk` (add `-s DEVICE` before `install` if multiple devices are connected).
- E02, E03 and E04 share the package ID `com.limelight.primelab.e02.unofficial`. It is separate from official Moonlight and E01. A fresh installation requires pairing/settings; an in-place upgrade from permanently signed E02/E03 should retain both.
- In-place updates require the same package ID and signing certificate, and an appropriate version code. The early E02 build used an ephemeral debug key and cannot be updated by the permanent-key build without a one-time uninstall/reinstall. Do not uninstall official Moonlight or E01.
- The permanent signing workflow uses a private repository Actions secret and checks the APK certificate against the restored key before uploading. Never commit the signing key. Builds with a different signing key cannot update the installed permanent-key APK.

## Source and build references

- [E01 reference branch](https://github.com/Trevshiro/moonlight-android/tree/prime-lab-v12.2)
- [E02 reference branch](https://github.com/Trevshiro/moonlight-android/tree/prime-lab-e02)
- [E03 reference branch](https://github.com/Trevshiro/moonlight-android/tree/prime-lab-e03)
- [E04 audio implementation](app/src/main/java/com/limelight/binding/audio/AndroidAudioRenderer.java)
- [E02 controller implementation](app/src/main/java/com/limelight/binding/input/ControllerHandler.java)
- [E02 decoder implementation](app/src/main/java/com/limelight/binding/video/MediaCodecDecoderRenderer.java)
- [E02 surface and stream configuration](app/src/main/java/com/limelight/Game.java)
- [Experimental preferences](app/src/main/res/xml/preferences.xml)
- [Build workflow](.github/workflows/prime-lab-e01.yml)

The original project credits and licence remain in place. See the upstream README below for the official application and development information.

---

# Moonlight Android

[![AppVeyor Build Status](https://ci.appveyor.com/api/projects/status/232a8tadrrn8jv0k/branch/master?svg=true)](https://ci.appveyor.com/project/cgutman/moonlight-android/branch/master)
[![Translation Status](https://hosted.weblate.org/widgets/moonlight/-/moonlight-android/svg-badge.svg)](https://hosted.weblate.org/projects/moonlight/moonlight-android/)

[Moonlight for Android](https://moonlight-stream.org) is an open source client for NVIDIA GameStream and [Sunshine](https://github.com/LizardByte/Sunshine).

Moonlight for Android will allow you to stream your full collection of games from your Windows PC to your Android device,
whether in your own home or over the internet.

Moonlight also has a [PC client](https://github.com/moonlight-stream/moonlight-qt) and [iOS/tvOS client](https://github.com/moonlight-stream/moonlight-ios).

You can follow development on our [Discord server](https://moonlight-stream.org/discord) and help translate Moonlight into your language on [Weblate](https://hosted.weblate.org/projects/moonlight/moonlight-android/).

## Downloads
* [Google Play Store](https://play.google.com/store/apps/details?id=com.limelight)
* [Amazon App Store](https://www.amazon.com/gp/product/B00JK4MFN2)
* [F-Droid](https://f-droid.org/packages/com.limelight)
* [APK](https://github.com/moonlight-stream/moonlight-android/releases)

## Building
* Install Android Studio and the Android NDK
* Run ‘git submodule update --init --recursive’ from within moonlight-android/
* In moonlight-android/, create a file called ‘local.properties’. Add an ‘ndk.dir=’ property to the local.properties file and set it equal to your NDK directory.
* Build the APK using Android Studio or gradle

## Authors

* [Cameron Gutman](https://github.com/cgutman)  
* [Diego Waxemberg](https://github.com/dwaxemberg)  
* [Aaron Neyer](https://github.com/Aaronneyer)  
* [Andrew Hennessy](https://github.com/yetanothername)

Moonlight is the work of students at [Case Western](http://case.edu) and was
started as a project at [MHacks](http://mhacks.org).
