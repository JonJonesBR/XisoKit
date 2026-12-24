#!/usr/bin/env bash
# Roda os testes de app/src/androidTest no emulador já ligado.
set -u
OUT=app/build/reports/androidTests
mkdir -p "$OUT"

# O aviso "não está respondendo" do lançador do emulador pode cobrir a tela testada.
adb shell settings put global hide_error_dialogs 1

if ! timeout 20m ./gradlew --no-daemon :app:connectedDebugAndroidTest; then
  adb logcat -d > "$OUT/logcat.txt"
  # Mostra no log do CI o que falhou, sem precisar baixar o relatório.
  find app/build/outputs/androidTest-results -name '*.xml' -exec grep -hA 12 '<failure' {} + | head -200
  exit 1
fi
