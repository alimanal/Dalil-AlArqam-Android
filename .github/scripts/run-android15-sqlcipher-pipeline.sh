#!/usr/bin/env bash
# Android 15 / 16 KB SQLCipher integration gate, kept outside the workflow YAML
# to keep GitHub Actions expression parsing below its 21,000-character limit.
set -euo pipefail
version="15-robolectric-14663667-2-i7"
directory="$HOME/.m2/repository/org/robolectric/android-all-instrumented/$version"
jar="$directory/android-all-instrumented-$version.jar"
mkdir -p "$directory"
if [ ! -s "$jar" ]; then
  curl --fail --location --retry 5 --retry-all-errors --retry-delay 2 --connect-timeout 30 \
    "https://maven-central.storage-download.googleapis.com/maven2/org/robolectric/android-all-instrumented/$version/android-all-instrumented-$version.jar" \
    --output "$jar"
fi
test -s "$jar"

      - name: Run Robolectric unit tests
        timeout-minutes: 30
        shell: bash
        run: |
set -uo pipefail
diagnostic_dir="$RUNNER_TEMP/robolectric-diagnostics"
mkdir -p "$diagnostic_dir"
echo "Robolectric diagnostics directory: $diagnostic_dir"

# Stream Gradle output and retain it for analysis even if this step times out.
./gradlew --max-workers=2 --console=plain --stacktrace --warning-mode all testDebugUnitTest 2>&1 | tee "$diagnostic_dir/gradle-test.log" &
gradle_pid=$!
dump_index=0
while kill -0 "$gradle_pid" 2>/dev/null; do
  {
    echo "===== Robolectric JVM snapshot $dump_index at $(date -u +%FT%TZ) ====="
    ps -eo pid,ppid,etime,%cpu,%mem,args | grep -E '[G]radleWorkerMain|[G]radleDaemon' || true
  } | tee "$diagnostic_dir/process-snapshot-$dump_index.txt"

  worker_pids="$(pgrep -f 'org.gradle.process.internal.worker.GradleWorkerMain' || true)"
  for worker_pid in $worker_pids; do
    echo "Capturing test-worker thread dump: pid=$worker_pid"
    "$JAVA_HOME/bin/jcmd" "$worker_pid" Thread.print \
      > "$diagnostic_dir/thread-dump-$dump_index-$worker_pid.txt" 2>&1 || true
  done
  dump_index=$((dump_index + 1))
  sleep 180
done

set +e
wait "$gradle_pid"
status=$?
set -e
echo "Gradle unit-test exit code: $status"
if (( status == 0 )) && grep -Eq "app/src/test/.* is deprecated\\." "$diagnostic_dir/gradle-test.log"; then
  echo "::error::Deprecated Kotlin/Compose API usage remains in app/src/test."
  grep -E "app/src/test/.* is deprecated\\." "$diagnostic_dir/gradle-test.log" || true
  exit 1
fi
if (( status == 0 )) && grep -Eiq "Deprecated Gradle features were used in this build|The .+ (method|property) has been deprecated" "$diagnostic_dir/gradle-test.log"; then
  echo "::error::A Gradle deprecation warning remains in testDebugUnitTest."
  grep -Ei "Deprecated Gradle features were used in this build|The .+ (method|property) has been deprecated" "$diagnostic_dir/gradle-test.log" || true
  exit 1
fi
exit "$status"

      - name: Summarize unit test results
        if: always()
        shell: bash
        run: |
set -euo pipefail
python3 - <<'PY'
import glob
import sys
import xml.etree.ElementTree as ET
reports = sorted(glob.glob("app/build/test-results/testDebugUnitTest/**/*.xml", recursive=True))
if not reports:
    print("No unit-test JUnit XML reports were generated.")
    raise SystemExit(1)
totals = {"tests": 0, "failures": 0, "errors": 0, "skipped": 0}
for report in reports:
    root = ET.parse(report).getroot()
    suites = list(root.findall("testsuite")) if root.tag == "testsuites" else [root]
    for suite in suites:
        for key in totals:
            totals[key] += int(suite.attrib.get(key, "0"))
print("Unit test results: " + ", ".join(f"{key}={value}" for key, value in totals.items()))
if totals["tests"] <= 0 or totals["failures"] or totals["errors"]:
    raise SystemExit("Unit tests did not complete cleanly.")
PY

      - name: Upload unit test heap dumps after failure
        if: failure()
        uses: actions/upload-artifact@v7.0.2
        with:
name: unit-test-heap-dumps
path: app/build/outputs/test-heap-dumps/**/*.hprof
if-no-files-found: warn
retention-days: 1

      - name: Upload Robolectric timeout diagnostics
        if: always()
        uses: actions/upload-artifact@v7.0.2
        with:
name: robolectric-timeout-diagnostics
path: ${{ runner.temp }}/robolectric-diagnostics/**
if-no-files-found: warn
retention-days: 14

      - name: Upload unit test JUnit reports
        if: always()
        uses: actions/upload-artifact@v7.0.2
        with:
name: unit-test-junit-reports
path: app/build/test-results/testDebugUnitTest/**/*.xml
if-no-files-found: warn
retention-days: 14

  build:
    runs-on: ubuntu-24.04
    timeout-minutes: 60
    steps:
      - name: Checkout repository source
        uses: actions/checkout@v7.0.1

      # Partner logos are committed locally so CI is deterministic and offline.
      - name: Verify bundled Yemen operator logos
        shell: bash
        run: |
set -euo pipefail
target="app/src/main/res/drawable-nodpi"
for resource in operator_ptc operator_sabafon operator_you operator_yemen_mobile operator_y operator_thuraya; do
  image="$target/${resource}.jpg"
  test -s "$image"
  mime="$(file --mime-type -b "$image")"
  test "$mime" = "image/jpeg"
  signature="$(od -An -tx1 -N3 "$image" | tr -d ' \\n')"
  test "$signature" = "ffd8ff"
  echo "Verified $resource ($mime, $(stat -c '%s bytes' "$image"))"
done
echo "All six operator artwork resources are bundled and verified offline."
      
      - name: Set up Java 17
        uses: actions/setup-java@v6.3.0
        with:
distribution: temurin
java-version: '17'
problem-matcher: true

      - name: Set up Android SDK
        uses: android-actions/setup-android@v4.0.4
        with:
cmdline-tools-version: '12266719'
packages: 'platform-tools platforms;android-36 build-tools;36.0.0'

      - name: Set up Gradle
        uses: gradle/actions/setup-gradle@v6.5.0
        with:
gradle-version: '9.9.4'
# Cache downloaded dependencies and wrapper distributions on this long-lived fix branch.
cache-read-only: false
gradle-home-cache-includes: |
  caches
  wrapper

      # Gradle stores the configuration cache in the project workspace, outside Gradle User Home.
      - name: Restore Gradle configuration cache
        uses: actions/cache@v6.1.0
        with:
path: .gradle/configuration-cache
key: gradle-configuration-${{ runner.os }}-${{ github.job }}-${{ hashFiles('**/*.gradle', '**/*.gradle.kts', 'gradle.properties', 'gradle/libs.versions.toml') }}
restore-keys: |
  gradle-configuration-${{ runner.os }}-${{ github.job }}-

      - name: Verify checked-out Android project
        shell: bash
        run: |
