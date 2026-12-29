---
name: verify
description: Drive the mebit mobile app (Kotlin Multiplatform with Compose, application id com.mebit.app) on a throwaway Android emulator or iOS simulator, tap through the real UI, and capture screenshots and UI hierarchies as proof. Use it to prove any change under vault-workspace/mobile-signer-ffi/app works, or when asked to run, screenshot, or verify the mobile app.
---

# Verify the mebit mobile app

The app lives in `vault-workspace/mobile-signer-ffi/app`. It is a Kotlin Multiplatform project built with the Kotlin Toolchain (`./kotlin`, pinned at 0.13.0). The Compose UI is in `shared/`, with thin shells in `androidApp/` and `iosApp/`. `features/README.md` lists the screens it covers.

Android is driven through `adb` and the accessibility tree. iOS is driven through a small XCUITest bundle in `scripts/ios-ui`, because `simctl` cannot inject touches and neither `idb` nor Maestro is installed.

`scripts/verify.sh` in this skill's directory does the work. Below, `verify.sh` means that path. From the repo root it is `vault-workspace/mobile-signer-ffi/app/.claude/skills/verify/scripts/verify.sh`. It finds the project itself, so run it from any directory.

Read `features/README.md` before you drive the app. Then follow the file for the feature you change.

## The whole loop

```
verify.sh start                          # about 40 s with a warm build
verify.sh see "id:screen_welcome"        # wait for the first screen
verify.sh shot mp-welcome                # prints the PNG and XML paths
verify.sh tap "id:cta_create"
verify.sh see "id:screen_onboarding/key-source"
verify.sh shot mp-create
verify.sh stop                           # evidence stays on disk
```

For iOS replace the commands with `ios-start`, `ios-see`, `ios-tap`, `ios-shot`, and `ios-stop`.

Give the first `start` on a machine a 30 minute timeout, and later ones 5 minutes. With every cache empty it took 14 min 38 s and downloaded 2.6 GB. The first 560 MB (the Kotlin Toolchain and its JRE) took 13 min on one run of this machine and about 8 min on another, so the time follows the network.

## Launch

`verify.sh start` does this, in order:

1. Boots a headless emulator from the first AVD that `emulator -list-avds` prints. It uses port 5580 (serial `emulator-5580`), `-read-only` and `-cores 4`. The AVD may say fewer cores, and the default AVD here says one, which is why `-cores` is there (see "Seen in practice"). Set `VERIFY_CORES` to change it. Nothing a run installs or changes survives the emulator, and the AVD's `config.ini` and userdata image keep their modification times. The emulator still rewrites small launch files in the AVD folder (`bootcompleted.ini`, `emu-launch-params.txt`, `initrd`, `modem_simulator/`). This was checked by installing the app and changing a setting, rebooting, and comparing the AVD folder before and after.
2. Checks that its emulator owns the port, then runs `./kotlin build -m androidApp` while the emulator boots. If another start won the port, it stops and says so.
3. Sets the emulator's screen lock to the PIN `1234` (`adb shell locksettings set-pin 1234`), because the app shows only its no-screen-lock block on a phone without one. Recipes type that PIN into the system prompt. Set `VERIFY_SCREEN_LOCK=0` to start without a lock, for [no screen lock](features/no-screen-lock.md). `meta.txt` records it as `screen_lock=pin 1234` or `screen_lock=none`.
4. Uninstalls a copy of `com.mebit.app` that the AVD itself may already hold, so the app starts with empty data. Then it runs `./kotlin run -m androidApp -d emulator-5580`, which installs and launches the app.
5. Checks that the app is in front. If the launcher or nothing is there, it starts the app once more and fails when that does not work.

It ends with `ready: emulator-5580 runs com.mebit.app` and the evidence directory, but only after the app was in front, the UI answered and no system dialog was on screen. Set `VERIFY_AVD` to pick another AVD and `VERIFY_PORT` (an even number from 5554 to 5682) to pick another port. An AVD name that does not exist fails at once with the emulator's own message.

A warm build starts in 19 to 40 s. The first start in a fresh clone compiles the project while the emulator boots. In 30 such starts of the committed script on the default AVD it took 37 to 47 s, median 39 s. The first start on a machine with every cache empty took 14 min 38 s. The iOS build after it added 5 min 54 s and 2.1 GB, and both platforms together left 4.8 GB in the empty cache directories. An iOS start alone with every cache empty (`ios-start`, then the first screen, a tap and the greeting) took 706 s once and left 3.3 GB.

