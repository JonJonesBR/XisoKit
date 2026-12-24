#!/usr/bin/env bash
# Roda os testes de app/src/androidTest no emulador já ligado.
set -u
OUT=app/build/reports/androidTests
mkdir -p "$OUT"

# O aviso "não está respondendo" do lançador do emulador pode cobrir a tela testada.
adb shell settings put global hide_error_dialogs 1
# O sistema só relê esse ajuste quando a configuração da tela muda: mexe na letra e volta.
adb shell settings put system font_scale 1.05; sleep 2
adb shell settings put system font_scale 1.0; sleep 2

timeout 14m ./gradlew --no-daemon :app:connectedDebugAndroidTest
resultado=$?

# Capturas de tela tiradas pelos testes, para os READMEs.
find app/build/outputs/connected_android_test_additional_output -name '*.png' -exec cp {} "$OUT/" \; 2>/dev/null

if [ "$resultado" -ne 0 ]; then
  adb logcat -d > "$OUT/logcat.txt"
  echo "Últimos testes:"
  grep "TestRunner" "$OUT/logcat.txt" | tail -15
  # Se o app travou, mostra onde a thread da tela está parada.
  pid=$(adb shell pidof io.github.jonjonesbr.xisokit)
  if [ -n "$pid" ]; then
    adb root > /dev/null 2>&1; sleep 3
    adb shell debuggerd -j "$pid" | grep -A 40 '"main"' | head -60
  fi
  # Mostra no log do CI o que falhou, sem precisar baixar o relatório.
  find app/build/outputs/androidTest-results -name '*.xml' -exec grep -hA 12 '<failure' {} + | head -200
  exit 1
fi

# Os testes usam o APK de depuração. O publicado passa pelo R8, então também tem de instalar e abrir.
APP=io.github.jonjonesbr.xisokit
adb uninstall "$APP" > /dev/null 2>&1
adb logcat -c
adb install -r app/build/outputs/apk/release/app-release.apk || exit 1
adb shell am start -W -n "$APP/.MainActivity" || exit 1
sleep 8
if ! adb shell pidof "$APP" > /dev/null || adb logcat -d -b crash | grep -q "$APP"; then
  echo "O APK reduzido pelo R8 fechou ao abrir:"
  adb logcat -d -b crash | tail -60
  exit 1
fi
echo "O APK reduzido pelo R8 abriu."
