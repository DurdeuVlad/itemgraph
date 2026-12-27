package com.itemgraph.db;

import com.itemgraph.db.migration.MigrationRunner;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.Properties;
import java.sql.SQLException;
import java.sql.Statement;

public class DatabaseManager {
    private static final Logger LOGGER = LoggerFactory.getLogger(DatabaseManager.class);
    private static final DatabaseManager INSTANCE = new DatabaseManager();
    private static final long CONNECTION_CLOSE_WAIT_MS = 1_000L;

    private Connection connection;
    private Path databasePath;
    private DatabaseSettings settings;
    private DatabaseDialect dialect = DatabaseDialect.SQLITE;
    private int currentSchemaVersion = 0;
    private String lastError = null;
    private boolean initialized = false;
    private boolean startupInitializationPending;

    private DatabaseManager() {}

    public static DatabaseManager getInstance() {
        return INSTANCE;
    }

    public synchronized void initialize() {
        initialize(DatabaseSettings.sqlite(resolvePath("itemgraph/itemgraph.db")));
    }

    public synchronized void initialize(Path path) {
        initialize(DatabaseSettings.sqlite(path));
    }

    /**
     * Stages ItemGraph-owned storage settings before a loader opens early capture
     * admission. This records paths and dialect only; it performs no JDBC or
     * filesystem work. {@link #initialize(DatabaseSettings)} remains responsible
     * for opening the connection and applying migrations.
     */
    public synchronized void prepareSettings(DatabaseSettings requestedSettings) {
        if (requestedSettings == null) {
            throw new IllegalArgumentException("database settings must not be null");
        }
        if (initialized) {
            throw new IllegalStateException("Cannot prepare ItemGraph database settings while the database is initialized");
        }
        this.settings = requestedSettings;
        this.dialect = DatabaseDialect.fromSettings(requestedSettings);
        this.databasePath = requestedSettings.sqlitePath();
        this.currentSchemaVersion = 0;
        this.lastError = null;
        this.startupInitializationPending = true;
    }

    /** Initializes ItemGraph-owned storage using the selected backend. */
    public synchronized void initialize(DatabaseSettings requestedSettings) {
        if (requestedSettings == null) {
            throw new IllegalArgumentException("database settings must not be null");
        }
        close();
        DriverLogging.quiet();
        this.settings = requestedSettings;
        this.dialect = DatabaseDialect.fromSettings(requestedSettings);
        this.databasePath = requestedSettings.sqlitePath();
        this.currentSchemaVersion = 0;
        this.lastError = null;
        this.startupInitializationPending = true;
        try {
            Connection raw;
            if (requestedSettings.backend() == DatabaseSettings.Backend.SQLITE) {
                Path path = requestedSettings.sqlitePath();
                if (path.getParent() != null) {
                    Files.createDirectories(path.getParent());
                }
                String url = "jdbc:sqlite:" + path.toAbsolutePath();
                LOGGER.info("Connecting to ItemGraph SQLite database at {}", path.toAbsolutePath());
                raw = SqliteJdbc.connect(url, new Properties());
                try (Statement stmt = raw.createStatement()) {
                    stmt.execute("PRAGMA foreign_keys = ON;");
                    stmt.execute("PRAGMA journal_mode = WAL;");
                    stmt.execute("PRAGMA busy_timeout = " + requestedSettings.connectionTimeoutMs() + ";");
                }
            } else {
                if ("disable".equals(requestedSettings.sslMode())
                        && !isLoopbackHost(requestedSettings.host())) {
                    LOGGER.warn("ItemGraph network database is configured with "
                            + "database_ssl_mode=disable; database traffic is plaintext. "
                            + "Use database_ssl_mode=verify-full (or verify-ca with a trusted CA) "
                            + "for non-loopback deployments.");
                }
                Class.forName("org.mariadb.jdbc.Driver");
                String url = "jdbc:mariadb://" + requestedSettings.host() + ":"
                        + requestedSettings.port() + "/" + requestedSettings.database()
                        + "?connectTimeout=" + requestedSettings.connectionTimeoutMs()
                        + "&socketTimeout=" + requestedSettings.connectionTimeoutMs()
                        + "&sslMode=" + requestedSettings.sslMode();
                Properties properties = new Properties();
                properties.setProperty("user", requestedSettings.username());
                properties.setProperty("password", requestedSettings.password());
                LOGGER.info("Connecting to ItemGraph {} database", requestedSettings.backend());
                raw = DriverManager.getConnection(url, properties);
                raw.setReadOnly(false);
            }
            this.connection = DialectConnection.wrap(raw, this.dialect);
            this.currentSchemaVersion = MigrationRunner.runMigrations(this.connection, this.dialect);
            StorageIndexManager.apply(this.connection, this.dialect, requestedSettings.useIndexes());
            DatabaseCompaction.runIfDue(this.connection, requestedSettings,
                    com.itemgraph.config.ItemGraphSettings.number("storage.compact_unused_percent"));
            this.initialized = true;
            LOGGER.info("ItemGraph database initialized successfully (schema version: {}).", this.currentSchemaVersion);
        } catch (ClassNotFoundException e) {
            this.lastError = "JDBC driver not found for backend " + requestedSettings.backend();
            LOGGER.error("Failed to load JDBC driver for ItemGraph backend {}", requestedSettings.backend(), e);
        } catch (SQLException e) {
            String sqlState = e.getSQLState();
            this.lastError = "Database initialization error"
                    + (sqlState == null ? "" : " (SQL state " + sqlState + ")");
            LOGGER.error("Failed to initialize ItemGraph {} database{}",
                    requestedSettings.backend(), sqlState == null ? "" : " (SQL state " + sqlState + ")");
        } catch (IOException e) {
            this.lastError = "Database initialization error: " + e.getMessage();
            LOGGER.error("Failed to initialize ItemGraph {} database", requestedSettings.backend(), e);
        } finally {
            this.startupInitializationPending = false;
        }
    }

