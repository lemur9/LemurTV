buildscript {
    repositories {
        google {
            content {
                includeGroupByRegex("com[.]android.*")
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com[.]google[.]testing.*")
            }
        }
        mavenCentral()
    }
    dependencies {
        classpath(libs.android.gradle)
        classpath(libs.kotlin.gradle)
        classpath(libs.compose.gradle)
    }
}
