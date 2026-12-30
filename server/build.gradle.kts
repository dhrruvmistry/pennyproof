plugins {
    application
    id("com.google.protobuf") version "0.10.1"
}

val grpc = "1.86.0"
val proto = "4.37.1"

dependencies {
    implementation(project(":core"))
    implementation("io.grpc:grpc-netty-shaded:$grpc")
    implementation("io.grpc:grpc-protobuf:$grpc")
    implementation("io.grpc:grpc-stub:$grpc")
    implementation("com.google.protobuf:protobuf-java:$proto")
    implementation("io.prometheus:prometheus-metrics-core:1.10.0")
    implementation("io.prometheus:prometheus-metrics-instrumentation-jvm:1.10.0")
    implementation("io.prometheus:prometheus-metrics-exporter-httpserver:1.10.0")
}

protobuf {
    protoc { artifact = "com.google.protobuf:protoc:$proto" }
    plugins { create("grpc") { artifact = "io.grpc:protoc-gen-grpc-java:$grpc" } }
    generateProtoTasks { all().configureEach { plugins { create("grpc") } } }
}

// Generated code isn't ours to keep free of warnings.
tasks.withType<JavaCompile> { options.compilerArgs.removeAll(listOf("-Werror", "-Xlint:all,-serial,-processing")) }

application { mainClass = "io.pennyproof.server.Main" }
