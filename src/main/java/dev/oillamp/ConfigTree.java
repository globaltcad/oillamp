package dev.oillamp;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import sprouts.Association;
import sprouts.Pair;
import sprouts.Tuple;

/// The configuration files merged into one tree, remembering which file each value came from.
///
/// **Tables merge key by key**: a later file overrides single values. **Arrays are replaced
/// as a whole**: a lamp that defines `network.rules` gets exactly the rules it lists, never
/// a combination with the global file's rules, which nobody could reason about. The template
/// written into each new lamp says this at the top.
///
/// A few tables are values rather than groups of settings, and are **replaced as a whole** like
/// arrays: [#WHOLE_TABLES]. A lamp that lists `web.ports` publishes exactly those ports, and can
/// list fewer than the global file, rather than only add to them.
///
/// A few arrays of tables are lists of things with a name, and are **merged by it**:
/// [#KEYED_ARRAYS]. The global file can name a company's MCP servers for every lamp, and a lamp
/// adds its own beside them; an entry of the later file with the same `name` replaces the earlier
/// entry as a whole, so that no key of one server, such as its token variable, sticks to another.
/// The repositories of `[[skills]]` merge the same way, by their `pull_from`.
///
/// The file of origin is kept for every key path, so a problem can name the file the bad value
/// came from.
record ConfigTree(JsonNode root, Association<String, Path> origins) {

    /// Tables that a later file replaces as a whole, by key path.
    static final Tuple<String> WHOLE_TABLES = Tuple.of(String.class, "web.ports", "agui." + dev.cli.LampConfig.Agui.LOGINS_KEY);

    /// Arrays of tables that a later file merges into, by key path, each with the key that tells
    /// its tables apart.
    static final Association<String, String> KEYED_ARRAYS = Association.between(String.class, String.class)
            .put("network.mcp", "name").put("skills", "pull_from");

    static ConfigTree of(JsonNode root, Path origin) {
        return new ConfigTree(root, recordOrigins(Association.between(String.class, Path.class), "", root, origin));
    }

    /// Merges `later` on top of this tree.
    ConfigTree mergedWith(JsonNode later, Path origin) {
        return mergedWith(later, origin, false);
    }

    /// Merges `later` on top of this tree, and, with `listsReplaced`, replaces the arrays that
    /// are merged by name as a whole too, as a patch does: a server the later tree leaves out is
    /// removed.
    ConfigTree mergedWith(JsonNode later, Path origin, boolean listsReplaced) {
        JsonNode merged = merge(root, later, "", listsReplaced);
        Association<String, Path> recorded = recordOrigins(origins, "", later, origin);
        if (!listsReplaced)
            for (String keyPath : KEYED_ARRAYS.keySet())
                recorded = originsByName(recorded, keyPath, at(root, keyPath), at(later, keyPath), origin);
        return new ConfigTree(merged, recorded);
    }

    /// The origins of an array merged by name, element by element in the merged order: an
    /// element of the earlier array keeps the file it came from, unless the later array replaced
    /// it, and every element of the later array comes from `origin`. Without this, the indexes
    /// recorded for the later file would point at the wrong elements of the merged array.
    private Association<String, Path> originsByName(Association<String, Path> recorded, String keyPath,
                                                    Optional<JsonNode> earlier, Optional<JsonNode> later, Path origin) {
        if (earlier.isEmpty() || later.isEmpty() || !earlier.get().isArray() || !later.get().isArray()) return recorded;
        Association<String, Path> kept = Association.between(String.class, Path.class);
        for (Pair<String, Path> entry : recorded)
            if (!entry.first().startsWith(keyPath + "[")) kept = kept.put(entry.first(), entry.second());
        int index = 0;
        for (int i = 0; i < earlier.get().size(); i++) {
            JsonNode element = earlier.get().get(i);
            if (replacedBy(later.get(), element, KEYED_ARRAYS.get(keyPath).orElseThrow())) continue;
            Path from = originOf(keyPath + "[" + i + "]").orElse(origin);
            kept = recordOrigins(kept, keyPath + "[" + index++ + "]", element, from);
        }
        for (JsonNode element : later.get())
            kept = recordOrigins(kept, keyPath + "[" + index++ + "]", element, origin);
        return kept;
    }

