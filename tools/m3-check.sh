#!/usr/bin/env bash
# Runs the app's tests on an emulator against a real hub. See usage() below.
set -euo pipefail

usage() {
    cat <<'TEXT'
Usage: mise exec -- tools/m3-check.sh [loop|all]

  loop   the full loop: import, print, pair, register offline, sync, pack, tick off (default)
  all    every instrumented test of the app, including those that need a running hub

Starts what is missing (emulator kena37, hub lab), and stops only what it started. Returns 0 only if tests ran
and none failed. Logs go to build/m3-check/<time>, or to a new folder in M3_LOGS.

Closes idle Gradle daemons before the emulator starts, and runs under a memory limit (M3_MEMORY, 10G if not set), so
that running out of memory stops the tests and nothing else.
TEXT
}

what=${1:-loop}
case $what in
    loop | all) ;;
    -h | --help) usage; exit 0 ;;
    *) usage >&2; exit 2 ;;
esac

# Nothing started here may keep a caller's lock file open.
for fd in /proc/$$/fd/*; do
    fd=${fd##*/}
    if ((fd > 2 && fd < 255)); then exec {fd}>&-; fi
done

# Starts again under a memory limit, apart from the terminal. Otherwise systemd-oomd may close the whole terminal.
if [[ -z ${M3_LIMITED:-} ]]; then
    if systemd-run --user --scope --quiet true >/dev/null 2>&1 </dev/null; then
        export M3_LIMITED=1
        exec systemd-run --user --scope --quiet --collect -p MemoryMax="${M3_MEMORY:-10G}" -p MemorySwapMax=2G \
            -p OOMPolicy=continue -- "$BASH" "${BASH_SOURCE[0]}" "$what"
    fi
    echo "No systemd user session: running without a memory limit" >&2
fi

root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
cd "$root"
sdk=${ANDROID_HOME:-$HOME/Android/Sdk}
adb=$sdk/platform-tools/adb
logs=${M3_LOGS:-$root/build/m3-check/$(date +%Y%m%d-%H%M%S)}
mkdir -p "$logs"
app=org.kena.app

say() { printf '%s  %s\n' "$(date +%H:%M:%S)" "$*"; }
fail() { say "FAILED: $*"; exit 1; }

serial=
emulator_pid=
child=
lab_gradle_pid=
lab_pid=
control=
installed=()

alive() { [[ -n $1 ]] && kill -0 "$1" 2>/dev/null; }

# Waits until process $1 is gone, at most $2 seconds.
gone() {
    local end=$((SECONDS + $2))
    while alive "$1"; do
        ((SECONDS < end)) || return 1
        sleep 0.5
    done
}

# Runs a long command so that this script can be stopped meanwhile: bash waits for a foreground command first.
run() {
    local code=0
    "$@" </dev/null &
    child=$!
    wait "$child" || code=$?
    child=
    return "$code"
}

# Sends one command to the lab and prints its answer.
ask_lab() {
    local answer
    exec {lab_fd}<>"/dev/tcp/127.0.0.1/$control"
    printf '%s\n' "$1" >&"$lab_fd"
    IFS= read -r -t 120 answer <&"$lab_fd"
    exec {lab_fd}>&-
    printf '%s\n' "$answer"
}

# The text or number called $2 in the flat JSON $1.
value() { sed -nE "s/.*\"$2\":\"?([^\",}]*).*/\1/p" <<<"$1"; }

# How many programs the memory limit has stopped.
out_of_memory() {
    [[ -n ${M3_LIMITED:-} ]] || { echo 0; return; }
    awk '$1 == "oom_kill" { n = $2 } END { print n + 0 }' "/sys/fs/cgroup$(cut -d: -f3- /proc/self/cgroup)/memory.events" 2>/dev/null || echo 0
}

# After a build, Gradle and the Kotlin compiler stay in memory with up to 5 GB, which the emulator needs. Only idle
# ones are closed, never a build that someone else is running. The compiler goes when its Gradle does.
close_idle_gradle() {
    local pids pid
    pids=$(./gradlew --status 2>/dev/null </dev/null | awk '$2 == "IDLE" { print $1 }') || true
    for pid in $pids; do
        if grep -qa GradleDaemon "/proc/$pid/cmdline" 2>/dev/null; then kill "$pid" 2>/dev/null || true; fi
    done
    for pid in $pids; do gone "$pid" 20 || say "Gradle (process $pid) did not stop"; done
    [[ -z $pids ]] || say "Closed idle Gradle daemons:" $pids
}