set -euo pipefail
test -f settings.gradle.kts
test -f app/build.gradle.kts
test -f gradle/wrapper/gradle-wrapper.properties
test -x ./gradlew
test -s gradle/wrapper/gradle-wrapper.jar
echo "Building repository source at $GITHUB_SHA"
grep -E '^distributionUrl=' gradle/wrapper/gradle-wrapper.properties
gradle --version

      - name: Restore stable debug signing key
        uses: actions/cache@v6.1.0
        with:
path: debug.keystore
key: dalil-al-arqam-debug-signing-v1

      - name: Create or reuse stable debug signing key
        shell: bash
        run: |
set -euo pipefail
if [ ! -s debug.keystore ] && [ -f dec-2-2026-4-37-01-am.zip ]; then
  zip_entry="$(unzip -Z1 dec-2-2026-4-37-01-am.zip | grep -E '(^|/)debug[.]keystore$' | head -n 1 || true)"
  if [ -n "$zip_entry" ]; then
    unzip -p dec-2-2026-4-37-01-am.zip "$zip_entry" > debug.keystore
    if ! keytool -list -keystore debug.keystore -storepass android -alias androiddebugkey >/dev/null 2>&1; then
      rm -f debug.keystore
    fi
  fi
fi
if [ ! -s debug.keystore ]; then
  keytool -genkeypair -v \
    -keystore "$GITHUB_WORKSPACE/debug.keystore" \
    -storepass android \
    -alias androiddebugkey \
    -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US"
fi
keytool -list -keystore debug.keystore -storepass android -alias androiddebugkey >/dev/null
echo "Stable debug signing key is ready; release signing credentials are not used."

      - name: Create ephemeral CI-only release signing key
        shell: bash
        run: |
set -euo pipefail
keystore="$RUNNER_TEMP/dalil-ci-release.jks"
password="$(openssl rand -hex 24)"
# GitHub does not automatically mask values generated during a workflow run.
echo "::add-mask::$password"
keytool -genkeypair -noprompt \
  -keystore "$keystore" \
  -storepass "$password" \
  -alias upload \
  -keypass "$password" \
  -keyalg RSA -keysize 2048 -validity 2 \
  -dname "CN=Dalil CI Verification,O=OpenAI CI,C=US"
{
  echo "KEYSTORE_PATH=$keystore"
  echo "STORE_PASSWORD=$password"
  echo "KEY_PASSWORD=$password"
} >> "$GITHUB_ENV"
keytool -list -keystore "$keystore" -storepass "$password" -alias upload >/dev/null
echo "Ephemeral release-signing material is available only to this CI job."

      - name: Verify no Kotlin test source is disabled
        shell: bash
        run: |
disabled_test="$(find app/src -type f -name '*.kt.disabled' -print -quit)"
if [ -n "$disabled_test" ]; then
  echo "::error::Disabled Kotlin test source remains: $disabled_test"
  exit 1
fi
echo "No Kotlin test sources are disabled."

      - name: Verify deprecated API surface and legacy compatibility allowlist
        shell: bash
        run: |
set -euo pipefail
annotations="$(grep -RInE '^[[:space:]]*@Deprecated\\b' app/src --include='*.kt' || true)"
if [[ -n "$annotations" ]]; then
  echo "::error::Project-owned deprecated Kotlin APIs remain:"
  echo "$annotations"
  exit 1
fi

suppressions="$(grep -RInF '@Suppress("DEPRECATION")' app/src/main --include='*.kt' || true)"
suppression_count="$(grep -cF '@Suppress("DEPRECATION")' <<< "$suppressions" || true)"
if [[ "$suppression_count" != "2" ]] ||
   ! grep -q 'CallerLockScreenActivity.kt' <<< "$suppressions" ||
   ! grep -q 'CallerOverlayManager.kt' <<< "$suppressions" ||
   grep -vE 'CallerLockScreenActivity[.]kt|CallerOverlayManager[.]kt' <<< "$suppressions" | grep -q .; then
  echo "::error::Unexpected deprecated-API suppression found; only the documented API 24-26 window fallbacks are permitted."
  echo "$suppressions"
  exit 1
fi
echo "No project-owned @Deprecated APIs remain; only the two documented API 24-26 window compatibility fallbacks are suppressed."

      - name: Run lint and build debug APK
        id: build
        timeout-minutes: 35
        shell: bash
        run: |
set -euo pipefail
# lintDebug is a required verification gate; never exclude it or mark it non-blocking.
./gradlew --max-workers=4 --console=plain --stacktrace --warning-mode all :app:dependencies lintDebug assembleDebug compileDebugAndroidTestKotlin 2>&1 | tee "$RUNNER_TEMP/gradle-build.log"
if grep -Eiq "Deprecated Gradle features were used in this build|The .+ (method|property) has been deprecated" "$RUNNER_TEMP/gradle-build.log"; then
  echo "::error::A Gradle deprecation warning remains in the build configuration."
  grep -Ei "Deprecated Gradle features were used in this build|The .+ (method|property) has been deprecated" "$RUNNER_TEMP/gradle-build.log" || true
  exit 1
fi
if grep -Eq "app/src/(main|androidTest)/.* is deprecated\\." "$RUNNER_TEMP/gradle-build.log"; then
  echo "::error::Deprecated Kotlin/Android/Compose API usage remains in production or instrumentation sources."
  grep -E "app/src/(main|androidTest)/.* is deprecated\\." "$RUNNER_TEMP/gradle-build.log" || true
  exit 1
fi

      - name: Summarize lintDebug findings
        if: always()
        env:
BUILD_STEP_OUTCOME: ${{ steps.build.outcome }}
        shell: bash
        run: |
set -euo pipefail
report="app/build/reports/lint-results-debug.xml"
if [ ! -s "$report" ]; then
  if [ "${BUILD_STEP_OUTCOME:-failure}" = "success" ]; then
    echo "::error::lintDebug completed successfully but its XML report was not generated."
    exit 1
  fi
  echo "::warning::lintDebug report is unavailable because the required build step failed before report generation."
  exit 0
fi
python3 - "$report" <<'PY'
import collections
import sys
import xml.etree.ElementTree as ET

root = ET.parse(sys.argv[1]).getroot()
issues = root.findall(".//issue")
counts = collections.Counter(issue.get("severity", "Unknown") for issue in issues)
print("lintDebug findings: " + ", ".join(f"{key}={value}" for key, value in sorted(counts.items())))
for issue in issues:
    severity = issue.get("severity", "Unknown")
    issue_id = issue.get("id", "Unknown")
    message = issue.get("message", "").replace("\\n", " ")
    location = issue.find("location")
    if location is not None:
        path = location.get("file", "")
        line = location.find("line")
        if line is not None:
            path += ":" + str(line.get("number", ""))
    else:
        path = ""
    print(f"{severity}: {issue_id}: {path}: {message}")
if issues:
    raise SystemExit(f"lintDebug must report zero issues; found {len(issues)}")
PY

      - name: Upload lintDebug report
        if: always()
        uses: actions/upload-artifact@v7.0.2
        with:
name: lintDebug-report
path: |
  app/build/reports/lint-results-debug.xml
  app/build/reports/lint-results-debug.html
if-no-files-found: warn

      # GitHub's minimal Ubuntu 24.04 runner image may omit PulseAudio's runtime
      # library, which the Android Emulator's x86_64 QEMU binary links at startup.
      - name: Verify all operator logos are packaged in the APK
        if: steps.build.outcome == 'success'
        shell: bash
        run: |
