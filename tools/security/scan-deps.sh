#!/usr/bin/env bash
#
# Known vulnerabilities (osv.dev) in the libraries inside the APK.
#
#   tools/security/scan-deps.sh <dependencies.txt> [output dir]     default: build/security
#
# The list is what Gradle prints for the release build:
#   ./gradlew -q :app:dependencies --configuration releaseRuntimeClasspath > dependencies.txt
# Accepted findings, each with its reason and an end date: tools/security/osv-scanner.toml.
# Exit code: 0 clean, 1 findings, 2 not run.
set -uo pipefail

# The version and its digest change together, by hand.
OSV=ghcr.io/google/osv-scanner:v2.8.1@sha256:d643fe87a1690564aad3675d994a2b602b03ac8284f54ee832b2222d0c0c2612

[ -s "${1:-}" ] || { echo "usage: $0 <dependencies.txt> [output dir]" >&2; exit 2; }
list=$(realpath "$1")
cd "$(git rev-parse --show-toplevel)" || exit 2
out=$(realpath -m "${2:-build/security}")
mkdir -p "$out/apk"

python3 - "$list" >"$out/apk/gradle.lockfile" <<'PY' || exit 2
import re, sys
found = set()
for line in open(sys.argv[1], encoding="utf-8"):
    # "+--- group:name:1.0 -> 1.1 (*)", "group:name -> 1.1", "group:name:{strictly 1.0} -> 1.0 (c)"
    m = re.match(r"^[| ]*[+\\]--- ([\w.-]+):([\w.-]+)(?::(\{[^}]*\}|\S+))?(?: -> (\S+))?", line)
    if not m:
        continue
    version = m[4] or m[3]
    if version.startswith("{"):  # "{strictly 1.0}", "{prefer 1.0}": nothing changed it
        version = version.strip("{}").split()[-1]
    if ":" in version:  # replaced by another module
        group, name, version = version.split(":")
    else:
        group, name = m[1], m[2]
    found.add(f"{group}:{name}:{version}")
if not found:
    sys.exit("no libraries in the list")
print("# This is a Gradle generated file for dependency locking.")
for library in sorted(found):
    print(f"{library}=releaseRuntimeClasspath")
print("empty=")
print(f"{len(found)} libraries", file=sys.stderr)
PY

# In the CI the scanner is installed (tools/ci/install-tools.sh); elsewhere, its image.
if command -v osv-scanner >/dev/null; then
  osv() { osv-scanner scan source --config tools/security/osv-scanner.toml --lockfile "$out/apk/gradle.lockfile"; }
else
  osv() {
    docker run --rm -v "$PWD/tools/security:/config:ro" -v "$out/apk:/apk:ro" "$OSV" \
      scan source --config /config/osv-scanner.toml --lockfile /apk/gradle.lockfile
  }
fi
osv | tee "$out/dependencies.txt"
result=${PIPESTATUS[0]}
# 1 means vulnerabilities; anything above, that the scanner itself failed (network, unreadable file).
[ "$result" -le 1 ] || { echo "the dependency scan did not complete" >&2; exit 2; }
exit "$result"