To test a cold start yourself, point every cache at an empty directory. `HOME` is not enough, because a JVM takes `user.home` from the operating system's user record. Set `HOME`, `JAVA_TOOL_OPTIONS=-Duser.home=<dir>`, `GRADLE_USER_HOME=<dir>/.gradle`, `KONAN_DATA_DIR=<dir>/.konan` and `ANDROID_USER_HOME=<dir>/.android`, and keep `ANDROID_AVD_HOME` on your real AVD folder. A run with `HOME` alone was cold only for the shell wrapper's downloads.

`verify.sh ios-start` creates a simulator named `mebit-verify-HHMMSS` on the newest installed iOS runtime, boots it, and runs `./kotlin run -m iosApp -p iosSimulatorArm64 -d <udid>`. It took 53 to 93 s, the longer figure with a fresh clone compiling Kotlin/Native. Set `VERIFY_IOS_RUNTIME` to use another runtime from `xcrun simctl list runtimes`. The device type then defaults to the first iPhone that runtime supports, so one variable is enough. Set `VERIFY_IOS_DEVICE_TYPE` as well to choose the device (an identifier from `xcrun simctl list devicetypes`). `ios-start` refuses a pair the runtime does not support and lists some that it does. On Xcode 27 the default is the iOS 26.5 runtime. The iOS 18.5 runtime passed 3 of 3 full replays with taps on Xcode 27 (`VERIFY_IOS_RUNTIME=com.apple.CoreSimulator.SimRuntime.iOS-18-5`, an iPhone 16 Pro, greeting `Compose: Hello, iOS 18.5!`). Do not run `start` and `ios-start` at the same time, in one checkout or in two. The Kotlin/Native build and the simulator boot starve the Android guest even with four vCPUs. In 7 such tries (3 in one checkout, 4 in two clones) the Android start was refused by the gate 6 times, with a "System UI isn't responding" or "Pixel Launcher isn't responding" dialog, while the iOS run was ready every time. Nothing collided in `build/`. Run them one after the other.

Both starts put the app in test mode (`MEBIT_TEST_MODE`). Only in test mode do the debug link to the route catalog (`id:open_catalog`) and Hardware Wallet's simulator buttons show, so an app opened from a phone's home screen never shows them. On Android, `start` launches the app again after `kotlin run` with `am start -S -n com.mebit.app/.MainActivity --es MEBIT_TEST_MODE 1`. On iOS, `ios.env` exports `SIMCTL_CHILD_MEBIT_TEST_MODE=1`, so `xcrun simctl launch` after `. build/verify/ios.env` keeps test mode. A relaunch without it loses test mode. The fake device's switch turns test mode on as well. A phone run is never in test mode.

Needs macOS on Apple Silicon, a JDK, python3, and an arm64 AVD. iOS also needs Xcode with a simulator runtime. Xcode 27.0 on macOS 27.0.1 was the host for every result below.

### Several runs at once

- One Android run and one iOS run per checkout. A second `start` in the same checkout is refused while the first emulator is alive.
- Two clones at once worked. With the default port the second clone's `start` is refused with `emulator-5580 is already device and this skill did not start it`. With `VERIFY_PORT=5582` both clones ran the full recipe at the same time with 0 failures each, using their own run directories, emulator processes and state files. Stopping one left the other running and drivable.
- Three starts in the same second on one port: in 30 rounds over five commits exactly one won every time, and the winner stayed healthy. The 60 losers failed with `does not own port 5580`. 58 left no state behind. In 2 the loser's emulator was still alive after SIGTERM (8 s, then 20 s), so `stop` kept the state and said `would not exit`. Both exited by themselves (the round counted one emulator once the winner's start had returned, 40 s or so after launch), and the next start in that checkout printed `dropping state of dead run`. The log of the second one showed the emulator's own watchdog reporting every vCPU thread and the main loop unresponsive for 15 to 19 s during graphics start-up. The first one's log was lost. Nothing kills such an emulator for you, so a loser can print `would not exit` and clear itself. Before the ownership check, both starts reported success for the same serial.
- Three clones at once on three AVDs and ports 5580, 5582 and 5584 all became ready with distinct run directories, pids and ports. Free memory went from 56% to 36%. Stopping the middle one left the other two running with `doctor` passing.
- Two iOS runs from two clones, started in the same second: 3 of 3 rounds, both ready, the full recipe in parallel with 0 failures, distinct simulators, and stopping one left the other booted and tappable.
- The machine matters. This host has 16 GB and 8 cores. See "Seen in practice" for what a compile and a booting emulator did to each other.