set -euo pipefail
apk="app/build/outputs/apk/debug/app-debug.apk"
test -s "$apk"
entries="$(unzip -Z1 "$apk")"
for logo in operator_ptc operator_sabafon operator_you operator_yemen_mobile operator_y operator_thuraya; do
  if ! grep -Eq "res/drawable[^/]*/${logo}\\.(jpg|png|webp)$" <<< "$entries"; then
    echo "::error::Missing bundled logo resource in APK: $logo"
    exit 1
  fi
  echo "APK contains $logo"
done

      - name: Install Android Emulator host runtime libraries
        if: steps.build.outcome == 'success' && ((github.event_name == 'push' && github.ref == 'refs/heads/main') || (github.event_name == 'workflow_dispatch' && inputs.run_sqlcipher) || github.event_name == 'pull_request')
        shell: bash
        run: |
set -euo pipefail
# [مُعدل] Reuse an installed emulator and retry transient/corrupt SDK downloads.
# sdkmanager can leave an incomplete archive after a network interruption; clear
# only its temporary download directory before retrying, never installed packages.
install_sdk_package() {
  local package="$1"
  local attempt
  for attempt in 1 2 3; do
    if sdkmanager --install "$package"; then
      return 0
    fi
    if (( attempt < 3 )); then
      echo "::warning::SDK package $package failed on attempt $attempt/3; clearing incomplete SDK downloads and retrying."
      rm -rf "$ANDROID_HOME/temp"
      sleep "$((attempt * 10))"
    fi
  done
  echo "::error::Unable to install SDK package after three attempts: $package"
  if [ -d "$ANDROID_HOME/temp" ]; then
    find "$ANDROID_HOME/temp" -maxdepth 3 -type f -printf '%p (%s bytes)\n' | head -n 80 || true
  fi
  return 1
}

if [ ! -x "$ANDROID_HOME/emulator/emulator" ]; then
  install_sdk_package "emulator"
else
  echo "Reusing installed Android Emulator: $("$ANDROID_HOME/emulator/emulator" -version | head -n 1)"
fi

if [[ "$GITHUB_EVENT_NAME" == "pull_request" ]]; then
  # Android 15 API 35 provides a Google APIs 16 KB x86_64 emulator image.
  system_image="system-images;android-35;google_apis_ps16k;x86_64"
  system_image_dir="$ANDROID_HOME/system-images/android-35/google_apis_ps16k/x86_64"
else
  system_image="system-images;android-36;google_apis;x86_64"
  system_image_dir="$ANDROID_HOME/system-images/android-36/google_apis/x86_64"
fi
if [ ! -d "$system_image_dir" ]; then
  install_sdk_package "$system_image"
else
  echo "Reusing installed Android system image: $system_image"
fi
sudo apt-get update
sudo apt-get install --no-install-recommends -y libpulse0
qemu_bin="$ANDROID_HOME/emulator/qemu/linux-x86_64/qemu-system-x86_64"
test -x "$qemu_bin"
# Emulator bundles private Qt and Android libraries in nested SDK directories.
mapfile -t emulator_lib_dirs < <(find "$ANDROID_HOME/emulator" -type f -name '*.so*' -printf '%h\n' | sort -u)
test "${#emulator_lib_dirs[@]}" -gt 0
emulator_libs="$(IFS=:; echo "${emulator_lib_dirs[*]}")"
missing="$(LD_LIBRARY_PATH="$emulator_libs${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}" ldd "$qemu_bin" | awk '/not found/{print $1}')"
if [ -n "$missing" ]; then
  echo "Android Emulator QEMU still has missing host libraries:"
  printf '%s\n' "$missing"
  echo "SDK library directories:"
  printf '%s\n' "${emulator_lib_dirs[@]}"
  exit 1
fi
echo "Android Emulator QEMU host dependencies are available."

      - name: Enable KVM for Android emulator when available
        if: steps.build.outcome == 'success' && ((github.event_name == 'push' && github.ref == 'refs/heads/main') || (github.event_name == 'workflow_dispatch' && inputs.run_sqlcipher) || github.event_name == 'pull_request')
        id: enable-kvm
        shell: bash
        run: |
set -euo pipefail
if [ -e /dev/kvm ]; then
  echo 'KERNEL=="kvm", GROUP="kvm", MODE="0666", OPTIONS+="static_node=kvm"' | sudo tee /etc/udev/rules.d/99-kvm4all.rules
  sudo udevadm control --reload-rules || true
  sudo udevadm trigger --name-match=kvm || true
  sudo udevadm settle || true
fi

if [ -r /dev/kvm ] && [ -w /dev/kvm ]; then
  accel_mode="on"
  echo "KVM is accessible; Android Emulator will use hardware acceleration."
else
  accel_mode="off"
  echo "::warning::KVM is not accessible on this runner; Android Emulator will use slow TCG software emulation."
  echo "ANDROID_I_WANT_MY_TCG=yes" >> "$GITHUB_ENV"
fi
echo "Selected Android Emulator acceleration mode: $accel_mode"
echo "accel_mode=$accel_mode" >> "$GITHUB_OUTPUT"

      # Exercise the real SQLCipher-backed Room import on Android, not Robolectric. This is a required CI gate.
      - name: Run SQLCipher external-source instrumentation tests
        if: steps.build.outcome == 'success' && ((github.event_name == 'push' && github.ref == 'refs/heads/main') || (github.event_name == 'workflow_dispatch' && inputs.run_sqlcipher))
        timeout-minutes: 45
        shell: bash
        run: |
set -euo pipefail
avd_name="daleel-sqlcipher-api36"
system_image="system-images;android-36;google_apis;x86_64"
# Keep AVD creation and emulator lookup on the exact same explicit directory.
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
echo "Using ANDROID_AVD_HOME=$ANDROID_AVD_HOME"
# setup-android installs SDK packages but does not consistently add the emulator directory to PATH.
sdkmanager --install "emulator"
emulator_bin="$ANDROID_HOME/emulator/emulator"
test -x "$emulator_bin"
export PATH="$ANDROID_HOME/emulator:$PATH"
echo "no" | avdmanager create avd --force --name "$avd_name" --package "$system_image" --device "pixel_2" --path "$ANDROID_AVD_HOME/$avd_name.avd"
test -s "$ANDROID_AVD_HOME/$avd_name.ini"
# [مُضاف] The API 36 image's default userdata partition is too small for this APK + test APK.
# Reserve 8 GB for /data so package installation is tested, not blocked by AVD storage.
avd_config="$ANDROID_AVD_HOME/$avd_name.avd/config.ini"
test -s "$avd_config"
# Android AVD stores this property as an exact byte count.
data_partition_bytes=8589934592
if grep -q '^disk.dataPartition.size=' "$avd_config"; then
  sed -i "s/^disk.dataPartition.size=.*/disk.dataPartition.size=$data_partition_bytes/" "$avd_config"
else
  echo "disk.dataPartition.size=$data_partition_bytes" >> "$avd_config"
