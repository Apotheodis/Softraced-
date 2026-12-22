#!/usr/bin/env bash
set -euo pipefail

if [[ $# -eq 0 ]]; then
  echo "Usage: bash scripts/gradle-retry.sh <gradle-task-and-arguments...>" >&2
  exit 2
fi

script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
mirror_init="$script_dir/maven-central-mirror.init.gradle"
if [[ ! -f "$mirror_init" ]]; then
  echo "Missing Gradle mirror init script: $mirror_init" >&2
  exit 2
fi

log_file="$(mktemp)"
trap 'rm -f "$log_file"' EXIT

for attempt in 1 2 3 4 5; do
  : >"$log_file"
  set +e
  timeout --signal=TERM --kill-after=30s 20m ./gradlew --init-script "$mirror_init" --max-workers=1 "$@" 2>&1 | tee "$log_file"
  status=${PIPESTATUS[0]}
  set -e

  if [[ "$status" -eq 0 ]]; then
    exit 0
  fi

  if [[ "$status" -eq 124 || "$status" -eq 137 ]]; then
    echo "Gradle attempt $attempt timed out after 20 minutes." >&2
    exit "$status"
  fi

  if ! grep -Eqi 'HTTP 429|status code 429|Too Many Requests' "$log_file"; then
    exit "$status"
  fi

  if [[ "$attempt" -eq 5 ]]; then
    echo "Gradle still received HTTP 429 after five attempts." >&2
    exit "$status"
  fi

  delay=$((30 * (2 ** (attempt - 1))))
  echo "Maven returned HTTP 429; retrying Gradle attempt $((attempt + 1))/3 in ${delay}s."
  sleep "$delay"
done
