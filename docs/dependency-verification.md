# Gradle dependency verification

<!-- AI assistance: OpenAI Codex drafted the verification workflow for #601. -->

`gradle/verification-metadata.xml` pins SHA-256 checksums for Gradle plugins, application and test
dependencies, their transitive dependencies, and dependency metadata (POM/module files).
Gradle automatically uses strict verification when this file exists, including in Android Studio
and the existing Linux CI jobs. Missing or different checksums fail dependency resolution.
No dependency versions or coverage thresholds are changed by enabling verification.

## Initial baseline provenance

The baseline was generated from this project's resolved dependency graph and reviewed for explicit
SHA-256 entries, with metadata verification enabled and no trusted-artifact exceptions. Cached
artifact hashes were checked against the baseline. Selected executable plugins and tools (AGP,
Google Services, KTFmt, Kotlin, JaCoCo and Sonar), plus Stripe, were independently downloaded from
Google Maven, Maven Central or the Gradle Plugin Portal and compared with the recorded hashes.
Windows, Linux and macOS AAPT2 artifacts and their POM were also checked against Google Maven.
The macOS `aapt2-9.3.0-15703166-osx.jar` was independently downloaded from
[Google Maven](https://dl.google.com/dl/android/maven2/com/android/tools/build/aapt2/9.3.0-15703166/aapt2-9.3.0-15703166-osx.jar)
on 14 December 2026. Its computed SHA-256
`1e35bc2ce18c3aae840be2a29659ce50d6043e907a44d98ee1cf375d044fa29c` matches the
repository's published `.sha256` file. The macOS CI job assembles both debug APKs in strict mode
without generating verification metadata, so native platform tools are exercised.
The Kotlin Android and Compose 2.3.0 plugin-marker POMs differ between Maven Central and the Gradle
Plugin Portal. Both repository versions were downloaded and compared: their coordinates, POM
packaging and single implementation dependency match, with no additional resolution directives.
Each of these two exact POM artifacts pins both reviewed hashes using `also-trust`; other artifacts
retain one checksum. This supports caches populated from either configured repository without
trusting an entire group, repository or artifact pattern.
These comparisons establish agreement with the repositories at baseline review time; they are
not a signature-based audit of every publisher or a vulnerability assessment.

## Updating dependencies

1. Make the intended version change in `gradle/libs.versions.toml` or the relevant build script.
2. From a trusted checkout, generate candidate entries:

   ```bash
   ./gradlew --write-verification-metadata sha256 help
   ```

   On Windows use `.\gradlew.bat` instead of `./gradlew`.
3. Run affected tasks with the same flag to discover dependencies resolved only during execution
   (for example AAPT2, lint, JaCoCo and compiler tools):

   ```bash
   ./gradlew --write-verification-metadata sha256 assemble check :app:assembleDebugAndroidTest :app:jacocoTestReport
   ```

   Include the normal Firebase/device test tasks when those dependencies change. Generate and
   review platform-specific entries on Windows, Linux and macOS, including each AAPT2 classifier.
   A successful `help` alone does not establish build completeness.
   Android Studio sync and source/Javadoc downloads can resolve additional detached dependencies.
   Validate IDE sync too; if it reports missing source artifacts, review and add checksums for
   those exact artifacts using the same process, rather than trusting every `*-sources.jar`.
4. Review the XML diff against the intended dependency graph and publisher/repository checksums.
   Check unexpected coordinates, versions, classifiers and any additional checksum for an existing
   artifact. Generation records downloaded bytes; it does **not** prove they are trustworthy.
   Independently verify important plugin/tool artifacts from their publishers before accepting
   the initial baseline or a replacement checksum. Preserve `<verify-metadata>true</verify-metadata>`.
5. Re-run the affected commands **without** `--write-verification-metadata` and with
   `--dependency-verification strict`. Run the existing Linux and macOS CI jobs before requesting
   review.
   Commit the reviewed metadata together with the version change and explain its provenance.

For a candidate that does not overwrite the baseline, append `--dry-run`; Gradle writes
`gradle/verification-metadata.dryrun.xml`. Task execution is skipped, so detached dependencies may
be absent. Do not commit the candidate file.

## Handling a verification failure

Read Gradle's dependency-verification report under `build/reports/dependency-verification/` and
identify the exact coordinate, artifact and repository. Investigate an unexpected checksum change
before downloading again or updating the baseline. For a legitimate new artifact, follow the
review process above. Do not disable verification, add broad trusted-artifact exceptions, or
regenerate checksums automatically in CI to make a build pass.

Checksums detect changes against the reviewed baseline; they do not audit dependency behavior or
replace vulnerability scanning. This Gradle mechanism does not cover npm packages, Android SDK
downloads, Robolectric's own runtime downloader, or the Gradle wrapper distribution.

Reference: [Gradle dependency verification](https://docs.gradle.org/current/userguide/securing_dependencies.html).
