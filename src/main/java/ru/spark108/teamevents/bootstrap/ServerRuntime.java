package ru.spark108.teamevents.bootstrap;

import com.google.gson.JsonObject;
import net.minecraft.command.ICommandSender;
import net.minecraft.entity.player.EntityPlayerMP;
import org.apache.logging.log4j.Logger;
import ru.spark108.teamevents.api.Ports;
import ru.spark108.teamevents.game.GameGateway;
import ru.spark108.teamevents.storage.EventStore;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Confines database and Minecraft state to their respective threads. */
public final class ServerRuntime implements Ports.Scheduler, Ports.Gateway, AutoCloseable {
    private static final int CAPACITY = 256;
    private static final int MAX_CALLBACKS_PER_TICK = 64;
    private static final int MAX_IN_FLIGHT_REQUESTS = 64;
    private static final long DATABASE_RETRY_DELAY = TimeUnit.SECONDS.toNanos(30);

    private final Logger log;
    private final File configFile;
    private final Path world;
    private final Path imports;
    private final Thread gameThread;
    private final ArrayBlockingQueue<Runnable> callbacks = new ArrayBlockingQueue<>(CAPACITY);
    private final ExecutorService worker;
    private volatile boolean running = true;
    private Ports.Store store;
    private volatile ModConfig config;
    private Ports.Gateway gateway;
    private int inFlight;
    private long retryDatabaseAt;

    public ServerRuntime(Logger log, File configFile, Path world, ModConfig settings) {
        this.log = log;
        this.configFile = configFile;
        this.world = world;
        this.gameThread = Thread.currentThread();
        this.imports = configFile.toPath().toAbsolutePath().getParent().resolve("teamevents").resolve("imports");
        this.config = settings;
        this.gateway = gameGateway(settings);
        this.worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(CAPACITY), task -> {
                    Thread thread = new Thread(task, "TeamEvents database");
                    thread.setDaemon(true);
                    return thread;
                }) {
            @Override
            protected void terminated() {
                if (store == null) return;
                try {
                    store.close();
                } catch (Exception failure) {
                    log.error("TeamEvents could not close the database ({})", failure.getClass().getSimpleName());
                }
            }
        };
        worker.execute(() -> openStore(settings));
    }

    private Ports.Gateway gameGateway(ModConfig settings) {
        return new GameGateway(this, settings.skyblock, settings.includeTrust,
                settings.economyProvider, settings.economyCommand, settings.permissionProvider, imports);
    }

    private void openStore(ModConfig settings) {
        try {
            Path backups = world.resolve("data").resolve("teamevents-backups");
            if ("mysql".equals(settings.databaseType)) {
                store = new EventStore(settings.mysqlUrl, settings.mysqlUser, settings.mysqlPassword,
                        Clock.systemUTC(), settings.zone, backups);
            } else {
                Path sqlite = settings.sqliteFile(world);
                Files.createDirectories(sqlite.toAbsolutePath().getParent());
                store = new EventStore("jdbc:sqlite:" + sqlite, "", "", Clock.systemUTC(), settings.zone, backups);
            }
            log.info("TeamEvents database ready ({})", settings.databaseType);
        } catch (Exception | LinkageError failure) {
            retryDatabaseAt = System.nanoTime() + DATABASE_RETRY_DELAY;
            log.error("TeamEvents database initialization failed ({}). Check the storage configuration.",
                    failure.getClass().getSimpleName());
            if (settings.debug && failure instanceof SQLException) {
                log.info("TeamEvents database error code: {}", ((SQLException) failure).getErrorCode());
            }
        }
    }

    @Override
    public <T> CompletableFuture<T> database(Ports.Job<T> job) {
        CompletableFuture<T> result = new CompletableFuture<>();
        if (!running) {
            result.completeExceptionally(new IllegalStateException("TeamEvents is stopping"));
            return result;
        }
        try {
            worker.execute(() -> {
                try {
                    if (store == null && System.nanoTime() - retryDatabaseAt >= 0) openStore(config);
                    if (store == null) throw new IllegalStateException("Database unavailable");
                    result.complete(job.run(store));
                } catch (Exception | LinkageError failure) {
                    result.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException busy) {
            result.completeExceptionally(busy);
        }
        return result;
    }

    @Override
    public void game(Runnable job) {
        if (!running) return;
        if (Thread.currentThread() == gameThread) {
            job.run();
            return;
        }
        try {
            // Keep each accepted database result until the server can act on its reservation.
            while (running && !callbacks.offer(job, 100, TimeUnit.MILLISECONDS)) { }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean active() {
        return running;
    }

    public String language() {
        return config.language;
    }

    @Override
    public void request(ICommandSender sender, String action, UUID requestId, JsonObject input,
                        Consumer<JsonObject> response) {
        if (!running) {
            response.accept(Ports.result(false, "server_stopping"));
            return;
        }
        if (inFlight >= MAX_IN_FLIGHT_REQUESTS) {
            response.accept(Ports.result(false, "server_busy"));
            return;
        }
        inFlight++;
        Consumer<JsonObject> finish = result -> {
            inFlight--;
            response.accept(result);
        };
        if ("admin.reload".equals(action)) {
            gateway.request(sender, "admin.list", requestId, new JsonObject(), allowed -> {
                if (!allowed.get("ok").getAsBoolean()) {
                    finish.accept(allowed);
                    return;
                }
                finish.accept(reload());
            });
        } else {
            gateway.request(sender, action, requestId, input, finish);
        }
    }

    private JsonObject reload() {
        try {
            ModConfig updated = ModConfig.read(configFile);
            if (!config.sameStartupSettings(updated)) return Ports.result(false, "restart_required");
            gateway = gameGateway(updated);
            config = updated;
            return Ports.result(true, "reloaded");
        } catch (RuntimeException failure) {
            log.warn("TeamEvents configuration reload failed ({})", failure.getClass().getSimpleName());
            return Ports.result(false, "config_error");
        }
    }

    @Override
    public void onTick() {
        for (int count = 0; count < MAX_CALLBACKS_PER_TICK; count++) {
            Runnable task = callbacks.poll();
            if (task == null) break;
            try {
                task.run();
            } catch (RuntimeException failure) {
                log.error("TeamEvents server callback failed ({})", failure.getClass().getSimpleName());
            }
        }
        gateway.onTick();
    }

    @Override
    public void onLogin(EntityPlayerMP player) {
        gateway.onLogin(player);
    }

    @Override
    public void close() {
        running = false;
        callbacks.clear();
        worker.shutdown();
        try {
            if (!worker.awaitTermination(5, TimeUnit.SECONDS)) {
                log.warn("TeamEvents database is still draining at server shutdown.");
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
        callbacks.clear();
    }
}