clean_up() {
    local result=$?
    trap - EXIT
    trap '' INT TERM
    set +e
    [[ $(out_of_memory) == 0 ]] || say "MEMORY RAN OUT: the limit of ${M3_MEMORY:-10G} stopped part of the tests"
    if alive "$child"; then
        kill "$child" 2>/dev/null
        gone "$child" 15 || say "Process $child did not stop"
        # The tests go on by themselves on the emulator.
        [[ -n $serial ]] && "$adb" -s "$serial" shell am force-stop "$app" >/dev/null 2>&1 </dev/null
    fi
    if alive "$lab_gradle_pid"; then
        [[ -n $control ]] && (ask_lab '{"do":"quit"}') >/dev/null 2>&1
        if [[ -z $control ]] || ! gone "$lab_gradle_pid" 30; then
            # The hubs stop with the lab. The PID may be reused, so look first.
            if alive "$lab_pid" && grep -qa HubLabKt "/proc/$lab_pid/cmdline"; then kill "$lab_pid"; fi
            kill "$lab_gradle_pid" 2>/dev/null
            gone "$lab_gradle_pid" 30 || say "The hub lab (process $lab_gradle_pid) did not stop"
        fi
    fi
    if [[ -n $serial ]]; then
        for package in "${installed[@]}"; do "$adb" -s "$serial" uninstall "$package" >/dev/null 2>&1; done
    fi
    if alive "$emulator_pid"; then
        [[ -n $serial ]] && "$adb" -s "$serial" emu kill >/dev/null 2>&1
        [[ -n $serial ]] && gone "$emulator_pid" 60 || kill "$emulator_pid" 2>/dev/null
        gone "$emulator_pid" 30 || say "The emulator (process $emulator_pid) did not stop"
    fi
    say "Logs: $logs"
    exit "$result"
}
trap clean_up EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

running_emulator() { "$adb" devices | awk '$1 ~ /^emulator-/ && $2 == "device" && !n++ { print $1 }'; }

start_emulator() {
    "$adb" start-server >"$logs/adb.log" 2>&1
    local end=$((SECONDS + 300)) found=
    until serial=$(running_emulator) && [[ -n $serial ]] &&
        [[ $("$adb" -s "$serial" shell getprop sys.boot_completed 2>/dev/null </dev/null | tr -d '\r') == 1 ]] &&
        "$adb" -s "$serial" shell pm path android >/dev/null 2>&1 </dev/null; do
        if [[ -n $emulator_pid ]]; then
            alive "$emulator_pid" || fail "the emulator stopped, see $logs/emulator.log"
        elif [[ $("$adb" devices) == *emulator-* ]]; then
            # One that is still starting is listed as offline. So is one that is stopping, so keep looking.
            [[ -n $found ]] || say "Waiting for the emulator that is running"
            found=1
        else
            say "Starting the emulator"
            # In a group of its own, or Ctrl-C would stop it before the app is removed again.
            setsid "$sdk/emulator/emulator" -avd kena37 -no-window -no-audio -no-boot-anim -no-metrics \
                -gpu swiftshader_indirect -memory 2560 -cores 4 >"$logs/emulator.log" 2>&1 </dev/null &
            emulator_pid=$!
        fi
        ((SECONDS < end)) || fail "the emulator did not start in 5 minutes"
        sleep 2
    done
    say "Emulator $serial is ready"
}

install_apks() {
    local package apk
    for package in "$app" "$app.test"; do
        # Left there afterwards only if it was there before.
        "$adb" -s "$serial" shell pm path "$package" >/dev/null 2>&1 </dev/null || installed+=("$package")
    done
    for apk in debug/app-debug.apk androidTest/debug/app-debug-androidTest.apk; do
        "$adb" -s "$serial" install -r -t "app/build/outputs/apk/$apk" >>"$logs/install.log" 2>&1 ||
            fail "could not install $apk, see $logs/install.log"
    done
    # An app that was there before may have it, and CameraTest needs to be refused first.
    "$adb" -s "$serial" shell pm revoke "$app" android.permission.CAMERA >>"$logs/install.log" 2>&1 </dev/null ||
        fail "could not take back the camera permission, see $logs/install.log"
}

