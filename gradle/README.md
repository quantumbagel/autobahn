<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Gradle build inputs

This directory pins what the build uses. It is checked in, unlike the local `.gradle/` cache.

- [libs.versions.toml](libs.versions.toml) is the version catalog. `[versions]` holds shared version numbers;
  `[libraries]` and `[plugins]` define the aliases used as `libs.…` and `libs.plugins.…` in module build files.
- [wrapper/](wrapper/) contains the Gradle wrapper JAR and [properties](wrapper/gradle-wrapper.properties). The
  properties select the Gradle distribution and pin its SHA-256 checksum. The root [gradlew](../gradlew) and
  [gradlew.bat](../gradlew.bat) scripts launch the wrapper, so you don't need a system Gradle installation.

To add a dependency, check the catalog for an existing alias first. Declare the dependency in the consuming module's
`build.gradle.kts`, not in the wrapper. [settings.gradle.kts](../settings.gradle.kts) controls repositories and module
inclusion. Check the [license and notice requirements](../CONTRIBUTING.md#using-other-projects) before adding a library.

See [prerequisites](../README.md#prerequisites) for the JDK and SDK and [tools](../tools/README.md) for verification.
