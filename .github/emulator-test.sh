#!/usr/bin/env bash
# Runs the cast test on the running emulator and collects its screenshots.
set -u
mkdir -p shots
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant com.akhilesh.localcast android.permission.POST_NOTIFICATIONS 2>/dev/null
adb shell pm grant com.akhilesh.localcast android.permission.READ_EXTERNAL_STORAGE 2>/dev/null
adb shell pm grant com.akhilesh.localcast android.permission.WRITE_EXTERNAL_STORAGE 2>/dev/null
# The emulator's own apps are slow to start and would cover ours with "not responding" boxes.
adb shell settings put global hide_error_dialogs 1
adb shell settings put secure immersive_mode_confirmations confirmed
sleep 20
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
adb logcat -c
adb shell am instrument -w com.akhilesh.localcast.test/androidx.test.runner.AndroidJUnitRunner | tee shots/result.txt
adb logcat -d > shots/logcat.txt
grep ' LCUI' shots/logcat.txt | sed 's/.*LCUI *: //'
grep -E 'AndroidRuntime|ExoPlayerImplInternal' shots/logcat.txt | head -40
for f in $(adb shell ls /sdcard/Download/ | tr -d '\r' | grep '^lc_'); do adb pull "/sdcard/Download/$f" shots/; done
grep -q '^OK (' shots/result.txt
