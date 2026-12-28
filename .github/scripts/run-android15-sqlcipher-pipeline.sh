#!/usr/bin/env bash
# Android 15 / 16 KB SQLCipher integration gate extracted from android-build.yml.
set -euo pipefail
avd_name="daleel-android15-startup"
system_image="system-images;android-35;google_apis_ps16k;x86_64"
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
export PATH="$ANDROID_HOME/emulator:$PATH"
emulator_bin="$ANDROID_HOME/emulator/emulator"
test -x "$emulator_bin"
# API 36 uses the default 5554/5555 pair in the preceding gate. Reserve a fixed,
# separate API 35 port and address this device by serial for every ADB operation.
emulator_port=5556
emulator_serial="emulator-$emulator_port"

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

accel_mode="${ANDROID15_ACCEL_MODE:?ANDROID15_ACCEL_MODE was not provided}"
# [مُعدل] Avoid the Android 17 guest mapper regression: SurfaceFlinger repeatedly aborts in RegionSamplingThread
# on the API 37 PS16K image, including after changing GPU modes. Keep the Android 15 16 KB image
# and use the same software SwiftShader mode as the separate API 36 emulator.
if timeout 10s adb devices | awk -v serial="$emulator_serial" '$1 == serial { found=1 } END { exit(found ? 0 : 1) }'; then
  echo "::error::ADB serial $emulator_serial is already registered before Android 15 launch."
  timeout 10s adb devices -l || true
  exit 1
fi
"$emulator_bin" -avd "$avd_name" -port "$emulator_port" -accel "$accel_mode" \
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
    timeout 15s adb -s "$emulator_serial" logcat -d -b all -v threadtime > "$diagnostics_dir/logcat-all.txt" 2>&1 || true
    timeout 15s adb -s "$emulator_serial" shell dumpsys user > "$diagnostics_dir/dumpsys-user.txt" 2>&1 || true
    timeout 15s adb -s "$emulator_serial" shell service list > "$diagnostics_dir/service-list.txt" 2>&1 || true
    timeout 15s adb -s "$emulator_serial" shell getprop > "$diagnostics_dir/getprop.txt" 2>&1 || true
    timeout 15s adb -s "$emulator_serial" shell dumpsys activity processes > "$diagnostics_dir/activity-processes.txt" 2>&1 || true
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
  if [ -n "$emulator_serial" ]; then
    timeout 10s adb -s "$emulator_serial" emu kill >/dev/null 2>&1 || true
  fi
  kill "$emulator_pid" >/dev/null 2>&1 || true
  exit "$exit_code"
}
trap cleanup EXIT

for attempt in $(seq 1 120); do
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    echo "Android 15 emulator exited before registering with ADB."
    tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
    exit 1
  fi
  adb_state="$(timeout 10s adb -s "$emulator_serial" get-state 2>/dev/null | tr -d '\r' || true)"
  if [ "$adb_state" = "device" ]; then
    reported_avd="$(timeout 15s adb -s "$emulator_serial" shell getprop ro.boot.qemu.avd_name 2>/dev/null | tr -d '\r' || true)"
    if [ "$reported_avd" = "$avd_name" ]; then
      echo "Verified Android 15 AVD $reported_avd is attached as $emulator_serial."
      break
    fi
    if [ -n "$reported_avd" ]; then
      echo "::error::Expected AVD $avd_name on $emulator_serial but received $reported_avd."
      timeout 10s adb devices -l || true
      exit 1
    fi
  fi
  if (( attempt % 8 == 0 )); then
    echo "Waiting for exact Android 15 ADB target $emulator_serial (attempt $attempt/120; state=$adb_state)."
    timeout 10s adb devices -l || true
    tail -n 40 "$RUNNER_TEMP/android15-emulator.log" || true
  fi
  sleep 2
