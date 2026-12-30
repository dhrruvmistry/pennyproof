plugins { application }

dependencies {
    implementation(project(":core"))
    implementation(project(":sim"))
    implementation("io.javalin:javalin:7.3.0")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.20")
}

application {
    mainClass = "io.pennyproof.live.Main"
    applicationDefaultJvmArgs = listOf("-Dorg.slf4j.simpleLogger.defaultLogLevel=warn")
}
