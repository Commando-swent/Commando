import org.gradle.api.tasks.testing.TestDescriptor
import org.gradle.api.tasks.testing.TestListener
import org.gradle.api.tasks.testing.TestResult
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.sonarqube.gradle.ResolutionSerializer
import org.sonarqube.gradle.SonarTask

plugins {
  alias(libs.plugins.androidApplication)
  alias(libs.plugins.kotlinCompose)
  alias(libs.plugins.ktfmt)
  alias(libs.plugins.sonar)
  id("jacoco")
  id("com.google.gms.google-services")
}

android {
  namespace = "com.commando.app"
  compileSdk = 37

  defaultConfig {
    applicationId = "com.android.sample"
    minSdk = 28
    // Retain the tested runtime target; upgrade/acceptance rationale: docs/android-target-sdk.md.
    targetSdk = 34
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    vectorDrawables { useSupportLibrary = true }
  }

  // CI signs the debug APK with the team keystore whose SHA-1 is registered in Firebase,
  // so Google Sign-In works on the published APK. Local builds keep each developer's key.
  signingConfigs {
    getByName("debug") { System.getenv("CI_KEYSTORE_PATH")?.let { storeFile = file(it) } }
  }

  buildTypes {
    release {
      // AI assistance: OpenAI Codex enabled release obfuscation for Sonar rule kotlin:S7204.
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(
          getDefaultProguardFile("proguard-android-optimize.txt"),
          "proguard-rules.pro",
      )
    }

    debug {
      enableUnitTestCoverage = true
      enableAndroidTestCoverage = true
    }

    // The local APK installs alongside the regular app and uses only Firebase emulators.
    create("local") {
      initWith(getByName("debug"))
      applicationIdSuffix = ".local"
      matchingFallbacks += "debug"
      enableUnitTestCoverage = false
      enableAndroidTestCoverage = false
    }
  }

  testCoverage { jacocoVersion = "0.8.11" }

  buildFeatures { compose = true }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }

  packaging { resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" } }

  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      isReturnDefaultValues = true
    }
  }

  // Robolectric needs to be run only in debug. But its tests are placed in the shared source set
  // (test)
  // The next lines transfers the src/test/* from shared to the testDebug one
  //
  // This prevent errors from occurring during unit tests
  sourceSets.getByName("testDebug") {
    val test = sourceSets.getByName("test")

    java.directories.clear()
    java.directories.addAll(test.java.directories)
    res.directories.clear()
    res.directories.addAll(test.res.directories)
    resources.directories.clear()
    resources.directories.addAll(test.resources.directories)
    // Fixtures shared with the device tests (androidTest).
    kotlin.directories.add(file("src/sharedTest/java").path)
  }

  sourceSets.getByName("androidTest") { kotlin.directories.add(file("src/sharedTest/java").path) }

  sourceSets.getByName("test") {
    java.directories.clear()
    res.directories.clear()
    resources.directories.clear()
  }
}

// Firebase Functions can use a legacy push token when Firebase Instance ID is installed.
// The emulator APK needs only Firebase Auth tokens and must avoid remote push registration.
configurations
    .matching { it.name == "localRuntimeClasspath" }
    .configureEach { exclude(group = "com.google.firebase", module = "firebase-iid") }

// With AGP 9+ the JVM target is set outside the Android block.
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }

sonar {
  properties {
    property("sonar.projectKey", "Commando-swent_Commando")
    property("sonar.projectName", "Commando")
    property("sonar.organization", "commando-swent")
    property("sonar.host.url", "https://sonarcloud.io")

    // Resolve LCOV paths from the checkout and keep the scanner's Android sources.
    property("sonar.projectBaseDir", rootProject.projectDir)
    val androidSources = properties["sonar.sources"]
    check(
        androidSources is Collection<*> &&
            androidSources.isNotEmpty() &&
            androidSources.all { it is File }
    ) {
      "Expected SonarScanner to compute a non-empty collection of Android source paths as File objects."
    }
    property("sonar.sources", androidSources + rootProject.file("functions/src"))
    property("sonar.javascript.lcov.reportPaths", "functions-lcov.info")
    property("sonar.exclusions", "app/src/**/*.png,app/src/**/*.webp")

    // Previews are IDE-only fixtures compiled in debug, not release application code.
    property(
        "sonar.coverage.exclusions",
        "app/src/debug/java/**/MainActivityPreviews.kt,app/src/debug/java/**/CheckoutPreviews.kt",
    )

    property(
        "sonar.junit.reportPaths",
        "${project.layout.buildDirectory.get()}/test-results/testDebugUnitTest/",
    )

    property(
        "sonar.androidLint.reportPaths",
        "${project.layout.buildDirectory.get()}/reports/lint-results-debug.xml",
    )

    property(
        "sonar.coverage.jacoco.xmlReportPaths",
        "${project.layout.buildDirectory.get()}/reports/jacoco/jacocoTestReport/jacocoTestReport.xml",
    )
  }
}

tasks.withType<SonarTask>().configureEach {
  val productionRoot = layout.projectDirectory.dir("src/main").asFile
  doFirst {
    val scanner = this as SonarTask
    val scannerProperties = scanner.getProperties().get()
    if (scannerProperties.isEmpty() || scannerProperties["sonar.skip"] == "true") return@doFirst

    // With AGP 9, SonarScanner adds Android sources from these resolver outputs during analysis.
    val hasApplicationSource =
        scanner.resolverFiles
            .asSequence()
            .mapNotNull { ResolutionSerializer.read(it).orElse(null) }
            .filter { it.isRootProject }
            .flatMap { it.androidSources.orEmpty().asSequence() }
            .map(::File)
            .filter { it.toPath().normalize().startsWith(productionRoot.toPath()) }
            .any { root ->
              root.walkTopDown().any {
                it.isFile && (it.extension == "kt" || it.extension == "java")
              }
            }
    check(hasApplicationSource) {
      "SonarScanner resolved no Android application sources (.kt or .java) under app/src/main."
    }
  }
}

