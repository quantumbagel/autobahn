<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Gradle's files

This folder pins what the build uses. [libs.versions.toml](libs.versions.toml) has the version of every library and
plugin. [wrapper/](wrapper/) has the Gradle wrapper, with the Gradle version and its checksum, so you don't need to
install Gradle.

To add a library, see if the catalog already has it. If it doesn't, add it there and use its `libs.…` name in the
`build.gradle.kts` of the module that needs it. Read the [rules for other people's code](../CONTRIBUTING.md) first: we
need a license we can name, and the release check fails if the app's list of licenses misses one.

What you need to build is in the [README](../README.md#prerequisites).
