package com.itemgraph.correlation;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;

/**
 * The transaction of one correlation pass. New observations wait while the pass holds the connection,
 * so it commits and lets them through every {@value #MAX_HOLD_MS} ms, however slow the database is.
 * Closing it keeps every finished step, also after
 * a failure: a failed {@link #step} undoes only itself, and the next pass takes up the rest.
 */
final class PassTransaction implements AutoCloseable {

    @FunctionalInterface
    interface Step {
        void run() throws SQLException;
    }

    private static final long MAX_HOLD_MS = 50;

    private final Connection connection;
    private final boolean originalAutoCommit;
    private long heldSince = System.nanoTime();
    private boolean committed;

    private PassTransaction(Connection connection, boolean originalAutoCommit) {
        this.connection = connection;
        this.originalAutoCommit = originalAutoCommit;
    }

    static PassTransaction begin(Connection connection) throws SQLException {
        PassTransaction transaction = new PassTransaction(connection, connection.getAutoCommit());
        connection.setAutoCommit(false);
        return transaction;
    }

    /** Runs {@code step} completely or not at all, inside the transaction of the pass. */
    static void step(Connection connection, Step step) throws SQLException {
        Savepoint before = connection.setSavepoint();
        try {
            step.run();
            connection.releaseSavepoint(before);
        } catch (SQLException | RuntimeException failure) {
            try {
                connection.rollback(before);
            } catch (SQLException rollbackFailure) {
                // The savepoint is gone, so nothing may be kept of this pass.
                failure.addSuppressed(rollbackFailure);
                connection.rollback();
            }
            throw failure;
        }
    }

    /**
     * Called between two observations, with the lock on the connection held once or more. Waiting on the
     * lock releases it; a waiting writer gets it, and this thread takes it back afterwards.
     */
    void letOthersWrite() throws SQLException {
        if (System.nanoTime() - heldSince < MAX_HOLD_MS * 1_000_000) return;
        commitOrRollback();
        connection.setAutoCommit(originalAutoCommit);
        try {
            connection.wait(1);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        connection.setAutoCommit(false);
        heldSince = System.nanoTime();
    }

    void commit() throws SQLException {
        committed = true;
        commitOrRollback();
    }

    private void commitOrRollback() throws SQLException {
        try {
            connection.commit();
        } catch (SQLException failure) {
            connection.rollback();
            throw failure;
        }
    }

    @Override
    public void close() throws SQLException {
        try {
            if (!committed) commit();
        } finally {
            connection.setAutoCommit(originalAutoCommit);
        }
    }
}
