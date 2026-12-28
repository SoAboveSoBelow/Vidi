plugins {
    alias(mihonx.plugins.android.library)
    alias(mihonx.plugins.spotless)
}

android {
    namespace = "animiru.core.sqlite"

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
    }

    externalNativeBuild {
        ndkBuild {
            path = file("src/main/jni/Android.mk")
        }
    }
}

dependencies {
    api(libs.androidx.sqlite)

    implementation(projects.core.common)
}
