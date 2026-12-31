import com.android.build.api.variant.ApplicationAndroidComponentsExtension

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.androidx.baselineprofile) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

// 主应用和独立翻译引擎都从仓库根目录读取许可，避免 APK 中的副本过期。
abstract class PackageLicense : DefaultTask() {
    @get:InputFile
    abstract val licenseFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copyLicense() {
        val target = outputDir.file("legal/LICENSE").get().asFile
        licenseFile.get().asFile.copyTo(target, overwrite = true)
    }
}

subprojects {
    pluginManager.withPlugin("com.android.application") {
        extensions.getByType<ApplicationAndroidComponentsExtension>().onVariants { variant ->
            val task = tasks.register<PackageLicense>("package${variant.name.replaceFirstChar { it.uppercase() }}License") {
                licenseFile.set(rootProject.layout.projectDirectory.file("LICENSE"))
            }
            variant.sources.assets?.addGeneratedSourceDirectory(task, PackageLicense::outputDir)
        }
    }
}
