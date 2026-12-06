#!/bin/bash
# Reproduces the reported Flashback conflict and records the acceptance evidence.
#
#   FOREIGN=1 bash scripts/conflict-harness/run.sh [fixture] [remote-url]   # Flashback's FFmpeg first
#   FOREIGN=0 bash scripts/conflict-harness/run.sh [fixture] [remote-url]   # WaterMedia alone
#
# The first run fetches the foreign FFmpeg 8.1.2 packages from Maven Central into the harness directory; every
# other library comes from the repository build and the local Gradle/JavaCPP caches.
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT"
JAVA_HOME=${JAVA_HOME:-/c/Program Files/Java/jdk-21.0.10}
export PATH="$JAVA_HOME/bin:$PATH"
H=${HARNESS_DIR:-/tmp/wm-conflict-harness}
FOREIGN=${FOREIGN:-1}
VERSION=${VERSION:-3.0.5}
BINARIES_VERSION=${BINARIES_VERSION:-3.0.4}
PLATFORM=${PLATFORM:-windows-x86_64}
rm -rf "$H"
mkdir -p "$H/foreign" "$H/app" "$H/run" "$H/downloads"

C=$HOME/.gradle/caches/modules-2/files-2.1
MAVEN=https://repo1.maven.org/maven2/org/bytedeco
JAVACPP=$(find "$C/org.bytedeco/javacpp" -name "javacpp-1.5.14.jar" | head -1)
LOG4J_API=$(find "$C/org.apache.logging.log4j/log4j-api" -name "log4j-api-2.26.1.jar" | head -1)
fetch() {
    if [ ! -f "$H/downloads/$2" ]; then curl -fsSL -o "$H/downloads/$2" "$MAVEN/$1/$2"; fi
    echo "$H/downloads/$2"
}

FF812=${FF812:-}
# THE FOREIGN API JAR IS ALWAYS NEEDED TO COMPILE THE FOREIGN SIDE OF THE HARNESS; ONLY THE RUN MAY LEAVE IT OUT
FF812=${FF812:-$(fetch ffmpeg/8.1.2-1.5.14 ffmpeg-8.1.2-1.5.14.jar)}
if [ "$FOREIGN" = "1" ]; then
    # THE FOREIGN BINDINGS: THE FFMPEG 8.1.2 API JAR AND THE NATIVE PACKAGES ANOTHER MOD SHIPS UNRELOCATED
    NAT812=${NAT812:-$(fetch ffmpeg/8.1.2-1.5.14 ffmpeg-8.1.2-1.5.14-$PLATFORM.jar)}
    JAVACPP_NATIVE=${JAVACPP_NATIVE:-$(fetch javacpp/1.5.14 javacpp-1.5.14-$PLATFORM.jar)}
    (
        cd "$H/foreign"
        unzip -qo "$JAVACPP"
        unzip -qo "$FF812"
        unzip -qo "$NAT812"
        unzip -qo "$JAVACPP_NATIVE"
        jar cf "$H/foreign.jar" .
    )
fi

# THE HARNESS ITSELF, COMPILED AGAINST BOTH WORLDS
javac -nowarn -d "$H/app" -cp "$JAVACPP:${FF812:+$FF812:}$ROOT/build/libs/watermedia-$VERSION.jar:$LOG4J_API" \
    scripts/conflict-harness/Flashback812.java scripts/conflict-harness/ConflictHarness.java
cp scripts/conflict-harness/log4j2.xml "$H/app/"

# EVERY LIBRARY A MINECRAFT INSTANCE PROVIDES, MINUS THE DEVELOPMENT OUTPUT AND BOTH BYTEDECO STACKS, THEN THE
# FOREIGN JAR FIRST AND WATERMEDIA SECOND: THE ORDER THAT BREAKS A SINGLE CLASS PATH
python - "$ROOT" "$H" "$FOREIGN" "$VERSION" "$BINARIES_VERSION" <<'EOF'
import os, subprocess, sys
root, home, foreign, version, binaries = (sys.argv[1], sys.argv[2], sys.argv[3] == '1', sys.argv[4], sys.argv[5])
dump = os.path.join(root, 'build', 'test-classpath.txt')
if not os.path.isfile(dump):
    gradle = os.path.join(root, 'gradlew.bat' if os.name == 'nt' else 'gradlew')
    init = os.path.join(root, 'scripts', 'conflict-harness', 'printTestCp.gradle')
    subprocess.run([gradle, '-I', init, 'printTestCp', '--console=plain', '-q'], check=True, cwd=root)
entries = []
with open(dump, encoding='utf-8') as stream:
    for entry in stream.read().replace('\r', '').split(';'):
        entry = entry.strip().replace('\\', '/')
        if not entry:
            continue
        low = entry.lower()
        if any(skip in low for skip in ('build/classes', 'build/resources', 'binaries/libs', 'modloaders',
                                        'javacpp-1.5.14.jar', 'junit', 'opentest4j', 'apiguardian')):
            continue
        entries.append(entry)
root = root.replace('\\', '/')
home = home.replace('\\', '/')
classpath = [home + '/app']
if foreign:
    classpath.append(home + '/foreign.jar')
classpath += [root + '/build/libs/watermedia-' + version + '.jar',
              root + '/binaries/build/libs/watermedia_binaries-' + binaries + '.jar']
classpath += entries
with open(home + '/classpath.txt', 'w', encoding='utf-8') as stream:
    stream.write(';'.join(classpath))
print('classpath:', len(classpath), 'entries; foreign jar first:', foreign)
EOF

cp "${FIXTURE:-$ROOT/src/test/resources/mp4/fibonaccisongh264.mp4}" "$H/run/fixture.mp4"
cd "$H/run"
java --enable-native-access=ALL-UNNAMED -Dfile.encoding=UTF-8 -Dharness.foreign="$FOREIGN" \
    -cp "$(cat "$H/classpath.txt")" ConflictHarness "$@" 2>&1 | tee "$H/harness.log"
