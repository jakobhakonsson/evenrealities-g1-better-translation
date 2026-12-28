plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
java { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

val sherpaClasses = files("libs/sherpa-onnx-classes-2.0.4.jar")

dependencies {
    // The app gets these classes, with their native code, from the sherpa-onnx AAR.
    compileOnly(sherpaClasses)
    testImplementation(sherpaClasses)
    testImplementation(kotlin("test"))
    testImplementation("org.apache.groovy:groovy-json:4.0.24")
}

tasks.test { useJUnitPlatform() }

/** Runs recordings through the app's own listening code. See README. */
tasks.register<JavaExec>("tryRecordings") {
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("app.g1translate.core.TryRecordingsKt")
    providers.gradleProperty("sherpaLib").orNull?.let { systemProperty("java.library.path", it) }
    args(providers.gradleProperty("runArgs").orElse("").get().split(" ").filter { it.isNotEmpty() })
}
