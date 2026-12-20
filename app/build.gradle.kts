import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Properties
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
}

layout.buildDirectory.set(
  file("${System.getProperty("user.home")}/.cache/workout-tracker-android-build/app")
)

abstract class ReleaseStampSource : ValueSource<String, ValueSourceParameters.None> {
  override fun obtain(): String {
    val nowMs = System.currentTimeMillis()
    val code = (nowMs / 10_000L).toInt()
    val name = Instant.ofEpochMilli(nowMs)
      .atZone(ZoneId.systemDefault())
      .format(DateTimeFormatter.ofPattern("yyyy.MM.dd-HHmm", Locale.US))
    return "$code|$name"
  }
}

val releaseStamp = providers.of(ReleaseStampSource::class) {}
val githubReleaseRepo = providers.gradleProperty("githubReleaseRepo").orElse("").map { it.trim() }

val keystoreProps = Properties().apply {
  val f = rootProject.file("keystore.properties")
  if (f.exists()) {
    f.inputStream().use { load(it) }
  }
}

android {
  namespace = "com.cyril.workouttracker"
  compileSdk {
    version = release(37) {
      minorApiLevel = 0
    }
  }
  defaultConfig {
    applicationId = "com.workouttracker.clean"
    minSdk = 28
    targetSdk = 37
    versionCode = 4
    versionName = "1.2"
    resValue("string", "github_release_repo", githubReleaseRepo.get())
  }

  signingConfigs {
    if (keystoreProps.getProperty("storeFile") != null) {
      create("friendsRelease") {
        storeFile = file(keystoreProps.getProperty("storeFile"))
        storePassword = keystoreProps.getProperty("storePassword")
        keyAlias = keystoreProps.getProperty("keyAlias")
        keyPassword = keystoreProps.getProperty("keyPassword")
      }
    }
  }

  buildTypes {
    release {
      isMinifyEnabled = true
      isShrinkResources = true
      signingConfig = signingConfigs.findByName("friendsRelease") ?: signingConfigs.getByName("debug")
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
  buildFeatures {
    compose = true
    aidl = false
    buildConfig = false
    resValues = true
    shaders = false
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
  }
}

androidComponents {
  onVariants(selector().withBuildType("release")) { variant ->
    variant.outputs.forEach { output ->
      output.versionCode.set(releaseStamp.map { it.substringBefore('|').toInt() })
      output.versionName.set(releaseStamp.map { it.substringAfter('|') })
    }
  }
}

kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_17)
  }
}

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)

  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.material3)

  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)

  testImplementation(libs.junit)
}
