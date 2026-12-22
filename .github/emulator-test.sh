#!/usr/bin/env bash
# Runs the cast test on the running emulator and collects its screenshots.
set -u
mkdir -p shots
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell pm grant com.akhilesh.localcast android.permission.POST_NOTIFICATIONS
adb logcat -c
adb shell am instrument -w com.akhilesh.localcast.test/androidx.test.runner.AndroidJUnitRunner | tee shots/result.txt
adb logcat -d > shots/logcat.txt
grep ' LCUI' shots/logcat.txt | sed 's/.*LCUI *: //'
grep -E 'AndroidRuntime|ExoPlayerImplInternal' shots/logcat.txt | head -40
for f in $(adb shell ls /sdcard/Download/ | tr -d '\r' | grep '^lc_'); do adb pull "/sdcard/Download/$f" shots/; done
grep -q '^OK (' shots/result.txt
