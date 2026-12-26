package com.itemgraph.fabric;

import com.itemgraph.config.ItemGraphSettings;
import com.itemgraph.config.Setting;
import com.itemgraph.config.SettingsStore;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * {@code config/itemgraph.properties}. A change replaces only the line of that setting, so the comments, the order
 * and the database login an owner wrote stay as they are.
 */
final class FabricSettingsFile implements SettingsStore {
    private final Path file;

    FabricSettingsFile(Path configDirectory) {
        this.file = configDirectory.resolve("itemgraph.properties");
    }

    Path path() {
        return file;
    }

    /** Creates the file with every setting, or adds the settings that an older version did not have yet. */
    void addMissingSettings() throws IOException {
        boolean fresh = !Files.exists(file);
        Properties present = fresh ? new Properties() : properties();
        List<String> lines = fresh ? new ArrayList<>(List.of("# ItemGraph server settings. Change them here or with /ig config."))
                : lines();
        int before = lines.size();
        String section = null;
        for (Setting setting : ItemGraphSettings.all()) {
            if (present.containsKey(setting.fabricKey()) || !fresh && setting.access() == Setting.Access.HIDDEN) {
                continue;
            }
            String heading = setting.store() == Setting.Store.DATABASE ? "MySQL or MariaDB connection" : setting.section();
            if (!heading.equals(section)) {
                section = heading;
                lines.add("");
                lines.add("# ===== " + section + " =====");
            }
            setting.comment().forEach(comment -> lines.add("# " + comment));
            lines.add(line(setting, setting.defaultValue()));
        }
        if (lines.size() > before) {
            Files.createDirectories(file.getParent());
            save(lines);
        }
    }

    Properties properties() throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(file, StandardCharsets.ISO_8859_1)) {
            properties.load(reader);
        } catch (IllegalArgumentException malformed) {
            throw new IOException("Malformed text in " + file + ": " + malformed.getMessage(), malformed);
        }
        return properties;
    }

    @Override
    public Object read(Setting setting) throws IOException {
        String text = properties().getProperty(setting.fabricKey());
        if (text == null) return setting.defaultValue();
        try {
            return setting.parse(text);
        } catch (IllegalArgumentException invalid) {
            throw new IOException(invalid.getMessage() + " in " + file, invalid);
        }
    }

    @Override
    public void write(Setting setting, Object value) throws IOException {
        List<String> kept = new ArrayList<>();
        int position = -1;
        List<String> lines = lines();
        for (int index = 0; index < lines.size(); ) {
            int end = endOfEntry(lines, index);
            List<String> entry = lines.subList(index, end);
            if (isEntryOf(setting, entry)) {
                // Java reads the last line of a key, so all of them go.
                position = position < 0 ? kept.size() : position;
            } else {
                kept.addAll(entry);
            }
            index = end;
        }
        kept.add(position < 0 ? kept.size() : position, line(setting, value));
        save(kept);
    }

    @Override
    public String fileOf(Setting setting) {
        return "config/itemgraph.properties";
    }

    private List<String> lines() throws IOException {
        return new ArrayList<>(Files.readAllLines(file, StandardCharsets.ISO_8859_1));
    }

    /** A value continues on the next line after an odd number of backslashes; a comment never does. */
    private static int endOfEntry(List<String> lines, int start) {
        int end = start + 1;
        String first = lines.get(start).stripLeading();
        if (first.isEmpty() || first.startsWith("#") || first.startsWith("!")) return end;
        while (end < lines.size() && continues(lines.get(end - 1))) end++;
        return end;
    }

    private static boolean continues(String line) {
        int backslashes = 0;
        while (backslashes < line.length() && line.charAt(line.length() - 1 - backslashes) == '\\') backslashes++;
        return backslashes % 2 == 1;
    }

    private static boolean isEntryOf(Setting setting, List<String> entry) throws IOException {
        Properties single = new Properties();
        try {
            single.load(new StringReader(String.join("\n", entry)));
        } catch (IllegalArgumentException malformed) {
            return false;
        }
        return single.containsKey(setting.fabricKey());
    }

    private static String line(Setting setting, Object value) {
        StringBuilder line = new StringBuilder(setting.fabricKey()).append('=');
        setting.format(value).chars().forEach(character -> {
            if (character == '\\') line.append("\\\\");
            else if (character < ' ' || character > '~') line.append(String.format("\\u%04x", character));
            else line.append((char) character);
        });
        return line.toString();
    }

    /** Written beside the file and moved over it, so a crash never leaves half a file with the login missing. */
    private void save(List<String> lines) throws IOException {
        Path target = Files.exists(file) ? file.toRealPath() : file;
        Path fresh = target.resolveSibling(target.getFileName() + ".tmp");
        byte[] content = (String.join(System.lineSeparator(), lines) + System.lineSeparator())
                .getBytes(StandardCharsets.ISO_8859_1);
        try {
            Files.deleteIfExists(fresh);
            createLike(target, fresh);
            Files.write(fresh, content);
            try {
                Files.move(fresh, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException | FileAlreadyExistsException unsupported) {
                Files.move(fresh, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(fresh);
        }
    }

    /** The new file may hold the database password, so it gets the old permissions before its content. */
    private static void createLike(Path target, Path fresh) throws IOException {
        Files.createFile(fresh);
        PosixFileAttributeView view = Files.getFileAttributeView(fresh, PosixFileAttributeView.class);
        if (view != null && Files.exists(target)) {
            view.setPermissions(Files.getPosixFilePermissions(target));
        }
    }
}
