// Prefer the Maven Central mirror used by the Android runners. Keep Google Maven
// and the project's other repositories, locks and checksum verification in force.
val centralMirror = "https://maven-central.storage-download.googleapis.com/maven2/"

gradle.settingsEvaluated {
    listOf(pluginManagement.repositories, dependencyResolutionManagement.repositories).forEach { repos ->
        val mirror = repos.maven { url = uri(centralMirror) }
        repos.remove(mirror)
        repos.add(0, mirror)
    }
}

allprojects {
    tasks.withType(org.gradle.api.tasks.testing.Test::class.java).configureEach {
        systemProperty("robolectric.dependency.repo.id", "google-maven-central")
        systemProperty("robolectric.dependency.repo.url", centralMirror)
    }
}
