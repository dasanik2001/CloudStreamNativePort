// Desktop-only stand-ins for the small set of Android classes that existing .cs3 extensions
// reference (measured from converted extension bytecode, see PORT_PLAN.md). Never used on Android.
plugins {
    alias(libs.plugins.kotlin.multiplatform)
}

kotlin {
    jvm()
    sourceSets {
        all {
            // Same opt-in as :shared; the shim mirrors app-internal helpers such as toJsonLiteral.
            languageSettings.optIn("com.lagradost.cloudstream3.InternalAPI")
        }
        jvmMain.dependencies {
            implementation(project(":library"))
            implementation(libs.nicehttp) // okhttp3, for CloudflareKiller
        }
        jvmTest.dependencies {
            implementation(libs.kotlin.test)
        }
    }
}