# The lab and its hubs take whatever ports are free, so a hub on 8443 or 8080 is not in the way.
start_lab() {
    local ready end=$((SECONDS + 240))
    say "Starting the hub lab"
    # Without a daemon, so that nothing stays in memory afterwards.
    ./gradlew --no-daemon :hub:lab -PlabFolder="$logs/lab" --quiet --console=plain >"$logs/lab.log" 2>&1 </dev/null &
    lab_gradle_pid=$!
    until ready=$(grep -m1 '^HUB LAB READY ' "$logs/lab.log"); do
        alive "$lab_gradle_pid" || fail "the hub lab stopped, see $logs/lab.log"
        ((SECONDS < end)) || fail "the hub lab did not start in 4 minutes, see $logs/lab.log"
        sleep 1
    done
    control=$(value "$ready" control)
    lab_pid=$(value "$ready" pid)
    hub_url=$(value "$ready" url)
    hub_pin=$(value "$ready" pin)
    [[ -n $control && -n $lab_pid && -n $hub_url && -n $hub_pin ]] || fail "the hub lab said: $ready"
    say "The hub lab listens on port $control"
}

total=0
bad=0

# run_tests <name> <argument> <value>…  `am instrument` returns 0 even when tests fail, so its text decides.
run_tests() {
    local name=$1 log="$logs/$1.log" arguments=() ok ran failed skipped
    shift
    while (($#)); do
        arguments+=(-e "$1" "$(printf %q "$2")")
        shift 2
    done
    say "Running $name"
    run timeout 2400 "$adb" -s "$serial" shell am instrument -w -r "${arguments[@]}" \
        "$app.test/androidx.test.runner.AndroidJUnitRunner" >"$log" 2>&1 || true
    tr -d '\r' <"$log" >"$log.tmp" && mv "$log.tmp" "$log"
    ok=$(sed -nE 's/^OK \(([0-9]+) tests?\)$/\1/p' "$log" | tail -1)
    ran=$(grep -c '^INSTRUMENTATION_STATUS_CODE: 1$' "$log" || true)
    failed=$(grep -cE '^INSTRUMENTATION_STATUS_CODE: -[12]$' "$log" || true)
    skipped=$(grep -cE '^INSTRUMENTATION_STATUS_CODE: -[34]$' "$log" || true)
    total=$((total + ran))
    say "$name: $ran run, $failed failed, $skipped skipped"
    if [[ -z $ok || $ok == 0 || $ran == 0 || $failed != 0 ]] || ! grep -q '^INSTRUMENTATION_CODE: -1$' "$log"; then
        bad=1
        say "$name did not pass, see $log"
        "$adb" -s "$serial" logcat -d -t 8000 >"$logs/$name-logcat.log" 2>&1 </dev/null || true
        # The class and name of each failed test, and the first line of what went wrong.
        awk '/^INSTRUMENTATION_STATUS: class=/ { c = $0; sub(/.*class=/, "", c) }
             /^INSTRUMENTATION_STATUS: test=/ { t = $0; sub(/.*test=/, "", t) }
             /^INSTRUMENTATION_STATUS: stack=/ { s = $0; sub(/.*stack=/, "", s) }
             /^INSTRUMENTATION_STATUS_CODE: -[12]$/ { print "    " c "." t ": " s }' "$log"
        grep -E '^INSTRUMENTATION_(FAILED|ABORTED)|shortMsg=' "$log" | sed 's/^/    /' || true
    fi
}

[[ ! -e $logs/lab ]] || fail "$logs holds the hubs of an earlier run, choose another folder"

say "Building"
run ./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :hub:testClasses --console=plain >"$logs/build.log" 2>&1 ||
    fail "the build, see $logs/build.log"
close_idle_gradle
start_emulator
install_apks
start_lab

if [[ $what == loop ]]; then
    run_tests full-loop class "$app.FullLoopTest" labPort "$control"
else
    # First, because a pairing code lasts 10 minutes and works once.
    invite=$(ask_lab '{"do":"invite","person":"Teacher Amber"}')
    code=$(value "$invite" code)
    [[ -n $code ]] || fail "no pairing code: $invite"
    real="$app.HubConnectionTest,$app.RealHubTest"
    run_tests real-hub class "$real" hubUrl "$hub_url" hubPin "$hub_pin" hubCode "$code"
    run_tests other-tests notClass "$real" labPort "$control"
fi

((total > 0)) || fail "no test ran"
((bad == 0)) || fail "$total tests run, not all passed"
say "PASSED: $total tests"