done
adb_state="$(timeout 10s adb -s "$emulator_serial" get-state 2>/dev/null | tr -d '\r' || true)"
reported_avd="$(timeout 15s adb -s "$emulator_serial" shell getprop ro.boot.qemu.avd_name 2>/dev/null | tr -d '\r' || true)"
if [ "$adb_state" != "device" ] || [ "$reported_avd" != "$avd_name" ]; then
  echo "::error::The launched Android 15 emulator did not register on its reserved serial $emulator_serial (state=$adb_state, avd=$reported_avd)."
  timeout 10s adb devices -l || true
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
  adb_state="$(timeout 10s adb -s "$emulator_serial" get-state 2>/dev/null | tr -d '\r' || true)"
  reported_avd="$(timeout 10s adb -s "$emulator_serial" shell getprop ro.boot.qemu.avd_name 2>/dev/null | tr -d '\r' || true)"
  if [ "$adb_state" = "device" ] && [ "$reported_avd" != "$avd_name" ] && [ -n "$reported_avd" ]; then
    echo "::error::ADB serial $emulator_serial changed AVD identity during boot: $reported_avd."
    timeout 10s adb devices -l || true
    exit 1
  fi
  if [ "$boot_state" = "1" ] && [ "$adb_state" = "device" ] && [ "$reported_avd" = "$avd_name" ]; then booted=true; break; fi
  if ! kill -0 "$emulator_pid" 2>/dev/null; then
    echo "Android 15 emulator exited before boot completed."
    tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
    exit 1
  fi
  if (( second % 30 == 0 )); then
    echo "Android 15 boot is still in progress ($((second / 2))/360 seconds; state=$adb_state; sys.boot_completed=$boot_state; avd=$reported_avd; serial=$emulator_serial)."
    timeout 10s adb devices -l || true
    timeout 20s adb -s "$emulator_serial" shell getprop ro.build.version.sdk 2>&1 || true
    tail -n 30 "$RUNNER_TEMP/android15-emulator.log" || true
  fi
  sleep 2
