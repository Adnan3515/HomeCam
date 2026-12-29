# tools/speed.sh <test method or "all"> [instrumentation arguments...]   e.g.  tools/speed.sh live -e net "40 1200"
A="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"; m=$1; shift; c=com.afcam.viewer.SpeedTest; [ "$m" = all ] || c="$c#$m"
q=""; for x in "$@"; do q="$q '$x'"; done
f=$(mktemp); "$A" logcat -c; "$A" logcat -s HCSPEED:I > "$f" & l=$!
timeout 560 "$A" shell "am instrument -w -e class $c $q com.homecam.viewer.test/androidx.test.runner.AndroidJUnitRunner" | grep -E "Error|^OK|Fail|Assum|\.kt" | head
sleep 1; kill $l; sed -n 's/.*HCSPEED *: //p' "$f"; rm -f "$f"
