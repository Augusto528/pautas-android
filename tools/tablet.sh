#!/bin/bash
# Testes num aparelho ou emulador ligado ao adb. Telas, arquivos exportados e log ficam em ./tablet
# "tools/tablet.sh atualizacao" faz só a parte da atualização
set -euo pipefail
mkdir -p tablet
trap 'adb logcat -d > tablet/logcat.txt || true; adb pull /sdcard/Download/pautas tablet/ || true' EXIT
adb shell settings put secure immersive_mode_confirmations confirmed
# avisos de travamento de OUTROS apps do emulador cobriam a tela; os do nosso são procurados no log, no fim
adb shell settings put global hide_error_dialogs 1
# logo depois de ligar, o emulador ainda está ocupado e outros apps travam: espera acalmar
for _ in $(seq 45); do [ "$(adb shell cat /proc/loadavg | cut -d. -f1)" -lt 4 ] && break; sleep 2; done; adb shell cat /proc/loadavg
adb logcat -c

[ "${1:-}" = atualizacao ] || ./gradlew :app:connectedDebugAndroidTest --console=plain || {
  python3 - <<'P'
import glob, xml.etree.ElementTree as E
for f in glob.glob("app/build/outputs/androidTest-results/connected/**/TEST-*.xml", recursive=True):
    for t in E.parse(f).iter("testcase"):
        for x in t.iter("failure"): print("FALHOU", t.get("name"), "\n".join(x.text.splitlines()[:25]))
P
  adb logcat -d -s PautasTest Pautas AndroidRuntime
  exit 1
}
adb logcat -d -s PautasTest Pautas

# O APK de distribuição é reduzido pelo R8. Instala uma versão antiga dele, escreve, atualiza pelo próprio app
# (um servidor local faz o papel do GitHub) e confere que a partitura continua lá e toca.
version() { adb shell dumpsys package app.pautas | grep -m1 -o 'versionName=.*' | tr -d '\r'; }
python3 - <<'P'
import hashlib, json, pathlib
b = pathlib.Path("apks/nova.apk").read_bytes()
pathlib.Path("apks/latest.json").write_text(json.dumps({"tag_name": "v99.0.0", "body": "Teste", "assets": [{"name": "nova.apk", "size": len(b), "digest": "sha256:" + hashlib.sha256(b).hexdigest(), "browser_download_url": "http://10.0.2.2:8000/nova.apk"}]}))
P
python3 -m http.server 8000 --directory apks > tablet/servidor.txt 2>&1 &
server=$!
trap 'kill $server; adb logcat -d > tablet/logcat.txt || true; adb pull /sdcard/Download/pautas tablet/ || true' EXIT
adb uninstall app.pautas || true
adb install apks/antiga.apk
old=$(version)
adb logcat -c
adb shell am start -W -n app.pautas/.MainActivity
locate() {  # centro do elemento com este texto ou descrição
  adb shell "rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml" > /dev/null 2>&1 || true
  adb exec-out cat /sdcard/ui.xml | python3 -c '
import re, sys
import xml.etree.ElementTree as E
for n in E.fromstring(sys.stdin.read()).iter("node"):
    if sys.argv[1].lower() in (n.get("text").lower(), n.get("content-desc").lower()):
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); print((a + c) // 2, (b + d) // 2); break' "$1" 2> /dev/null || true
}
tap() {
  local p
  for _ in $(seq 20); do
    p=$(locate "$1")
    if [ -n "$p" ]; then adb shell input tap $p; return; fi
    sleep 1
  done
  echo "não encontrei: $1; na tela:"; adb exec-out cat /sdcard/ui.xml | grep -oE ' (text|content-desc)="[^"]+"' || true
  adb exec-out screencap -p > tablet/erro.png; cat tablet/servidor.txt
  adb logcat -d | grep -iE 'pautas|PackageInstaller|InstallStaging|appop' | tail -60; exit 1
}
tap "Nova partitura"; tap "Criar"; tap "Inserir notas"
read -r w h < <(adb shell wm size | tail -1 | grep -o '[0-9]*x[0-9]*' | tr x ' ')
[ "$w" -lt "$h" ] && { t=$w; w=$h; h=$t; }
for i in 30 36 42; do adb shell input tap $((w * i / 100)) $((h * 36 / 100)); sleep 1; done
tap "Voltar"; sleep 2
adb exec-out screencap -p > tablet/atualizar.png
# primeira vez: o Android pede autorização para o app instalar; depois confirma ou, no 12 em diante, instala direto
tap "Atualizar"; tap "Settings"
allowed() { adb shell appops get app.pautas REQUEST_INSTALL_PACKAGES | grep -q ': allow'; }
for _ in $(seq 30); do      # faz o que uma pessoa faria em cada tela e anota
  [ "$(version)" != "$old" ] && break
  if p=$(locate "Allow from this source"); [ -n "$p" ]; then
    if allowed; then echo "autorizado: volta"; adb shell input keyevent BACK; else echo "autoriza"; adb shell input tap $p; fi
  elif p=$(locate "Update"); [ -n "$p" ]; then echo "confirma"; adb shell input tap $p
  elif p=$(locate "Atualizar"); [ -n "$p" ]; then echo "pede de novo"; adb shell input tap $p
  elif [ -z "$(adb shell pidof app.pautas)" ]; then echo "o app fechou: abre"; adb shell am start -W -n app.pautas/.MainActivity
  fi
  sleep 2
done
[ "$(version)" != "$old" ] || tap "a versão nova instalada"      # falha mostrando a tela
echo "$old -> $(version)"
adb shell am start -W -n app.pautas/.MainActivity
tap "Sem título"; tap "Tocar"; sleep 3
adb exec-out screencap -p > tablet/release.png
tap "Pausar"
adb shell pidof app.pautas
if adb logcat -d | grep -E 'FATAL EXCEPTION|Fatal signal|ANR in app.pautas'; then exit 1; fi
