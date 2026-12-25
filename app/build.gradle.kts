plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.nemo.trans"
    compileSdk {
        version = release(37)
    }
    defaultConfig {
        applicationId = "com.nemo.trans"
        minSdk = 28
        targetSdk = 37
        versionCode = 1
        versionName = "1.0"
    }
    buildTypes {
        release {
            optimization {
                enable = false
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.mlkit.translate)
    compileOnly(libs.xposed.api)
}
