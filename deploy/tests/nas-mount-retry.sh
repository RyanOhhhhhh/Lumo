#!/usr/bin/env bash
# Run on Linux with bash. Exercise the production setup and mount phase only.
set -euo pipefail
script=${1:-$(dirname "$0")/../nas-sync.sh}
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
export LUMO_DATA="$tmp/data" LUMO_NAS_CONF="$tmp/conf" TMPDIR="$tmp"
mkdir -p "$LUMO_DATA/state/media"
echo test >"$LUMO_DATA/state/liuguang.db"
cat >"$LUMO_NAS_CONF" <<'CONF'
NAS_HOST=example.invalid
NAS_SHARE=test
NAS_USER=test
NAS_PASS=fixture
NAS_MOUNT="$LUMO_DATA/mount"
CONF
# No mount privileges or network. Only the setup and mount section can execute.
sed '/^if \[\[ "\$MODE" == "check" \]\]; then/,$d' "$script" >"$tmp/phase"
grep -q '^  mount_share$' "$tmp/phase"
cat >>"$tmp/phase" <<'END'
echo READY
END
mountpoint() { [[ "$scenario" == occupied && -s "$tmp/waits" ]]; }
mount() {
  echo attempt >>"$tmp/attempts"
  case "$scenario" in
    first) return 0 ;;
    fallback) [[ $(wc -l <"$tmp/attempts") == 2 ]] && return 0 ;;
    recovered) [[ $(wc -l <"$tmp/waits") == 2 ]] && return 0 ;;
    auth) echo "mount error(13): Permission denied fixture" >&2; return 1 ;;
  esac
  echo "mount error(113): could not connect fixture" >&2
  return 1
}
sleep() {
  echo "$1" >>"$tmp/waits"
  if flock -n "$LUMO_DATA/state/.nas-sync.lock" true; then exit 91; fi
}
sync() { :; }
umount() { echo unmounted >>"$tmp/unmounted"; }
export -f mountpoint mount sleep sync umount
export tmp scenario
check() {
  scenario=$1
  local rc=0
  : >"$tmp/attempts"; : >"$tmp/waits"; : >"$tmp/unmounted"
  bash "$tmp/phase" "${5:-}" >"$tmp/log" 2>&1 || rc=$?
  [[ "$rc" == "$2" && $(wc -l <"$tmp/attempts") == "$3" && $(paste -sd, "$tmp/waits") == "$4" ]]
  if grep -q fixture "$tmp/log"; then exit 92; fi
  if (( rc == 0 )); then
    grep -q READY "$tmp/log"
    [[ $(wc -l <"$tmp/unmounted") == 1 ]]
  else
    [[ ! -s "$tmp/unmounted" ]]
    grep -q '失败' "$tmp/log"
  fi
  echo "PASS $scenario ${5:-sync}"
}
check first 0 1 ''
check fallback 0 2 ''
check recovered 0 5 5m,15m
check offline 1 8 5m,15m,30m
check auth 1 2 ''
check occupied 1 2 5m
check offline 1 2 '' --check
check offline 1 2 '' --dry-run
