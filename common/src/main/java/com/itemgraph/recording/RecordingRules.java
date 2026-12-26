package com.itemgraph.recording;

import com.itemgraph.audit.EventTaxonomy;
import com.itemgraph.audit.TransformationEvidence;
import com.itemgraph.canon.CanonicalItem;
import com.itemgraph.ingest.InternalObservationService.InternalAuditEvent;
import com.itemgraph.ingest.InternalObservationService.InternalObservation;
import com.itemgraph.ingest.InternalObservationService.InternalTransformation;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What the server owner chose not to record: whole kinds of events ({@code record.*}) and single items, blocks,
 * entities, commands, players and worlds ({@code exclude.*}). Immutable, so any thread may ask.
 *
 * <p>Some evidence ignores these choices, because leaving it out would make the rest wrong or would let an
 * admin hide items: items moved by players are no kind of their own, a broken container is always recorded,
 * and items made or removed by commands are recorded whoever and whatever is excluded.
 */
public final class RecordingRules {
    public static final List<String> KINDS = List.of("chat", "commands", "sessions", "blocks", "entities",
            "world_changes", "automation", "crafting", "item_contents");
    public static final List<String> LISTS = List.of("items", "blocks", "entities", "commands", "players", "worlds");
    public static final RecordingRules EVERYTHING = new RecordingRules(Set.of(), Map.of(), Map.of());

    private static final Map<String, String> KIND_OF_FAMILY = Map.ofEntries(
            Map.entry("chat", "chat"), Map.entry("command", "commands"), Map.entry("player_session", "sessions"),
            Map.entry("block_action", "blocks"), Map.entry("creative_world_action", "blocks"),
            Map.entry("entity_interaction", "entities"), Map.entry("entity_lifecycle", "entities"),
            Map.entry("projectile", "entities"), Map.entry("world_environment", "world_changes"),
            Map.entry("automation", "automation"), Map.entry("transformation", "crafting"),
            Map.entry("item_processing", "crafting"));

    private final Set<String> kindsOff;
    private final Map<String, List<String>> excluded;
    private final NamePatterns items;
    private final NamePatterns blocks;
    private final NamePatterns entities;
    private final NamePatterns commands;
    private final NamePatterns players;
    private final NamePatterns worlds;

    /** @param tagMembers the members of every {@code #tag} entry, by list name */
    private RecordingRules(Set<String> kindsOff, Map<String, List<String>> excluded, Map<String, Set<String>> tagMembers) {
        this.kindsOff = Set.copyOf(kindsOff);
        this.excluded = Map.copyOf(excluded);
        items = patterns("items", tagMembers);
        blocks = patterns("blocks", tagMembers);
        entities = patterns("entities", tagMembers);
        commands = patterns("commands", tagMembers);
        players = patterns("players", tagMembers);
        worlds = patterns("worlds", tagMembers);
    }

    private NamePatterns patterns(String list, Map<String, Set<String>> tagMembers) {
        Set<String> names = new HashSet<>(tagMembers.getOrDefault(list, Set.of()));
        excluded.getOrDefault(list, List.of()).stream().filter(entry -> !entry.startsWith("#")).forEach(names::add);
        return new NamePatterns(names);
    }

    /** Reads the {@code record.*} and {@code exclude.*} settings. Tags get the members they have now. */
    public static RecordingRules of(Map<String, Object> settings) {
        Set<String> off = new HashSet<>();
        for (String kind : KINDS) {
            if (Boolean.FALSE.equals(settings.get("record." + kind))) off.add(kind);
        }
        Map<String, List<String>> excluded = new LinkedHashMap<>();
        Map<String, Set<String>> tagMembers = new LinkedHashMap<>();
        for (String list : LISTS) {
            if (settings.get("exclude." + list) instanceof List<?> entries && !entries.isEmpty()) {
                List<String> names = entries.stream().map(String::valueOf).toList();
                excluded.put(list, names);
                Set<String> members = new HashSet<>();
                names.stream().filter(name -> name.startsWith("#")).forEach(name -> members.addAll(tagMembers(list, name)));
                tagMembers.put(list, members);
            }
        }
        return off.isEmpty() && excluded.isEmpty() ? EVERYTHING : new RecordingRules(off, excluded, tagMembers);
    }

