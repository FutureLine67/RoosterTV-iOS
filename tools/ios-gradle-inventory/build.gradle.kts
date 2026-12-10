// Isolated iOS dependency graph fixture. Keep declarations aligned with the full iOS
// dependencies in composeApp/build.gradle.kts; deliberately no Android plugin or SDK.
plugins { id("org.jetbrains.kotlin.multiplatform") version "2.4.10" }

kotlin {
    applyDefaultHierarchyTemplate()
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation("io.coil-kt.coil3:coil-compose:3.6.3") { exclude(group = "org.jetbrains.skiko", module = "skiko") }
                implementation("io.coil-kt.coil3:coil-network-ktor3:3.6.3") { exclude(group = "org.jetbrains.skiko", module = "skiko") }
                implementation("io.coil-kt.coil3:coil-network-cache-control:3.6.3") { exclude(group = "org.jetbrains.skiko", module = "skiko") }
                implementation("io.coil-kt.coil3:coil-svg:3.6.3") { exclude(group = "org.jetbrains.skiko", module = "skiko") }
                implementation("dev.chrisbanes.haze:haze:1.7.3")
                implementation("org.jetbrains.compose.runtime:runtime:1.13.0-beta01")
                implementation("org.jetbrains.compose.foundation:foundation:1.13.0-beta01")
                implementation("org.jetbrains.compose.material3:material3:1.13.0-beta01")
                implementation("org.jetbrains.compose.material:material-ripple:1.13.0-beta01")
                implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
                implementation("org.jetbrains.compose.ui:ui:1.13.0-beta01")
                implementation("org.jetbrains.compose.components:components-resources:1.13.0-beta01")
                implementation("org.jetbrains.compose.ui:ui-tooling-preview:1.13.0-beta01")
                implementation("org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose:2.11.0")
                implementation("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
                implementation("org.jetbrains.androidx.savedstate:savedstate:1.4.0")
                implementation("org.jetbrains.androidx.savedstate:savedstate-compose:1.4.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.10.0")
                implementation("org.jetbrains.kotlinx:atomicfu:0.32.1")
                implementation("com.materialkolor.palette:core:4.0.0-beta02")
                implementation("org.jetbrains.androidx.navigation3:navigation3-ui:1.2.0")
                implementation("co.touchlab:kermit:2.0.5")
                implementation("io.github.jan-tennert.supabase:postgrest-kt:3.4.1")
                implementation("io.github.jan-tennert.supabase:auth-kt:3.4.1")
                implementation("io.github.jan-tennert.supabase:functions-kt:3.4.1")
                implementation("io.github.jan-tennert.supabase:storage-kt:3.4.1")
                implementation("io.github.jan-tennert.supabase:realtime-kt:3.4.1")
                implementation("sh.calvin.reorderable:reorderable:3.0.0")
            }
        }
        val iosMain by getting {
            dependencies {
                implementation("io.ktor:ktor-client-darwin:3.4.1")
                implementation("com.sorrowblue.kmcifs:kmcifs-client:0.2.0")
                implementation("io.github.dokar3:quickjs-kt:1.0.15")
                implementation("com.fleeksoft.ksoup:ksoup:0.2.6")
            }
        }
    }
}