done
if [ "$booted" != true ]; then
  echo "Android 15 emulator did not finish booting within 12 minutes."
  timeout 15s adb -s "$emulator_serial" logcat -d -b all -t 5000 || true
  timeout 10s adb devices -l || true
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
    package_service="$(timeout 10s adb -s "$emulator_serial" shell service check package 2>/dev/null | tr -d '\r' || true)"
    activity_service="$(timeout 10s adb -s "$emulator_serial" shell service check activity 2>/dev/null | tr -d '\r' || true)"
    package_probe="$(timeout 10s adb -s "$emulator_serial" shell cmd package path android 2>/dev/null | tr -d '\r' || true)"
    activity_probe="$(timeout 10s adb -s "$emulator_serial" shell am get-current-user 2>/dev/null | tr -d '\r' || true)"
    user0_state="$(timeout 10s adb -s "$emulator_serial" shell dumpsys user 2>/dev/null | awk '
      /UserInfo\{0:/ { in_user_zero=1; next }
      in_user_zero && /UserInfo\{/ { in_user_zero=0 }
      in_user_zero && /State:/ { print $2; exit }
    ' | tr -d '\r' | tr -d '[:space:]' || true)"

    input_ok=false
    if input_output="$(timeout 10s adb -s "$emulator_serial" shell input keyevent 82 2>&1)"; then
      input_ok=true
    fi
    if [[ "$input_output" == *"Can't find service"* ]]; then
      input_ok=false
    fi

    window_ok=false
    if window_output="$(timeout 10s adb -s "$emulator_serial" shell wm dismiss-keyguard 2>&1)"; then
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
  timeout 15s adb -s "$emulator_serial" shell service list | grep -E 'package|activity|input|window' || true
  timeout 15s adb -s "$emulator_serial" shell dumpsys user || true
  timeout 15s adb -s "$emulator_serial" shell getprop | grep -E 'boot|init.svc.zygote|init.svc.system_server' || true
  timeout 20s adb -s "$emulator_serial" logcat -d -b all -t 5000 || true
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
timeout 30s adb -s "$emulator_serial" root
timeout 60s adb -s "$emulator_serial" wait-for-device
timeout 30s adb -s "$emulator_serial" shell stop
timeout 30s adb -s "$emulator_serial" shell setprop dalvik.vm.usejit false
configured_jit="$(timeout 15s adb -s "$emulator_serial" shell getprop dalvik.vm.usejit | tr -d '\r')"
if [ "$configured_jit" != "false" ]; then
  echo "::error::Unable to disable ART JIT on the Android 15 16 KB CI emulator."
  timeout 15s adb -s "$emulator_serial" shell getprop dalvik.vm.usejit || true
  exit 1
fi
timeout 30s adb -s "$emulator_serial" shell start
if ! wait_for_android15_stable_user; then
  echo "::error::Android 15 services did not recover after restarting zygote with ART JIT disabled."
  exit 1
fi
effective_jit="$(timeout 15s adb -s "$emulator_serial" shell getprop dalvik.vm.usejit | tr -d '\r')"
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
  timeout 15s adb -s "$emulator_serial" shell service check package || true
  timeout 15s adb -s "$emulator_serial" shell dumpsys package || true
  timeout 15s adb -s "$emulator_serial" shell dumpsys user || true
  timeout 20s adb -s "$emulator_serial" logcat -d -b all -t 5000 || true
  tail -n 300 "$RUNNER_TEMP/android15-emulator.log" || true
  exit 1
fi

# Instrumentation accesses the target app's private files through targetContext.
# Do not require adb run-as here: it is a shell/debuggable-package convenience,
# not a prerequisite for AndroidJUnitRunner or the authenticated startup test.
installed_package="$(timeout 20s adb -s "$emulator_serial" shell pm path com.aistudio.daleel.alarqam | tr -d '\r')"
if [[ "$installed_package" != package:* ]]; then
  echo "::error::The installed app package path is unavailable after APK installation."
  timeout 15s adb -s "$emulator_serial" shell pm list packages -f | grep -F 'com.aistudio.daleel.alarqam' || true
  timeout 15s adb -s "$emulator_serial" logcat -d -b all -t 3000 || true
  exit 1
fi
echo "Android 15 user 0 is unlocked and the target app is installed; instrumentation will access app-private data through targetContext."

api_level="$(timeout 20s adb -s "$emulator_serial" shell getprop ro.build.version.sdk | tr -d '\r')"
page_size="$(timeout 20s adb -s "$emulator_serial" shell getconf PAGE_SIZE | tr -d '\r')"
reported_avd="$(timeout 15s adb -s "$emulator_serial" shell getprop ro.boot.qemu.avd_name | tr -d '\r')"
echo "Verified ADB serial=$emulator_serial AVD=$reported_avd API=$api_level page_size=$page_size"
test "$reported_avd" = "$avd_name"
echo "Android emulator API=$api_level page_size=$page_size"
online_emulators="$(timeout 10s adb devices | grep -E '^emulator-[0-9]+[[:space:]]+device$' | cut -f1 || true)"
if [ "$online_emulators" != "$emulator_serial" ]; then
  echo "::error::Android 15 tests require only $emulator_serial online; found: ${online_emulators:-none}."
  timeout 10s adb devices -l || true
  exit 1
fi
export ANDROID_SERIAL="$emulator_serial"
test "$api_level" -eq 35
test "$page_size" = "16384"
echo "Android 15 emulator internal storage:"
timeout 15s adb -s "$emulator_serial" shell df -h /data / || true
timeout 15s adb -s "$emulator_serial" shell getprop ro.boot.hardware || true
timeout 15s adb -s "$emulator_serial" shell settings put global window_animation_scale 0 || true
timeout 15s adb -s "$emulator_serial" shell settings put global transition_animation_scale 0 || true
timeout 15s adb -s "$emulator_serial" shell settings put global animator_duration_scale 0 || true
timeout 10s adb -s "$emulator_serial" logcat -c

# Run the complex backup/restore regression by itself under the ART interpreter.
# On this Android 15 16 KB image the JIT has intermittently crashed in
# ContinuationImpl.<init>; keeping this one coroutine-heavy test isolated prevents
# that guest-runtime failure from blocking the performance-sensitive XLSX preview.
timeout 10s adb -s "$emulator_serial" logcat -c
set +e
./gradlew --stacktrace --warning-mode all connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.SmsArchiveParallelPipelineSqlCipherTests#sqlCipherSmsBackupRestorePreservesClassificationAndRepairsLegacyYearContainers \
  2>&1 | tee "$RUNNER_TEMP/android15-backup-test.log"
backup_gradle_status=${PIPESTATUS[0]}
set -e
timeout 30s adb -s "$emulator_serial" logcat -d -b all -v threadtime \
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

# Keep ART JIT disabled for the complete Android 15 / 16 KB instrumentation suite.
# The PS16K guest has also crashed in ReferenceQueueDaemon while JIT is active, including
# in both com.google.android.as and the app process during the parallel SMS worker.
# The JIT-enabled API 36 SQLCipher suite separately enforces the strict 500 ms XLSX preview budget.
effective_jit="$(timeout 15s adb -s "$emulator_serial" shell getprop dalvik.vm.usejit | tr -d '\r')"
echo "Android 15 ART JIT for the full SQLCipher integration suite: $effective_jit"
if [ "$effective_jit" != "false" ]; then
  echo "::error::Android 15 ART JIT unexpectedly became enabled before the SQLCipher integration suite."
  exit 1
fi

# [مُعدل] Retry once only for a confirmed emulator system-service failure.
# A real instrumentation assertion/crash must fail immediately and must never be retried away.
gradle_status=1
attempt=1
while (( attempt <= 2 )); do
  timeout 10s adb -s "$emulator_serial" logcat -c || true
  set +e
  ./gradlew --stacktrace --warning-mode all connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.smsPreviewBudgetMs=3000 \
    -Pandroid.testInstrumentationRunnerArguments.class="com.example.Android15StartupSmokeTest,com.example.SmsArchiveParallelPipelineSqlCipherTests#archiveOverviewDoesNotRecountMessageRowsUntilSourceFileCompletion,com.example.SmsArchiveParallelPipelineSqlCipherTests#rowCheckpointResumesAfterSqlCipherCommitWindowWithoutLosingOrDuplicatingRows,com.example.SmsArchiveParallelPipelineSqlCipherTests#actualBatchWorkerResumesCommittedSqlCipherRowAndCompletesArchive,com.example.SmsArchiveParallelPipelineSqlCipherTests#bulkYearMovePreservesMessagesFilesOwnersAndRemovesOnlyEmptyOldContainers,com.example.SmsArchiveParallelPipelineSqlCipherTests#parallelProducersUseOneSqlCipherWriterAndDeduplicateAcrossSources,com.example.ExternalSqliteSourceSqlCipherTests" \
    2>&1 | tee -a "$RUNNER_TEMP/android15-startup-test.log"
  gradle_status=${PIPESTATUS[0]}
  set -e
  timeout 30s adb -s "$emulator_serial" logcat -d -b all -v threadtime \
    > "$RUNNER_TEMP/android15-startup-logcat.txt" || true

  if (( gradle_status == 0 )); then
    if grep -Eq 'started: .*Android15StartupSmokeTest' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'started: .*SmsArchiveParallelPipelineSqlCipherTests' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'started: .*ExternalSqliteSourceSqlCipherTests' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'run finished:[[:space:]]*7 tests?,[[:space:]]*0 failed,[[:space:]]*0 ignored' "$RUNNER_TEMP/android15-startup-logcat.txt"; then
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
  if grep -Eq 'started: .*Android15StartupSmokeTest|started: .*SmsArchiveParallelPipelineSqlCipherTests|started: .*ExternalSqliteSourceSqlCipherTests' \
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
grep -Eq 'run finished:[[:space:]]*7 tests?,[[:space:]]*0 failed,[[:space:]]*0 ignored' \
  "$RUNNER_TEMP/android15-startup-logcat.txt"
echo "Android 15 integration passed: 1 isolated backup/restore test plus 7 interpreter-mode startup, SQLCipher checkpoint/worker, and external-source tests (8 total, 0 failed, 0 ignored)."
 | cut -f1)"
if [ "$online_emulators" != "$emulator_serial" ]; then
  echo "::error::Android 15 tests require only $emulator_serial online; found: $online_emulators."
  timeout 10s adb devices -l || true
  exit 1
fi
export ANDROID_SERIAL="$emulator_serial"
echo "Android 15 instrumentation will run only on $emulator_serial ($reported_avd)."
test "$api_level" -eq 35
test "$page_size" = "16384"
echo "Android 15 emulator internal storage:"
timeout 15s adb -s "$emulator_serial" shell df -h /data / || true
timeout 15s adb -s "$emulator_serial" shell getprop ro.boot.hardware || true
timeout 15s adb -s "$emulator_serial" shell settings put global window_animation_scale 0 || true
timeout 15s adb -s "$emulator_serial" shell settings put global transition_animation_scale 0 || true
timeout 15s adb -s "$emulator_serial" shell settings put global animator_duration_scale 0 || true
timeout 10s adb -s "$emulator_serial" logcat -c

# Run the complex backup/restore regression by itself under the ART interpreter.
# On this Android 15 16 KB image the JIT has intermittently crashed in
# ContinuationImpl.<init>; keeping this one coroutine-heavy test isolated prevents
# that guest-runtime failure from blocking the performance-sensitive XLSX preview.
timeout 10s adb -s "$emulator_serial" logcat -c
set +e
./gradlew --stacktrace --warning-mode all connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.example.SmsArchiveParallelPipelineSqlCipherTests#sqlCipherSmsBackupRestorePreservesClassificationAndRepairsLegacyYearContainers \
  2>&1 | tee "$RUNNER_TEMP/android15-backup-test.log"
backup_gradle_status=${PIPESTATUS[0]}
set -e
timeout 30s adb -s "$emulator_serial" logcat -d -b all -v threadtime \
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

# Keep ART JIT disabled for the complete Android 15 / 16 KB instrumentation suite.
# The PS16K guest has also crashed in ReferenceQueueDaemon while JIT is active, including
# in both com.google.android.as and the app process during the parallel SMS worker.
# The JIT-enabled API 36 SQLCipher suite separately enforces the strict 500 ms XLSX preview budget.
effective_jit="$(timeout 15s adb -s "$emulator_serial" shell getprop dalvik.vm.usejit | tr -d '\r')"
echo "Android 15 ART JIT for the full SQLCipher integration suite: $effective_jit"
if [ "$effective_jit" != "false" ]; then
  echo "::error::Android 15 ART JIT unexpectedly became enabled before the SQLCipher integration suite."
  exit 1
fi

# [مُعدل] Retry once only for a confirmed emulator system-service failure.
# A real instrumentation assertion/crash must fail immediately and must never be retried away.
gradle_status=1
attempt=1
while (( attempt <= 2 )); do
  timeout 10s adb -s "$emulator_serial" logcat -c || true
  set +e
  ./gradlew --stacktrace --warning-mode all connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.smsPreviewBudgetMs=3000 \
    -Pandroid.testInstrumentationRunnerArguments.class="com.example.Android15StartupSmokeTest,com.example.SmsArchiveParallelPipelineSqlCipherTests#archiveOverviewDoesNotRecountMessageRowsUntilSourceFileCompletion,com.example.SmsArchiveParallelPipelineSqlCipherTests#rowCheckpointResumesAfterSqlCipherCommitWindowWithoutLosingOrDuplicatingRows,com.example.SmsArchiveParallelPipelineSqlCipherTests#actualBatchWorkerResumesCommittedSqlCipherRowAndCompletesArchive,com.example.SmsArchiveParallelPipelineSqlCipherTests#bulkYearMovePreservesMessagesFilesOwnersAndRemovesOnlyEmptyOldContainers,com.example.SmsArchiveParallelPipelineSqlCipherTests#parallelProducersUseOneSqlCipherWriterAndDeduplicateAcrossSources,com.example.ExternalSqliteSourceSqlCipherTests" \
    2>&1 | tee -a "$RUNNER_TEMP/android15-startup-test.log"
  gradle_status=${PIPESTATUS[0]}
  set -e
  timeout 30s adb -s "$emulator_serial" logcat -d -b all -v threadtime \
    > "$RUNNER_TEMP/android15-startup-logcat.txt" || true

  if (( gradle_status == 0 )); then
    if grep -Eq 'started: .*Android15StartupSmokeTest' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'started: .*SmsArchiveParallelPipelineSqlCipherTests' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'started: .*ExternalSqliteSourceSqlCipherTests' "$RUNNER_TEMP/android15-startup-logcat.txt" &&
       grep -Eq 'run finished:[[:space:]]*7 tests?,[[:space:]]*0 failed,[[:space:]]*0 ignored' "$RUNNER_TEMP/android15-startup-logcat.txt"; then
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
  if grep -Eq 'started: .*Android15StartupSmokeTest|started: .*SmsArchiveParallelPipelineSqlCipherTests|started: .*ExternalSqliteSourceSqlCipherTests' \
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
grep -Eq 'run finished:[[:space:]]*7 tests?,[[:space:]]*0 failed,[[:space:]]*0 ignored' \
  "$RUNNER_TEMP/android15-startup-logcat.txt"
echo "Android 15 integration passed: 1 isolated backup/restore test plus 7 interpreter-mode startup, SQLCipher checkpoint/worker, and external-source tests (8 total, 0 failed, 0 ignored)."