fi
grep -Fx "disk.dataPartition.size=$data_partition_bytes" "$avd_config"
test -d "$ANDROID_AVD_HOME/$avd_name.avd"
echo "Created AVD registration:"
cat "$ANDROID_AVD_HOME/$avd_name.ini"
echo "Created AVD files:"
ls -la "$ANDROID_AVD_HOME/$avd_name.avd" | head -n 30
"$emulator_bin" -list-avds | tee "$RUNNER_TEMP/daleel-avd-list.log"
grep -Fxq "$avd_name" "$RUNNER_TEMP/daleel-avd-list.log"
echo "Android Emulator binary:"
"$emulator_bin" -version
echo "Host accelerator check (diagnostic; TCG fallback remains allowed):"
"$emulator_bin" -accel-check || true
accel_mode="${ANDROID15_ACCEL_MODE:?ANDROID15_ACCEL_MODE was not provided}"
echo "Starting AVD with explicit -accel $accel_mode"
"$emulator_bin" -avd "$avd_name" -accel "$accel_mode" \
  -no-window -no-audio -no-boot-anim -camera-back none \
  -no-snapshot -wipe-data -memory 2048 -cores 2 \
  -gpu swiftshader_indirect > "$RUNNER_TEMP/daleel-emulator.log" 2>&1 &
emulator_pid=$!
cleanup() {
  adb emu kill >/dev/null 2>&1 || true
  kill "$emulator_pid" >/dev/null 2>&1 || true
}
trap cleanup EXIT

# Do not let ADB wait forever if the emulator process starts but never registers.
echo "Waiting up to 4 minutes for the emulator to appear in ADB..."
emulator_serial=""
for attempt in $(seq 1 120); do
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    echo "Emulator process exited before registering with ADB."
    tail -n 300 "$RUNNER_TEMP/daleel-emulator.log" || true
    exit 1
  fi
  emulator_serial="$(timeout 10s adb devices 2>/dev/null | awk '/^emulator-[0-9]+[[:space:]]+device$/{print $1; exit}' || true)"
  if [ -n "$emulator_serial" ]; then
    echo "ADB detected emulator device: $emulator_serial"
    break
  fi
  if (( attempt % 8 == 0 )); then
    echo "Still waiting for emulator registration (attempt $attempt/120). ADB devices:"
    timeout 10s adb devices -l || true
    echo "Latest emulator log:"
    tail -n 60 "$RUNNER_TEMP/daleel-emulator.log" || true
  fi
  sleep 2
done
if [ -z "$emulator_serial" ]; then
  echo "Emulator did not register with ADB within 4 minutes."
  timeout 10s adb devices -l || true
  tail -n 300 "$RUNNER_TEMP/daleel-emulator.log" || true
  exit 1
fi

echo "Waiting up to 60 seconds for ADB transport..."
if ! timeout 60s adb -s "$emulator_serial" wait-for-device; then
  echo "ADB transport did not become ready within 60 seconds."
  timeout 10s adb devices -l || true
  tail -n 300 "$RUNNER_TEMP/daleel-emulator.log" || true
  exit 1
fi

echo "Waiting up to 12 minutes for Android boot completion..."
booted=false
for second in $(seq 1 360); do
  boot_state="$(timeout 15s adb -s "$emulator_serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
  if [ "$boot_state" = "1" ]; then
    booted=true
    break
  fi
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    echo "Emulator process exited before boot completed."
    tail -n 300 "$RUNNER_TEMP/daleel-emulator.log" || true
    exit 1
  fi
  if (( second % 30 == 0 )); then
    echo "Android is still booting ($((second / 2))/360 seconds); sys.boot_completed='$boot_state'."
    timeout 10s adb devices -l || true
    tail -n 40 "$RUNNER_TEMP/daleel-emulator.log" || true
  fi
  sleep 2
done
if [ "$booted" != true ]; then
  echo "Emulator did not finish booting within 12 minutes."
  timeout 10s adb -s "$emulator_serial" logcat -d -b all -t 5000 || true
  tail -n 300 "$RUNNER_TEMP/daleel-emulator.log" || true
  exit 1
fi
echo "Emulator boot completed; waiting for Android package manager."
package_ready=false
for second in $(seq 1 120); do
  if timeout 20s adb -s "$emulator_serial" shell cmd package list packages >/dev/null 2>&1; then
    package_ready=true
    break
  fi
  if (( second % 15 == 0 )); then
    echo "Package manager is not ready yet (attempt $second/120)."
    timeout 10s adb devices -l || true
  fi
  sleep 2
done
if [ "$package_ready" != true ]; then
  echo "Package manager did not become ready within 4 minutes."
  timeout 20s adb -s "$emulator_serial" logcat -d -b all -t 5000 || true
  tail -n 300 "$RUNNER_TEMP/daleel-emulator.log" || true
  exit 1
fi
adb shell settings put global window_animation_scale 0 || true
adb shell settings put global transition_animation_scale 0 || true
adb shell settings put global animator_duration_scale 0 || true
# Clear stale runner output so the captured log belongs only to this test invocation.
adb -s "$emulator_serial" logcat -c
# Keep the Gradle exit code, but always collect logcat and instrumentation XML/HTML
# before failing the job. With set -euo pipefail alone, the old pipeline exited at
# connectedDebugAndroidTest and hid the actual AndroidJUnitRunner failure from artifacts.
set +e
./gradlew --stacktrace --warning-mode all connectedDebugAndroidTest 2>&1 | tee "$RUNNER_TEMP/sqlcipher-instrumentation.log"
gradle_status=${PIPESTATUS[0]}
set -e
adb -s "$emulator_serial" logcat -d -b all -v threadtime \
  | tee -a "$RUNNER_TEMP/sqlcipher-instrumentation.log" >/dev/null || true
if (( gradle_status != 0 )); then
  echo "::error::connectedDebugAndroidTest failed with exit code $gradle_status; collecting per-test diagnostics before returning the failure."
  python3 - <<'PYTESTREPORT'
from pathlib import Path
import xml.etree.ElementTree as ET

report_roots = (
    Path("app/build/outputs/androidTest-results/connected/debug"),
    Path("app/build/reports/androidTests/connected/debug"),
)
found = False
for root_dir in report_roots:
    if not root_dir.exists():
        continue
    for report in sorted(root_dir.rglob("*.xml")):
        found = True
        try:
            root = ET.parse(report).getroot()
        except Exception as error:
            print(f"Could not parse {report}: {error}")
            continue
        print(f"INSTRUMENTATION_REPORT {report}: {root.attrib}")
        for case in root.iter("testcase"):
            failures = [node for node in list(case) if node.tag in ("failure", "error")]
            for failure in failures:
                print(
                    "INSTRUMENTATION_FAILURE "
                    f"{case.attrib.get('classname', '')}."
                    f"{case.attrib.get('name', '')}: "
                    f"{failure.attrib.get('message', '')}"
                )
                if failure.text:
                    print(failure.text[:12000])
if not found:
    print("No Android instrumentation XML report was generated; use the attached logcat artifact.")
PYTESTREPORT
  echo "Recent AndroidJUnitRunner and fatal process diagnostics:"
  grep -E "I/TestRunner|E/TestRunner|FATAL EXCEPTION|AndroidRuntime|Process .* has died|INSTRUMENTATION_" \
    "$RUNNER_TEMP/sqlcipher-instrumentation.log" | tail -n 240 || true
  exit "$gradle_status"
fi

