#!/bin/bash
# Install, start each mode, and print what the app logged. Never fails the job: the log is the result.
set -x
APK=app/build/outputs/apk/debug/app-debug.apk
[ -s arcore.apk ] && adb install -r arcore.apk
adb install -r -g $APK
adb logcat -c
adb shell am start -n com.arshooter.game/.MenuActivity; sleep 8
adb shell screencap -p /sdcard/menu.png
for mode in WAVES ZOMBIES; do
  adb shell am start -W -n com.arshooter.game/.MainActivity --es mode $mode; sleep 25
  adb shell dumpsys activity activities | grep -E "mResumedActivity|topResumedActivity" | head -3
  adb shell pidof com.arshooter.game || echo "APP PROCESS GONE"
done
echo "===== CRASHES ====="
adb logcat -d -b crash
echo "===== APP LOG ====="
adb logcat -d | grep -E "AndroidRuntime|FATAL|DEBUG +:|libc +:|Looks|arshooter|ARCore|third_party/arcore|GLSurfaceView|SoundPool|ActivityTaskManager.*arshooter|lowmemorykiller" | tail -300
exit 0
