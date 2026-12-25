@echo off
setlocal EnableExtensions

rem Drag one or more IQ recordings onto this file, or pass their paths as arguments.
rem Uses kp_replay's built-in --mp4 export (the encoder implementation already in main).
rem Requires ffmpeg.exe on PATH and a Windows desktop build at build\desktop\kp_replay.exe.

set "ROOT=%~dp0.."
for %%I in ("%ROOT%") do set "ROOT=%%~fI"
set "REPLAY=%ROOT%\build\desktop\kp_replay.exe"

where ffmpeg.exe >nul 2>nul
if errorlevel 1 (
  echo ERROR: ffmpeg.exe was not found on PATH.
  echo Install FFmpeg and reopen this command prompt.
  exit /b 1
)

if not exist "%REPLAY%" (
  echo ERROR: kp_replay.exe was not found:
  echo   "%REPLAY%"
  echo Build the Windows desktop tools with the repository's CMake configuration first.
  exit /b 1
)

if "%~1"=="" (
  echo Usage: %~nx0 recording.pk48 [another-recording.pk48 ...]
  echo You can also drag IQ recording files onto this .bat file.
  exit /b 2
)

:next
if "%~1"=="" goto done
if not exist "%~1" (
  echo ERROR: Input file not found: "%~1"
  set "FAILED=1"
  shift
  goto next
)

echo.
echo Exporting "%~1"
"%REPLAY%" "%~1" --mp4 "%~dpn1.mp4"
if errorlevel 1 (
  echo ERROR: Export failed for "%~1"
  set "FAILED=1"
) else (
  echo Saved "%~dpn1.mp4"
)
shift
goto next

:done
if defined FAILED exit /b 1
exit /b 0