# Require all critical suites to actually execute; a green Gradle task alone is insufficient
# if an argument accidentally narrows the instrumentation selection.
python3 - "$RUNNER_TEMP/sqlcipher-instrumentation.log" <<'PY'
import re
import sys
from pathlib import Path

log = Path(sys.argv[1]).read_text(encoding="utf-8", errors="replace")
runner_lines = [line for line in log.splitlines() if re.search(r"\bI(?:/|\s+)TestRunner:", line)]
required_classes = (
    "SqlCipherImportBenchmarkTest",
    "SqliteSourceSearchEngineCipherTests",
    "BackupStreamingSafetyTests",
    "RoomSqlCipherMigrationTests",
)
missing = [
    name for name in required_classes
    if not any(re.search(rf"started: .+\(com\.example\.{re.escape(name)}\)\s*$", line) for line in runner_lines)
]
if missing:
    raise SystemExit(
        "Required Android instrumentation suites did not execute: "
        + ", ".join(missing)
    )

summaries = []
for line in runner_lines:
    match = re.search(
        r"run finished:\s*(\d+)\s+tests?,\s*(\d+)\s+failed,\s*(\d+)\s+ignored",
        line,
    )
    if match:
        summaries.append(tuple(map(int, match.groups())))
if not summaries:
    raise SystemExit("AndroidJUnitRunner completion summary is missing from logcat.")
tests, failures, ignored = summaries[-1]
if tests < 8:
    raise SystemExit(f"Expected at least 8 instrumentation tests, but runner reported {tests}.")
if failures or ignored:
    raise SystemExit(
        f"Instrumentation tests are not clean: tests={tests}, failures={failures}, ignored={ignored}"
    )
print(
    "Verified SQLCipher instrumentation suites: "
    f"{', '.join(required_classes)}; tests={tests}, failures=0, ignored=0."
)
PY
echo "SQLCipher external-source instrumentation tests completed successfully."


      # Run the authenticated production launch and SQLCipher batch pipeline on Android 15 / 16 KB pages for every PR.
      - name: Run Android 15 startup and SQLCipher pipeline integration tests
        if: steps.build.outcome == 'success' && (github.event_name == 'pull_request' || (github.event_name == 'workflow_dispatch' && inputs.run_sqlcipher))
        timeout-minutes: 35
        shell: bash
        run: |
set -euo pipefail
avd_name="daleel-android15-startup"
system_image="system-images;android-35;google_apis_ps16k;x86_64"
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
export PATH="$ANDROID_HOME/emulator:$PATH"
emulator_bin="$ANDROID_HOME/emulator/emulator"
test -x "$emulator_bin"

# [مُعدل] Use the stable Android 15 API 35 16 KB image; API 37 repeatedly crashes in the emulator's SurfaceFlinger mapper.
echo "no" | avdmanager create avd --force --name "$avd_name" --package "$system_image" --device "pixel_2" --path "$ANDROID_AVD_HOME/$avd_name.avd"
test -s "$ANDROID_AVD_HOME/$avd_name.ini"
# [مُضاف] Configure the Android 15 AVD itself; do not modify the separate API 36 SQLCipher AVD.
avd_config="$ANDROID_AVD_HOME/$avd_name.avd/config.ini"
test -s "$avd_config"
data_partition_bytes=8589934592
if grep -q '^disk.dataPartition.size=' "$avd_config"; then
  sed -i "s/^disk.dataPartition.size=.*/disk.dataPartition.size=$data_partition_bytes/" "$avd_config"
else
  echo "disk.dataPartition.size=$data_partition_bytes" >> "$avd_config"
fi
grep -Fx "disk.dataPartition.size=$data_partition_bytes" "$avd_config"
"$emulator_bin" -list-avds | tee "$RUNNER_TEMP/android15-avd-list.log"
grep -Fxq "$avd_name" "$RUNNER_TEMP/android15-avd-list.log"

accel_mode="${{ steps.enable-kvm.outputs.accel_mode }}"
# [مُعدل] Avoid the Android 17 guest mapper regression: SurfaceFlinger repeatedly aborts in RegionSamplingThread
# on the API 37 PS16K image, including after changing GPU modes. Keep the Android 15 16 KB image
# and use the same software SwiftShader mode as the separate API 36 emulator.
"$emulator_bin" -avd "$avd_name" -accel "$accel_mode" \
  -no-window -no-audio -no-boot-anim -camera-back none \
  -no-snapshot -wipe-data -memory 4096 -cores 4 \
  -gpu swiftshader_indirect > "$RUNNER_TEMP/android15-emulator.log" 2>&1 &
emulator_pid=$!
cleanup() {
  local exit_code=$?
  trap - EXIT
  diagnostics_dir="$RUNNER_TEMP/android15-diagnostics"
  mkdir -p "$diagnostics_dir"
  {
    echo "Android 15 diagnostics captured at $(date -u +%FT%TZ)"
    echo "Workflow step exit code: $exit_code"
    echo "Emulator PID: $emulator_pid"
    echo "ADB serial: ${emulator_serial:-unassigned}"
  } > "$diagnostics_dir/summary.txt"
  if [ -n "${emulator_serial:-}" ]; then
    adb -s "$emulator_serial" logcat -d -b all -v threadtime > "$diagnostics_dir/logcat-all.txt" 2>&1 || true
    adb -s "$emulator_serial" shell dumpsys user > "$diagnostics_dir/dumpsys-user.txt" 2>&1 || true
    adb -s "$emulator_serial" shell service list > "$diagnostics_dir/service-list.txt" 2>&1 || true
    adb -s "$emulator_serial" shell getprop > "$diagnostics_dir/getprop.txt" 2>&1 || true
    adb -s "$emulator_serial" shell dumpsys activity processes > "$diagnostics_dir/activity-processes.txt" 2>&1 || true
  fi
  if [ -s "$RUNNER_TEMP/android15-emulator.log" ]; then
    cp "$RUNNER_TEMP/android15-emulator.log" "$diagnostics_dir/emulator.log"
  fi
  if [ -s "$RUNNER_TEMP/android15-startup-test.log" ]; then
    cp "$RUNNER_TEMP/android15-startup-test.log" "$diagnostics_dir/startup-test.log"
  fi
  if [ -s "$RUNNER_TEMP/android15-backup-test.log" ]; then
    cp "$RUNNER_TEMP/android15-backup-test.log" "$diagnostics_dir/backup-test.log"
  fi
  if [ -s "$RUNNER_TEMP/android15-backup-logcat.txt" ]; then
    cp "$RUNNER_TEMP/android15-backup-logcat.txt" "$diagnostics_dir/backup-logcat.txt"
  fi
  if [ -d "app/build/outputs/androidTest-results/connected/debug" ]; then
    cp -a "app/build/outputs/androidTest-results/connected/debug" "$diagnostics_dir/backup-suite-results" || true
  fi
  adb emu kill >/dev/null 2>&1 || true
  kill "$emulator_pid" >/dev/null 2>&1 || true
  exit "$exit_code"
}
trap cleanup EXIT

emulator_serial=""
for attempt in $(seq 1 120); do
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    echo "Android 15 emulator exited before registering with ADB."
    tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
    exit 1
  fi
  emulator_serial="$(timeout 10s adb devices 2>/dev/null | awk '/^emulator-[0-9]+[[:space:]]+device$/{print $1; exit}' || true)"
  if [ -n "$emulator_serial" ]; then break; fi
  sleep 2
