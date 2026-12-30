plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val depsRoot = rootProject.file(".native-deps")
val uiuiJava = depsRoot.resolve("UiUi/Platform/Android/java")
val fetchUiUi by tasks.registering(Exec::class) {
    val script = rootProject.file("tools/fetch-uiui.py")
    inputs.file(script)
    outputs.dirs(depsRoot.resolve("UiUi"), depsRoot.resolve("IPR"))
    commandLine("python3", script.absolutePath)
}
val copyNotices by tasks.registering(Sync::class) {
    dependsOn(fetchUiUi)
    for (name in listOf("UiUi", "IPR")) {
        from(depsRoot.resolve(name)) {
            include("LICENSE", "THIRD_PARTY_NOTICES.md")
            into("licenses/$name")
        }
    }
    into(layout.buildDirectory.dir("generated/notices"))
}

android {
    namespace = "com.RichardLiu.notionaccounting"
    compileSdk { version = release(37) { minorApiLevel = 2 } }
    ndkVersion = "29.0.14206865"
    defaultConfig {
        applicationId = "com.RichardLiu.notionaccounting"
        minSdk = 26
        targetSdk = 37
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        versionCode = 21
        versionName = "2.3.6"
        ndk {
            abiFilters += providers.gradleProperty("ledgerAbis")
                .getOrElse("arm64-v8a,armeabi-v7a,x86_64,x86")
                .split(",")
        }
        externalNativeBuild {
            cmake {
                targets += "notion_ui"
                arguments += listOf("-DANDROID_STL=c++_shared", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            }
        }
    }
    externalNativeBuild {
        cmake {
            version = "3.22.1"
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }
    sourceSets.getByName("main") {
        java.srcDir(uiuiJava)
        assets.srcDir(layout.buildDirectory.dir("generated/notices").get().asFile)
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        create("preview") {
            initWith(getByName("release"))
            applicationIdSuffix = ".preview"
            versionNameSuffix = "-preview"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
}

tasks.configureEach {
    if (name == "preBuild") dependsOn(copyNotices)
    if (name.startsWith("configureCMake") || name.startsWith("generateJsonModel")) {
        dependsOn(fetchUiUi)
    }
}

dependencies {
    implementation(project(":shared"))
    // Inspect only the signed v1 app's BuildConfig metadata. Never load code from a backup.
    implementation("com.android.tools.smali:smali-dexlib2:3.0.10")
    implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.7.1")
    implementation("androidx.activity:activity-ktx:1.13.1")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.customview:customview:1.2.0")
    // Android can also switch to Compose explicitly in settings.
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.compose.ui:ui:1.13.0")
    implementation("androidx.compose.foundation:foundation:1.13.0")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("androidx.compose.runtime:runtime:1.13.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel:2.11.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    // The cold-start test holds the first read of an isolated in-memory ledger.
    androidTestImplementation("androidx.room:room-runtime:2.8.5")
    androidTestImplementation("androidx.sqlite:sqlite-bundled:2.7.1")
    androidTestImplementation("io.ktor:ktor-client-mock:3.6.3")
    androidTestImplementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
}