    public boolean recordsEverything() {
        return this == EVERYTHING;
    }

    /** The kinds that are switched off, in settings order. */
    public List<String> kindsOff() {
        return KINDS.stream().filter(kindsOff::contains).toList();
    }

    public List<String> excluded(String list) {
        return excluded.getOrDefault(list, List.of());
    }

    public boolean keeps(InternalObservation observation) {
        if (recordsEverything()) return true;
        String family = family(observation.actionType(), EventTaxonomy.Surface.ITEM_OBSERVATION);
        if (family.equals("admin_inventory")) return true;
        if (outside(observation.levelName()) || outside(observation.targetLevelName())) return false;
        if (family.equals("creative_inventory")) return true;
        return !(family.equals("automation") && kindsOff.contains("automation"))
                && !isExcludedPlayer(observation.playerName(), observation.playerUuid())
                && !items.matches(observation.item() == null ? observation.itemId() : observation.item().itemId());
    }

    public boolean keeps(InternalTransformation transformation) {
        if (recordsEverything()) return true;
        String family = family(transformation.transformationType(), EventTaxonomy.Surface.TRANSFORMATION);
        if (family.equals("admin_inventory")) return true;
        return !outside(transformation.levelName())
                && !kindsOff.contains("crafting")
                && !isExcludedPlayer(transformation.playerName(), transformation.playerUuid())
                && !items.matches(outcome(transformation));
    }

    /** The made item, or the used one when nothing was made. */
    private static String outcome(InternalTransformation transformation) {
        CanonicalItem result = transformation.resultItem();
        CanonicalItem shown = result == null || result.itemId().equals(TransformationEvidence.NON_ITEM_ENDPOINT.itemId())
                ? transformation.sourceItem() : result;
        return shown == null ? null : shown.itemId();
    }

    public boolean keeps(InternalAuditEvent event) {
        return keepsEvent(event.eventType(), event.playerName(), event.playerUuid(), event.levelName(),
                event.subjectId(), event.detail());
    }

    /** Also decides about rows from a GriefLogger database, which uses the same event names. */
    public boolean keepsEvent(String type, String playerName, String playerUuid, String world, String subject, String text) {
        if (recordsEverything()) return true;
        String family = family(type, EventTaxonomy.Surface.AUDIT_EVENT);
        if (family.equals("admin_item_command")) return true;
        if (outside(world)) return false;
        if (family.equals("creative_inventory")) return true;
        boolean item = type.startsWith("ITEM_ENTITY_");
        if (!item && kindsOff.contains(KIND_OF_FAMILY.getOrDefault(family, ""))
                || isExcludedPlayer(playerName, playerUuid)) {
            return false;
        }
        return switch (family) {
            case "command" -> !commands.matches(commandName(text));
            case "block_action", "creative_world_action", "world_environment" -> !blocks.matches(subject);
            case "entity_interaction" -> !entities.matches(subject);
            case "entity_lifecycle" -> !(item ? items : entities).matches(subject);
            case "projectile" -> !items.matches(subject) && !entities.matches(subject);
            case "item_processing" -> !items.matches(subject);
            default -> true;
        };
    }

    /** For item movements that another mod or GriefLogger reports. */
    public boolean keepsItem(String playerName, String playerUuid, String world, String itemId) {
        return recordsEverything()
                || !outside(world) && !isExcludedPlayer(playerName, playerUuid) && !items.matches(itemId);
    }

    /** For crafted items that GriefLogger reports. */
    public boolean keepsCrafting() {
        return !kindsOff.contains("crafting");
    }

    /** Whether a filled shulker box or bundle is also found by what is inside it. */
    public boolean keepsItemContents() {
        return !kindsOff.contains("item_contents");
    }

