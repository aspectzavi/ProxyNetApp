# ProxyNet Android App — Agent Handoff Guide

This document explains how the ProxyNet Android proxy app was built so the next agent can continue development.

---

## 1. Project Overview

**ProxyNet** is an Android proxy server app that turns a phone into a SOCKS5 + HTTP CONNECT proxy. Other devices on the same Wi-Fi can route traffic through the phone by connecting to `<phone-ip>:<port>`.

**GitHub:** https://github.com/aspectzavi/ProxyNetApp  
**Package:** `com.example.proxynet`  
**Min SDK:** 24 | **Target SDK:** 35  
**Build system:** Custom shell script (`build.sh`) using `aapt2`, `javac`, `d8`, `apksigner` (no Gradle)

---

## 2. Build System (Important!)

There is **no Gradle build**. The project uses a custom shell script:

```
ProxyNetApp/build.sh
```

### How `build.sh` works (6 steps):
1. **aapt2 compile** — Compiles all XML resources in `res/` to `.flat` files
2. **aapt2 link** — Links resources into `app-unsigned.apk` and generates `R.java`
3. **javac** — Compiles ALL `.java` files in `src/java/com/example/proxynet/` + `R.java`
4. **d8** — Converts `.class` files to `classes.dex`
5. **Python zipfile** — Adds `classes.dex` into the unsigned APK
6. **apksigner** — Signs the APK with a debug keystore

### Critical Fix (Dec 2026)
The build script originally only compiled `MainActivity.java`. All other Java files were missing from the APK, so the proxy did nothing. The fix was to compile **all** Java files:

```bash
JAVA_FILES=""
for f in $(find "$SRC_DIR/java" -name "*.java"); do
    JAVA_FILES="$JAVA_FILES $f"
done
"$JAVAC" --release 8 -sourcepath "$SRC_DIR/java" -cp "$ANDROID_JAR:$GEN_DIR" -d "$CLASSES_DIR" $JAVA_FILES "$R_FILE"
```

### Build Tool Locations (AndroidHarness environment)
```
SDK_ROOT=/data/local/tmp/androidharness/com.androidharness.app/linux/home/android-sdk
AAPT2=/data/local/tmp/androidharness/com.androidharness.app/linux/bin/aapt2
D8=/data/local/tmp/androidharness/com.androidharness.app/linux/bin/d8
APKSIGNER=/data/local/tmp/androidharness/com.androidharness.app/linux/bin/apksigner
JAVAC=/data/local/tmp/androidharness/com.androidharness.app/linux/lib/jvm/java-21-openjdk/bin/javac
KEYTOOL=/data/local/tmp/androidharness/com.androidharness.app/linux/lib/jvm/java-21-openjdk/bin/keytool
```

To build:
```bash
cd ProxyNetApp
rm -rf build
sh build.sh
```

Output: `build/app.apk`

---

## 3. Install & Test

```bash
# Uninstall old version (signature mismatch will block reinstall)
pm uninstall com.example.proxynet

# Install new APK
pm install /path/to/ProxyNetApp/build/app.apk

# Launch
am start -n com.example.proxynet/.MainActivity

# Start the proxy (tap "Start Proxy" in the UI, or via service):
am startservice -n com.example.proxynet/.ProxyService --es action com.example.proxynet.action.TOGGLE --ez enabled true

# Check logs
read_logcat --package_name com.example.proxynet --level E --lines 50
```

### Installation gotcha
If you get `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, you must uninstall first because the signing keystore changed. The keystore is stored in `build/debug.keystore` and is preserved across builds by `build.sh`.

---

## 4. Project Structure

```
ProxyNetApp/
├── build.sh                      # Custom build script (6-step pipeline)
├── build.gradle                  # Placeholder (not used)
├── settings.gradle               # Placeholder (not used)
├── gradle.properties             # Placeholder (not used)
├── .gitignore                    # Excludes build/, *.apk, *.keystore, etc.
└── app/
    ├── build.gradle              # namespace + applicationId = com.example.proxynet
    ├── src/main/
    │   ├── AndroidManifest.xml   # Permissions, uses-sdk, service, activity
    │   ├── res/
    │   │   ├── drawable/         # card_background, button_primary, edit_background, etc.
    │   │   ├── layout/           # activity_main.xml, dialog_*.xml
    │   │   └── values/           # colors.xml, strings.xml, themes.xml
    │   └── java/com/example/proxynet/
    │       ├── MainActivity.java     # UI: 4 tabs (Dashboard, Stats, Settings, Logs), FAB toggle
    │       ├── ProxyServer.java      # SOCKS5 + HTTP CONNECT proxy, auth, IP access control
    │       ├── ProxyService.java     # Foreground service, lifecycle, preference loading
    │       ├── StatsTracker.java     # Byte/per-client stats, time-series graph data
    │       ├── AppPreferences.java   # SharedPreferences wrapper
    │       ├── DataGraphView.java    # Custom line graph view
    │       └── LogLevel.java         # Log severity enum
