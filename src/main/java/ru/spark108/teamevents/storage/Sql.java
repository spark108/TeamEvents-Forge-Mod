package ru.spark108.teamevents.storage;

import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.SQLNonTransientConnectionException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

final class Sql implements AutoCloseable {
    private static final String[] TABLES = {
        "schema_version", "players", "teams", "team_members", "team_member_history", "team_invites", "team_invite_cooldowns",
        "challenges", "challenge_conditions", "challenge_rewards", "challenge_periods", "submissions",
        "submission_members", "participant_locks", "team_locks", "team_nominations", "reward_queue",
        "submission_operations", "submission_roster_guards", "certificates", "audit_log", "wipes"
    };

    private static final long RECONNECT_DELAY_NANOS = 2000000000L;
    private Connection connection;
    private boolean closed;
    private long nextReconnect;
    private FileChannel lockChannel;
    private FileLock fileLock;
    private final boolean sqlite;
    private final Path backups;
    private final String url;
    private final String user;
    private final String password;

    Sql(String url, String user, String password, Path backups) throws Exception {
        sqlite = url.startsWith("jdbc:sqlite:");
        if (!sqlite && !url.startsWith("jdbc:mysql:") && !url.startsWith("jdbc:mariadb:")) throw new IllegalArgumentException("Invalid database type");
        this.backups = backups;
        this.url = url;
        this.user = user;
        this.password = password;
        try {
            if (sqlite) openSqlite(url);
            else openMysql(url, user, password);
            migrate();
        } catch (Exception exception) {
            try {
                close();
            } catch (Exception suppressed) {
                exception.addSuppressed(suppressed);
            }
            throw exception;
        }
    }

