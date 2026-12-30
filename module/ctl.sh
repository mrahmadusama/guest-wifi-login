#!/system/bin/sh
# Starts, stops and talks to the background watcher. Never put the password in an argument:
# other processes can read those. It goes to "save" on standard input.
umask 077
DIR=/data/local/tmp/guest-wifi-login
HERE=${MODDIR:-$(dirname "$0")}
CODE=$(sed -n 's/^versionCode=//p' "$HERE/module.prop")

java() { CLASSPATH="$1" app_process -Xmx48m / --nice-name=guest-wifi-login guestlogin.Main "$2" "$DIR"; }

# The process id of the running watcher, or nothing.
pid() {
  p=$(cat "$DIR/pid" 2>/dev/null) || return 1
  case "$p" in ''|*[!0-9]*) return 1 ;; esac
  # After a restart of the phone the number can belong to something else, so check.
  tr '\0' ' ' < "/proc/$p/cmdline" 2>/dev/null | grep -qF "$DIR/run.sh" && echo "$p"
}

stop() {
  p=$(pid) && kill -TERM -- "-$p" 2>/dev/null
  rm -f "$DIR/pid" "$DIR/request" "$DIR/down"
  # Wait for it to let go of its files.
  n=0; while [ -n "$p" ] && kill -0 -- "-$p" 2>/dev/null && [ $n -lt 20 ]; do sleep 0.1; n=$((n+1)); done
}

start() {
  [ -f "$DIR/config" ] || { echo "message=Not set up yet. Open the module's page to set it up"; return 0; }
  [ -n "$(pid)" ] && [ ! -f "$DIR/down" ] && [ "$(cat "$DIR/version" 2>/dev/null)" = "$CODE" ] && return 0
  stop
  # Shevery deletes this folder when the script ends, so the watcher runs from its own copy.
  cp "$HERE/login.dex" "$DIR/login.dex.new" && chmod 400 "$DIR/login.dex.new" && mv -f "$DIR/login.dex.new" "$DIR/login.dex" || return 1
  cat > "$DIR/run.sh" <<'RUN'
# Shevery deletes the folder this was started from, and Android's runtime crashes in a deleted folder.
cd "$1" || exit 1
echo $$ > pid
while :; do
  rm -f down
  CLASSPATH="$1/login.dex" app_process -Xmx48m / --nice-name=guest-wifi-login guestlogin.Main watch "$1"
  [ $? = 0 ] && break
  : > down
  echo "$(date '+%Y-%m-%d %H:%M:%S')  The watcher stopped unexpectedly" >> log
  sleep 60
done
rm -f pid
RUN
  echo "$CODE" > "$DIR/version"
  # Its own session, so it outlives this script.
  setsid sh "$DIR/run.sh" "$DIR" </dev/null >/dev/null 2>&1 &
  n=0; while [ -z "$(pid)" ] && [ $n -lt 20 ]; do sleep 0.1; n=$((n+1)); done
  [ -n "$(pid)" ] || { echo "error=The watcher did not start"; return 1; }
}

status() {
  # The encrypted password stays out of the page.
  grep -E '^(ssid|origin)=' "$DIR/config" 2>/dev/null
  grep -E '^(state|message|lastLogin|ended|expires|lastCheck|error|errorAt)=' "$DIR/state" 2>/dev/null
  [ -f "$DIR/config" ] && echo "setup=1"
  [ -n "$(pid)" ] && [ ! -f "$DIR/down" ] && echo "running=1"
  return 0
}

login() {
  start || return 1
  [ -f "$DIR/config" ] || return 0
  id="$$-$(date +%s)"
  echo "id=$id" > "$DIR/request.tmp" && mv -f "$DIR/request.tmp" "$DIR/request"
  n=0
  while [ $n -lt 90 ]; do
    grep -qxF "done=$id" "$DIR/state" 2>/dev/null && { status; return 0; }
    sleep 0.5; n=$((n+1))
  done
  echo "error=No answer from the watcher"; status; return 1
}

case "$1" in
  start) start && status ;;
  stop) stop ;;
  status) status ;;
  # The page opened: move a running watcher to the installed version, but do not start one that is off.
  open) if [ -n "$(pid)" ]; then start; fi; status ;;
  login) login ;;
  find) java "$HERE/login.dex" find ;;
  save) mkdir -p "$DIR" && chmod 700 "$DIR" && java "$HERE/login.dex" save && stop && login ;;
  forget) stop; java "$HERE/login.dex" forget; rm -rf "$DIR"; echo "removed=1" ;;
  *) echo "error=Unknown command"; exit 2 ;;
esac