    /// The node at a dotted key path, if every table on the way is there.
    private static Optional<JsonNode> at(JsonNode node, String keyPath) {
        JsonNode current = node;
        for (String key : Tuple.of(String.class, keyPath.split("\\.", -1))) {
            if (!(current instanceof ObjectNode object) || object.get(key) == null) return Optional.empty();
            current = object.get(key);
        }
        return Optional.of(current);
    }

    /// What `key` holds in a table of an array merged by it; empty for anything else, which is
    /// never replaced and is reported by the reader.
    private static Optional<String> nameOf(JsonNode element, String key) {
        JsonNode name = element instanceof ObjectNode object ? object.get(key) : null;
        return name != null && name.isTextual() ? Optional.of(name.asText()) : Optional.empty();
    }

    /// Whether the later array has a table with the same value of `key` as `element`.
    private static boolean replacedBy(JsonNode later, JsonNode element, String key) {
        Optional<String> name = nameOf(element, key);
        if (name.isEmpty()) return false;
        for (JsonNode other : later)
            if (nameOf(other, key).equals(name)) return true;
        return false;
    }

    /// The earlier array, without the tables the later one names again, followed by the later one.
    private static JsonNode mergedByName(JsonNode earlier, JsonNode later, String key) {
        if (!earlier.isArray() || !later.isArray()) return later;
        ArrayNode result = ((ArrayNode) earlier).arrayNode();
        for (JsonNode element : earlier)
            if (!replacedBy(later, element, key)) result.add(element);
        for (JsonNode element : later) result.add(element);
        return result;
    }

    /// Which file last set this key path, if any.
    Optional<Path> originOf(String keyPath) {
        Optional<Path> exact = origins.get(keyPath);
        if (exact.isPresent()) return exact;
        // Fall back to the nearest parent key, for example for an element inside an array of tables.
        String path = keyPath;
        while (true) {
            int cut = Math.max(path.lastIndexOf('.'), path.lastIndexOf('['));
            if (cut <= 0) return Optional.empty();
            path = path.substring(0, cut);
            Optional<Path> ancestor = origins.get(path);
            if (ancestor.isPresent()) return ancestor;
        }
    }

    private static JsonNode merge(JsonNode base, JsonNode later, String keyPath, boolean listsReplaced) {
        Optional<String> key = KEYED_ARRAYS.get(keyPath);
        if (key.isPresent() && !listsReplaced) return mergedByName(base, later, key.get());
        if (!(base instanceof ObjectNode baseObject) || !(later instanceof ObjectNode laterObject)
                || WHOLE_TABLES.contains(keyPath))
            return later;                                  // scalars, arrays and whole tables replace
        ObjectNode result = baseObject.deepCopy();
        for (Map.Entry<String, JsonNode> field : laterObject.properties()) {
            JsonNode existing = result.get(field.getKey());
            String child = keyPath.isEmpty() ? field.getKey() : keyPath + "." + field.getKey();
            result.set(field.getKey(), existing == null ? field.getValue() : merge(existing, field.getValue(), child, listsReplaced));
        }
        return result;
    }

    private static Association<String, Path> recordOrigins(Association<String, Path> origins,
                                                           String keyPath, JsonNode node, Path origin) {
        Association<String, Path> result = origins;
        if (!keyPath.isEmpty()) result = result.put(keyPath, origin);
        if (node instanceof ObjectNode object) {
            for (Map.Entry<String, JsonNode> field : object.properties()) {
                String child = keyPath.isEmpty() ? field.getKey() : keyPath + "." + field.getKey();
                result = recordOrigins(result, child, field.getValue(), origin);
            }
        } else if (node.isArray()) {
            for (int i = 0; i < node.size(); i++)
                result = recordOrigins(result, keyPath + "[" + i + "]", node.get(i), origin);
        }
        return result;
    }
}
