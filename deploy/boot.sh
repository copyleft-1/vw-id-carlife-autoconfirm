#!/bin/sh
# CarLife AutoConfirm standalone injector (one-shot):
#   wait for HMI java -> attach agent -> verify reply -> exit
DIR=/data/carlife-autoconfirm
LOG=$DIR/boot.log
JAR=$DIR/carlife-autoconfirm-agent.jar
JAVA=/lge/hmi/jvm/bin/java
TOOLS=/lge/hmi/jvm/lib/tools.jar
LOADER=$DIR/attach-loader.jar
REPLY=/tmp/carlife-autoconfirm.reply
MARK=/tmp/carlife-autoconfirm.done

[ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -ge 131072 ] && mv -f "$LOG" "$LOG.1" 2>/dev/null
log() { echo "$(date '+%F %T') $*" >> "$LOG" 2>/dev/null; }

log "=== carlife-autoconfirm boot start ==="
[ -f "$JAR" ] || { log "missing $JAR"; exit 1; }
[ -f "$LOADER" ] || { log "missing $LOADER"; exit 1; }

i=0
pid=""
while [ "$i" -lt 90 ]; do
  pid=$(ps -eo pid,args 2>/dev/null | awk '/de\.vw\.mib\.MIBMain/ && !/awk/ {print $1; exit}')
  [ -z "$pid" ] && pid=$(ps 2>/dev/null | awk '/de\.vw\.mib\.MIBMain/ && !/awk/ {print $1; exit}')
  [ -n "$pid" ] && break
  sleep 2
  i=$((i + 1))
done
if [ -z "$pid" ]; then
  log "no MIBMain after 180s"
  exit 1
fi
log "hmi pid=$pid"
if [ -f "$MARK" ] && [ "$(cat "$MARK" 2>/dev/null)" = "$pid" ]; then
  log "already installed pid=$pid"
  exit 0
fi

sleep 2

tries=0
while [ "$tries" -lt 10 ]; do
  tries=$((tries + 1))
  rm -f "$REPLY" "${REPLY}.pending"
  opts=$(printf 'install\n%s\n%s' "$REPLY" "$JAR")
  out=$("$JAVA" -cp "$TOOLS:$LOADER" carplay.loader.AttachLoader \
      --pid "$pid" --agent "$JAR" --options "$opts" 2>&1)
  rc=$?
  log "try=$tries attach_rc=$rc out=$(printf '%s' "$out" | tr '\n' ' ')"
  i=0
  while [ "$i" -lt 10 ]; do
    [ -s "$REPLY" ] && break
    sleep 1
    i=$((i + 1))
  done
  if [ -s "$REPLY" ]; then
    res=$(cat "$REPLY" | tr '\n' ' ')
    log "reply=$res"
    case "$res" in
      AUTOCONFIRM_READY*)
        echo "$pid" > "$MARK"
        log "=== carlife-autoconfirm installed ==="
        exit 0
        ;;
    esac
  else
    log "no reply (10s timeout)"
  fi
  sleep 2
done
log "attach failed after $tries tries"
exit 1
