import com.android.build.gradle.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidNdkConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val skipExternalNativeBuild = providers.gradleProperty("skipExternalNativeBuild")
            .map { it.toBoolean() }
            .orElse(false)
            .get()
        val abiListOverride = providers.gradleProperty("abiList")
            .orNull
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.takeIf { it.isNotEmpty() }

        extensions.configure<LibraryExtension> {
            if (!skipExternalNativeBuild) {
                ndkVersion = libs.findVersion("ndk").get().toString()
            }
            defaultConfig {
                ndk {
                    // 64-bit ABIs matching ARCHITECTURE.md Q3 (arm64-v8a devices + x86_64 emulator/Chromebook)
                    abiFilters += (abiListOverride ?: listOf("arm64-v8a", "x86_64"))
                }
            }
            packaging {
                jniLibs {
                    useLegacyPackaging = false
                }
            }
        }
    }
}