    private boolean outside(String world) {
        return worlds.matches(world);
    }

    private boolean isExcludedPlayer(String name, String uuid) {
        return players.matches(name) || players.matches(uuid);
    }

    private static String family(String type, EventTaxonomy.Surface surface) {
        return EventTaxonomy.find(type, surface).map(EventTaxonomy.Definition::family).orElse("");
    }

    static String commandName(String text) {
        if (text == null) return null;
        String command = text.strip();
        if (command.startsWith("/")) command = command.substring(1);
        int end = command.indexOf(' ');
        return end < 0 ? command : command.substring(0, end);
    }

    /** One stable line for the history of rules: empty when everything is recorded. */
    public String describe() {
        List<String> parts = new ArrayList<>();
        if (!kindsOff.isEmpty()) parts.add("off: " + String.join(", ", kindsOff()));
        for (String list : LISTS) {
            List<String> entries = excluded(list);
            if (!entries.isEmpty()) {
                parts.add("exclude." + list + ": " + String.join(", ", entries.stream().sorted().toList()));
            }
        }
        return String.join("; ", parts);
    }

    /** Whether the server knows the id or tag right now. Patterns, players and commands always count as known. */
    public static boolean isKnown(String list, String entry) {
        Registry<?> registry = registry(list);
        if (registry == null || entry.indexOf('*') >= 0) return true;
        if (entry.startsWith("#")) return !tagMembers(list, entry).isEmpty();
        ResourceLocation id = ResourceLocation.tryParse(entry);
        return id != null && registry.containsKey(id);
    }

    /** The registry behind a list, or null for lists of names. */
    public static Registry<?> registry(String list) {
        return switch (list) {
            case "items" -> BuiltInRegistries.ITEM;
            case "blocks" -> BuiltInRegistries.BLOCK;
            case "entities" -> BuiltInRegistries.ENTITY_TYPE;
            default -> null;
        };
    }

    private static Set<String> tagMembers(String list, String tag) {
        Registry<?> registry = registry(list);
        ResourceLocation id = ResourceLocation.tryParse(tag.substring(1));
        return registry == null || id == null ? Set.of() : members(registry, id);
    }

    private static <T> Set<String> members(Registry<T> registry, ResourceLocation tag) {
        Set<String> ids = new HashSet<>();
        for (Holder<T> holder : registry.getTagOrEmpty(TagKey.create(registry.key(), tag))) {
            holder.unwrapKey().ifPresent(key -> ids.add(key.location().toString()));
        }
        return ids;
    }

    /** {@code Stone} becomes {@code minecraft:stone}; {@code *_carpet} stays, because any mod can have one. */
    public static String cleanId(String text) {
        String id = text.strip().toLowerCase(Locale.ROOT);
        if (!id.matches("[a-z0-9_.*-]+(:[a-z0-9_./*-]+)?")) {
            throw new IllegalArgumentException("'" + text + "' is no id. Example: minecraft:stone");
        }
        return id.indexOf(':') >= 0 || id.startsWith("*") ? id : "minecraft:" + id;
    }

    public static String cleanIdOrTag(String text) {
        String id = text.strip();
        if (!id.startsWith("#")) return cleanId(id);
        if (id.indexOf('*') >= 0) throw new IllegalArgumentException("'" + text + "': a tag cannot contain *");
        return "#" + cleanId(id.substring(1));
    }

    public static String cleanCommand(String text) {
        String name = text.strip().toLowerCase(Locale.ROOT);
        if (name.startsWith("/")) name = name.substring(1);
        if (name.isEmpty() || name.indexOf(' ') >= 0) {
            throw new IllegalArgumentException("'" + text + "' is no command name. Only its first word counts, for example login");
        }
        return name;
    }

    public static String cleanPlayer(String text) {
        String name = text.strip();
        if (name.isEmpty()) throw new IllegalArgumentException("a player name must not be empty");
        return name;
    }
}
