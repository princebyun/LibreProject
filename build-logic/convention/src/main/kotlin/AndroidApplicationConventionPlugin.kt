import com.android.build.api.dsl.ApplicationExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        pluginManager.apply("com.android.application")
        pluginManager.apply("org.jetbrains.kotlin.android")

        val abiListOverride = providers.gradleProperty("abiList")
            .orNull
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }

        extensions.configure<ApplicationExtension> {
            configureKotlinAndroid(this)
            defaultConfig {
                targetSdk = libs.findVersion("androidTargetSdk").get().toString().toInt()
                ndk {
                    // 64-bit ABIs matching ARCHITECTURE.md Q3 (arm64-v8a devices + x86_64 emulator/Chromebook)
                    abiFilters += (abiListOverride ?: listOf("arm64-v8a", "x86_64"))
                }
            }
            packaging {
                jniLibs {
                    useLegacyPackaging = false
                }
                resources {
                    // Keep open-source license texts inside the APK/AAB (#43) while avoiding duplicate merge errors.
                    pickFirsts += listOf("/META-INF/AL2.0", "/META-INF/LGPL2.1")
                }
            }
        }
    }
}
