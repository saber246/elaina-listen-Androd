@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 1

set "ANDROID_SDK=%ANDROID_HOME%"
if not exist "%ANDROID_SDK%\platform-tools\adb.exe" set "ANDROID_SDK=%ANDROID_SDK_ROOT%"
if not exist "%ANDROID_SDK%\platform-tools\adb.exe" set "ANDROID_SDK=%LOCALAPPDATA%\Android\Sdk"
set "PHONE_ADB=%ANDROID_SDK%\platform-tools\adb.exe"
set "APK_INSPECTOR=%ANDROID_SDK%\build-tools\36.0.0\aapt.exe"
set "PHONE_APK=%CD%\app\build\outputs\apk\debug\app-debug.apk"

if not exist "%PHONE_ADB%" (
    echo Android SDK Platform-Tools not found. Install them with Android Studio SDK Manager.
    goto :failed
)
if not exist "%APK_INSPECTOR%" (
    echo Android SDK Build-Tools 36.0.0 not found. Install them with Android Studio SDK Manager.
    goto :failed
)
set "ANDROID_HOME=%ANDROID_SDK%"
set "ANDROID_SDK_ROOT=%ANDROID_SDK%"
if defined JAVA_HOME if not exist "%JAVA_HOME%\bin\java.exe" set "JAVA_HOME="
if not defined JAVA_HOME if exist "%ProgramFiles%\Android\Android Studio\jbr\bin\java.exe" set "JAVA_HOME=%ProgramFiles%\Android\Android Studio\jbr"

:find_phone
set "PHONE_SERIAL="
for /f "delims=" %%S in ('call "%PHONE_ADB%" -d get-serialno 2^>nul') do set "PHONE_SERIAL=%%S"
if defined PHONE_SERIAL goto :check_phone
"%PHONE_ADB%" devices -l
echo Connect one phone by USB, unlock it, and allow USB debugging.
if /i "%~1"=="/nopause" goto :failed
choice /c RQ /n /m "Press R to retry or Q to quit. "
if errorlevel 2 goto :failed
goto :find_phone

:check_phone
"%PHONE_ADB%" -s "%PHONE_SERIAL%" shell getprop ro.product.cpu.abilist | findstr.exe /c:"arm64-v8a" >nul
if errorlevel 1 (
    echo Could not confirm ARM64 support on the connected phone.
    goto :failed
)
echo Installing elaina listen on:
"%PHONE_ADB%" -s "%PHONE_SERIAL%" shell getprop ro.product.model

echo Building the current project's ARM64 debug APK...
call "%CD%\gradlew.bat" :app:assembleDebug -PelainaAbi=arm64-v8a --console=plain
if errorlevel 1 goto :failed

"%APK_INSPECTOR%" dump badging "%PHONE_APK%" | findstr.exe /b /c:"native-code: 'arm64-v8a'" >nul
if errorlevel 1 (
    echo Could not verify that the built APK contains ARM64 libraries.
    goto :failed
)

echo Installing the APK. If your phone asks for USB installation approval, allow it.
"%PHONE_ADB%" -s "%PHONE_SERIAL%" install -r "%PHONE_APK%"
if errorlevel 1 goto :failed

echo Installation complete.
"%PHONE_ADB%" -s "%PHONE_SERIAL%" shell dumpsys package com.elainalisten | findstr.exe /c:"versionName="
popd
if /i not "%~1"=="/nopause" pause
exit /b 0

:failed
echo Installation stopped. See the message above.
popd
if /i not "%~1"=="/nopause" pause
exit /b 1
