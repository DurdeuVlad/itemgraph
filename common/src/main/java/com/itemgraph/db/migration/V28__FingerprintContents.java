package com.itemgraph.db.migration;

import com.itemgraph.db.DatabaseDialect;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/** Remembers which items a recorded shulker box or bundle carries inside. */
public final class V28__FingerprintContents implements SchemaMigration {
    @Override
    public int getVersion() {
        return 28;
    }

    @Override
    public String getDescription() {
        return "Remember which items a recorded item carries inside";
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        apply(connection, DatabaseDialect.fromConnection(connection));
    }

    @Override
    public void apply(Connection connection, DatabaseDialect dialect) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            // amount: how many of the content one holding item carries.
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS ig_fingerprint_contents (
                        fingerprint_id BIGINT NOT NULL,
                        content_fingerprint_id BIGINT NOT NULL,
                        amount INTEGER NOT NULL,
                        PRIMARY KEY (fingerprint_id, content_fingerprint_id),
                        FOREIGN KEY (fingerprint_id) REFERENCES ig_item_fingerprints(id),
                        FOREIGN KEY (content_fingerprint_id) REFERENCES ig_item_fingerprints(id)
                    )
                    """);
        }
    }
}
