@echo off
set "JAVA_HOME=C:\Program Files\Microsoft\jdk-17.0.8.7-hotspot"
set "ANDROID_HOME=G:\AndroidDev\sdk"
set "ANDROID_SDK_ROOT=G:\AndroidDev\sdk"
set "ANDROID_USER_HOME=G:\AndroidDev\android-user"
set "GRADLE_USER_HOME=G:\AndroidDev\gradle-home"
set "TEMP=G:\AndroidDev\tmp"
set "TMP=G:\AndroidDev\tmp"
set "JAVA_TOOL_OPTIONS=-Duser.home=G:\AndroidDev\home -Djava.io.tmpdir=G:\AndroidDev\tmp -Dfile.encoding=UTF-8"
if not exist "G:\AndroidDev\home" mkdir "G:\AndroidDev\home"
if not exist "G:\AndroidDev\tmp" mkdir "G:\AndroidDev\tmp"
call "G:\AndroidDev\gradle-8.11.1\bin\gradle.bat" -p "%~dp0." %*