### Images that were tested

Each row counts full replays of the recipes in `features/`, run one after the other in one fresh clone, one emulator at a time. Every AVD ran 3 replays on the script of `c6fbb2c`. The 16 KB AVD failed all 3 on the closing `doctor` (the crash buffer, see below), so `doctor` was changed and that AVD ran 3 more on the final script, which passed. The default AVD and `Pixel_5` also ran one more replay on the final script. The `start` column is the median over the `c6fbb2c` replays.

| AVD | System image | Screen | vCPUs in its config | Replays passed | `start` median |
|---|---|---|---|---|---|
| `Medium_Phone_API_36.0` (the default) | API 36 Google Play | 1080x2400 | 1 | 4 of 4 | 32 s |
| `Pixel_4a` | API 36.1 Google APIs, no Play Store | 1080x2340 | 4 | 3 of 3 | 30 s |
| `Pixel_5` | API 36.1 Google APIs, no Play Store | 1080x2340 | 4 | 4 of 4 | 30 s |
| `Pixel_6` | API 36.1 Google APIs, no Play Store | 1080x2400 | 4 | 3 of 3 | 29 s |
| `Pixel_7` | API 36.1 Google Play | 1080x2400 | 4 | 3 of 3 | 29 s |
| `Pixel_7a` | API 36.1 Google Play | 1080x2400 | 4 | 3 of 3 | 29 s |
| `Small_Phone` | CANARY (API 36.1) Google Play | 720x1280 | 4 | 3 of 3 | 23 s |
| throwaway | API 35 Google Play | 1080x2400 | 4 | 3 of 3 | 32 s |
| throwaway | API 37.2 Google APIs, 16 KB page size | 1080x2340 | 4 | 0 of 3, then 3 of 3 on the final script | 27 s |

`start` gives every AVD 4 vCPUs, whatever its config says (`VERIFY_CORES`, see Launch). `Pixel_4a`, `Pixel_6` and `Pixel_7a` share images with `Pixel_5` and `Pixel_7`, and they are different AVDs, so each ran on its own. Of the 32 replays, the only ones that failed were the 3 first replays on the 16 KB AVD, and they failed in `doctor` with every earlier step passing.

The throwaway AVDs were created in a separate AVD folder with `avdmanager`, from system images that were already installed, and removed afterwards. The API 35 one is the user's `Pixel_7` config with only the image changed. Nothing was downloaded. Pixel_6's folder holds a stale `hardware-qemu.ini.lock` from December that names a dead process. The emulator started anyway.

The API 37.2 image with 16 KB pages boots in 18 to 21 s on HVF (page size 16384, Android 17), and the app passed 3 of 3 replays on it. The first round's two attempts that did not boot were an AVD made with this machine's `avdmanager`, and what failed was that AVD. `avdmanager` warns that it understands SDK XML up to version 3 while the SDK has version 4, and it wrote `target=android-0` into the AVD's `.ini`. The emulator then logs `hvf is not enabled on this aarch64 host` and starts a software CPU that does not boot in minutes. Setting only that value to `android-37.2` made the same AVD boot in 40 s, and putting `android-0` into a working AVD's `.ini` reproduced the hang. `start` now looks for that line and fails at once with the reason. Make AVDs for new images in Android Studio, or fix the `.ini` by hand. The image's UWB service (`android.hardware.uwb-service`) aborts at every boot and fills the crash buffer with 190 KB, which is why `doctor` judges a crash by its owner. The two API 35 16 KB image folders are empty, so they were not tested.

## Doctor

`verify.sh doctor` is read-only and returns 0 when everything it checks is fine. Run it first when anything looks off. It checks the tools, and that the last built APK packs the same Rust library as `androidApp/jniLibs`. The Toolchain does not count `jniLibs` as an input, so a build after a hand-copied `.so` keeps the old one, and the app then runs old Rust without any error. `scripts/ffi.sh` deletes the packaged APK each time it changes a copy. It does not count `androidApp/src/AndroidManifest.xml` either, and nothing checks that: after a change there run `rm -rf build/tasks/_androidApp_buildAndroidDebug build/tasks/_androidApp_prepareAndroidDebug` before the build. Then, for an active run:

