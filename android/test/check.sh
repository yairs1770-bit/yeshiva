#!/bin/bash
# opens the app on an Android emulator, goes through it and takes pictures
set -x
P=il.yeshiva.nihulkita; mkdir -p shots
A(){ timeout 40 adb "$@"; }
S(){ A exec-out screencap -p > shots/$1.png; }
T(){ A shell input tap $1 $2; sleep ${3:-1}; }
A shell settings put secure immersive_mode_confirmations confirmed
A shell cmd overlay enable com.android.internal.systemui.navbar.gestural
for k in animator_duration_scale transition_animation_scale window_animation_scale; do A shell settings put global $k 1; done
A shell wm size; A shell wm density
A reverse tcp:8000 tcp:8000
A install -r debug.apk
A logcat -c
A shell am start -W -n $P/.Main; adb devices | grep -q 'device$' || exit 1; S 00; sleep 1; S 01; sleep 1; S 02; sleep 8; S 03
A shell am force-stop $P; sleep 1; A shell am start -W -n $P/.Main
for i in 1 2 3 4 5 6; do S 1$i; done; sleep 4; S 17
A shell am force-stop $P; sleep 1
timeout 40 adb shell screenrecord --time-limit 12 --size 360x800 /sdcard/open.mp4 & sleep 1.5
A shell am start -W -n $P/.Main; wait $!; sleep 2; A pull /sdcard/open.mp4 shots/open.mp4
A shell am force-stop $P; sleep 1; A shell am start -W -n $P/.Main; sleep 1; A shell input keyevent 3; sleep 2; A shell am start -W -n $P/.Main; sleep 8; S 18   # leaving in the middle of the opening
# with battery saving on, as on the user's phone
A shell am force-stop $P; A shell cmd battery unplug; A shell cmd power set-mode 1; A shell settings put global animator_duration_scale 0; sleep 2; timeout 20 adb shell dumpsys power | grep -E "mBatterySaverEnabled|mIsPowerSaveMode|BatterySaver.*nabled|mSettingBatterySaverEnabled=" > shots/saving.txt
timeout 40 adb shell screenrecord --time-limit 12 --size 360x800 /sdcard/save.mp4 & sleep 1.5
A shell am start -W -n $P/.Main; wait $!; sleep 2; A pull /sdcard/save.mp4 shots/save.mp4
A shell cmd power set-mode 0; A shell settings put global animator_duration_scale 1; A shell cmd battery reset; sleep 1
# closed with the back button and opened again, and left for a while: both are whole openings
A shell log -t KITA "back, open"; A shell input keyevent 4; sleep 2; A shell am start -W -n $P/.Main; sleep 10; S 19
A shell log -t KITA "home, wait, open"; A shell input keyevent 3; sleep 8; A shell am start -W -n $P/.Main; sleep 10; S 1a
A shell dumpsys gfxinfo $P reset > /dev/null
T 297 1150; T 297 1440; S 20                          # mark
T 692 1295 2; S 21                                    # name -> its row opens in place
T 847 1558 2; S 2a                                    # late
A shell input keyevent 4; sleep 1
A shell am force-stop $P; sleep 1; A shell am start -W -n $P/.Main; sleep 12
T 692 1295 2; T 233 1558 2; T 540 1634 3; S 22        # typing the note, with the keyboard
A shell input text ok; sleep 1; S 23
A shell input keyevent 4; sleep 2; S 2b
T 540 2176 4; S 24; T 540 1724 2; S 2d; T 102 215 3; S 2e   # the roll call, and back
T 760 2190 2; S 25; T 540 2130 2; S 26                # summary, share
T 540 1878 9; S 27                                    # share an image: Android's own window
A shell input keyevent 4; sleep 2; S 2c               # back closes Android's window
T 283 2190 2; S 28; T 540 1064 2; S 29                 # grades, open an exam
A shell input swipe 200 1500 900 1500 200; sleep 2; S 30
A shell dumpsys gfxinfo $P | sed -n '/Total frames/,/99th/p' | tee shots/frames.txt
A logcat -d | grep -iE "AndroidRuntime|chromium.*(ERROR|Uncaught)|$P.*(Exception|FATAL)" | head -60 > shots/log.txt
A logcat -d | grep -E 'KITA' > shots/timing.txt
# the real app, against the real site: only its opening and the sign-in page
A shell input keyevent 3; sleep 1; A uninstall $P
# the size of the screen changes in the middle of the opening: the published version, and then the new one
turn(){ A shell log -t KITA "size changes, $1"; A shell am force-stop $P; A shell am start -W -n $P/.Main; sleep .7; A shell wm size 1080x2300; sleep 1; A shell wm size reset; sleep 11; }
A install old.apk; sleep 2; A logcat -c; turn old; A install -r release.apk 2>&1 | tee shots/update.txt; A shell dumpsys package $P | grep -E 'versionCode|InstallTime|UpdateTime' | tee -a shots/update.txt
grep -q Success shots/update.txt || { A uninstall $P; A install release.apk; }
turn new; A logcat -d | grep -E 'KITA' > shots/size.txt; A shell am force-stop $P
A logcat -c; A shell am start -W -n $P/.Main; sleep 4; S 39; sleep 10; S 40; T 540 1450 8; S 41
A logcat -d | grep -iE "$P|AndroidRuntime|FATAL|chromium" | grep -v dex2oat | head -80 > shots/log-release.txt
A shell dumpsys window | grep mCurrentFocus | tee shots/focus.txt
true
