#!/bin/bash
A="timeout 60 adb"
( while true; do echo "HOST $(date +%T) $(free -m | awk 'NR==2{print $3"/"$2" MB benutzt, frei "$7}') cpu $(nproc) qemu_rss_kb $(ps -C qemu-system-x86_64 -o rss= | head -1) load $(cut -d" " -f1 /proc/loadavg)"; sleep 5; done ) >> host.log 2>&1 &
MON=$!
$A install -r BraveTube.apk
$A logcat -G 16M || true          # sonst verdraengt das Chromium-Geplapper die Testzeilen, bevor wir sie abholen
$A logcat -c
$A shell am start -n com.foxysoxy.bravetube/.MainActivity --es selftest p3ug4IRm_ic --es testurl 'https://foxysoxy-tech.github.io/bt-test/test.mp4?itag=18'
for i in 1 2 3 4 5 6 7 8; do
  sleep 15
  timeout 25 adb logcat -b all -d -v brief > tmp1.txt 2>/dev/null
  [ -s tmp1.txt ] && cp tmp1.txt alllog1.txt
  echo "Lauf $i: $(wc -l < tmp1.txt) Zeilen, Geraet: $(timeout 10 adb get-state 2>&1 | head -1)"
done
grep BTTEST alllog1.txt > bttest.log
echo "Phase 1 fertig: $(wc -l < alllog1.txt) Zeilen"
timeout 30 adb shell am force-stop com.foxysoxy.bravetube
sleep 3
timeout 30 adb logcat -c
timeout 30 adb shell am start -n com.foxysoxy.bravetube/.MainActivity --es selftest p3ug4IRm_ic --es testurl AD
sleep 125
timeout 90 adb logcat -d -v brief > alllog2.txt
if [ ! -s alllog2.txt ]; then sleep 5; timeout 90 adb logcat -d -v brief > alllog2.txt; fi
echo "Phase-2-Log: $(wc -l < alllog2.txt) Zeilen"
# Der Neustart der App nach dem Abschuss klappt im Emulator nicht immer. Meldet die App gar nichts,
# ist das kein Fehler der App: einmal sauber wiederholen, bevor der Test rot wird.
if ! grep -q BTTEST alllog2.txt; then
  echo "Phase 2 ohne Rueckmeldung - ein zweiter Anlauf"
  timeout 30 adb shell am force-stop com.foxysoxy.bravetube || true
  sleep 6
  $A logcat -c
  timeout 30 adb shell am start -n com.foxysoxy.bravetube/.MainActivity --es selftest p3ug4IRm_ic --es testurl AD
  sleep 125
  timeout 90 adb logcat -d -v brief > alllog2.txt
  echo "Phase-2-Log (zweiter Anlauf): $(wc -l < alllog2.txt) Zeilen"
fi
grep BTTEST alllog2.txt > bttest2.log
cat alllog1.txt alllog2.txt > alllog.txt
echo "Phase 2 fertig: $(wc -l < alllog2.txt) Zeilen"
echo "============== PHASE 2 (getrennte Spuren) =============="
cat bttest2.log
echo "--- letzte App-/WebView-Zeilen aus Phase 2 ---"
grep -E "BTTEST|BTPOT|BTPERF|Testzweig|FATAL|AndroidRuntime" alllog2.txt | tail -50
echo "======================================================="

# ---- Phase 3: echtes YouTube (PO-Token und getrennte Spuren) ----
echo "--- Netz des Laufers ---"
for u in https://www.google.com/generate_204 https://www.youtube.com/ ; do
  echo "Laufer $u -> $(curl -s -o /dev/null -m 20 -w '%{http_code}' "$u")"
done
timeout 30 adb shell am force-stop com.foxysoxy.bravetube
sleep 3
timeout 30 adb logcat -c
timeout 30 adb shell am start -n com.foxysoxy.bravetube/.MainActivity --es potest p3ug4IRm_ic
sleep 175
timeout 90 adb logcat -d -v brief > alllog3.txt
if [ ! -s alllog3.txt ]; then sleep 5; timeout 90 adb logcat -d -v brief > alllog3.txt; fi
grep BTPOT alllog3.txt > btpot.log
echo "Phase 3 fertig: $(wc -l < btpot.log) BTPOT-Zeilen"
echo "=================== PO-TOKEN-TEST ==================="
cat btpot.log
echo "====================================================="

kill $MON 2>/dev/null
tail -n 25 host.log
sudo dmesg 2>/dev/null | grep -i -E "oom|killed process|segfault" | tail -5
echo "dmesg fertig"
exit 0
