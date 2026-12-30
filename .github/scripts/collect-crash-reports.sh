#!/usr/bin/env bash
# Copy the crash reports of dead JVMs and name every process that a fatal signal ended in a warning of the run.
# usage: collect-crash-reports.sh <destination> <kernel log> <directory>...
# Looks only at the top level of each directory: that is where a JVM started there writes its report.
# A JVM that calls abort() may write no report. The kernel log names it when kernel.print-fatal-signals is 1.
# Do not read the EDT log for this: EDT stops a form renderer with SIGKILL when the form closes, and logs the
# same InterruptedException as after a crash.
set -euo pipefail
dest=$1; kernel_log=$2; shift 2
count=0
for dir in "$@"; do
  for report in "$dir"/hs_err_pid*.log; do
    [ -f "$report" ] || continue
    mkdir -p "$dest"
    cp "$report" "$dest/"
    count=$((count + 1))
    signal=$(grep -m1 -E '^#  +(SIG|EXCEPTION_|Internal Error|Out of Memory)' "$report" | sed 's/^# *//' || true)
    frame=$(grep -m1 -A1 '^# Problematic frame' "$report" | tail -n 1 | sed 's/^# *//' || true)
    command=$(grep -m1 '^Command Line:' "$report" | grep -oE '[A-Za-z0-9_.]+\.Worker\b' | head -n 1 || true)
    echo "::warning title=JVM crash::$(basename "$report"): ${signal:-unknown signal}; ${frame:-unknown frame}${command:+; $command}"
  done
done
echo "JVM crash reports: $count"
# 4 SIGILL, 5 SIGTRAP (a fatal GLib error), 6 SIGABRT, 7 SIGBUS, 8 SIGFPE, 11 SIGSEGV
killed=$(grep -E 'potentially unexpected fatal signal (4|5|6|7|8|11)\.' "$kernel_log" || true)
if [ -n "$killed" ]; then
  mkdir -p "$dest"
  cp "$kernel_log" "$dest/kernel.log"
  echo "$killed" | sed 's/^/::warning title=Process crash::/'
  count=$((count + $(echo "$killed" | wc -l)))
fi
if [ -n "${GITHUB_OUTPUT:-}" ]; then echo "count=$count" >> "$GITHUB_OUTPUT"; fi