// When a library is used both by robolectric and connected tests, use this function
fun DependencyHandlerScope.globalTestImplementation(dep: Any) {
  androidTestImplementation(dep)
  testImplementation(dep)
}

// Espresso-contrib's legacy protobuf shadows Firestore's runtime in the instrumentation APK.
configurations.named("androidTestImplementation") {
  exclude(group = "com.google.protobuf", module = "protobuf-lite")
}

dependencies {
  val composeBom = platform(libs.compose.bom)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.appcompat)
  implementation(libs.material)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)

  // Firebase
  implementation(platform(libs.firebase.bom))
  implementation(libs.firebase.auth)
  implementation(libs.firebase.functions)
  implementation(libs.firebase.firestore)
  implementation(libs.stripe.android)

  // Authentication and coroutines
  implementation(libs.androidx.credentials)
  implementation(libs.androidx.credentials.play.services.auth)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.coroutines.play.services)
  implementation(libs.googleid)

  // ------------- Jetpack Compose ------------------
  implementation(composeBom)
  implementation(libs.compose.ui)
  implementation(libs.compose.ui.graphics)
  // Material Design 3
  implementation(libs.compose.material3)
  // Integration with activities
  implementation(libs.compose.activity)
  // Integration with ViewModels
  implementation(libs.compose.viewmodel)
  implementation(libs.compose.navigation)
  // Product images
  implementation(libs.coil.compose)
  implementation(libs.coil.network.okhttp)
  // Android Studio Preview support
  implementation(libs.compose.preview)

  debugImplementation(libs.compose.tooling)
  debugImplementation(libs.compose.test.manifest)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.mockk)
  // ---------- Robolectric ----------
  testImplementation(libs.robolectric)

  globalTestImplementation(composeBom)
  globalTestImplementation(libs.androidx.junit)
  globalTestImplementation(libs.androidx.espresso.core)
  // UI Tests
  globalTestImplementation(libs.compose.test.junit)
  // --------- Kaspresso test framework ----------
  globalTestImplementation(libs.kaspresso)
  globalTestImplementation(libs.kaspresso.compose)
}

// AI assistance: OpenAI Codex. Match suites by their stable package suffix across namespace moves.
val firebaseEmulatorTestPatterns =
    mapOf(
        "auth" to "*.emulator.auth.*",
        "firestoreAdapter" to "*.emulator.firestore.adapter.*",
        "firestoreSecurity" to "*.emulator.firestore.security.*",
    )
val firebaseEmulatorProfile = providers.gradleProperty("firebaseEmulatorProfile").orNull

tasks.withType<Test> {
  // Resolve Android runtime jars from Maven Central's canonical endpoint.
  systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
  testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }

  // Configure Jacoco for each tests
  configure<JacocoTaskExtension> {
    isIncludeNoLocationClasses = true
    excludes = listOf("jdk.internal.*")
  }

  if (firebaseEmulatorProfile == null) {
    filter { firebaseEmulatorTestPatterns.values.forEach { excludeTestsMatching(it) } }
  } else if (name == "testDebugUnitTest") {
    filter {
      val testPattern =
          firebaseEmulatorTestPatterns[firebaseEmulatorProfile]
              ?: throw GradleException(
                  "Unknown Firebase emulator profile '$firebaseEmulatorProfile'. " +
                      "Expected one of: ${firebaseEmulatorTestPatterns.keys.joinToString()}"
              )
      includeTestsMatching(testPattern)
      isFailOnNoMatchingTests = true
    }
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }

    addTestListener(
        object : TestListener {
          override fun beforeSuite(suite: TestDescriptor) = Unit

          override fun afterSuite(suite: TestDescriptor, result: TestResult) {
            if (suite.parent == null && result.skippedTestCount > 0) {
              throw GradleException(
                  "Firebase emulator profile '$firebaseEmulatorProfile' skipped " +
                      "${result.skippedTestCount} test(s)"
              )
            }
          }

          override fun beforeTest(testDescriptor: TestDescriptor) = Unit

          override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) = Unit
        }
    )
  }
}

tasks.register("jacocoTestReport", JacocoReport::class) {
  group = "verification"
  description = "Generates combined JVM, Firebase emulator and Android test coverage reports."
  dependsOn("testDebugUnitTest")
  mustRunAfter("testDebugUnitTest", "connectedDebugAndroidTest")

  reports {
    xml.required = true
    html.required = true
  }

  val fileFilter =
      listOf(
          "**/R.class",
          "**/R$*.class",
          "**/BuildConfig.*",
          "**/Manifest*.*",
          "**/*Test*.*",
          "android/**/*.*",
      )

  val debugTree =
      fileTree(
          "${project.layout.buildDirectory.get()}/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes"
      ) {
        exclude(fileFilter)
      }

  val mainSrc = "${project.layout.projectDirectory}/src/main/java"
  sourceDirectories.setFrom(files(mainSrc))
  classDirectories.setFrom(files(debugTree))
  executionData.setFrom(
      fileTree(project.layout.buildDirectory.get()) {
        include("outputs/unit_test_code_coverage/debugUnitTest/testDebugUnitTest.exec")
        // Written by scripts/ci/run-firebase-emulator-tests.sh, one file per emulator profile
        include("jacoco/firebaseEmulator/*.exec")
        include("outputs/code_coverage/debugAndroidTest/connected/*/coverage.ec")
      }
  )
}
