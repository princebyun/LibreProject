import com.android.build.gradle.LibraryExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidNdkConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        extensions.configure<LibraryExtension> {
            ndkVersion = libs.findVersion("ndk").get().toString()
            defaultConfig {
                ndk {
                    // 64-bit ABIs matching ARCHITECTURE.md Q3 (arm64-v8a devices + x86_64 emulator/Chromebook)
                    abiFilters += listOf("arm64-v8a", "x86_64")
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
