pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven {
            url = uri("https://jitpack.io")
            content { includeGroup("com.github.k2-fsa.sherpa-onnx") }
        }
    }
}

rootProject.name = "fds-android"
include(":app")
// 1.9.191：本地模型插件（单独的安装包）
include(":plugin-llm")
// Worker is opt-in. The production pair and disposable emulator have distinct identities.
val securityWorker = providers.gradleProperty("fdsSecurityEmulator").orNull == "true"
val productionWorker = providers.gradleProperty("fdsProductionWorker").orNull == "true"
val migrationBridge = providers.gradleProperty("fdsMigrationBridge").orNull == "true"
require(listOf(securityWorker, productionWorker, migrationBridge).count { it } <= 1) {
    "Worker profiles are mutually exclusive"
}
if (securityWorker || productionWorker) {
    include(":security-python-worker")
}
