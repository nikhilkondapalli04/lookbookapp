@echo off
setlocal
cd /d "%~dp0" || exit /b 1
if not exist "build" mkdir "build"
set "LOG=build\release-check.log"
set "REPORT=build\isolated-app\reports\lint-results-release.txt"
echo Checking Lookbook. The first run can take several minutes.
echo Build output goes to %CD%\%LOG%
call gradlew.bat --no-daemon -PisolatedBuild=true --console=plain testDebugUnitTest testReleaseUnitTest lintRelease assembleDebug bundleRelease > "%LOG%" 2>&1
set "RC=%ERRORLEVEL%"
type "%LOG%"
if not "%RC%"=="0" goto done
if not exist "%REPORT%" goto missing
echo.
echo Release lint:
findstr /i /c:"errors," /c:"No issues found" "%REPORT%"
findstr /i /c:"Warning:" /c:"Error:" "%REPORT%" >nul
if not errorlevel 1 goto issues
echo No lint findings in the release text report.
goto done
:issues
echo Review %REPORT% before pushing.
set "RC=2"
goto done
:missing
echo Missing lint report. Check the build output.
set "RC=3"
:done
echo.
echo Full log at %CD%\%LOG%
if /i not "%~1"=="--no-pause" pause
exit /b %RC%
