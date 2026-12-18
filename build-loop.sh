#!/bin/bash
export JAVA_HOME=~/workspace/tools/jdk ANDROID_HOME=~/workspace/tools/android-sdk ANDROID_SDK_ROOT=~/workspace/tools/android-sdk GRADLE_USER_HOME=~/.gradle GRADLE_OPTS="-Xmx1g"
cd ~/workspace/qin-tube
for i in 1 2 3 4 5 6; do
  echo "=== ATTEMPT $i $(date +%T) ===" >> build-loop.log
  ~/workspace/tools/gradle/bin/gradle --no-daemon assembleDebug >> build-loop.log 2>&1
  rc=$?
  echo "=== ATTEMPT $i EXIT=$rc ===" >> build-loop.log
  if [ $rc -eq 0 ]; then echo SUCCESS; break; fi
  if grep -q "^e: " build-loop.log; then echo KOTLIN_ERRORS; break; fi
  sleep 5
done
ls -lh app/build/outputs/apk/debug/ 2>/dev/null
