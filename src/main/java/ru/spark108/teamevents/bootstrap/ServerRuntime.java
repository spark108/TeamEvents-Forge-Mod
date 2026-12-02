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

    private final Logger log;
    private final File configFile;
    private final Path world;
    private final Path imports;
    private final ArrayBlockingQueue<Runnable> callbacks = new ArrayBlockingQueue<>(CAPACITY);
    private final ExecutorService worker;
    private volatile boolean running = true;
    private Ports.Store store;
    private ModConfig config;
    private Ports.Gateway gateway;

    public ServerRuntime(Logger log, File configFile, Path world, ModConfig settings) {
        this.log = log;
        this.configFile = configFile;
        this.world = world;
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
        worker.execute(this::openStore);
    }

    private Ports.Gateway gameGateway(ModConfig settings) {
        return new GameGateway(this, settings.skyblock, settings.includeTrust,
                settings.economyProvider, settings.economyCommand, settings.permissionProvider, imports);
    }

    private void openStore() {
        try {
            Path backups = world.resolve("data").resolve("teamevents-backups");
            if ("mysql".equals(config.databaseType)) {
                Class.forName("com.mysql.cj.jdbc.Driver");
                store = new EventStore(config.mysqlUrl, config.mysqlUser, config.mysqlPassword,
                        Clock.systemUTC(), config.zone, backups);
            } else {
                Class.forName("org.sqlite.JDBC");
                Path sqlite = config.sqliteFile(world);
                Files.createDirectories(sqlite.toAbsolutePath().getParent());
                store = new EventStore("jdbc:sqlite:" + sqlite, "", "", Clock.systemUTC(), config.zone, backups);
            }
            log.info("TeamEvents database ready ({})", config.databaseType);
        } catch (Exception | LinkageError failure) {
            log.error("TeamEvents database initialization failed ({}). Check the storage configuration.",
                    failure.getClass().getSimpleName());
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
        try {
            // Apply backpressure off the server thread. A response can require a database reservation to be released.
            if (!callbacks.offer(job, 5, TimeUnit.SECONDS) && running) {
                log.error("TeamEvents callback queue exhausted. Pending effects require recovery.");
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean active() {
        return running;
    }

    @Override
    public void request(ICommandSender sender, String action, UUID requestId, JsonObject input,
                        Consumer<JsonObject> response) {
        if (!running) {
            response.accept(Ports.result(false, "server_stopping"));
            return;
        }
        if ("admin.reload".equals(action)) {
            gateway.request(sender, "admin.list", requestId, new JsonObject(), allowed -> {
                if (!allowed.get("ok").getAsBoolean()) {
                    response.accept(allowed);
                    return;
                }
                try {
                    ModConfig updated = ModConfig.read(configFile);
                    if (!config.sameStartupSettings(updated)) {
                        response.accept(Ports.result(false, "restart_required"));
                        return;
                    }
                    gateway = gameGateway(updated);
                    config = updated;
                    response.accept(Ports.result(true, "reloaded"));
                } catch (RuntimeException failure) {
                    log.warn("TeamEvents configuration reload failed ({})", failure.getClass().getSimpleName());
                    response.accept(Ports.result(false, "config_error"));
                }
            });
        } else {
            gateway.request(sender, action, requestId, input, response);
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
