package com.itemgraph.db;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configurator;

/**
 * Keeps the database drivers from writing every SQL statement to the debug log. NeoForge writes that file on
 * every server, so a busy evening filled it with tens of megabytes. A level that the server owner chose
 * for these loggers in a log4j configuration stays as it is.
 */
final class DriverLogging {
    private static final String[] DRIVERS = {"org.sqlite", "org.mariadb.jdbc"};

    private DriverLogging() {
    }

    static void quiet() {
        try {
            if (!(LogManager.getContext(false) instanceof LoggerContext context)) return;
            for (String driver : DRIVERS) {
                if (!context.getConfiguration().getLoggers().containsKey(driver)
                        && context.getConfiguration().getLoggerConfig(driver).getName().isEmpty()) {
                    Configurator.setLevel(driver, Level.INFO);
                }
            }
        } catch (RuntimeException | LinkageError unknownLoggingSetup) {
            // Another logging library is in charge. The drivers then log what it lets through.
        }
    }
}
