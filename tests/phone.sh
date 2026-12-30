#!/bin/bash
# Checks the scripts on a connected phone, run the way Shevery runs them: from a folder that is deleted straight
# afterwards. Uses its own folder and a made-up Wi-Fi, and never touches a real setup or its Keystore key.
set -euo pipefail
cd "$(dirname "$0")/.."
B=/data/local/tmp/gwl-phone-test
tmp=$(mktemp -d); trap 'rm -rf "$tmp"; adb shell "rm -rf $B"' EXIT
cp -R module "$tmp/keep"
sed -i.bak -e "s#^DIR=.*#DIR=$B/state#" -e 's/sleep 60/sleep 3/' "$tmp/keep/ctl.sh"; rm "$tmp/keep/ctl.sh.bak"
adb shell "rm -rf $B; mkdir -p $B/state"; adb push "$tmp/keep" "$B/" >/dev/null
cat > "$tmp/t.sh" <<'T'
umask 077; S=$B/state; fail=0
ok() { if [ "$2" = "$3" ]; then echo "ok      $1"; else echo "FAILED  $1: got [$2], wanted [$3]"; fail=1; fi; }
# Like Shevery: a fresh copy, run inside it, deleted the moment the script ends.
ctl() { rm -rf $B/run; cp -R $B/keep $B/run; (cd $B/run && MODDIR=$B/run sh $B/run/ctl.sh "$@"); r=$?; rm -rf $B/run; return $r; }
started() { grep -c "  Started" $S/log 2>/dev/null; }
upto() { n=0; while [ "$(started)" != "$1" ] && [ $n -lt 15 ]; do sleep 1; n=$((n+1)); done; started; }
java() { ps -A -o PID,PPID,NAME | grep " $(cat $S/pid) guest-wifi" | awk '{print $1}'; }
printf 'ssid=Made-up Net\norigin=http://192.0.2.20\nsecret=a:b\n' > $S/config
ok "opening the page leaves it off" "$(ctl open | grep -c running=1)" 0
ctl start; ok "starts although its folder is deleted" "$(upto 1)" 1
ok "answers a request" "$(ctl login | grep ^state=)" "state=AWAY"
kill -9 "$(java)"; sleep 1
ok "page reports a stopped watcher" "$(ctl status | grep -c running=1)" 0
ok "comes back after a crash" "$(upto 2)" 2
echo 0 > $S/version; ctl open >/dev/null; ok "an update takes over" "$(upto 3)" 3
ok "answers after the update" "$(ctl login | grep -c running=1)" 1
p=$(cat $S/pid); ctl open >/dev/null; ok "same version is left alone" "$(cat $S/pid)" "$p"
ctl stop; sleep 1; ok "stops completely" "$([ -d /proc/$p ] && echo alive)" ""
exit $fail
T
adb push "$tmp/t.sh" "$B/t.sh" >/dev/null
adb shell "B=$B sh $B/t.sh"
