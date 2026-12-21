#!/usr/bin/env bash
# Usage: ./scan.sh <app|web|mobile|all> [url] [extra options]
#   ./scan.sh app                         check only the build in ./app
#   ./scan.sh web                         check only the desktop website
#   ./scan.sh mobile                      check only the mobile website
#   ./scan.sh device                      install and run the app on an emulator/phone (needs Android SDK)
#   ./scan.sh all https://www.snapdeal.com --max-pages 3
# Uses Maven if installed; otherwise compiles with javac against the jars in ~/.m2
# (run "Reload Maven project" in IntelliJ once so those jars are downloaded). Needs JDK 17+.
set -euo pipefail
cd "$(dirname "$0")"

section="${1:-all}"
[ $# -gt 0 ] && shift
case "$section" in
  app|web|mobile|device) only=(--only "$section") ;;
  all) only=() ;;
  *) echo "First argument must be app, web, mobile, device or all (got '$section')" >&2; exit 2 ;;
esac

if command -v mvn >/dev/null 2>&1; then
  JAR=target/ai-website-health-api-monitoring-agent-1.0-SNAPSHOT.jar
  mvn -q -B -DskipTests package
  exec java -jar "$JAR" "$@" ${only[@]+"${only[@]}"}
fi

M2="$HOME/.m2/repository"
LIBS=(
  org/jsoup/jsoup/1.17.2/jsoup-1.17.2.jar
  com/fasterxml/jackson/core/jackson-databind/2.17.2/jackson-databind-2.17.2.jar
  com/fasterxml/jackson/core/jackson-annotations/2.17.2/jackson-annotations-2.17.2.jar
  com/fasterxml/jackson/core/jackson-core/2.17.2/jackson-core-2.17.2.jar
  net/dongliu/apk-parser/2.6.10/apk-parser-2.6.10.jar
  com/microsoft/playwright/playwright/1.48.0/playwright-1.48.0.jar
  com/microsoft/playwright/driver/1.48.0/driver-1.48.0.jar
  com/microsoft/playwright/driver-bundle/1.48.0/driver-bundle-1.48.0.jar
  com/google/code/gson/gson/2.11.0/gson-2.11.0.jar
  com/google/errorprone/error_prone_annotations/2.27.0/error_prone_annotations-2.27.0.jar
  org/opentest4j/opentest4j/1.3.0/opentest4j-1.3.0.jar
)
CP=""
for l in "${LIBS[@]}"; do
  [ -f "$M2/$l" ] || { echo "Missing $M2/$l. Reload the Maven project in IntelliJ, or install Maven." >&2; exit 2; }
  CP="$CP:$M2/$l"
done

mkdir -p target/classes
javac -d target/classes -cp "${CP#:}" $(find src/main/java -name '*.java')
cp -R src/main/resources/. target/classes/
exec java -cp "target/classes$CP" org.example.Main "$@" ${only[@]+"${only[@]}"}
