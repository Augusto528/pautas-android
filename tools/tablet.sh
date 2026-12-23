#!/bin/bash
# Testes num aparelho ou emulador ligado ao adb. Telas, arquivos exportados e log ficam em ./tablet
set -euo pipefail
mkdir -p tablet
trap 'adb logcat -d > tablet/logcat.txt || true; adb pull /sdcard/Download/pautas tablet/ || true' EXIT
adb shell settings put secure immersive_mode_confirmations confirmed
# avisos de travamento de OUTROS apps do emulador cobriam a tela; os do nosso são procurados no log, no fim
adb shell settings put global hide_error_dialogs 1
adb logcat -c

./gradlew :app:connectedDebugAndroidTest --console=plain || {
  python3 - <<'P'
import glob, xml.etree.ElementTree as E
for f in glob.glob("app/build/outputs/androidTest-results/connected/**/TEST-*.xml", recursive=True):
    for t in E.parse(f).iter("testcase"):
        for x in t.iter("failure"): print("FALHOU", t.get("name"), "\n".join(x.text.splitlines()[:25]))
P
  adb logcat -d -s PautasTest AndroidRuntime
  exit 1
}
adb logcat -d -s PautasTest

# O APK de distribuição é reduzido pelo R8: confere que abre, cria, reconhece o toque e toca sem cair.
adb uninstall app.pautas || true
adb install app/build/outputs/apk/release/app-release.apk
adb logcat -c
adb shell am start -W -n app.pautas/.MainActivity
tap() {     # toca no elemento com este texto ou descrição
  local p
  for _ in $(seq 20); do
    adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 || true
    p=$(adb exec-out cat /sdcard/ui.xml | python3 -c '
import re, sys
import xml.etree.ElementTree as E
for n in E.fromstring(sys.stdin.read()).iter("node"):
    if sys.argv[1] in (n.get("text"), n.get("content-desc")):
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); print((a + c) // 2, (b + d) // 2); break' "$1" || true)
    if [ -n "$p" ]; then adb shell input tap $p; return; fi
    sleep 1
  done
  echo "não encontrei: $1"; exit 1
}
tap "Nova partitura"; tap "Criar"; tap "Inserir notas"
read -r w h < <(adb shell wm size | tail -1 | grep -o '[0-9]*x[0-9]*' | tr x ' ')
[ "$w" -lt "$h" ] && { t=$w; w=$h; h=$t; }
for i in 30 36 42; do adb shell input tap $((w * i / 100)) $((h * 36 / 100)); sleep 1; done
tap "Tocar"; sleep 3
adb exec-out screencap -p > tablet/release.png
tap "Pausar"
adb shell pidof app.pautas
if adb logcat -d | grep -E 'FATAL EXCEPTION|Fatal signal|ANR in app.pautas'; then exit 1; fi
