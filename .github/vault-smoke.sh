set -euo pipefail
pkg=com.subhashh.lumen.alt.debug
collect() {
  adb logcat -d > evidence/logcat.txt || true
  adb pull "/sdcard/Android/data/$pkg/files/screens/." evidence/ || true
}
trap collect EXIT
adb logcat -c
adb install -r -t app/build/outputs/apk/debug/*.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/*.apk
timeout 180 adb shell am instrument -w -r -e class com.subhashh.lumen.VaultSmokeTest "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee evidence/test.txt
collect
trap - EXIT
grep -q 'OK (1 test)' evidence/test.txt
test "$(find evidence -name '*.png' | wc -l)" -eq 14
if grep -E 'FATAL EXCEPTION|Fatal signal [0-9]+|ANR in com.subhashh.lumen' evidence/logcat.txt; then exit 1; fi