    public static Path resolvePath(String pathStr) {
        Path path = Path.of(pathStr);
        if (!path.isAbsolute()) {
            path = Path.of(".").resolve(path);
        }
        return path;
    }

    public synchronized boolean isConnected() {
        try {
            return connection != null && !connection.isClosed();
        } catch (SQLException e) {
            return false;
        }
    }

    /** Performs a JDBC protocol keepalive for the shared network database connection. */
    public boolean validateNetworkConnection(int timeoutSeconds) throws SQLException {
        Connection current;
        synchronized (this) {
            if (settings == null || !settings.isNetworkBackend()) {
                return true;
            }
            boolean needsInitialization = !initialized || connection == null;
            if (!needsInitialization) {
                try {
                    needsInitialization = connection.isClosed();
                } catch (SQLException ignored) {
                    needsInitialization = true;
                }
            }
            if (needsInitialization) {
                initialize(settings);
            }
            if (!initialized || connection == null) {
                throw new SQLException("ItemGraph network database is not initialized"
                        + (lastError == null ? "" : ": " + lastError));
            }
            current = connection;
        }
        synchronized (current) {
            boolean valid;
            try {
                valid = current.isValid(timeoutSeconds);
            } catch (SQLException failure) {
                invalidateIfCurrent(current);
                throw failure;
            }
            if (!valid) invalidateIfCurrent(current);
            return valid;
        }
    }

    private synchronized void invalidateIfCurrent(Connection expected) {
        if (connection == expected) {
            close();
        }
    }

    public synchronized boolean isInitialized() {
        return initialized && isConnected();
    }

    public synchronized Connection getConnection() throws SQLException {
        if (connection == null || connection.isClosed()) {
            if (startupInitializationPending) {
                throw new SQLException("ItemGraph database startup initialization is pending");
            }
            if (settings != null) {
                initialize(settings);
            } else {
                initialize();
            }
        }
        return connection;
    }

    /**
     * Opens a short-lived, read-only connection to the configured ItemGraph backend,
     * for queries that run off the server thread.
     *
     * <h2>Why not just reuse {@link #getConnection()}</h2>
     *
     * <p>{@link #getConnection()} hands out the one shared connection the ingestion
     * worker writes through, in explicit transactions ({@code setAutoCommit(false)},
     * batch, {@code commit()}). A query issued on another thread against that same
     * connection would execute <em>inside</em> the writer's open transaction and could
     * read rows that are about to be rolled back. For a forensic tool that is not a
     * performance detail: an admin could be shown an observation that never existed.
     *
     * <p>SQLite runs in WAL mode and network backends use independent sessions, so an
     * independent reader sees committed data without borrowing the ingestion handle.
     *
     * <p>{@code PRAGMA query_only = ON} enforces the read-only intent for SQLite;
     * MySQL/MariaDB receives JDBC read-only mode on the independent session. Callers
     * must close the returned connection; it is theirs, not the shared one.
     *
     * @throws SQLException if the database has not been initialized yet, or the
     *                      connection could not be opened
     */
    public Connection openReadOnlyConnection() throws SQLException {
        DatabaseSettings current;
        synchronized (this) {
            if (!initialized || settings == null) {
                throw new SQLException("ItemGraph database is not initialized"
                        + (lastError != null ? " (" + lastError + ")" : ""));
            }
            current = settings;
        }
        Connection readConn = openIndependentConnection(current, true);
        return DialectConnection.wrap(readConn, DatabaseDialect.fromSettings(current));
    }