done
if [ -z "$emulator_serial" ]; then
  echo "Android 15 emulator did not register with ADB."
  tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
  exit 1
fi

if ! timeout 60s adb -s "$emulator_serial" wait-for-device; then
  echo "Android 15 emulator ADB transport did not become ready."
  tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
  exit 1
fi

booted=false
for second in $(seq 1 360); do
  boot_state="$(timeout 15s adb -s "$emulator_serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
  if [ "$boot_state" = "1" ]; then booted=true; break; fi
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    echo "Android 15 emulator exited before boot completed."
    tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
    exit 1
  fi
  if (( second % 30 == 0 )); then
    echo "Android 15 boot is still in progress ($((second / 2))/360 seconds)."
    tail -n 50 "$RUNNER_TEMP/android15-emulator.log" || true
  fi
  sleep 2
done
if [ "$booted" != true ]; then
  echo "Android 15 emulator did not finish booting within 12 minutes."
  adb -s "$emulator_serial" logcat -d -b all -t 5000 || true
  tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
  exit 1
fi

# [مُضاف] sys.boot_completed can become 1 before system_server publishes
# PackageManager and ActivityManager. Never install APKs until both services respond.
# [مُعدل] Boot completion can precede several system_server services.
# Wait for package, activity, input and window services before touching the UI or installing.
# [مُعدل] Require stable package/activity/input/window behavior and an unlocked user 0.
# service check alone can report a binder service while its shell command is still unavailable.
wait_for_android15_stable_user() {
  local stable_count=0
  local attempt user0_state package_service activity_service package_probe activity_probe
  local input_output window_output input_ok window_ok

  for attempt in $(seq 1 180); do
    package_service="$(adb -s "$emulator_serial" shell service check package 2>/dev/null | tr -d '\r' || true)"
    activity_service="$(adb -s "$emulator_serial" shell service check activity 2>/dev/null | tr -d '\r' || true)"
    package_probe="$(adb -s "$emulator_serial" shell cmd package path android 2>/dev/null | tr -d '\r' || true)"
    activity_probe="$(adb -s "$emulator_serial" shell am get-current-user 2>/dev/null | tr -d '\r' || true)"
    user0_state="$(adb -s "$emulator_serial" shell dumpsys user 2>/dev/null | awk '
      /UserInfo\{0:/ { in_user_zero=1; next }
      in_user_zero && /UserInfo\{/ { in_user_zero=0 }
      in_user_zero && /State:/ { print $2; exit }
    ' | tr -d '\r' | tr -d '[:space:]' || true)"

    input_ok=false
    if input_output="$(adb -s "$emulator_serial" shell input keyevent 82 2>&1)"; then
      input_ok=true
    fi
    if [[ "$input_output" == *"Can't find service"* ]]; then
      input_ok=false
    fi

    window_ok=false
    if window_output="$(adb -s "$emulator_serial" shell wm dismiss-keyguard 2>&1)"; then
      window_ok=true
    fi
    if [[ "$window_output" == *"Can't find service"* ]]; then
      window_ok=false
    fi

    if [[ "$package_service" == *"found"* && "$activity_service" == *"found"* &&
          "$package_probe" == package:* && "$activity_probe" == "0" &&
          "$user0_state" == "RUNNING_UNLOCKED" && "$input_ok" == true && "$window_ok" == true ]]; then
      stable_count=$((stable_count + 1))
      if [ "$stable_count" -ge 3 ]; then
        echo "Android 15 user 0 and package/activity/input/window operations remained ready for three consecutive probes."
        return 0
      fi
    else
      stable_count=0
    fi

    if (( attempt % 15 == 0 )); then
      echo "Waiting for stable Android 15 readiness (attempt $attempt/180; stable=$stable_count/3)."
      echo "PackageManager: $package_service; ActivityManager: $activity_service; current-user=$activity_probe"
      echo "User 0: $user0_state; input-ok=$input_ok ($input_output); window-ok=$window_ok ($window_output)"
    fi
    sleep 2
  done

  echo "::error::Android 15 did not maintain stable user 0 and system-service readiness."
  adb -s "$emulator_serial" shell service list | grep -E 'package|activity|input|window' || true
  adb -s "$emulator_serial" shell dumpsys user || true
  adb -s "$emulator_serial" shell getprop | grep -E 'boot|init.svc.zygote|init.svc.system_server' || true
  adb -s "$emulator_serial" logcat -d -b all -t 5000 || true
  tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
  return 1
}

if ! wait_for_android15_stable_user; then
  exit 1
fi

# This Android 15 / 16 KB AVD intermittently crashed inside ART's JIT code cache:
# SIGSEGV at PC 0 from kotlin.coroutines.jvm.internal.ContinuationImpl.<init>.
# This is a guest-runtime failure, not an app/SQLCipher assertion. Disable JIT for
# this CI emulator only, using the documented stop -> setprop -> start sequence;
# production builds and physical-device runtime configuration are unchanged.
adb -s "$emulator_serial" root
timeout 60s adb -s "$emulator_serial" wait-for-device
timeout 30s adb -s "$emulator_serial" shell stop
timeout 30s adb -s "$emulator_serial" shell setprop dalvik.vm.usejit false
configured_jit="$(adb -s "$emulator_serial" shell getprop dalvik.vm.usejit | tr -d '\r')"
if [ "$configured_jit" != "false" ]; then
  echo "::error::Unable to disable ART JIT on the Android 15 16 KB CI emulator."
  adb -s "$emulator_serial" shell getprop dalvik.vm.usejit || true
  exit 1
fi
timeout 30s adb -s "$emulator_serial" shell start
if ! wait_for_android15_stable_user; then
  echo "::error::Android 15 services did not recover after restarting zygote with ART JIT disabled."
  exit 1
fi
effective_jit="$(adb -s "$emulator_serial" shell getprop dalvik.vm.usejit | tr -d '\r')"
echo "Android 15 ART JIT after zygote restart: $effective_jit"
if [ "$effective_jit" != "false" ]; then
  echo "::error::ART JIT remained enabled after the runtime restart."
  exit 1
fi

# [مُعدل] Retry installation only after system_server and user 0 recover to stable readiness.
apk="app/build/outputs/apk/debug/app-debug.apk"
test -s "$apk"
install_succeeded=false
for attempt in $(seq 1 3); do
  if timeout 180s adb -s "$emulator_serial" install -r --no-streaming "$apk"; then
    install_succeeded=true
    break
  fi
  echo "::warning::APK installation failed (attempt $attempt/3); waiting for Android 15 system services to recover."
  if ! wait_for_android15_stable_user; then
    echo "::error::Android 15 services did not recover after the failed APK installation."
    break
  fi
done
if [ "$install_succeeded" != true ]; then
  echo "::error::Android 15 could not install the debug APK after three stable-readiness attempts."
  adb -s "$emulator_serial" shell service check package || true
  adb -s "$emulator_serial" shell dumpsys package || true
  adb -s "$emulator_serial" shell dumpsys user || true
  adb -s "$emulator_serial" logcat -d -b all -t 5000 || true
  tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
  exit 1
fi

# Instrumentation accesses the target app's private files through targetContext.
# Do not require adb run-as here: it is a shell/debuggable-package convenience,
# not a prerequisite for AndroidJUnitRunner or the authenticated startup test.
installed_package="$(adb -s "$emulator_serial" shell pm path com.aistudio.daleel.alarqam | tr -d '\r')"
if [[ "$installed_package" != package:* ]]; then
  echo "::error::The installed app package path is unavailable after APK installation."
  adb -s "$emulator_serial" shell pm list packages -f | grep -F 'com.aistudio.daleel.alarqam' || true
  adb -s "$emulator_serial" logcat -d -b all -t 3000 || true
  exit 1
fi
echo "Android 15 user 0 is unlocked and the target app is installed; instrumentation will access app-private data through targetContext."

api_level="$(adb -s "$emulator_serial" shell getprop ro.build.version.sdk | tr -d '\r')"
page_size="$(adb -s "$emulator_serial" shell getconf PAGE_SIZE | tr -d '\r')"
echo "Android emulator API=$api_level page_size=$page_size"
test "$api_level" -eq 35
test "$page_size" = "16384"
echo "Android 15 emulator internal storage:"
adb -s "$emulator_serial" shell df -h /data / || true
adb -s "$emulator_serial" shell getprop ro.boot.hardware || true
adb -s "$emulator_serial" shell settings put global window_animation_scale 0 || true
adb -s "$emulator_serial" shell settings put global transition_animation_scale 0 || true
adb -s "$emulator_serial" shell settings put global animator_duration_scale 0 || true
adb -s "$emulator_serial" logcat -c

# Run the complex backup/restore regression by itself under the ART interpreter.
# On this Android 15 16 KB image the JIT has intermittently crashed in
# ContinuationImpl.<init>; keeping this one coroutine-heavy test isolated prevents
# that guest-runtime failure from blocking the performance-sensitive XLSX preview.
adb -s "$emulator_serial" logcat -c
set +e
./gradlew --stacktrace --warning-mode all connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.SmsArchiveParallelPipelineSqlCipherTests#sqlCipherSmsBackupRestorePreservesClassificationAndRepairsLegacyYearContainers \
  2>&1 | tee "$RUNNER_TEMP/android15-backup-test.log"
backup_gradle_status=${PIPESTATUS[0]}
set -e
adb -s "$emulator_serial" logcat -d -b all -v threadtime \
  > "$RUNNER_TEMP/android15-backup-logcat.txt" || true
if (( backup_gradle_status != 0 )) ||
   ! grep -Eq 'started: .*sqlCipherSmsBackupRestorePreservesClassificationAndRepairsLegacyYearContainers' \
     "$RUNNER_TEMP/android15-backup-logcat.txt" ||
   ! grep -Eq 'run finished:[[:space:]]*1 tests?,[[:space:]]*0 failed,[[:space:]]*0 ignored' \
     "$RUNNER_TEMP/android15-backup-logcat.txt"; then
  echo "::error::The isolated SQLCipher backup/restore instrumentation test did not pass under the interpreter."
  grep -E "I/TestRunner|E/TestRunner|FATAL EXCEPTION|AndroidRuntime|Process .* has died|INSTRUMENTATION_|signal 11 \\(SIGSEGV\\)" \
    "$RUNNER_TEMP/android15-backup-logcat.txt" | tail -n 180 || true
  exit 1
fi
mkdir -p "$RUNNER_TEMP/android15-diagnostics"
cp "$RUNNER_TEMP/android15-backup-test.log" "$RUNNER_TEMP/android15-diagnostics/backup-test.log"
cp "$RUNNER_TEMP/android15-backup-logcat.txt" "$RUNNER_TEMP/android15-diagnostics/backup-logcat.txt"
if [ -d "app/build/outputs/androidTest-results/connected/debug" ]; then
  cp -a "app/build/outputs/androidTest-results/connected/debug" \
    "$RUNNER_TEMP/android15-diagnostics/backup-suite-results" || true
fi

# Restore ART JIT for the time-bounded XLSX preview and production pipeline tests.
adb -s "$emulator_serial" root
timeout 60s adb -s "$emulator_serial" wait-for-device
timeout 30s adb -s "$emulator_serial" shell stop
timeout 30s adb -s "$emulator_serial" shell setprop dalvik.vm.usejit true
configured_jit="$(adb -s "$emulator_serial" shell getprop dalvik.vm.usejit | tr -d '\r')"
if [ "$configured_jit" != "true" ]; then
  echo "::error::Unable to re-enable ART JIT for the performance-sensitive Android 15 integration suite."
  adb -s "$emulator_serial" shell getprop dalvik.vm.usejit || true
  exit 1
fi
timeout 30s adb -s "$emulator_serial" shell start
if ! wait_for_android15_stable_user; then
  echo "::error::Android 15 services did not recover after re-enabling ART JIT."
  exit 1
fi
effective_jit="$(adb -s "$emulator_serial" shell getprop dalvik.vm.usejit | tr -d '\r')"
echo "Android 15 ART JIT before XLSX preview suite: $effective_jit"
if [ "$effective_jit" != "true" ]; then
  echo "::error::ART JIT was not enabled for the measured XLSX preview."
  exit 1
fi

# [مُعدل] Retry once only for a confirmed emulator system-service failure.
# A real instrumentation assertion/crash must fail immediately and must never be retried away.
gradle_status=1
attempt=1
while (( attempt <= 2 )); do
  adb -s "$emulator_serial" logcat -c || true
  set +e
  ./gradlew --stacktrace --warning-mode all connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class="com.example.Android15StartupSmokeTest,com.example.SmsArchiveParallelPipelineSqlCipherTests#archiveOverviewDoesNotRecountMessageRowsUntilSourceFileCompletion,com.example.SmsArchiveParallelPipelineSqlCipherTests#rowCheckpointResumesAfterSqlCipherCommitWindowWithoutLosingOrDuplicatingRows,com.example.SmsArchiveParallelPipelineSqlCipherTests#actualBatchWorkerResumesCommittedSqlCipherRowAndCompletesArchive,com.example.SmsArchiveParallelPipelineSqlCipherTests#bulkYearMovePreservesMessagesFilesOwnersAndRemovesOnlyEmptyOldContainers,com.example.SmsArchiveParallelPipelineSqlCipherTests#sixColumnXlsxFilesWith626And5004MessagesPreviewAndArchiveAllRowsInSqlCipher,com.example.SmsArchiveParallelPipelineSqlCipherTests#parallelProducersUseOneSqlCipherWriterAndDeduplicateAcrossSources,com.example.ExternalSqliteSourceSqlCipherTests" \
    2>&1 | tee -a "$RUNNER_TEMP/android15-startup-test.log"
  gradle_status=${PIPESTATUS[0]}
  set -e
  adb -s "$emulator_serial" logcat -d -b all -v threadtime \
    > "$RUNNER_TEMP/android15-startup-logcat.txt" || true

  if (( gradle_status == 0 )); then
    if grep -Eq 'started: .*Android15StartupSmokeTest' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'started: .*SmsArchiveParallelPipelineSqlCipherTests' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'started: .*ExternalSqliteSourceSqlCipherTests' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'started: .*sixColumnXlsxFilesWith626And5004MessagesPreviewAndArchiveAllRowsInSqlCipher' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'run finished:[[:space:]]*8 tests?,[[:space:]]*0 failed,[[:space:]]*0 ignored' "$RUNNER_TEMP/android15-startup-logcat.txt"; then
      break
    fi
    # Gradle may report BUILD SUCCESSFUL when the Android test runner could not
    # install/launch instrumentation. Treat that as incomplete, not as a passed test.
    gradle_status=1
  fi

  # Preserve each attempt's logcat before a retry clears the device buffer.
  cp "$RUNNER_TEMP/android15-startup-logcat.txt" \
    "$RUNNER_TEMP/android15-startup-logcat-attempt-$attempt.txt" || true

  # Retry only for a proven emulator/platform failure. App assertions and app-process
  # crashes remain terminal even when they happen after instrumentation has started.
  retryable_infrastructure_failure="Can't find service: (package|activity)|Failed to get current user ID|DELETE_FAILED_INTERNAL_ERROR|DeadObjectException|DeadSystemException|FATAL EXCEPTION IN SYSTEM PROCESS|Failure calling service (package|activity): Broken pipe"
  platform_art_system_server_crash=false
  if grep -Fq 'Cmdline: system_server' \
       "$RUNNER_TEMP/android15-startup-logcat.txt" &&
     grep -Fq 'signal 11 (SIGSEGV)' \
       "$RUNNER_TEMP/android15-startup-logcat.txt" &&
     grep -Fq 'art::mirror::Class::FindClassMethod' \
       "$RUNNER_TEMP/android15-startup-logcat.txt" &&
     grep -Fq 'PrintManagerService$PrintManagerImpl.getOrCreateUserStateLocked' \
       "$RUNNER_TEMP/android15-startup-logcat.txt" &&
     grep -Fq 'PrintManagerService$PrintManagerImpl$2.onPackageModified' \
       "$RUNNER_TEMP/android15-startup-logcat.txt" &&
     grep -Eq 'INSTRUMENTATION_ABORTED|DeadSystemException' \
       "$RUNNER_TEMP/android15-startup-test.log" \
       "$RUNNER_TEMP/android15-startup-logcat.txt"; then
    platform_art_system_server_crash=true
    echo "::warning::Detected the exact Android 15 Google APIs PS16K system_server/libart PrintManager package-monitor SIGSEGV signature."
  fi

  # Google Play system applications can independently SIGSEGV on this
  # Google APIs PS16K guest. Accept only multiple crashes from this explicit
  # external-process allowlist; never classify our app or instrumentation APK
  # as infrastructure. A retry is still forbidden after a test-start marker.
  google_platform_process_crashes="$(
    grep -E 'Fatal signal 11 .*pid [0-9]+ \(([^)]*apps[.]wellbeing|[^)]*apps[.]messaging|[^)]*gms[.]persistent)\)' \
      "$RUNNER_TEMP/android15-startup-logcat.txt" |
    sed -E 's/.*\(([^)]*)\).*/\1/' |
    sort -u || true
  )"
  google_platform_process_crash_count="$(printf '%s\n' "$google_platform_process_crashes" | sed '/^$/d' | wc -l | tr -d ' ')"
  google_platform_process_crash=false
  if (( google_platform_process_crash_count >= 2 )); then
    google_platform_process_crash=true
    echo "::warning::Detected independent SIGSEGV crashes in multiple allowlisted Google platform processes (not the app or test APK):"
    printf '%s\n' "$google_platform_process_crashes"
  fi

  google_background_service_crash=false
  if grep -Fq 'Process: com.google.android.as.oss' \
       "$RUNNER_TEMP/android15-startup-logcat.txt" &&
     grep -Fq 'java.lang.reflect.Array.newArray(Array.java:776)' \
       "$RUNNER_TEMP/android15-startup-logcat.txt" &&
     grep -Fq 'FATAL EXCEPTION: pool-2-thread-1' \
       "$RUNNER_TEMP/android15-startup-logcat.txt"; then
    google_background_service_crash=true
    echo "::warning::Detected the Android 15 Google on-device service reflection crash; this is external to the app and may be retried only before instrumentation starts."
  fi

  retryable_infrastructure_detected=false
  if grep -Eq "$retryable_infrastructure_failure" \
       "$RUNNER_TEMP/android15-startup-test.log" \
       "$RUNNER_TEMP/android15-startup-logcat.txt" ||
     [ "$platform_art_system_server_crash" = true ] ||
     [ "$google_background_service_crash" = true ] ||
     [ "$google_platform_process_crash" = true ]; then
    retryable_infrastructure_detected=true
  fi

  instrumentation_started=false
  if grep -Eq 'started: .*Android15StartupSmokeTest|started: .*SmsArchiveParallelPipelineSqlCipherTests|started: .*ExternalSqliteSourceSqlCipherTests|started: .*sixColumnXlsxFilesWith626And5004MessagesPreviewAndArchiveAllRowsInSqlCipher' \
       "$RUNNER_TEMP/android15-startup-logcat.txt"; then
    instrumentation_started=true
  fi

  # The specific system_server tombstone above proves that the guest OS died;
  # its test-start marker must not misclassify that platform crash as an app failure.
  # For every other failure, a started test remains non-retryable.
  if (( attempt >= 2 )) ||
     [ "$retryable_infrastructure_detected" != true ] ||
     { [ "$instrumentation_started" = true ] &&
       [ "$platform_art_system_server_crash" != true ]; }; then
    echo "::error::Android 15 startup/SQLCipher integration failed with exit code $gradle_status; no approved infrastructure-only retry remains."
    grep -E "I/TestRunner|E/TestRunner|FATAL EXCEPTION|AndroidRuntime|Process .* has died|INSTRUMENTATION_|Can't find service|Failed to get current user ID|DELETE_FAILED_INTERNAL_ERROR|Cmdline: system_server|signal 11 \(SIGSEGV\)|FindClassMethod|PrintManagerService" \
      "$RUNNER_TEMP/android15-startup-logcat.txt" | tail -n 260 || true
    exit "$gradle_status"
  fi

  if [ "$platform_art_system_server_crash" = true ]; then
    echo "::warning::Android 15 system_server crashed inside ART/PrintManager during package modification; verifying service recovery before one isolated instrumentation retry."
  else
    echo "::warning::Android 15 emulator lost PackageManager/ActivityManager before instrumentation; waiting for stable services before one infrastructure-only retry."
  fi
  if ! wait_for_android15_stable_user; then
    echo "::error::Android 15 system services did not recover; preserving the original instrumentation failure."
    exit "$gradle_status"
  fi
  attempt=$((attempt + 1))
done

if (( gradle_status != 0 )); then
  echo "::error::Android 15 startup/SQLCipher integration suite still failed after the single infrastructure retry."
  exit "$gradle_status"
fi

grep -Eq 'started: .*Android15StartupSmokeTest' "$RUNNER_TEMP/android15-startup-logcat.txt"
grep -Eq 'started: .*SmsArchiveParallelPipelineSqlCipherTests' "$RUNNER_TEMP/android15-startup-logcat.txt"
grep -Eq 'started: .*ExternalSqliteSourceSqlCipherTests' "$RUNNER_TEMP/android15-startup-logcat.txt"
grep -Eq 'run finished:[[:space:]]*8 tests?,[[:space:]]*0 failed,[[:space:]]*0 ignored' \
  "$RUNNER_TEMP/android15-startup-logcat.txt"
echo "Android 15 integration passed: 1 interpreter-isolated backup/restore test plus 8 JIT-enabled startup, XLSX/SQLCipher, and external-source tests (9 total, 0 failed, 0 ignored)."
