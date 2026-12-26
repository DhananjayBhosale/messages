import java.util.Properties

plugins {
    id("messages.android.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

/** The Android client id from Google Cloud (docs/build/BACKUP.md). Empty = Google Drive backup says "not set up". */
val driveClientId: Provider<String> = providers
    .fileContents(rootProject.layout.projectDirectory.file("local.properties")).asText.orElse("")
    .map { text -> Properties().apply { load(text.reader()) }.getProperty("drive.clientId", "").filter { it.isLetterOrDigit() || it in ".-" } }

android {
    namespace = "com.dhananjaytech.messages.backup"
    buildFeatures { buildConfig = true }
    defaultConfig { buildConfigField("String", "DRIVE_CLIENT_ID", "\"${driveClientId.get()}\"") }
    testOptions {
        unitTests.all {
            // Small on purpose: LargeBackupTest proves that 100,000 messages do not need more.
            it.maxHeapSize = "512m"
            it.jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
        }
    }
}

// Without the Drive backup the app has no internet permission at all.
androidComponents.onVariants { variant ->
    if (driveClientId.get().isNotEmpty()) variant.sources.manifests.addStaticManifestFile("src/drive/AndroidManifest.xml")
}

dependencies {
    api(project(":core:model"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.work.runtime)
    // Only Google's sign-in window and access token. Drive itself is called with HttpURLConnection.
    implementation(libs.play.services.auth)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.work.testing)
}
