package com.itemgraph.config;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * One value an admin can change. The config files, {@code /ig config} and the docs all describe the same entry.
 *
 * @param key         {@code section.name}, as in the NeoForge files and in {@code /ig config}
 * @param fabricKey   name in {@code config/itemgraph.properties}, which has no sections
 * @param minimum     lowest number, only for numbers
 * @param maximum     highest number, only for numbers
 * @param check       returns the cleaned text of a text value or list entry, or throws with the reason
 * @param description what it does, one sentence per line
 */
public record Setting(String key, String fabricKey, Store store, Object defaultValue, int minimum, int maximum,
                      Applies applies, Access access, Function<String, String> check, List<String> description) {

    /** NeoForge file that holds the value. Fabric keeps everything in one file. */
    public enum Store {
        /** Shared with joining clients by the loader, so nothing private belongs here. */
        SERVER("itemgraph-server.toml"),
        DATABASE("itemgraph-database.toml"),
        RECORDING("itemgraph-recording.toml");

        private final String fileName;

        Store(String fileName) {
            this.fileName = fileName;
        }

        public String fileName() {
            return fileName;
        }
    }

    public enum Applies { AT_ONCE, AFTER_RESTART }

    /** Who can change the value with {@code /ig config}. */
    public enum Access {
        COMMAND,
        /** Changes that delete evidence need more than a stolen operator account. */
        CONSOLE,
        FILE,
        /** Like {@link #FILE}, and commands never show the value: a path, an address or a login. */
        HIDDEN
    }

    public Setting {
        description = List.copyOf(description);
    }

    public String section() {
        return key.substring(0, key.indexOf('.'));
    }

    public String name() {
        return key.substring(key.indexOf('.') + 1);
    }

    public boolean isSwitch() {
        return defaultValue instanceof Boolean;
    }

    public boolean isNumber() {
        return defaultValue instanceof Integer;
    }

    public boolean isList() {
        return defaultValue instanceof List;
    }

    /** Reads a typed or stored text. Throws {@link IllegalArgumentException} with a message for the admin. */
    public Object parse(String text) {
        String value = text.trim();
        if (isSwitch()) {
            if (value.equalsIgnoreCase("true")) return true;
            if (value.equalsIgnoreCase("false")) return false;
            throw new IllegalArgumentException(key + " must be true or false, got: " + value);
        }
        if (isNumber()) {
            int number;
            try {
                number = Integer.parseInt(value);
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException(key + " must be a whole number from " + minimum + " to " + maximum
                        + ", got: " + value);
            }
            return validate(number);
        }
        if (isList()) {
            List<String> entries = new ArrayList<>();
            for (String entry : value.split(",")) {
                if (!entry.isBlank()) entries.add(entry);
            }
            return validate(entries);
        }
        return validate(value);
    }

    /** Returns the cleaned value, or throws {@link IllegalArgumentException} with a message for the admin. */
    public Object validate(Object value) {
        if (value instanceof Integer number && isNumber()) {
            if (number < minimum || number > maximum) {
                throw new IllegalArgumentException(key + " must be between " + minimum + " and " + maximum
                        + ", got: " + number);
            }
            return number;
        }
        if (value instanceof List<?> entries && isList()) {
            return entries.stream().map(entry -> entry(String.valueOf(entry))).distinct().toList();
        }
        if (value instanceof String text && defaultValue instanceof String) {
            return check.apply(text);
        }
        if (value instanceof Boolean && isSwitch()) {
            return value;
        }
        throw new IllegalArgumentException(key + " cannot be: " + value);
    }

    /** Cleans one entry of a list. */
    public String entry(String text) {
        if (text.isBlank() || text.indexOf(',') >= 0) {
            throw new IllegalArgumentException(key + " entries must not be empty or contain a comma");
        }
        return check.apply(text);
    }

    public String format(Object value) {
        return value instanceof List<?> entries
                ? String.join(", ", entries.stream().map(String::valueOf).toList()) : String.valueOf(value);
    }

    /** The description plus default, range and time of effect, for the comment in a config file. */
    public List<String> comment() {
        List<String> lines = new ArrayList<>(description);
        String facts = "Default: " + (isList() ? "empty" : defaultValue.equals("") ? "\"\"" : defaultValue) + ".";
        if (isNumber()) facts += " Range: " + minimum + " to " + maximum + ".";
        facts += applies == Applies.AT_ONCE
                ? " With /ig config it applies at once, edited here after a restart."
                : " Applies after a restart.";
        lines.add(facts);
        return lines;
    }
}
