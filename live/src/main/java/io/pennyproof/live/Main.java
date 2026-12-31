package io.pennyproof.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.staticfiles.Location;
import io.javalin.websocket.WsContext;
import io.pennyproof.sim.ChaosRun;
import io.pennyproof.sim.PlantedBug;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/** Gives every visitor a cluster of their own over a WebSocket, and replays chaos runs by seed. */
public final class Main {
    private static final int FRAME = 50, MOST_VISITORS = 200, MOST_ACTIONS_PER_SECOND = 20;
    private static final Duration IDLE = Duration.ofMinutes(5);
    /** Free hosts cut long connections off, so it can be set to end a visit politely just before that. */
    private static final long LONGEST_VISIT = TimeUnit.SECONDS.toMillis(
            Long.parseLong(System.getenv().getOrDefault("VISIT_SECONDS", "1800")));

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, Visitor> visitors = new ConcurrentHashMap<>();
    private final ScheduledExecutorService clock = Executors.newScheduledThreadPool(
            Math.max(2, Runtime.getRuntime().availableProcessors()));
    private final Semaphore replays = new Semaphore(2);
    private final List<String> origins;

    private Main(List<String> origins) {
        this.origins = origins;
    }

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("PORT", "7070"));
        List<String> origins = Arrays.stream(System.getenv().getOrDefault("ALLOWED_ORIGINS", "").split(","))
                .filter(s -> !s.isBlank()).toList();
        new Main(origins).app(Path.of(System.getenv().getOrDefault("WEB_DIR", "web/dist"))).start(port);
    }

    private Javalin app(Path web) {
        return Javalin.create(config -> {
            if (Files.isDirectory(web)) config.staticFiles.add(web.toString(), Location.EXTERNAL);
            if (!origins.isEmpty()) {
                config.bundledPlugins.enableCors(cors -> cors.addRule(rule -> origins.forEach(o -> rule.allowHost(o))));
            }
            config.routes.get("/api/health", ctx -> ctx.json(Map.of("ok", true, "visitors", visitors.size())));
            config.routes.get("/api/replay", ctx -> {
                long seed = ctx.queryParamAsClass("seed", Long.class).get();
                String name = ctx.queryParam("bug");
                PlantedBug bug = name == null || name.isBlank() ? null : PlantedBug.valueOf(name);
                if (!replays.tryAcquire(5, TimeUnit.SECONDS)) {
                    ctx.status(503);
                    return;
                }
                try {
                    List<String> story = new ArrayList<>();
                    ChaosRun.Report report = ChaosRun.run(seed, bug, story::add);
                    ctx.json(Map.of("report", report, "story", story));
                } finally {
                    replays.release();
                }
            });
            config.routes.exception(IllegalArgumentException.class, (e, ctx) -> ctx.status(400));
            config.routes.ws("/live", ws -> {
                ws.onConnect(ctx -> {
                    String origin = ctx.header("Origin");
                    if (!origins.isEmpty() && (origin == null || !origins.contains(origin))) {
                        ctx.closeSession(1008, "not from here");
                    } else if (visitors.size() >= MOST_VISITORS) {
                        ctx.closeSession(1013, "full");
                    } else {
                        ctx.session.setIdleTimeout(IDLE);
                        ctx.session.setMaxTextMessageSize(1_000);
                        visitors.put(ctx.sessionId(), new Visitor(ctx));
                    }
                });
                ws.onMessage(ctx -> {
                    Visitor visitor = visitors.get(ctx.sessionId());
                    if (visitor != null) visitor.act(json.readTree(ctx.message()));
                });
                ws.onClose(ctx -> leave(ctx.sessionId()));
                ws.onError(ctx -> leave(ctx.sessionId()));
            });
        });
    }

    private void leave(String id) {
        Visitor visitor = visitors.remove(id);
        if (visitor != null) visitor.timer.cancel(false);
    }

    private final class Visitor {
        private final WsContext socket;
        private final ScheduledFuture<?> timer;
        private final long since = System.currentTimeMillis();
        private Playground playground = fresh();
        private boolean paused;
        private long second;
        private int actions;

        Visitor(WsContext socket) {
            this.socket = socket;
            timer = clock.scheduleAtFixedRate(this::frame, 0, FRAME, TimeUnit.MILLISECONDS);
        }

        private static Playground fresh() {
            return new Playground(ThreadLocalRandom.current().nextLong());
        }

        private synchronized void frame() {
            try {
                if (!socket.session.isOpen()) {
                    leave(socket.sessionId());
                } else if (System.currentTimeMillis() - since > LONGEST_VISIT) {
                    socket.closeSession(1000, "time is up");
                } else if (!paused) {
                    socket.send(json.writeValueAsString(playground.advance(FRAME)));
                }
            } catch (Exception e) {
                leave(socket.sessionId());
                socket.closeSession(1011, "something went wrong");
            }
        }

        synchronized void act(JsonNode ask) {
            long now = System.currentTimeMillis() / 1_000;
            if (now != second) {
                second = now;
                actions = 0;
            }
            if (++actions > MOST_ACTIONS_PER_SECOND) return;
            int server = ask.path("server").asInt(-1);
            boolean known = server >= 0 && server < Playground.SERVERS;
            boolean on = ask.path("on").asBoolean();
            switch (ask.path("do").asText()) {
                case "kill" -> {
                    if (known) playground.kill(server);
                }
                case "start" -> {
                    if (known) playground.start(server);
                }
                case "split" -> {
                    List<Integer> side = new ArrayList<>();
                    ask.path("side").forEach(n -> side.add(n.asInt(-1)));
                    playground.split(side);
                }
                case "heal" -> playground.heal();
                case "lose" -> playground.loseMessages(on);
                case "pay" -> playground.pay();
                case "repeat" -> playground.repeat();
                case "crash" -> playground.crashEverything();
                case "autopay" -> playground.autopay(on);
                case "pause" -> paused = on;
                case "reset" -> playground = fresh();
                default -> { }
            }
        }
    }
}
