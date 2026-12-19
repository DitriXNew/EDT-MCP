#!/usr/bin/env bash
# Retry Maven builds only when every [ERROR] line is a recognised transient p2
# repository/network diagnostic. Enumerating every possible real build failure
# cannot be completed, so an unknown error must fail rather than risk being masked
# by a retry that turns a red build green.

set -euo pipefail

log="${RUNNER_TEMP:-/tmp}/mvn.log"
sleep_seconds="${MVN_RETRY_SLEEP_SECONDS:-30}"

# Transient p2/network diagnostics, Maven dependency-resolution hiccups and
# trailer noise allowed on [ERROR] lines. Trailer entries are anchored to the
# [ERROR] line start so their text cannot launder a real failure message that
# merely contains the same words. Extend this allowlist when another
# unambiguously retryable diagnostic is identified.
transient_error_allowlist='Could not mirror artifact|Unable to read repository|Connection reset|HTTP code: 50[0-9]|Return code is: 50[0-9]|Could not resolve target platform specification|Failed to resolve target definition|Cannot resolve target definition|No repository found at|Failed to load p2 repository|Read timed out|Connection timed out|UnknownHostException|Some problems were encountered while processing the POMs|Unresolveable build extension: Plugin [^ ]+ or one of its dependencies could not be resolved|Failed to read artifact descriptor for|The build could not read [0-9]+ project|The project [^ ]+ \(.*\) has [0-9]+ error|^[[:space:]]*\[ERROR\][[:space:]]+(re-run Maven|For more information about the errors|After correcting the problems|To see the full stack trace|Re-run Maven using|-> \[Help [0-9]+\]|\[Help [0-9]+\])|^[[:space:]]*\[ERROR\][[:space:]]*$'

# Maven Central throttling or refusing a plugin download (the resolver's own wording).
# Each entry is anchored at both ends and names central's URL, so a compiler or test
# message that merely mentions 429 or central cannot match. A genuinely wrong
# coordinate also prints "Could not find artifact"; it fails all three attempts.
central='central \(https://repo\.maven\.apache\.org/maven2\)'
central_refusal="status code: (429|50[0-9]), reason phrase: [^:]*"
transient_error_allowlist+="|^[[:space:]]*\[ERROR\][[:space:]]+Plugin [^ ]+ or one of its dependencies could not be resolved:\$"
transient_error_allowlist+="|^[[:space:]]*\[ERROR\][[:space:]]+The following artifacts could not be resolved: .*: Could not transfer artifact [^ ]+ from/to $central: $central_refusal\$"
transient_error_allowlist+="|^[[:space:]]*\[ERROR\][[:space:]]+Could not transfer artifact [^ ]+ from/to $central: $central_refusal\$"
transient_error_allowlist+="|^[[:space:]]*\[ERROR\][[:space:]]+Could not find artifact [^ ]+ in $central\$"

# A goal prefix that cannot be mapped to a plugin is transient only when Central
# refused this attempt's plugin or metadata downloads; a mistyped prefix fails at once.
prefix_error='^[[:space:]]*\[ERROR\][[:space:]]+No plugin found for prefix [^ ]+ in the current project and in the plugin groups \[.*\] available from the repositories \[.*\]( -> \[Help [0-9]+\])?$'
central_refused_download="^[[:space:]]*(\[(WARNING|ERROR)\])?[[:space:]].*(from/to $central: $central_refusal|Could not find artifact [^ ]+ in $central)\$"

for attempt in 1 2 3; do
  # Maven caches a failed transfer in the local repository for the rest of the
  # update interval. A retry must ask the remote again instead of replaying the
  # cached failure, but the first attempt keeps the caller's exact arguments.
  update_flag=()
  if (( attempt > 1 )); then
    update_flag=(-U)
  fi

  if mvn "${update_flag[@]}" "$@" 2>&1 | tee "$log"; then
    exit 0
  fi

  error_lines="$(grep -E '^[[:space:]]*\[ERROR\]' "$log" || true)"
  if [[ -z "$error_lines" ]]; then
    echo "::error::Maven build failed; not retrying (no [ERROR] lines found in attempt log)"
    exit 1
  fi

  while IFS= read -r error_line; do
    if [[ "$error_line" =~ $prefix_error ]] && grep -qE "$central_refused_download" "$log"; then
      continue
    fi
    if ! [[ "$error_line" =~ $transient_error_allowlist ]]; then
      echo "::error::Maven build failed; not retrying (unrecognised error: $error_line)"
      exit 1
    fi
  done <<< "$error_lines"

  if (( attempt < 3 )); then
    echo "::warning::transient p2 repository failure (attempt $attempt/3); cooling ${sleep_seconds}s"
    sleep "$sleep_seconds"
  fi
done

exit 1
