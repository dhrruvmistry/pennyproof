package io.pennyproof.server;

import io.prometheus.metrics.exporter.httpserver.HTTPServer;
import io.prometheus.metrics.instrumentation.jvm.JvmMetrics;
import java.nio.file.Path;
import java.util.List;

/** {@code ID host:port,host:port,... DATA_FOLDER METRICS_PORT}, with IDs counting from 0. */
public final class Main {
    public static void main(String[] args) {
        if (args.length != 4) {
            System.err.println("usage: ID ADDRESSES DATA_FOLDER METRICS_PORT");
            System.exit(2);
        }
        try {
            JvmMetrics.builder().register();
            HTTPServer.builder().port(Integer.parseInt(args[3])).buildAndStart();
            new PennyServer(Integer.parseInt(args[0]), List.of(args[1].split(",")), Path.of(args[2])).run();
        } catch (Throwable e) {
            // After a failed save there is no knowing what is on disk. Stop at once and read it again on restart.
            e.printStackTrace();
            Runtime.getRuntime().halt(1);
        }
    }
}
