package ru.spark108.teamevents.bootstrap;

import net.minecraftforge.common.config.Configuration;

import java.io.File;
import java.nio.file.Path;
import java.time.ZoneId;

public final class ModConfig {
    public final String databaseType;
    public final String sqlitePath;
    public final String mysqlUrl;
    public final String mysqlUser;
    public final String mysqlPassword;
    public final boolean skyblock;
    public final boolean includeTrust;
    public final String economyProvider;
    public final String economyCommand;
    public final String permissionProvider;
    public final ZoneId zone;
    public final String language;
    public final boolean debug;
    public final int requestCooldown;
    public final int pageSize;
    public final int packetSize;

    public static ModConfig read(File file) {
        Configuration configuration = new Configuration(file);
        configuration.load();
        ModConfig settings = new ModConfig(configuration);
        if (configuration.hasChanged()) configuration.save();
        return settings;
    }

    private ModConfig(Configuration config) {
        databaseType = config.getString("type", "database", "sqlite", "Storage engine",
                new String[]{"sqlite", "mysql"});
        sqlitePath = config.getString("path", "database.sqlite", "data/teamevents.sqlite",
                "Absolute path or path relative to the world save directory");
        String host = config.getString("host", "database.mysql", "localhost", "MySQL host");
        int port = config.getInt("port", "database.mysql", 3306, 1, 65535, "MySQL port");
        String database = config.getString("database", "database.mysql", "teamevents", "MySQL database");
        if ("mysql".equals(databaseType) &&
                (!host.matches("[A-Za-z0-9._-]+|\\[[0-9a-fA-F:]+\\]") || !database.matches("[A-Za-z0-9_]{1,64}"))) {
            throw new IllegalArgumentException("Invalid MySQL host or database name");
        }
        String sslMode = config.getString("sslMode", "database.mysql", "disable", "TLS connection mode",
                new String[]{"disable", "trust", "verify-ca", "verify-full"});
        mysqlUrl = "jdbc:mariadb://" + host + ":" + port + "/" + database
                + "?connectTimeout=5000&socketTimeout=10000&sslMode=" + sslMode;
        mysqlUser = config.getString("username", "database.mysql", "teamevents", "MySQL username");
        mysqlPassword = config.getString("password", "database.mysql", "", "MySQL password, server only");
        skyblock = config.getBoolean("enabled", "integration.skyblock", false, "Use a registered island provider");
        includeTrust = config.getBoolean("includeTrustMembers", "integration.skyblock", false,
                "Include trusted island players in snapshots and locks");
        economyProvider = config.getString("provider", "integration.economy", "none",
                "none, command, or the name of a registered provider");
        economyCommand = config.getString("command", "integration.economy", "",
                "Server command for currency delivery when provider is command");
        permissionProvider = config.getString("provider", "integration.permissions", "op",
                "op or the name of a registered permissions provider");
        zone = ZoneId.of(config.getString("timezone", "general", "Europe/Moscow", "IANA timezone for calendar periods"));
        language = config.getString("language", "general", "ru_RU", "Server message language",
                new String[]{"ru_RU", "en_US"});
        debug = config.getBoolean("debug", "general", false, "Log additional status information");
        requestCooldown = config.getInt("requestCooldown", "network", 250, 50, 10000, "Milliseconds between requests");
        pageSize = config.getInt("maxPageSize", "network", 10, 1, 50, "Maximum rows per request");
        packetSize = config.getInt("maxPacketSize", "network", 24576, 2048, 30000, "Maximum serialized JSON bytes");
    }

    public Path sqliteFile(Path world) {
        Path path = world.getFileSystem().getPath(sqlitePath);
        return (path.isAbsolute() ? path : world.resolve(path)).normalize();
    }

    public boolean sameStartupSettings(ModConfig next) {
        return databaseType.equals(next.databaseType) && sqlitePath.equals(next.sqlitePath)
                && mysqlUrl.equals(next.mysqlUrl) && mysqlUser.equals(next.mysqlUser)
                && mysqlPassword.equals(next.mysqlPassword) && zone.equals(next.zone)
                && requestCooldown == next.requestCooldown && pageSize == next.pageSize && packetSize == next.packetSize;
    }
}
