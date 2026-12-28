pluginManagement {
    includeBuild("gradle/build-logic")
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven(url = "https://www.jitpack.io")
    }
}

// AM (ADAPTIVE_TIMELINE) -->
// Build the mpv library from the fork next to this checkout instead of
// resolving a published artifact. The fork carries the demuxer and decoder
// patches the adaptive timeline needs, so the two have to move together; going
// through mavenLocal meant publishing by hand after every library change and
// gave no error at all when that step was forgotten - the build just used the
// last artifact published.
//
// This used to be guarded on the fork existing and fall back to the published
// library when it did not. That fallback was silent, and a build that quietly
// links a different mpv than the one you just patched is worse than no build:
// it produces an APK that looks right and tests nothing. It fails now instead.
//
// There is deliberately no opt-out. vidi.mpvFork=published used to exist and
// resolved the version catalog's mpv-lib entry, which is
// io.github.secozzi:mpv-android-lib - UPSTREAM's library, carrying none of the
// demuxer or decoder patches. An APK built that way compiles, installs, runs,
// and silently has no adaptive timeline in it, which is the exact failure the
// rest of this block exists to prevent, reached through the back door.
//
// Restoring an artifact path means publishing the fork and pointing the catalog
// at the fork's own coordinates, not reusing upstream's. Until that exists the
// flag errors rather than quietly building the wrong library, so a stale
// gradle.properties line cannot resurrect it.
val mpvLibraryBuild = file("../mpv-android-vidi")
when {
    providers.gradleProperty("vidi.mpvFork").orNull != null ->
        error(
            "vidi.mpvFork is no longer supported: it resolved the upstream library, " +
                "which has none of the patches this app needs. Remove it and build " +
                "from the fork checkout at ${mpvLibraryBuild.absolutePath}.",
        )

    !mpvLibraryBuild.resolve("lib/build.gradle.kts").isFile ->
        error(
            "mpv fork not found at ${mpvLibraryBuild.absolutePath}. Clone " +
                "SoAboveSoBelow/mpv-android-vidi next to this checkout and run " +
                "buildscripts/buildall.sh --arch arm64 mpv-android there.",
        )

    !mpvLibraryBuild.resolve("lib/src/main/libs/arm64-v8a/libmpv.so").isFile ->
        error(
            "mpv fork at ${mpvLibraryBuild.absolutePath} has no built libraries. Run " +
                "buildscripts/buildall.sh --arch arm64 mpv-android there first.",
        )

    else -> includeBuild(mpvLibraryBuild) {
        dependencySubstitution {
            substitute(module("io.github.secozzi:mpv-android-lib")).using(project(":lib"))
        }
    }
}
// <-- AM (ADAPTIVE_TIMELINE)

dependencyResolutionManagement {
    versionCatalogs {
        create("mihonx") {
            from(files("gradle/mihon.versions.toml"))
        }
        // AY -->
        create("aniyomilibs") {
            from(files("gradle/aniyomi.versions.toml"))
        }
        // <-- AY
    }

    @Suppress("UnstableApiUsage")
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)

    @Suppress("UnstableApiUsage")
    repositories {
        mavenLocal()
        google()
        mavenCentral()
        maven(url = "https://www.jitpack.io")
    }
}

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

rootProject.name = "Animiru"
include(":app")
include(":baseline-profile")
include(":core-metadata")
include(":core:archive")
include(":core:common")
include(":core:metro")
// AM (ENCRYPTED_DATABASE)
include(":core:sqlite")
include(":data")
include(":domain")
include(":i18n")
// AY -->
include(":i18n-aniyomi")
// <-- AY
// AM -->
include(":i18n-animiru")
// <-- AM
include(":presentation-core")
include(":presentation-widget")
include(":source-api")
include(":source-local")
// AM -->
include(":cast")
// <-- AM
include(":baseline-profile")
