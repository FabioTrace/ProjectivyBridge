@echo off
setlocal
cd /d "%~dp0"
title Gerador Fire Home Bridge 4.0.0 - PC
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0GERAR-APK.ps1"
if errorlevel 1 (
  echo.
  echo A GERACAO NAO FOI CONCLUIDA. Leia a mensagem de erro acima.
  pause
  exit /b 1
)
echo.
echo Fire Home Bridge 4.0.0 criado em SAIDA\FireHomeBridge.apk
echo Dependencias ausentes foram baixadas e verificadas automaticamente.
echo Compile SDK 36; minSdk 25; targetSdk 36.
echo Nenhum Fire TV foi conectado ou alterado durante a compilacao.
pause