- the emulator process is the one this skill started, and it owns the port
- the emulator answers `adb shell` within 8 s. A frozen emulator does not, and `doctor` then reports that one line and skips the checks that need the device, so it takes about 10 s instead of minutes
- the device is online and finished booting
- the installed APK has the same sha256 as the one in `build/tasks/_androidApp_buildAndroidDebug`, so you are not driving a stale build
- `com.mebit.app` is in the foreground
- no "isn't responding" dialog is on screen, and `uiautomator` can dump the UI
- the app has not crashed. The crash buffer holds every process of the guest, and other processes show as information: the Pixel launcher crashes at boot now and then, and the UWB service of the Android 17 image aborts at every boot

For an active iOS run it checks that the simulator is booted and the app is running.

If it prints `FAIL emulator pid ... is gone`, run `verify.sh stop` and then `verify.sh start`. If the APK differs, do the same, because `start` rebuilds.

What to do when `doctor` is red:

| `doctor` says | Do this |
|---|---|
| a system "isn't responding" dialog is on screen | If the screen answers, `verify.sh tap "id:aerr_wait"`, then `doctor` again. A dialog that comes back means the process behind it is still stuck, so `stop` and `start`. |
| `uiautomator` cannot dump the UI | Something is frozen, the emulator or the app in front. `stop`, then `start`. |
| the emulator does not answer `adb` within 8 s | The emulator process is hung. `stop`, and if it says `would not exit`, run the `kill -9` it prints and `stop` again. |
| anything about the emulator pid or the port | `stop`, then `start`. |

## Drive

| Command | What it does |
|---|---|
| `see SELECTOR [SECONDS]` | Waits until the node is on screen (default 10 s). On failure it prints what is on screen. |
| `gone SELECTOR [SECONDS]` | Waits until the node is off screen. |
| `tap SELECTOR [N]` | Taps the centre of the matching node. Pass N when several match. It does not wait afterwards. |
| `shot LABEL` | Saves `NN-LABEL.png` and `NN-LABEL.xml` (the UI hierarchy) in the run directory. |
| `drawer` | Presses HOME and opens the launcher's all-apps list. From API 36 it tries the key first and then two swipes. Below API 36 it tries the swipes first and the key last. After a failed round it presses HOME and tries once more. |
| `adb ARGS...` | Runs `adb -s emulator-5580 ARGS`. Use it for key events, `am`, `pm`, and `logcat`. |
| `ios-see`, `ios-tap`, `ios-gone SELECTOR` | The same three actions on the iOS simulator. About 5 s each, 15 s the first time while the test bundle builds, and about 20 s when the action fails. |
| `ios-type SELECTOR TEXT` | Taps the element, then types TEXT into the keyboard focus. A `\n` in TEXT presses the return key. |
| `UI_DX=0.15 ios-tap SELECTOR` | Taps at that fraction of the element's width, for a wide button whose middle the debug link covers. |
| `ios-shot LABEL` | Saves `NN-LABEL.png` from the simulator. |

A selector is `[KIND[~]:]VALUE`. KIND is `text` (the default), `desc` (content description) or `id` (resource id, or a Compose `testTag`). A `~` after the kind means "contains" instead of "equals". Examples are `"สร้างกระเป๋าใหม่"`, `"text~:คุณถือเองทุกดอก"`, `"desc:mebit"`, `"id:cta_create"`. On iOS `text` and `desc` both match the accessibility label, and `id` matches the accessibility identifier.

- Find controls by what the user sees. Never type coordinates yourself.
- Follow every `tap` with `see` or `gone` for its result. Never use `sleep` to wait for the UI.
- Each Android command dumps the hierarchy with `uiautomator`, so expect 2 to 3 s per command. When the emulator does not answer `adb` at all, `see`, `gone`, `tap` and `drawer` stop after one bounded attempt and say so, instead of retrying for minutes.
- The Android commands see the whole screen, not only this app. `features/app-launch.md` uses the same selectors in the launcher.
- When you add a screen, give each control a `contentDescription` or a `testTag`. `id:` matches a `testTag` on both platforms: on iOS as the accessibility identifier, on Android because `androidApp/src/MainActivity.kt` sets `testTagsAsResourceId = true` on the root.
- On Android, scrolling and typing go through `verify.sh adb shell input swipe ...` and `input text` (ASCII only, `%s` for a space). Neither is exercised yet. On iOS, typing is `ios-type`, which the Import Seed recipe uses. There is no iOS scroll action.

