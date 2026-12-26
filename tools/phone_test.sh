#!/bin/bash
# phone_test.sh [--apk <file>] [--loud] [--bluetooth] <A> <B> [C]
#
# Tries the main paths of a DEBUG build on two or three phones that are plugged in, and prints PASS or
# FAIL for each. With three phones, B stands between A and C. The phones may lie on one desk: A and C are
# told to act as if they were out of each other's range. A real walk is still the real test.
#
# It never uninstalls, never clears data and never changes a name. It does add the phones to each other as
# contacts, and the test messages stay in the chats. Volumes and settings it touches are saved first and
# put back at the end. Between 22:00 and 09:00 it keeps the phones silent and refuses --loud.
#
#   --apk <file>    install this build over the present one first (data stays)
#   --loud          let the first responder alarm and a priority ring really sound
#   --bluetooth     also switch Bluetooth off and on again on B
export MSYS_NO_PATHCONV=1
ADB=${ADB:-adb}; P=com.chmod777.itantra; APK=; LOUD=; BT=; OUT=${OUT:-phone-test-$(date +%Y%m%d-%H%M)}
while [ $# -gt 0 ]; do case "$1" in --apk) APK=$2; shift 2 ;; --loud) LOUD=1; shift ;; --bluetooth) BT=1; shift ;; *) break ;; esac; done
[ $# -ge 2 ] || { sed -n '2,17p' "$0" | sed 's/^# \{0,1\}//'; $ADB devices; exit 1; }
A=$1; B=$2; C=$3; PHONES="$A $B $C"; mkdir -p "$OUT"; fails=0; h=$((10#$(date +%H)))
NIGHT=; { [ $h -ge 22 ] || [ $h -lt 9 ]; } && NIGHT=1; [ -n "$NIGHT" ] && [ -n "$LOUD" ] && { echo "It is night. Not with --loud."; exit 1; }

ph() { local s=$1; shift; timeout 90 $ADB -s "$s" "$@" </dev/null; }
sh_() { ph "$1" shell "$2" | tr -d '\r'; }
cmd() { local s=$1; shift; sh_ "$s" "am broadcast -n $P/.debug.ValidationReceiver --es cmd $*" >/dev/null; }
last() { sh_ "$1" "run-as $P tail -n 1 files/validation/val.jsonl"; }
state() { cmd "$1" state; sleep 1; last "$1"; }
field() { printf '%s' "$1" | sed -n "s/.*\"$2\":\"\{0,1\}\([^\",}]*\).*/\1/p"; }
get() { field "$(state "$1")" "$2"; }
pass() { echo "PASS $1"; }
fail() { echo "FAIL $1"; fails=$((fails+1)); }
# wait_for <what> <phone> <field> <pattern> <seconds>
wait_for() {
  local t=$SECONDS v=
  while [ $((SECONDS-t)) -lt "$5" ]; do v=$(get "$2" "$3"); echo "$v" | grep -qE "$4" && { pass "$1 ($((SECONDS-t)) s)"; return 0; }; done
  fail "$1: after $5 s $3 was '$v'"; return 1
}
sounds() { sleep 2; sh_ "$1" "cat /sdcard/Android/data/$P/files/bench/*.jsonl 2>/dev/null" | grep -a '"sound_start"' | grep -ac "${2:-.}"; }
card() { sh_ "$1" "dumpsys notification --noredact" | grep -A60 "pkg=$P " | grep -qF "$2"; }
volume() { sh_ "$1" "cmd media_session volume --stream $2 --get" | sed -n 's/.*volume is \([0-9]*\).*/\1/p'; }
warm() { # A weak battery must not get hot.
  local t; t=$(sh_ "$1" "dumpsys battery" | sed -n 's/.*temperature: \([0-9]*\).*/\1/p')
  [ "${t:-0}" -lt 420 ] || { echo "STOP: $1 is at $((t/10)) degrees. Let it cool below 38 first."; exit 1; }
}

put_back() {
  trap - EXIT INT TERM
  echo "--- putting everything back"
  for s in $PHONES; do
    local f="$OUT/before-$s.txt"; [ -f "$f" ] || continue
    cmd "$s" "out_of_range --es ids ''"; cmd "$s" "sos_available --es as $(sed -n 's/^receiving=//p' "$f")"
    for n in 3 4 2 5; do v=$(sed -n "s/^volume$n=//p" "$f"); [ -n "$v" ] && sh_ "$s" "cmd media_session volume --stream $n --set $v" >/dev/null; done
    [ -n "$BT" ] && sh_ "$s" "svc bluetooth enable" >/dev/null
    sh_ "$s" "input keyevent SLEEP" >/dev/null
  done
  echo; [ $fails = 0 ] && echo "ALL PASSED" || echo "$fails FAILED"; echo "Details: $OUT"
}

for s in $PHONES; do
  [ "$(ph "$s" get-state 2>/dev/null | tr -d '\r')" = device ] || { echo "$s is not connected, or this computer is not allowed on it."; exit 1; }
  sh_ "$s" "pm path $P" | grep -q package: || [ -n "$APK" ] || { echo "$s does not have iTantra. Give --apk."; exit 1; }
  warm "$s"
done
if [ -n "$APK" ]; then for s in $PHONES; do
  r=$(timeout 900 $ADB -s "$s" install -r "$(cygpath -m "$APK" 2>/dev/null || echo "$APK")" 2>&1 | tail -1)
  echo "$s install: $r"; echo "$r" | grep -q Success || { echo "Not installed. Nothing was removed."; exit 1; }
done; fi
for s in $PHONES; do
  sh_ "$s" "am start -n $P/.MainActivity" >/dev/null; f="$OUT/before-$s.txt"
  { for n in 3 4 2 5; do echo "volume$n=$(volume "$s" $n)"; done; echo "receiving=$(get "$s" receiving)"
    for k in "global zen_mode" "global low_power" "system screen_off_timeout" "global stay_on_while_plugged_in"; do echo "$k=$(sh_ "$s" "settings get $k")"; done; } > "$f"
  grep -q "^receiving=[A-Z]" "$f" || { echo "$s: this needs a debug build of iTantra."; exit 1; }
done
trap put_back EXIT INT TERM
if [ -n "$NIGHT" ]; then for s in $PHONES; do sh_ "$s" "cmd media_session volume --stream 3 --set 0" >/dev/null; done; fi
for s in $PHONES; do cmd "$s" "sos_available --es as NORMAL"; done

echo "--- the phones find each other"
wait_for "A connects" "$A" linked "." 60; wait_for "B connects" "$B" linked "." 30; [ -n "$C" ] && wait_for "C connects" "$C" linked "." 60
a=$(get "$A" me); b=$(get "$B" me); [ -n "$C" ] && c=$(get "$C" me)

add() { # add <shows> <its id> <scans> <its id> <names>
  if get "$3" known | grep -q "$2" && get "$1" known | grep -q "$4"; then echo "     $5 know each other already"; return; fi
  cmd "$1" person_show; sleep 1; local code; code=$(field "$(last "$1")" code)
  cmd "$3" "person_scan --es code '$code'"
  wait_for "one scan adds both, $5 (1)" "$3" known "$2" 30; wait_for "one scan adds both, $5 (2)" "$1" known "$4" 20; cmd "$1" person_hide
}
echo "--- adding people"; add "$A" "$a" "$B" "$b" "A and B"; [ -n "$C" ] && add "$A" "$a" "$C" "$c" "A and C"

echo "--- a message to a locked phone"
sh_ "$B" "input keyevent HOME"; sleep 1; sh_ "$B" "input keyevent SLEEP"; n=$(get "$B" delivered); s0=$(sounds "$B")
cmd "$A" "send --es to $b --es tag TEST"; wait_for "it arrives at B" "$B" delivered "^$((n+1))$" 45
sleep 2; card "$B" "TEST-001" && pass "B shows a card" || fail "B shows no card"
[ "$(sounds "$B")" -gt "$s0" ] && pass "B made its sound" || echo "     B made no sound (quiet hours, or one came less than a minute ago)"

if [ -n "$C" ]; then
  echo "--- through B, with A and C out of each other's range"
  ia=$(get "$A" short_id); ic=$(get "$C" short_id); cmd "$A" "out_of_range --es ids $ic"; cmd "$C" "out_of_range --es ids $ia"
  wait_for "A has B" "$A" linked "." 60; wait_for "C has B" "$C" linked "." 60
  get "$A" linked | grep -q "$ic" && fail "A is still connected to C" || pass "A and C are not connected"
  n=$(get "$C" delivered); nb=$(get "$B" delivered); cmd "$A" "send --es to $c --es tag HOP"; wait_for "A to C through B" "$C" delivered "^$((n+1))$" 90
  [ "$(get "$B" delivered)" = "$nb" ] && pass "B could not read it" || fail "B got it as its own message"
  n=$(get "$A" delivered); cmd "$C" "send --es to $a --es tag BACK"; wait_for "C to A through B" "$A" delivered "^$((n+1))$" 90
  cmd "$A" "out_of_range --es ids ''"; cmd "$C" "out_of_range --es ids ''"
fi

echo "--- SOS from A"
[ -n "$LOUD" ] && cmd "$B" "sos_available --es as FIRST_RESPONDER"
warm "$A"; warm "$B"; s0=$(sounds "$B" ALARM)
cmd "$A" sos_start; wait_for "B gets it" "$B" sos_in "OFFERED" 40; [ -n "$C" ] && wait_for "C gets it" "$C" sos_in "OFFERED" 40
[ -n "$LOUD" ] && { sleep 2; [ "$(sounds "$B" ALARM)" -gt "$s0" ] && pass "the first responder's alarm rings" || fail "no alarm on B"; }
cmd "$B" sos_accept; wait_for "A sees that someone is coming" "$A" sos_out "^COMING" 20
[ -n "$C" ] && wait_for "C sees it too" "$C" sos_in "OFFERED:COMING" 20
k=; for i in 1 2 3 4 5; do k=$(get "$A" sos_out | sed -n 's/.*sas=\([0-9]*\).*/\1/p'); [ -n "$k" ] && get "$B" sos_in | grep -q "sas=$k" && break; k=; done
[ -n "$k" ] && pass "the same 6 digits on both" || fail "the 6 digits differ or are missing"
cmd "$A" "sos_chat --es text Test"; wait_for "the chat works" "$B" sos_in "chat=[1-9]" 15
if [ -n "$BT" ]; then sh_ "$B" "svc bluetooth disable"; sleep 6; sh_ "$B" "svc bluetooth enable"; wait_for "B is back after Bluetooth was off" "$B" linked "." 90; wait_for "and still the helper" "$A" sos_out "^COMING" 60; fi
cmd "$A" sos_cancel; wait_for "it ends on B" "$B" sos_in "^ENDED|^LOST" 20
cmd "$A" sos_start; wait_for "a second SOS works straight after" "$B" sos_in "^OFFERED" 45; cmd "$A" sos_cancel

echo "--- the app is killed on B"
sh_ "$B" "run-as $P sh -c 'kill -9 \$(pidof $P)'" >/dev/null; sleep 5
wait_for "it comes back by itself and connects" "$B" linked "." 90
for s in $PHONES; do sh_ "$s" "logcat -d -b crash" | grep -A12 "Process: $P" > "$OUT/crash-$s.txt"; [ -s "$OUT/crash-$s.txt" ] && fail "the app crashed on $s at some time, see $OUT/crash-$s.txt"; done
