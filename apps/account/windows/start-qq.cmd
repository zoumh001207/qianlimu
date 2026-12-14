@echo off
setlocal
python.exe -I -X utf8 -B "%~dp0qq_account.py" --open
if errorlevel 1 pause
endlocal
