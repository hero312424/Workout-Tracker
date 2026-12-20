plugins {
  alias(libs.plugins.android.application) apply false
  alias(libs.plugins.compose.compiler) apply false
  alias(libs.plugins.kotlin.serialization) apply false
}

layout.buildDirectory.set(
  file("${System.getProperty("user.home")}/.cache/workout-tracker-android-build/root")
)
