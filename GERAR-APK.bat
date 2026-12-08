@echo off
setlocal
cd /d "%~dp0"
title Gerador Projectivy Bridge - PC
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -File "%~dp0GERAR-APK.ps1"
if errorlevel 1 (
  echo.
  echo A GERACAO NAO FOI CONCLUIDA. Leia a mensagem de erro acima.
  pause
  exit /b 1
)
echo.
echo APK criado em SAIDA\ProjectivyBridge.apk
echo Dependencias ausentes foram baixadas e verificadas automaticamente.
echo Nenhum Fire TV foi conectado ou alterado durante a compilacao.
pause