```

---

## 5. Key Design Decisions

| Decision | Reason |
|----------|--------|
| No Gradle | Gradle not reliably available in AndroidHarness environment; shell script is simpler |
| SOCKS5 + HTTP CONNECT | Covers both proxy protocol types; auto-detected by first byte |
| No authentication by default | Easier testing; can be enabled in Settings dialog |
| Foreground service (`dataSync`) | Required on Android 15 to keep proxy alive in background |
| 64 KB relay buffer + TCP_NODELAY | Performance optimization for throughput and latency |
| 30s socket read timeout | Watchdog to kill dead connections |
| SharedPreferences for stats persistence | Stats survive app restarts |

---

## 6. How to Extend

### Add a new Java class
1. Create file in `app/src/main/java/com/example/proxynet/`
2. Add `package com.example.proxynet;` at top
3. `build.sh` automatically compiles all `.java` files in that directory
4. Rebuild: `rm -rf build && sh build.sh`

### Add a new UI screen
1. Create layout XML in `app/src/main/res/layout/`
2. Add string resources in `values/strings.xml`
3. Add a tab button in `activity_main.xml` top tab bar
4. Add screen container `<LinearLayout>` with `android:visibility="gone"`
5. Add tab click handler in `MainActivity.java` `switchScreen()`
6. Add screen visibility toggle logic

### Add a new proxy feature
1. Modify `ProxyServer.java` (the core proxy logic)
2. Wire callbacks through `ProxyServer.Listener`, `BytesListener`, `LogListener`
3. Update `ProxyService.java` to implement new listener methods
4. Add UI controls in `MainActivity.java` and `activity_main.xml`

---

## 7. Known Issues / Limitations

| Issue | Details | Workaround |
|-------|---------|------------|
| No Gradle | Can't use Android Studio import directly | Use shell script build |
| `FOREGROUND_SERVICE_DATA_SYNC` permission | Required on API 34+; app requests it at runtime | Grant permission when prompted |
| Port already in use | `start()` returns false if port is bound | Change port in Settings dialog |
| No UDP proxy support | TCP only (SOCKS5 CONNECT + HTTP CONNECT) | Add `SOCKS5 UDP ASSOCIATE` handler |
| Stats reset on reinstall | SharedPreferences cleared on uninstall | Export stats before uninstalling |
| Only same-Wi-Fi devices can connect | Proxy binds to Wi-Fi IP | Use hotspot/tethering for different networks |

---

## 8. GitHub Workflow

```bash
cd ProxyNetApp
git status           # Check changes
git add -A           # Stage all
git commit -m "..."  # Commit
git push origin main # Push
```

Remote: `https://github.com/aspectzavi/ProxyNetApp.git`  
Current branch: `main`

---

## 9. Testing Checklist

Before marking a feature complete:

- [ ] App launches without crashes (check logcat for `AndroidRuntime`)
- [ ] Proxy starts when tapping FAB (check notification appears)
- [ ] Stats update when traffic flows (bytes, rate, packets)
- [ ] Connected clients appear in Stats screen
- <|open|>argument key="logs" value="Event logs show connections with IP, host:port, protocol"
- [ ] Authentication works if enabled (407 for HTTP, auth failure for SOCKS5)
- [ ] IP access control blocks/allows correctly
- [ ] Settings persist across app restarts
- [ ] APK installs cleanly (uninstall first if signature changed)

---

## 10. Common Commands

```bash
# Build
cd ProxyNetApp && rm -rf build && sh build.sh

# Install
cp build/app.apk /data/local/tmp/androidharness-scratch/ && pm install /data/local/tmp/androidharness-scratch/ProxyShare.apk

# Launch
am start -n com.example.proxynet/.MainActivity

# Start proxy via service
am startservice -n com.example.proxynet/.ProxyService --es action com.example.proxynet.action.TOGGLE --ez enabled true

# Stop proxy
am startservice -n com.example.proxynet/.ProxyService --es action com.example.proxynet.action.TOGGLE --ez enabled false

# View logs
read_logcat --package_name com.example.proxynet --level E --lines 50

# Force stop
am force-stop com.example.proxynet

# Uninstall
pm uninstall com.example.proxynet
```

---

## 11. Credits

**Developer:** Kevin Kamau  
**App:** ProxyNet  
**Repository:** https://github.com/aspectzavi/ProxyNetApp

Good luck with the next phase of development!
