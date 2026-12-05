#!/usr/bin/env bash
# AI assistance: OpenAI Codex.
# Run from the checkout root. Optional arguments are forwarded to Gradle.
set -eu

mkdir -p build
fixture=$(mktemp -d build/sonar-sources-test.XXXXXX)
trap 'rm -f "$fixture/init.gradle" "$fixture/gradle.log"; rmdir "$fixture"' EXIT

cat > "$fixture/init.gradle" <<'GRADLE'
gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':app')
    app.tasks.named('sonarResolver').configure {
        androidSources.setFrom(app.layout.projectDirectory.file('build.gradle.kts'))
    }
    app.tasks.named('sonar').configure {
        // Keep the pre-analysis guard and suppress the scanner's network action.
        actions = actions.dropRight(1)
    }
}
GRADLE

if ./gradlew :app:sonar -I "$fixture/init.gradle" "$@" > "$fixture/gradle.log" 2>&1; then
    cat "$fixture/gradle.log"
    echo 'Sonar unexpectedly accepted build.gradle.kts as the only Android source.' >&2
    exit 1
fi

if ! grep -F 'SonarScanner resolved no Android application sources' "$fixture/gradle.log"; then
    cat "$fixture/gradle.log"
    exit 1
fi
