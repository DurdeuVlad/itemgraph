package com.itemgraph.retention;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * The archive file: gzip-compressed text with one JSON value per line, readable without ItemGraph.
 *
 * <pre>
 * {"format":"itemgraph-evidence-archive","version":1,...}      header
 * {"table":"ig_observations","columns":["id",...]}             before the first row of each table
 * ["ig_observations",17,...]                                   a row that was moved into the file
 * ["*ig_observations",18,...]                                  a copy of a row that a moved link cites; it stayed
 * {"end":true,"rows":2,"sha256":"..."}                         hash of all lines above
 * </pre>
 */
final class ArchiveFile {
    static final String EXTENSION = ".jsonl.gz";
    static final int VERSION = 1;
    private static final String FORMAT = "itemgraph-evidence-archive";
    private static final char COPY = '*';

    private ArchiveFile() { }

    /** What the header and the last line say. */
    record Summary(int schemaVersion, long fromMs, long cutoffMs, long createdAtMs, long rows, String sha256) { }

    /** One row; {@code copy} marks a row that was not moved. */
    record Row(String table, boolean copy, List<String> columns, List<Object> values) {
        Object value(String column) {
            int index = columns.indexOf(column);
            if (index < 0) throw new IllegalArgumentException(table + " has no column " + column);
            return values.get(index);
        }
    }

    @FunctionalInterface
    interface RowConsumer {
        void accept(Row row) throws IOException, java.sql.SQLException;
    }

    static final class Writer implements AutoCloseable {
        private final FileChannel channel;
        private final GZIPOutputStream gzip;
        private final OutputStream out;
        private final MessageDigest digest = sha256();
        private final Map<String, List<String>> columns = new HashMap<>();
        private long rows;

        Writer(Path file, int schemaVersion, long fromMs, long cutoffMs, long createdAtMs) throws IOException {
            channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            gzip = new GZIPOutputStream(Channels.newOutputStream(channel), 65_536);
            out = new BufferedOutputStream(gzip, 65_536);
            JsonObject header = new JsonObject();
            header.addProperty("format", FORMAT);
            header.addProperty("version", VERSION);
            header.addProperty("schema", schemaVersion);
            header.addProperty("from_ms", fromMs);
            header.addProperty("cutoff_ms", cutoffMs);
            header.addProperty("created_at_ms", createdAtMs);
            line(header.toString());
        }

        void row(Row row) throws IOException {
            List<String> known = columns.get(row.table());
            if (known == null) {
                JsonObject definition = new JsonObject();
                definition.addProperty("table", row.table());
                var names = new com.google.gson.JsonArray();
                row.columns().forEach(names::add);
                definition.add("columns", names);
                line(definition.toString());
                columns.put(row.table(), row.columns());
            } else if (!known.equals(row.columns())) {
                throw new IOException("the columns of " + row.table() + " changed while the archive was written");
            }
            StringWriter text = new StringWriter();
            JsonWriter json = new JsonWriter(text);
            json.beginArray().value((row.copy() ? COPY : "") + row.table());
            for (Object value : row.values()) {
                if (value == null) {
                    json.nullValue();
                } else if (value instanceof Number number) {
                    json.value(number);
                } else if (value instanceof byte[] bytes) {
                    json.beginObject().name("base64").value(Base64.getEncoder().encodeToString(bytes)).endObject();
                } else {
                    json.value(value.toString());
                }
            }
            json.endArray();
            line(text.toString());
            rows++;
        }

        /** Writes the last line and waits until the disk has everything. */
        String finish() throws IOException {
            String hash = HexFormat.of().formatHex(digest.digest());
            JsonObject end = new JsonObject();
            end.addProperty("end", true);
            end.addProperty("rows", rows);
            end.addProperty("sha256", hash);
            line(end.toString());
            out.flush();
            gzip.finish();
            channel.force(true);
            close();
            return hash;
        }

        private void line(String text) throws IOException {
            byte[] bytes = (text + "\n").getBytes(StandardCharsets.UTF_8);
            digest.update(bytes);
            out.write(bytes);
        }

