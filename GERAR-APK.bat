@echo off
setlocal
cd /d "%~dp0"
title Gerador Projectivy Bridge
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0GERAR-APK.ps1" %*
if errorlevel 1 (
  echo.
  echo FALHA: confira a mensagem acima.
  pause
  exit /b 1
)
echo.
echo APK salvo em SAIDA\ProjectivyBridge.apk
pause
