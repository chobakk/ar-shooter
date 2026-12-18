#!/bin/bash
# Install, tap each mode in the menu like a player would, and print what the app logged. Never fails the job: the log is the result.
set -x
APK=app/build/outputs/apk/debug/app-debug.apk
[ -s arcore.apk ] && adb install -r arcore.apk
adb install -r -g $APK
adb logcat -c
# Tap the first on-screen element whose text matches $1 (case-insensitive).
tap() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
  b=$(adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -i "text=\"[^\"]*\($1\)" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+')
  [ -z "$b" ] && { echo "NO ELEMENT: $1"; return 1; }
  set -- $b; adb shell input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 ))
}
state() {
  adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" | head -2
  adb shell pidof com.arshooter.game || echo "APP PROCESS GONE"
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb shell cat /sdcard/ui.xml | grep -o 'text="[^"]\+"' | head -15
}
for mode in "Wave survival" "Zombie infection"; do
  adb shell am force-stop com.arshooter.game
  adb shell am start -n com.arshooter.game/.MenuActivity; sleep 8
  tap "Later"; sleep 2   # the updater offers the newest release over this debug build
  tap "I understand"; sleep 2
  tap "Close"; sleep 1
  tap "$mode"; sleep 4
  state
  tap "Install\|Continue\|Allow\|OK"; sleep 25
  echo "===== AFTER $mode ====="
  state
done
echo "===== CRASHES ====="
adb logcat -d -b crash
echo "===== APP LOG ====="
adb logcat -d | grep -E "AndroidRuntime|FATAL|DEBUG +:|libc +:|Looks|CrashLog|arshooter|ARCore|third_party/arcore|GLSurfaceView|SoundPool|ActivityTaskManager.*arshooter|lowmemorykiller|E/" | grep -v "^.*E/(chatty|GoogleApiManager|Finsky)" | tail -400
exit 0
