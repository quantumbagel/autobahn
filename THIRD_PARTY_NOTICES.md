<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Third-party notices

Autobahn's own code is GPL-3.0-or-later ([LICENSE](LICENSE)). This is an inventory of everything else that is built into it
or used to build it. Versions come from [gradle/libs.versions.toml](gradle/libs.versions.toml), each module's
`build.gradle.kts` and Gradle's resolved dependency trees. Those were checked 2026-12-19, and for the release APK again 2026-12-30, with
`./gradlew --offline <module>:dependencies` on the release runtime and test classpaths of `:app` and `:windows`, which
together pull in everything the other modules do.

## In the app

**Settings → About → Licenses** has everything in the release APK: whose it is, and the whole text of its license. It reads
[index.txt](app/src/main/assets/licenses/index.txt), which names each library. `tools/release.py --verify`, which
[tools/check.sh](tools/check.sh) runs, compares it with the list the Android Gradle Plugin writes when it builds the release
(`app/build/outputs/sdk-dependencies/release/sdkDependencies.txt`). It fails on a library without a license, on one that is gone and on a missing text.
It can't tell whether the license is the right one: read it before you add a library.

Where the texts come from, read 2026-12-30:

| File | Source |
| --- | --- |
| `GPL-3.0.txt` | Our own [LICENSE](LICENSE). The check compares the two |
| `Apache-2.0.txt` | [apache.org](https://www.apache.org/licenses/LICENSE-2.0.txt). The same file as in the repositories of Kotlin 2.4.21, JSpecify 1.0.0 and Guava 26.0. 43 of the 56 AndroidX libraries carry the same terms in `META-INF`; the others name the license in their POM |
| `ThreeTen-BSD.txt`, `Boost-1.0.txt` | [license/third_party](https://github.com/JetBrains/kotlin/tree/v2.4.21/license) of Kotlin 2.4.21, whose README says which parts of the standard library they cover |
| `Shizuku-MIT.txt` | [LICENSE](https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE) of the Shizuku API, unchanged there since 2021. Its libraries carry none, and their POMs say MIT and point to it |

No library has a `NOTICE` file in it. The page has the lines of the `NOTICE` files in the repositories of Kotlin 2.4.21, kotlinx.coroutines 1.11.0 and
kotlinx.serialization 1.13.0, the copyright line of the license of JetBrains Annotations 23.0.0, and for the others that of their source files.

**Code inside the libraries:** Compose Runtime has a copy of kotlinx.collections.immutable, and AndroidX Emoji2 one of FlatBuffers, both Apache-2.0. The only
native library is `libandroidx.graphics.path.so`, from AndroidX Graphics Path, Apache-2.0. The App windows companion runs from the same APK and brings nothing of its own.

## Runtime dependencies (shipped in an APK or AAR)

| Component                                                                                                                                             | Version         | License    | Used by                                                                 |
| ----------------------------------------------------------------------------------------------------------------------------------------------------- | --------------- | ---------- | ----------------------------------------------------------------------- |
| Kotlin standard library                                                                                                                               | 2.4.21          | Apache-2.0 | every module                                                            |
| kotlinx.coroutines (`core`; `android` in `:car` and `:windows`)                                                                                       | 1.11.0          | Apache-2.0 | `:core :vehicle :link :headunit-sim :assistant :car :windows`, the apps |
| kotlinx.serialization (`json`, and `core` with it)                                                                                                    | 1.13.0          | Apache-2.0 | `:core :vehicle :assistant :labs`, and `:app` (profile files)           |
| AndroidX Core and Core KTX                                                                                                                            | 1.19.1          | Apache-2.0 | `:app :car :assistant-android :windows :probe :labs`                    |
| AndroidX Activity (Compose, KTX; pinned in `:windows` and `:assistant-android`)                                                                       | 1.13.0          | Apache-2.0 | `:app :car :assistant-android :windows`                                 |
| AndroidX Lifecycle (runtime Compose and its dependencies)                                                                                             | 2.11.1          | Apache-2.0 | `:app :car :assistant-android :windows`                                 |
| Jetpack Compose (BOM, UI, Foundation, Runtime, Animation, Material 3 and their dependencies)                                                          | BOM 2026.09.00  | Apache-2.0 | `:app :car :assistant-android :windows`                                 |
| AndroidX Media (`MediaBrowserCompat`, `MediaBrowserServiceCompat`)                                                                                    | 1.7.1           | Apache-2.0 | `:assistant-android :probe :labs`                                       |
| Other AndroidX libraries pulled in transitively (Collection pinned at 1.6.0, Annotation, Startup, Profile Installer, Window, Savedstate, and similar) | as resolved     | Apache-2.0 | the Android modules                                                     |
| JetBrains Annotations                                                                                                                                 | 23.0.0 in the app | Apache-2.0 | transitive, via Kotlin and kotlinx                                      |
| JSpecify annotations                                                                                                                                  | 1.0.0           | Apache-2.0 | transitive, via AndroidX                                                |
| Guava `listenablefuture` (the stub artifact only)                                                                                                     | 1.0             | Apache-2.0 | transitive, via AndroidX                                                |
| Shizuku API (`dev.rikka.shizuku:api` and `:provider`, and with them `:aidl` and `:shared`)                                                            | 13.1.5          | MIT        | `:windows` (starting the App windows companion on the phone)            |

The Shizuku API's license was read from the four artifacts' POM files in the Gradle cache
(`~/.gradle/caches/modules-2/files-2.1/dev.rikka.shizuku/{api,provider,aidl,shared}/13.1.5/*/*.pom`, checked
2026-12-20): each says `<license><name>MIT License</name><url>https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE</url>`.
Shizuku asks for `androidx.annotation` 1.3.0; the build resolves and pins 1.10.0 (Apache-2.0).

`:headunit-sim` adds no third-party library of its own and is only in debug builds and tests.

## Test-only dependencies (never shipped)

| Component                                                             | Version      | License                    | Used by                                                                         |
| --------------------------------------------------------------------- | ------------ | -------------------------- | ------------------------------------------------------------------------------- |
| JUnit 4                                                               | 4.13.2       | Eclipse Public License 1.0 | every module with tests                                                         |
| Hamcrest Core (a dependency of JUnit 4)                               | 1.3          | BSD 3-Clause               | every module with tests                                                         |
| kotlinx.coroutines test                                               | 1.11.0       | Apache-2.0                 | JVM and Android unit tests                                                      |
| AndroidX Test: runner, ext-junit and their AndroidX Test dependencies | 1.7.0, 1.3.0 | Apache-2.0                 | `:app`, `:car`, `:assistant-android`, `:windows` and `:labs` instrumented tests |

## Build tools (used to build, not shipped)

| Component                                                           | Version | License    | Notes                                                                                                                  |
| ------------------------------------------------------------------- | ------- | ---------- | ---------------------------------------------------------------------------------------------------------------------- |
| Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/`)        | 9.7.1   | Apache-2.0 | Copied from Gradle and committed unchanged; it downloads the Gradle distribution named in `gradle-wrapper.properties`. |
| Android Gradle Plugin                                               | 9.3.3   | Apache-2.0 | Fetched at build time, not committed.                                                                                  |
| Kotlin Gradle plugin, Compose compiler plugin, serialization plugin | 2.4.21  | Apache-2.0 | Fetched at build time, not committed. The serialization plugin is also applied in `:app` since the profile export.     |

The Android SDK (platform 37, build-tools 37.0.0) is installed separately under Google's license terms and isn't
redistributed here.

## Fonts and other assets

**We bundle no fonts, pictures or sounds of others.** Text uses the system's typefaces. Built-in backgrounds are drawn by code,
and a wallpaper is a picture the user picks at run time; it's stored privately and never bundled.

This was checked 2026-12-19, and again after backgrounds and wallpapers were added, by listing every tracked
resource directory: `app/src/main/res`, `app/src/debug/res`, `assistant-android/src/main/res`, `car/src/main/res`,
`car/src/debug/res`, `windows/src/main/res` and `probe/src/main/res`. They hold only XML: vector drawables (the icons and the
launcher icon), string and theme values, and backup and accessory rules. There is no `font`, `raw` or bitmap
resource directory (the only `mipmap` directory is `mipmap-anydpi`, an XML adaptive icon), and no `.ttf`, `.otf`, `.webp`,
`.mp3` or `.ogg` file is tracked. `app/src/main/assets` has the license texts and nothing else.

The release APK was listed 2026-12-30. What isn't ours in it comes with the libraries above: 16 small PNGs of AndroidX Core
for notifications, the native library, and Kotlin's own metadata.

The tracked binaries are `gradle/wrapper/gradle-wrapper.jar` and one evidence screenshot,
`docs/evidence/app/emulator-api37-20261219/home-own-tiles.png`. It shows Autobahn's own Home and tiles and isn't part of any
build. The two AIDL files in `:windows` are Autobahn's own source.

- The icons are vector drawables made for Autobahn.
- Test fixtures (screen documents, signal timelines, the assistant's corpus) are synthetic and written for Autobahn.

## Data from services

Autobahn bundles none of this. The app fetches it when the user asks about the weather or looks for places, and names the sources on the card and in Settings, About.

- **Weather data by [Open-Meteo.com](https://open-meteo.com/)**, under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/) ([licence](https://open-meteo.com/en/licence)). Autobahn rounds it and sums it up
  in a sentence.
- Names of towns by [GeoNames](https://www.geonames.org/), through Open-Meteo, also under CC BY 4.0.
- Weather warnings by the [US National Weather Service](https://www.weather.gov/documentation/services-web-api), free for any use.
- **Places from [OpenStreetMap](https://www.openstreetmap.org/copyright)**, © OpenStreetMap contributors, under the [Open Database License](https://opendatacommons.org/licenses/odbl/). They come as map tiles of
  [OpenFreeMap](https://openfreemap.org/) in the schema of [OpenMapTiles](https://www.openmaptiles.org/) (© OpenMapTiles), and their opening hours through [Overpass by Private.coffee](https://overpass.private.coffee/).

## Code from other projects

None. The car-link protocol's ids and field numbers come from public projects, listed in
[link/PROVENANCE.md](link/PROVENANCE.md) and [car/PROVENANCE.md](car/PROVENANCE.md). Most are in aasdk, Copyright (C) 2018 f1x.studio (Michal Szwaj),
GPL-3.0-or-later. [Some aren't cleared](link/PROVENANCE.md#open-items).
