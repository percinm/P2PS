import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// composeApp = paylaşılan KMP modülü. AGP 9'da KMP modülü "com.android.application"
// olamaz; Android giriş noktası :androidApp modülündedir.
plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.kotlinSerialization)
}

kotlin {
    androidLibrary {
        // Uygulama modülünün namespace'inden (org.percin.p2ps) FARKLI olmalı
        namespace = "org.percin.p2ps.shared"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget.set(JvmTarget.JVM_11) }
    }

    jvm()

    // iOS hedefleri yalnızca macOS'ta tanımlanır (iosX64 / Intel simülatör kaldırıldı).
    val isMac = System.getProperty("os.name").startsWith("Mac OS X")
    if (isMac) {
        listOf(iosArm64(), iosSimulatorArm64()).forEach { iosTarget ->
            iosTarget.binaries.framework {
                baseName = "ComposeApp"
                isStatic = true
            }
        }
    }

    sourceSets {
        // Android ve Desktop (JVM) java.net kodunu ortak kullanır. Ara source set yerine
        // klasör iki hedefe de eklenir; böylece AGP 9'un hiyerarşi kurallarıyla çakışma olmaz.
        val androidJvmDir = "src/androidJvmMain/kotlin"
        androidMain { kotlin.srcDir(androidJvmDir) }
        jvmMain { kotlin.srcDir(androidJvmDir) }

        commonMain.dependencies {
            implementation(compose.runtime)
            implementation(compose.foundation)
            implementation(compose.material3)
            implementation(compose.ui)

            implementation(libs.androidx.lifecycle.viewmodel)
            implementation(libs.androidx.lifecycle.runtime)
            implementation(libs.androidx.lifecycle.viewmodelCompose)
            implementation(libs.androidx.lifecycle.runtimeCompose)

            implementation(libs.ktor.client.core)
            implementation(libs.ktor.client.content.negotiation)
            implementation(libs.ktor.serialization.json)
            implementation(libs.ktor.server.core)
            implementation(libs.ktor.server.cio)
            implementation(libs.ktor.server.content.negotiation)

            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.okio)
        }

        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
            implementation(libs.androidx.core.ktx)
            implementation(libs.ktor.client.okhttp)
        }

        jvmMain.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutines.swing)
            implementation(libs.ktor.client.cio)
        }

        if (isMac) {
            iosMain.dependencies {
                implementation(libs.ktor.client.darwin)
            }
        }

        commonTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}

compose.desktop {
    application {
        mainClass = "org.percin.p2ps.MainKt"
        nativeDistributions {
            targetFormats(TargetFormat.Dmg, TargetFormat.Msi, TargetFormat.Deb)
            packageName = "org.percin.p2ps"
            packageVersion = "1.0.0"
            windows { iconFile.set(project.file("icons/p2ps.ico")) }
            macOS { iconFile.set(project.file("icons/p2ps.icns")) }
            linux { iconFile.set(project.file("icons/p2ps.png")) }
        }
    }
}