    /**
     * Opens an independent writer connection to the initialized ItemGraph database.
     *
     * <p>The normal {@link #getConnection()} handle is shared by live observation
     * persistence and is deliberately serialized by {@code InternalObservationService}.
     * Long-running maintenance jobs must use this handle instead so they can commit
     * bounded batches without holding the live writer's monitor or delaying evidence
     * queue draining. SQLite WAL mode permits the two writers to make progress; the
     * busy timeout provides bounded lock contention handling.</p>
     *
     * <p>The caller owns the returned connection and must close it.</p>
     */
    public Connection openWriteConnection() throws SQLException {
        DatabaseSettings current;
        synchronized (this) {
            if (!initialized || settings == null) {
                throw new SQLException("ItemGraph database is not initialized"
                        + (lastError != null ? " (" + lastError + ")" : ""));
            }
            current = settings;
        }
        Connection writeConn = openIndependentConnection(current, false);
        return DialectConnection.wrap(writeConn, DatabaseDialect.fromSettings(current));
    }

    static Connection openIndependentConnection(DatabaseSettings current, boolean readOnly)
            throws SQLException {
        if (current.backend() == DatabaseSettings.Backend.SQLITE) {
            Connection connection = SqliteJdbc.connect(
                    "jdbc:sqlite:" + current.sqlitePath().toAbsolutePath(), new Properties());
            try (Statement stmt = connection.createStatement()) {
                stmt.execute("PRAGMA busy_timeout = " + current.connectionTimeoutMs() + ";");
                if (readOnly) {
                    stmt.execute("PRAGMA query_only = ON;");
                } else {
                    stmt.execute("PRAGMA foreign_keys = ON;");
                }
            }
            return connection;
        }
        String url = "jdbc:mariadb://" + current.host() + ":" + current.port() + "/" + current.database()
                + "?connectTimeout=" + current.connectionTimeoutMs()
                + "&socketTimeout=" + current.connectionTimeoutMs()
                + "&sslMode=" + current.sslMode();
        Properties properties = new Properties();
        properties.setProperty("user", current.username());
        properties.setProperty("password", current.password());
        try {
            Connection connection = DriverManager.getConnection(url, properties);
            connection.setReadOnly(readOnly);
            return connection;
        } catch (SQLException failure) {
            throw DatabaseDiagnostics.redact(failure);
        }
    }

    static boolean isLoopbackHost(String host) {
        if (host == null) {
            return false;
        }
        String normalized = host.trim().toLowerCase(java.util.Locale.ROOT);
        return normalized.equals("localhost")
                || normalized.equals("127.0.0.1")
                || normalized.equals("::1")
                || normalized.equals("[::1]");
    }

    public synchronized Path getDatabasePath() {
        return databasePath;
    }

    public synchronized DatabaseSettings getSettings() {
        return settings;
    }

    /** True between early settings staging and completion of the first connection attempt. */
    public synchronized boolean isStartupInitializationPending() {
        return startupInitializationPending;
    }

    public synchronized DatabaseDialect getDialect() {
        return dialect;
    }

    public synchronized int getCurrentSchemaVersion() {
        return currentSchemaVersion;
    }

    public synchronized String getLastError() {
        return lastError;
    }

    public synchronized void close() {
        Connection closing = connection;
        connection = null;
        initialized = false;
        if (closing == null) {
            return;
        }

        Thread closer = new Thread(() -> {
            try {
                if (!closing.isClosed()) {
                    closing.close();
                    LOGGER.info("ItemGraph database connection closed.");
                }
            } catch (SQLException failure) {
                LOGGER.error("Error closing ItemGraph database connection (SQL state {})",
                        failure.getSQLState());
            }
        }, "ItemGraph-Database-Close");
        closer.setDaemon(true);
        closer.start();
        boolean interrupted = false;
        try {
            closer.join(CONNECTION_CLOSE_WAIT_MS);
        } catch (InterruptedException stopInterrupted) {
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (closer.isAlive()) {
            LOGGER.error("ItemGraph JDBC connection close exceeded {} ms; server shutdown will continue while the daemon close worker finishes",
                    CONNECTION_CLOSE_WAIT_MS);
        }
    }
}