    private void openSqlite(String url) throws Exception {
        Class.forName("org.sqlite.JDBC");
        String file = url.substring("jdbc:sqlite:".length());
        if (!":memory:".equals(file)) {
            Path path = Paths.get(file).toAbsolutePath().normalize();
            Files.createDirectories(path.getParent());
            lockChannel = FileChannel.open(path.resolveSibling(path.getFileName() + ".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            fileLock = lockChannel.tryLock();
            if (fileLock == null) throw new SQLException("TeamEvents database is in use");
            url = "jdbc:sqlite:" + path;
        }
        connection = DriverManager.getConnection(url);
        try (Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA busy_timeout = 5000");
            statement.execute("PRAGMA journal_mode = WAL");
            statement.execute("PRAGMA synchronous = FULL");
            statement.execute("PRAGMA foreign_keys = ON");
        }
    }

    private void openMysql(String url, String user, String password) throws Exception {
        if (url.startsWith("jdbc:mysql:")) url = "jdbc:mariadb:" + url.substring("jdbc:mysql:".length());
        Class.forName("org.mariadb.jdbc.Driver");
        connection = DriverManager.getConnection(url, user, password);
        String database = connection.getCatalog();
        if (database == null || database.isEmpty()) throw new SQLException("TeamEvents database name required");
        String lock = "teamevents:" + UUID.nameUUIDFromBytes(database.getBytes(StandardCharsets.UTF_8));
        if (scalar("SELECT GET_LOCK(?, 0)", lock) != 1L) throw new SQLException("TeamEvents database is in use");
        connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
    }

    private void migrate() throws SQLException {
        ddl("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER PRIMARY KEY, applied_at BIGINT NOT NULL)");
        long version = scalar("SELECT COALESCE(MAX(version), 0) FROM schema_version");
        if (version > 3) throw new SQLException("TeamEvents schema is newer than this mod");
        if (version == 0) migrateInitial();
        if (version < 2) migrateRosterGuards();
        if (version < 3) migrateInviteCooldowns();
    }

    private void migrateInviteCooldowns() throws SQLException {
        ddl("CREATE TABLE IF NOT EXISTS team_invite_cooldowns (inviter VARCHAR(36) NOT NULL, "
                + "player_uuid VARCHAR(36) NOT NULL, sent_at BIGINT NOT NULL, PRIMARY KEY(inviter,player_uuid))");
        index("ix_invite_cooldowns_date", "team_invite_cooldowns", "sent_at");
        update("INSERT INTO schema_version(version, applied_at) VALUES (?, ?)", 3, Instant.now().toEpochMilli());
    }

    private void migrateRosterGuards() throws SQLException {
        ddl("CREATE TABLE IF NOT EXISTS submission_roster_guards (operation_id VARCHAR(36) NOT NULL, "
                + "team_id VARCHAR(36) NOT NULL, player_uuid VARCHAR(36) NOT NULL, PRIMARY KEY(operation_id,player_uuid))");
        index("ix_roster_guard_team", "submission_roster_guards", "team_id");
        index("ix_roster_guard_player", "submission_roster_guards", "player_uuid");
        update("INSERT INTO schema_version(version, applied_at) VALUES (?, ?)", 2, Instant.now().toEpochMilli());
    }

    private void migrateInitial() throws SQLException {
        String auto = sqlite ? "INTEGER PRIMARY KEY AUTOINCREMENT" : "BIGINT AUTO_INCREMENT PRIMARY KEY";
        ddl("CREATE TABLE IF NOT EXISTS players (uuid VARCHAR(36) PRIMARY KEY, name VARCHAR(64) NOT NULL, "
                + "name_key VARCHAR(64) NOT NULL, last_seen BIGINT NOT NULL)");
        ddl("CREATE TABLE IF NOT EXISTS teams (id VARCHAR(36) PRIMARY KEY, name VARCHAR(64) NOT NULL, "
                + "name_key VARCHAR(64) NOT NULL UNIQUE, leader VARCHAR(36) NOT NULL, source VARCHAR(12) NOT NULL, "
                + "revision BIGINT NOT NULL, created_at BIGINT NOT NULL)");
        ddl("CREATE TABLE IF NOT EXISTS team_members (team_id VARCHAR(36) NOT NULL, player_uuid VARCHAR(36) NOT NULL, "
                + "role VARCHAR(8) NOT NULL, joined_at BIGINT NOT NULL, PRIMARY KEY(team_id, player_uuid))");
        ddl("CREATE TABLE IF NOT EXISTS team_member_history (id " + auto + ", team_id VARCHAR(36) NOT NULL, "
                + "player_uuid VARCHAR(36) NOT NULL, action VARCHAR(16) NOT NULL, details VARCHAR(64) NOT NULL, "
                + "changed_at BIGINT NOT NULL)");
        ddl("CREATE TABLE IF NOT EXISTS team_invites (team_id VARCHAR(36) NOT NULL, player_uuid VARCHAR(36) NOT NULL, "
                + "inviter VARCHAR(36) NOT NULL, expires_at BIGINT NOT NULL, PRIMARY KEY(team_id, player_uuid))");
        ddl("CREATE TABLE IF NOT EXISTS challenges (id VARCHAR(48) PRIMARY KEY, title_key VARCHAR(100) NOT NULL, "
                + "category_key VARCHAR(48) NOT NULL, priority INTEGER NOT NULL, visible INTEGER NOT NULL, "
                + "revision BIGINT NOT NULL, deleted INTEGER NOT NULL, configuration " + longText() + " NOT NULL)");
        ddl("CREATE TABLE IF NOT EXISTS challenge_conditions (challenge_id VARCHAR(48) NOT NULL, slot INTEGER NOT NULL, "
                + "configuration " + longText() + " NOT NULL, PRIMARY KEY(challenge_id, slot))");
        ddl("CREATE TABLE IF NOT EXISTS challenge_rewards (challenge_id VARCHAR(48) NOT NULL, slot INTEGER NOT NULL, "
                + "configuration " + longText() + " NOT NULL, PRIMARY KEY(challenge_id, slot))");
        ddl("CREATE TABLE IF NOT EXISTS challenge_periods (challenge_id VARCHAR(48) NOT NULL, period_key VARCHAR(48) NOT NULL, "
                + "starts_at BIGINT NOT NULL, ends_at BIGINT NOT NULL, occupied BIGINT NOT NULL, PRIMARY KEY(challenge_id, period_key))");
        ddl("CREATE TABLE IF NOT EXISTS submissions (id VARCHAR(36) PRIMARY KEY, challenge_id VARCHAR(48) NOT NULL, "
                + "period_key VARCHAR(48) NOT NULL, place BIGINT NOT NULL, player_uuid VARCHAR(36) NOT NULL, "
                + "team_id VARCHAR(36) NOT NULL, participation VARCHAR(12) NOT NULL, completed_at BIGINT NOT NULL, points BIGINT NOT NULL, "
                + "disqualified INTEGER NOT NULL, snapshot " + longText() + " NOT NULL, "
                + "UNIQUE(challenge_id, period_key, place))");
        ddl("CREATE TABLE IF NOT EXISTS submission_members (submission_id VARCHAR(36) NOT NULL, "
                + "player_uuid VARCHAR(36) NOT NULL, player_name VARCHAR(64) NOT NULL, points BIGINT NOT NULL, "
                + "PRIMARY KEY(submission_id, player_uuid))");
        ddl("CREATE TABLE IF NOT EXISTS participant_locks (challenge_id VARCHAR(48) NOT NULL, period_key VARCHAR(48) NOT NULL, "
                + "player_uuid VARCHAR(36) NOT NULL, submission_id VARCHAR(36) NOT NULL, "
                + "PRIMARY KEY(challenge_id, period_key, player_uuid))");
        ddl("CREATE TABLE IF NOT EXISTS team_locks (challenge_id VARCHAR(48) NOT NULL, period_key VARCHAR(48) NOT NULL, "
                + "team_id VARCHAR(36) NOT NULL, submission_id VARCHAR(36) NOT NULL, PRIMARY KEY(challenge_id, period_key, team_id))");
        ddl("CREATE TABLE IF NOT EXISTS team_nominations (team_id VARCHAR(36) NOT NULL, challenge_id VARCHAR(48) NOT NULL, "
                + "kind VARCHAR(9) NOT NULL, player_uuid VARCHAR(36) NOT NULL, PRIMARY KEY(team_id, challenge_id, kind))");
        ddl("CREATE TABLE IF NOT EXISTS reward_queue (id " + auto + ", submission_id VARCHAR(36) NOT NULL, "
                + "challenge_id VARCHAR(48) NOT NULL, player_uuid VARCHAR(36) NOT NULL, state VARCHAR(16) NOT NULL, "
                + "reason VARCHAR(200) NOT NULL, created_at BIGINT NOT NULL, payload " + longText() + " NOT NULL)");
        ddl("CREATE TABLE IF NOT EXISTS submission_operations (id VARCHAR(36) PRIMARY KEY, player_uuid VARCHAR(36) NOT NULL, "
                + "request_id VARCHAR(36) NOT NULL, challenge_id VARCHAR(48) NOT NULL, period_key VARCHAR(48) NOT NULL, "
                + "state VARCHAR(16) NOT NULL, changed_at BIGINT NOT NULL, payload " + longText() + " NOT NULL, "
                + "UNIQUE(player_uuid, request_id))");
        ddl("CREATE TABLE IF NOT EXISTS certificates (serial VARCHAR(36) PRIMARY KEY, challenge_id VARCHAR(48) NOT NULL, "
                + "issued_by VARCHAR(36) NOT NULL, issued_at BIGINT NOT NULL, operation_id VARCHAR(36), redeemed_at BIGINT)");
        ddl("CREATE TABLE IF NOT EXISTS audit_log (id " + auto + ", actor_uuid VARCHAR(36) NOT NULL, "
                + "actor_name VARCHAR(64) NOT NULL, action VARCHAR(48) NOT NULL, target VARCHAR(128) NOT NULL, "
                + "created_at BIGINT NOT NULL)");
        ddl("CREATE TABLE IF NOT EXISTS wipes (id VARCHAR(36) PRIMARY KEY, challenge_id VARCHAR(48), "
                + "actor_uuid VARCHAR(36) NOT NULL, created_at BIGINT NOT NULL, backup_path VARCHAR(128) NOT NULL)");

        index("ix_players_name", "players", "name_key, last_seen");
        index("ix_members_player", "team_members", "player_uuid, team_id");
        index("ix_member_history", "team_member_history", "team_id, changed_at");
        index("ix_invites_player", "team_invites", "player_uuid, expires_at");
        index("ix_challenge_pages", "challenges", "deleted, visible, priority, id");
        index("ix_submissions_team", "submissions", "team_id, completed_at");
        index("ix_team_lock_team", "team_locks", "team_id, challenge_id");
        index("ix_participant_lock_player", "participant_locks", "player_uuid, challenge_id");
        index("ix_submissions_date", "submissions", "completed_at, id");
        index("ix_submission_participants", "submission_members", "player_uuid, submission_id");
        index("ix_reward_player", "reward_queue", "player_uuid, state, id");
        index("ix_reward_event", "reward_queue", "challenge_id, state");
        index("ix_reward_submission", "reward_queue", "submission_id, state");
        index("ix_operations_scope", "submission_operations", "challenge_id, period_key, state");
        index("ix_operations_player", "submission_operations", "player_uuid, state");
        index("ix_certificate_operation", "certificates", "operation_id");
        update("INSERT INTO schema_version(version, applied_at) VALUES (?, ?)", 1, Instant.now().toEpochMilli());
    }

    private String longText() {
        return sqlite ? "TEXT" : "MEDIUMTEXT";
    }

    private void ddl(String query) throws SQLException {
        update(query + (sqlite ? "" : " ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin"));
    }

    private void index(String name, String table, String columns) throws SQLException {
        if (!sqlite && scalar("SELECT COUNT(*) FROM information_schema.statistics"
                + " WHERE table_schema = DATABASE() AND table_name = ? AND index_name = ?", table, name) > 0) return;
        update("CREATE INDEX " + (sqlite ? "IF NOT EXISTS " : "") + name + " ON " + table + " (" + columns + ")");
    }

    <T> T transaction(boolean write, Work<T> work) throws Exception {
        ensureConnected();
        return inTransaction(write, work);
    }

    private <T> T inTransaction(boolean write, Work<T> work) throws Exception {
        try {
            connection.setAutoCommit(false);
            if (write) update("UPDATE schema_version SET applied_at = applied_at WHERE version = 1");
            T result = work.run();
            connection.commit();
            connection.setAutoCommit(true);
            return result;
        } catch (Exception | Error failure) {
            try {
                connection.rollback();
                connection.setAutoCommit(true);
            } catch (SQLException reset) {
                failure.addSuppressed(reset);
                disconnect(failure);
            }
            if (connectionLost(failure)) disconnect(failure);
            throw failure;
        }
    }

    private void ensureConnected() throws Exception {
        if (closed) throw new SQLNonTransientConnectionException("TeamEvents database is closed", "08003");
        if (connection != null && !connection.isClosed()) return;
        long now = System.nanoTime();
        if (sqlite || (nextReconnect != 0 && now - nextReconnect < 0)) {
            throw new SQLNonTransientConnectionException("TeamEvents database unavailable", "08003");
        }
        try {
            openMysql(url, user, password);
            inTransaction(true, () -> {
                recoverInterrupted(Instant.now().toEpochMilli());
                return null;
            });
            nextReconnect = 0;
        } catch (Exception failure) {
            disconnect(failure);
            nextReconnect = now + RECONNECT_DELAY_NANOS;
            throw failure;
        }
    }

    void recoverInterrupted(long now) throws SQLException {
        update("UPDATE submission_operations SET state = 'REVIEW_REQUIRED', changed_at = ? WHERE state = 'PREPARED'", now);
        update("UPDATE reward_queue SET state = 'REVIEW_REQUIRED', reason = 'interrupted_delivery' WHERE state = 'PROCESSING'");
        update("DELETE FROM submission_roster_guards");
    }

    private static boolean connectionLost(Throwable failure) {
        if (!(failure instanceof SQLException)) return false;
        String state = ((SQLException) failure).getSQLState();
        return state != null && state.startsWith("08");
    }

    private void disconnect(Throwable failure) {
        if (connection == null) return;
        Connection lost = connection;
        connection = null;
        try {
            lost.close();
        } catch (SQLException close) {
            failure.addSuppressed(close);
        }
    }

    int update(String query, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(query)) {
            bind(statement, parameters);
            return statement.executeUpdate();
        }
    }

    void batch(String query, List<Object[]> rows) throws SQLException {
        if (rows.isEmpty()) return;
        try (PreparedStatement statement = connection.prepareStatement(query)) {
            for (Object[] row : rows) {
                bind(statement, row);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    <T> List<T> select(String query, Row<T> mapper, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(query)) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                List<T> result = new ArrayList<>();
                while (rows.next()) result.add(mapper.read(rows));
                return result;
            }
        }
    }

    <T> T first(String query, Row<T> mapper, Object... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(query)) {
            bind(statement, parameters);
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? mapper.read(rows) : null;
            }
        }
    }

    long scalar(String query, Object... parameters) throws SQLException {
        Long value = first(query, row -> row.getLong(1), parameters);
        return value == null ? 0 : value;
    }

    private static void bind(PreparedStatement statement, Object[] parameters) throws SQLException {
        for (int i = 0; i < parameters.length; i++) {
            statement.setObject(i + 1, parameters[i]);
        }
    }

    String backup() throws SQLException, IOException {
        Files.createDirectories(backups);
        String id = "teamevents-" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + ".json";
        Path partial = Files.createTempFile(backups, "teamevents-", ".partial");
        try {
            try (JsonWriter writer = new JsonWriter(Files.newBufferedWriter(partial, StandardCharsets.UTF_8))) {
                writer.beginObject().name("format").value(1).name("tables").beginObject();
                for (String table : TABLES) writeTable(writer, table);
                writer.endObject().endObject();
            }
            try (FileChannel output = FileChannel.open(partial, StandardOpenOption.WRITE)) {
                output.force(true);
            }
            Path finalPath = backups.resolve(id);
            try {
                Files.move(partial, finalPath, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(partial, finalPath);
            }
            return id;
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    private void writeTable(JsonWriter writer, String table) throws SQLException, IOException {
        writer.name(table).beginArray();
        try (Statement statement = connection.createStatement()) {
            if (!sqlite) statement.setFetchSize(256);
            try (ResultSet rows = statement.executeQuery("SELECT * FROM " + table)) {
                ResultSetMetaData columns = rows.getMetaData();
                while (rows.next()) {
                    writer.beginObject();
                    for (int i = 1; i <= columns.getColumnCount(); i++) {
                        writer.name(columns.getColumnName(i));
                        Object value = rows.getObject(i);
                        if (value == null) writer.nullValue();
                        else if (value instanceof Number) writer.value((Number) value);
                        else writer.value(value.toString());
                    }
                    writer.endObject();
                }
            }
        }
        writer.endArray();
    }

    @Override public void close() throws Exception {
        closed = true;
        try {
            if (connection != null) connection.close();
        } finally {
            try {
                if (fileLock != null) fileLock.close();
            } finally {
                if (lockChannel != null) lockChannel.close();
            }
        }
    }

    @FunctionalInterface interface Work<T> {
        T run() throws Exception;
    }

    @FunctionalInterface interface Row<T> {
        T read(ResultSet row) throws SQLException;
    }
}