        @Override
        public void close() throws IOException {
            if (channel.isOpen()) {
                out.close();
            }
        }
    }

    /**
     * Reads the whole file, hands over each row, and checks format, row count and hash at the end. Rows
     * arrive before the hash is known, so read once with {@code row -> {}} before trusting them.
     */
    static Summary read(Path file, RowConsumer consumer) throws IOException, java.sql.SQLException {
        MessageDigest digest = sha256();
        Map<String, List<String>> columns = new HashMap<>();
        long rows = 0;
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(
                new GZIPInputStream(Files.newInputStream(file), 65_536), StandardCharsets.UTF_8), 65_536)) {
            String first = lines.readLine();
            JsonObject header = object(first);
            if (!header.has("format") || !FORMAT.equals(header.get("format").getAsString())) {
                throw new IOException("this is no ItemGraph archive");
            }
            if (header.get("version").getAsInt() != VERSION) {
                throw new IOException("this archive needs another ItemGraph version (format "
                        + header.get("version").getAsInt() + ")");
            }
            update(digest, first);
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                if (line.startsWith("[")) {
                    consumer.accept(row(line, columns));
                    rows++;
                } else {
                    JsonObject object = object(line);
                    if (object.has("end")) {
                        String hash = HexFormat.of().formatHex(digest.digest());
                        if (!hash.equals(object.get("sha256").getAsString()) || rows != object.get("rows").getAsLong()
                                || lines.readLine() != null) {
                            throw new IOException("the archive was changed or damaged: its hash does not match");
                        }
                        return new Summary(header.get("schema").getAsInt(), header.get("from_ms").getAsLong(),
                                header.get("cutoff_ms").getAsLong(), header.get("created_at_ms").getAsLong(), rows, hash);
                    }
                    List<String> names = new ArrayList<>();
                    object.getAsJsonArray("columns").forEach(name -> names.add(name.getAsString()));
                    columns.put(object.get("table").getAsString(), List.copyOf(names));
                }
                update(digest, line);
            }
            throw new IOException("the archive is incomplete: its last line is missing");
        } catch (java.io.EOFException | java.util.zip.ZipException damaged) {
            throw new IOException("the archive is damaged or incomplete", damaged);
        } catch (IllegalStateException | NullPointerException | IllegalArgumentException | com.google.gson.JsonParseException
                 | ClassCastException damaged) {
            throw new IOException("the archive is damaged: a line cannot be read", damaged);
        }
    }

    private static Row row(String line, Map<String, List<String>> columns) throws IOException {
        JsonReader json = new JsonReader(new StringReader(line));
        json.beginArray();
        String table = json.nextString();
        boolean copy = !table.isEmpty() && table.charAt(0) == COPY;
        if (copy) table = table.substring(1);
        List<Object> values = new ArrayList<>();
        while (json.hasNext()) {
            JsonToken token = json.peek();
            switch (token) {
                case NULL -> {
                    json.nextNull();
                    values.add(null);
                }
                case NUMBER -> {
                    String number = json.nextString();
                    boolean whole = number.chars().allMatch(c -> c == '-' || Character.isDigit(c));
                    values.add(whole ? (Object) Long.valueOf(number) : Double.valueOf(number));
                }
                case BEGIN_OBJECT -> {
                    json.beginObject();
                    json.nextName();
                    values.add(Base64.getDecoder().decode(json.nextString()));
                    json.endObject();
                }
                default -> values.add(json.nextString());
            }
        }
        List<String> names = columns.get(table);
        if (names == null || names.size() != values.size()) {
            throw new IOException("the archive is damaged: a row of " + table + " does not fit its columns");
        }
        return new Row(table, copy, names, values);
    }

    private static JsonObject object(String line) throws IOException {
        if (line == null || !line.startsWith("{")) throw new IOException("this is no ItemGraph archive");
        return JsonParser.parseString(line).getAsJsonObject();
    }

    private static void update(MessageDigest digest, String line) {
        digest.update((line + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
