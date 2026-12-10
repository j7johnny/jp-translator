// 推論探測 App：獨立的 Gradle 專案，和正式版（../app）分開建置，互不影響。
// 建置：在專案根目錄執行  ./probe/scripts/fetch-probe-deps.sh  再執行  ./gradlew -p probe assembleRelease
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
    }
}

rootProject.name = "JpTranslatorProbe"