## Evidence

Each run writes to `vault-workspace/mobile-signer-ffi/app/build/verify/<run-id>/`, and each iOS run to `<run-id>-ios/`. The directory is inside the gitignored `build/`.

| File | Content |
|---|---|
| `NN-LABEL.png`, `NN-LABEL.xml` | Screenshot and UI hierarchy from `shot`, numbered in order. iOS has the PNG only. |
| `steps.tsv` | UTC time, command, selector, and result of every `start`, `see`, `gone`, `tap`, `shot`, `drawer` and `ios-*` action |
| `meta.txt` | Branch, commit, clean or dirty tree, toolchain version, APK sha256, device model and API level |
| `crash.txt`, `logcat-warn.txt` | Written by `stop` when the device was online. `crash.txt` lists crashes of every process in the guest, so it is not always empty. `stop` says whether the app is among them. |
| `build.log`, `run.log`, `emulator.log` | Output of the launch steps |
| `ui-NN-ACTION.log` | The `xcodebuild` output of each iOS action |

Proof standards for this app:

- Drive the real path. Tap the rendered UI. Do not call into the app, fake state with intents, or edit app data.
- Capture the action and the result. Take a `shot` before the action, act, wait with `see` or `gone`, then take a `shot` after.
- Look at the PNGs. The Android accessibility tree misses images, so the Compose logo is provable only from the screenshot. Use the Read tool on the PNG.
- On iOS the app saves a created or imported key in the Keychain, with a marker file in Application Support, and the wallets and App Lock in a second Keychain item, so a cold start opens an unlock screen, not Welcome. Android (API 30, the app's floor, with the screen lock the app requires) saves the key as one envelope file under a Keystore key, with no marker, and the wallets in a second file, `vaults/book`. [Wallet restart](features/wallet-restart.md) has the read-only second view of the stored item (the simulator's keychain database, never the item's value) and the ways back to Welcome. The hot wallet also calls the testnet Esplora server. Check for a crash as well: `stop` prints a WARNING and `crash.txt` is non-empty if the app crashed. When the app starts to store other data or call another service, add a read-only second view of it to the feature file.
- The app's external boundaries are the testnet4 Esplora server and, in test mode, the fake hardware device. Name which one a run used.
- In your report, name the run directory, the feature IDs you drove, and every path you could not drive.

## Cleanup

`verify.sh stop` saves the logs, shuts down the emulator this skill started, waits until `adb` stops listing the serial, removes the run state, and keeps the evidence. It is safe on a run whose emulator already died. When the emulator ignores a polite kill for 20 s, `stop` exits 1, prints the `kill -9` to run, and keeps the run state, so the next `start` still refuses to run beside that process. Run the `kill -9`, then `stop` again. A `start` that fails stops its own emulator the same way, so the same exit 1 and kept state apply when that emulator does not exit. `verify.sh ios-stop` shuts down and deletes the simulator it created, and warns if the app was not running at the end.

- Kill only what this skill started. Both `stop` commands check the recorded process or device before they act, and `stop` talks to the serial only while its own emulator owns the port.
- Never run `adb kill-server`, `pkill`, or `killall`. The user may have their own emulators and simulators open.
- Leave the Gradle and Kotlin daemons running. The toolchain and the user's own builds share them.
- Do not delete `build/verify`. `./kotlin clean` removes build output and may remove this directory too, so copy evidence you still need before you run it.
- An abandoned run whose emulator is still alive blocks the next `start`. Run `verify.sh stop` and `verify.sh ios-stop` to clear it.

## Seen in practice

- **A one-vCPU guest starves while it boots.** The default AVD, `Medium_Phone_API_36.0`, is the only one on this host with `hw.cpu.ncore = 1`. Headless, it renders in software, and on one vCPU about a quarter of starts logged ANRs, lost the app to a framework restart, or ended behind a "System UI isn't responding" dialog. That is why `start` passes `-cores 4` (0 failures in 30 fresh-clone starts since) and checks that the app is in front. Building before the boot does not prevent it. The gate stays, because a slower host can still raise a dialog.
- **A dialog can arrive after `start` reported ready.** In one replay the first `see` passed and a "System UI isn't responding" dialog was there by the fourth step. A pilot trial saw the same, a dialog right after a `start` that had returned 0. The gate cannot see that. `doctor` can, and the recipes end with it.
- **Dismissing the dialog.** With a real dialog on the default AVD (forced with `VERIFY_CORES=1` and six busy loops), `doctor` exited 1 with the dialog line, `verify.sh tap "id:aerr_wait"` cleared it, and `doctor` then passed and the first screen was visible. `stop` and `start` also restored everything. In the replication of the earlier script, 9 such dialogs appeared by themselves after a `start` that had returned 0. `doctor` exited 1 each time, and `tap "id:aerr_wait"` brought the app back to the front each time. The full first-screen probe then passed in 3 of the 9. A dialog cannot be forced on these images by freezing a process, with or without root, so that provocation is not a recipe.
- **A frozen emulator used to cost minutes.** With its process stopped by SIGSTOP, `doctor` took 226 s and said the app was not installed, `see` with a 5 s budget ran past 300 s, and `stop` took 131 s, deleted its state and said stopped while the process was alive. Now `doctor` answers in 8 to 9 s with one line, `see` in about 16 s, and `stop` in about 29 s (8 s of waiting for adb, then 20 s for the polite kill) with exit 1, the `kill -9` to run, and the state kept.
- **The crash buffer holds every process.** The launcher crashed during a boot now and then, and `doctor` and `stop` used to say the app crashed. They name the processes now.
- **`stop` no longer reports a crash for an emulator that never booted.** Before the fix it wrote adb's "waiting for device" into `crash.txt` and warned that the app crashed.
- **Right after a stop, adb still lists the old serial for a moment.** `stop` now waits for it to disappear. Before that, an immediate `start` was refused, or its emulator could not bind the port.
- **`xcodebuild` can sit after a finished test.** Once on Xcode 27, an `ios-gone` that had already failed at 10 s left `xcodebuild` running for 8 minutes and stalled the helper. That was 1 hang in 7 failing actions. The `ios-*` actions now read the result from the test log, give `xcodebuild` six seconds to exit, and then stop it. Six failing actions after that change did not hang.
- **Gestures for the all-apps list differ by image, and a starved launcher ignores them.** See `features/app-launch.md`. Below API 36 `drawer` tries the swipes first (the key opened the list 0 of 4 times on API 35) and the key last; from API 36 the key first. When a round fails it presses HOME and tries once more, and when it gives up it prints what is in front. The one failure in about 700 measured calls came under host load, with the launcher dropping every gesture for 103 s, which is a launcher timing problem, not an app or selector bug.

## Helpers

- `scripts/verify.sh` is the script you run. With no arguments it prints the command list. It exits 0 on success, 1 on failure with the reason on stderr, and 2 on a usage error.
- `scripts/ui.py` matches selectors against a `uiautomator` dump, and `verify.sh` calls it for you. Run it yourself only to test a selector against a saved hierarchy, for example `python3 -I scripts/ui.py find scripts/testdata/app-first-screen.xml "Click me! na kub"` on the saved fixture that `selftest.sh` uses, which prints the tap point `540 126`. Its `list` command prints every node that has text, a description, or an id. `ui.py crash FILE PKG` reads a crash buffer and prints `app` when the package is in it, and otherwise the names of the processes that crashed.
- `scripts/ios-ui/` holds the XCUITest bundle behind `ios-tap`, `ios-see` and `ios-gone`: `Tests/IosUi.swift` is the test, and `IosUi.xcodeproj` is generated from `project.yml` with `xcodegen generate --spec project.yml`. You need xcodegen only to regenerate the project. `verify.sh` passes the action to the test through `TEST_RUNNER_UI_*` environment variables and builds into `build/verify/ios-ui-derived`.
- `scripts/selftest.sh` runs the offline regression checks in about 30 s and boots nothing. It covers the selectors against real captured dumps (`scripts/testdata/`), the iOS runtime and device type pairing (`scripts/ios_pick.py`), and `stop`, `doctor` and `see` against a frozen emulator stub. Run it after any change to `verify.sh`.
- `scripts/trials.sh N [AVD]` re-measures first-start reliability. Each trial is a fresh clone of this checkout with the working tree's skill files, one `start`, the first-screen recipe, a 30 s settle and `doctor`. A trial that fails once gets one `stop` and `start`. The last line gives initial success and recovery success apart. About 100 s per trial. Each run writes `app/build/verify/trials-<time>/`, which keeps the start output of every trial and the whole clone of a failing one.
- `VERIFY_ADB_SECONDS` (default 30) bounds every `adb` call. The self-test sets it to 1 so the frozen-emulator checks take seconds.
- `start` writes `build/verify/android.env` and `ios-start` writes `build/verify/ios.env`. They record the run directory and the emulator pid or simulator id. The matching `stop` command removes them.

## Other checks in this repo

- `./kotlin test -m shared -p android`, run from the app directory, runs the shared module's unit tests on the JVM with no device attached. Run `vault-workspace/mobile-signer-ffi/scripts/ffi.sh build` first. `VaultBsmsTest` calls the Rust library through the host copy that this script puts in `shared/testResources@android/`, so without it that test cannot load the library. Without `-m shared` the command also runs the tests of the `mobileSignerFfi` module, which need the same build. Do not run the iOS tests (`-p iosSimulatorArm64`) while the user has simulators open. The toolchain picks a simulator itself (here "iPhone 17e"), boots it, and shuts it down when the tests end.
- **Closed runs leave a window behind.** `ios-start` makes a simulator named `mebit-verify-HHMMSS` and Xcode 27 opens a Device Hub window for it. `ios-stop` deletes the simulator, and the window stays open with `mebit-verify-HHMMSS is unavailable`. It is harmless and can be closed. The skill does not close it, because that needs an Automation permission for the terminal.
- **A physical iPhone works. A physical Android phone is not supported.** `VERIFY_IOS_DEVICE=<udid> VERIFY_IOS_TEAM=<team id> verify.sh ios-start` builds the checked-in Xcode project with the team (and `VERIFY_IOS_BUNDLE_ID`) passed as build settings, installs the app with `devicectl`, launches it, and then `ios-see`, `ios-tap`, `ios-gone`, `ios-shot`, `doctor` and `ios-stop` work as on a simulator. The UDID comes from `xcrun devicectl list devices`. The team id is the OU of the Apple Development certificate (`security find-certificate -c "Apple Development" -p | openssl x509 -noout -subject`). It passed 3 clean replays of the home-greeting recipe on an iPhone 15 (iOS 27.0.1) over USB (210 s with the first test-runner build, then 62 s and 60 s), and the greeting there reads `Compose: Hello, iOS 27.0.1!`. A fourth attempt failed at the launch because the trust had been dropped (point 5). The phone needs to be unlocked and plugged in, with Developer Mode and Settings, Developer, Enable UI Automation on, and Xcode needs a live Apple ID session (Settings, Accounts). Things that stopped the first attempts, in order. (1) `./kotlin run -p iosArm64` builds the app unsigned and then refuses, because the toolchain reads `DEVELOPMENT_TEAM` from the project (empty) and has no `module.yaml` setting for it, and its `xcodebuild` has no `-allowProvisioningUpdates`, so device mode calls `xcodebuild` itself. (2) An expired Xcode login gives `The login details for account ... were rejected`. It needs an interactive sign-in. (3) `com.mebit.app` was already owned by another team (`Failed Registering Bundle Identifier`), so this phone's team needs its own id, for example `VERIFY_IOS_BUNDLE_ID=com.<you>.mebit.verify`. (4) The first launch is refused with `its profile has not been explicitly trusted` until you trust the developer on the phone (Settings, General, VPN & Device Management, Developer App). The app stays installed after that failure so the entry is there to tap, and `ios-start` can simply be run again. (5) `ios-stop` uninstalls the app and the test runner, which also drops the trust, so the next run needs trusting again. `VERIFY_IOS_KEEP_APP=1` keeps the app. The first `ios-see` took 139 s while the test runner was built, signed and installed, and later actions took 6 to 7 s. Signing creates an App ID for each bundle id (the app and `<id>.ui`) in the developer account and a development profile on the Mac. A personal team's profiles expire after 7 days. `devicectl device capture screenshot` shows the whole screen, so take shots only while the app is in front. An Android phone would need a `VERIFY_SERIAL` mode that skips the emulator launch, which does not exist.
- The Rust crates in `vault-workspace/` have no mobile UI. The root `AGENTS.md` lists their `cargo` commands. This skill does not cover them, and it does not cover the Jade and Trezor hardware, which need the physical device over Bluetooth.
