@echo off
rem Cria o atalho "DroidPad Receiver" (com icone) na Area de Trabalho.
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -Command "$s=(New-Object -ComObject WScript.Shell).CreateShortcut([Environment]::GetFolderPath('Desktop')+'\DroidPad Receiver.lnk'); $s.TargetPath='%~dp0start-server.bat'; $s.WorkingDirectory='%~dp0'; $s.IconLocation='%~dp0icon.ico'; $s.Description='DroidPad - receptor do PC'; $s.Save()"
if errorlevel 1 (
  echo Nao foi possivel criar o atalho.
) else (
  echo Atalho "DroidPad Receiver" criado na Area de Trabalho.
)
pause
