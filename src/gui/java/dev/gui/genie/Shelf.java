package dev.gui.genie;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.nio.file.NoSuchFileException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.gui.model.Conversations;
import dev.gui.model.Genie;
import dev.gui.model.Lang;
import dev.gui.model.Palette;
import dev.gui.model.Settings;

import sprouts.Tuple;

/// Where Genies keeps what outlives it, in one directory:
///
/// - `genies.json`: each genie's id and name, in order, the directory of each lamp Genies
///   did not make, but found lit elsewhere or was given, and the model settings of each genie
///   that has a model of its own, kept as `settings.json` keeps the shared ones, keys as well,
///   which is why this file too is readable by this user only;
/// - `removed-lamps.json`: the lamps from elsewhere the user removed, not to be taken in again;
/// - `settings.json`: the model settings, readable by this user only, because it can hold a key;
/// - `look.json`: how the window looks: the palette the user picked, dark or light, and the
///   language and tone they picked; until they pick any, it is not there, and the window follows
///   the desktop ([SystemLook]);
/// - `lamps/<id>/`: each genie's lamp, with its home and its conversation in it;
/// - `ollama/`: Ollama, when Genies installed it, and what Ollama says when Genies starts it;
/// - `ollama-library.json`: the models ollama.com offered when Genies last asked it, for when it
///   cannot reach ollama.com;
/// - `ollama-headers.json`: what Genies read from the headers of models' files, so as to read
///   each only once;
/// - `genies.lock` and `genies.socket`: the [ShelfClaim] of the Genies open on the shelf.
///
/// The directory is `$XDG_DATA_HOME/genies`, which is usually `~/.local/share/genies`.
public final class Shelf {

    private static final Logger LOG = LoggerFactory.getLogger(Shelf.class);

    private static final ObjectMapper JSON = new ObjectMapper();

    private final Path root;

    public Shelf(Path root) { this.root = root; }

    /// The shelf in the user's data directory.
    public static Shelf standard(Function<String, Optional<String>> environment) {
        Path data = environment.apply("XDG_DATA_HOME").filter(value -> !value.isBlank()).map(Path::of)
                .orElseGet(() -> Path.of(System.getProperty("user.home"), ".local", "share"));
        return new Shelf(data.resolve("genies"));
    }

    public Path root() { return root; }

    /// Where Genies writes what went wrong that it did not expect.
    public Path errorLog() { return root.resolve("errors.log"); }

    /// Where Genies writes what it logged, among it what each genie's lamp reported, such as why
    /// a run failed. See [dev.gui.AppLog].
    public Path appLog() { return root.resolve("genies.log"); }

    /// Where Genies installs Ollama.
    public Path ollama() { return root.resolve("ollama"); }

    /// Where Genies keeps the models ollama.com offered when it last asked.
    public Path ollamaLibrary() { return root.resolve("ollama-library.json"); }

    /// Where Genies keeps what it read from the headers of models' files.
    public Path ollamaHeaders() { return root.resolve("ollama-headers.json"); }

    /// The file whose lock is the [ShelfClaim] on this shelf.
    public Path claimLock() { return root.resolve("genies.lock"); }

    /// Where the Genies that holds the [ShelfClaim] listens for another asking it to show itself.
    public Path claimSocket() { return root.resolve("genies.socket"); }

    /// Whether settings were kept before; not the first time Genies starts.
    public boolean hasSettings() { return Files.exists(root.resolve("settings.json")); }

    /// The lamp directory of the genie `id`.
    public Path lampOf(UUID id) { return root.resolve("lamps").resolve(id.toString()); }

    /// The genies there were when Genies last closed, all asleep, with their cards folded. None,
    /// the first time.
    public Tuple<Genie> genies() {
        Tuple<Genie> genies = Tuple.of(Genie.class);
        for (JsonNode entry : read("genies.json").path("genies")) {
            try {
                Optional<Path> elsewhere = entry.hasNonNull("lamp") ? Optional.of(Path.of(entry.path("lamp").asText())) : Optional.empty();
                Optional<Settings> ownModel = entry.path("model").isObject() ? Optional.of(settingsIn(entry.path("model"))) : Optional.empty();
                genies = genies.add(Genie.asleep(UUID.fromString(entry.path("id").asText()), entry.path("name").asText())
                                         .withElsewhere(elsewhere)
                                         .withOwnModel(ownModel)
                                         .withConversations(Conversations.NONE.withFolded(true)));
            } catch (IllegalArgumentException notAnIdOrAPath) {
                // An entry someone edited by hand into something else is skipped.
                LOG.warn("Skipped an entry of genies.json that names no genie: {}", entry, notAnIdOrAPath);
            }
        }
        return genies;
    }

    /// Keeps the genies, and the lamp's directory of each whose lamp Genies did not make.
    public void keep(Tuple<Genie> genies) throws IOException {
        ArrayNode list = JSON.createArrayNode();
        for (Genie genie : genies) {
            ObjectNode entry = list.addObject().put("id", genie.id().toString()).put("name", genie.name());
            genie.elsewhere().ifPresent(lamp -> entry.put("lamp", lamp.toString()));
            genie.ownModel().ifPresent(own -> entry.set("model", settingsNode(own)));
        }
        ObjectNode file = JSON.createObjectNode();
        file.set("genies", list);
        write("genies.json", file);
    }

    /// The lamps from elsewhere the user removed from Genies, by directory: Genies does not take
    /// them in again when it finds them lit, unless the user adds one by hand.
    public Tuple<Path> removedLamps() {
        Tuple<Path> removed = Tuple.of(Path.class);
        for (JsonNode lamp : read("removed-lamps.json").path("lamps")) removed = removed.add(Path.of(lamp.asText()));
        return removed;
    }

    public void keepRemovedLamps(Tuple<Path> removed) throws IOException {
        ArrayNode list = JSON.createArrayNode();
        for (Path lamp : removed) list.add(lamp.toString());
        ObjectNode file = JSON.createObjectNode();
        file.set("lamps", list);
        write("removed-lamps.json", file);
    }

    /// The palette the user last picked, or none, before they ever did.
    public Optional<Palette> palette() {
        return switch (read("look.json").path("palette").asText()) {
            case "LIGHT" -> Optional.of(Palette.LIGHT);
            case "DARK" -> Optional.of(Palette.DARK);
            default -> Optional.empty();
        };
    }

    /// The palette the user picked; before they ever did, the one that fits the `desktop`, so
    /// that Genies comes light on a light desktop; and the lamp at night when nothing says.
    public Palette paletteOr(SystemLook desktop) {
        return palette().or(desktop::palette).orElse(Palette.DARK);
    }

    public void keep(Palette palette) throws IOException {
        write("look.json", look().put("palette", palette.isDark() ? "DARK" : "LIGHT"));
    }

    /// The language the user last picked, or none, before they ever did. A file from before tone
    /// was kept still reads, in the default tone.
    public Optional<Lang> lang() {
        JsonNode look = read("look.json");
        Optional<Lang.Spoken> spoken = Arrays.stream(Lang.Spoken.values())
                .filter(it -> it.name().equals(look.path("lang").asText()))
                .findFirst();
        if (spoken.isEmpty()) return Optional.empty();
        Lang.Tone tone = Arrays.stream(Lang.Tone.values())
                .filter(it -> it.name().equals(look.path("tone").asText()))
                .findFirst()
                .orElse(Lang.Tone.PLAYFUL);
        return spoken.map(it -> new Lang(it, tone));
    }

    /// The language the user picked; before they ever did, the `desktop`'s, if Genies speaks it;
    /// English otherwise. The tone is the one the user picked; before they ever did, `defaultTone`.
    public Lang langOr(SystemLook desktop, Lang.Tone defaultTone) {
        Lang.Tone tone = keptTone().orElse(defaultTone);
        return lang()
                .map(it -> it.withTone(tone))
                .or(() -> desktop.lang().map(it -> new Lang(it.spoken(), tone)))
                .orElse(new Lang(Lang.Spoken.ENGLISH, tone));
    }

    /// The language and tone the user picked; before they ever did, the desktop's language and
    /// the playful default tone.
    public Lang langOr(SystemLook desktop) {
        return langOr(desktop, Lang.Tone.PLAYFUL);
    }

    /// The tone the user last picked, or none, before they ever did, or in a file from before tone
    /// was kept.
    private Optional<Lang.Tone> keptTone() {
        String name = read("look.json").path("tone").asText();
        return Arrays.stream(Lang.Tone.values()).filter(it -> it.name().equals(name)).findFirst();
    }

    /// Keeps the language the user picked, and leaves the tone as it is kept, or not kept.
    public void keep(Lang.Spoken spoken) throws IOException {
        write("look.json", look().put("lang", spoken.name()));
    }

    /// Keeps the tone the user picked, and leaves the language as it is kept, or not kept.
    public void keep(Lang.Tone tone) throws IOException {
        write("look.json", look().put("tone", tone.name()));
    }

    /// What `look.json` holds, so that keeping the palette keeps the language, and the other way round.
    private ObjectNode look() {
        return read("look.json") instanceof ObjectNode look ? look : JSON.createObjectNode();
    }

    /// The settings as last kept, or the defaults.
    ///
    /// A file from before a server elsewhere could be chosen still reads. Its "hosted service" is
    /// the top-level `service`, `keySource`, `key` and `model`: Eden AI's settings when the
    /// service is Eden AI, and otherwise those of a server elsewhere, which is what it was.
    public Settings settings() {
        return settingsIn(read("settings.json"));
    }

    /// The settings `file` holds, as [#settings()] reads them.
    private static Settings settingsIn(JsonNode file) {
        Settings defaults = Settings.defaults();
        JsonNode local = file.path("local");
        Settings.OnThisMachine onThisMachine = new Settings.OnThisMachine(
                local.path("address").asText(defaults.local().address()), local.path("model").asText(defaults.local().model()));
        if (file.has("edenAi")) {
            JsonNode eden = file.path("edenAi");
            JsonNode elsewhere = file.path("elsewhere");
            return new Settings(placeIn(file.path("place").asText(), defaults.place()),
                    new Settings.EdenAi(keySourceIn(eden), eden.path("key").asText(""),
                                        eden.path("model").asText(defaults.edenAi().model())),
                    new Settings.Elsewhere(elsewhere.path("address").asText(""), elsewhere.path("key").asText(""),
                                           elsewhere.path("model").asText("")),
                    onThisMachine);
        }
        String service = file.path("service").asText(Settings.EDEN_AI_SERVICE);
        String model = file.path("model").asText(defaults.edenAi().model());
        boolean edenAi = Settings.isEdenAi(service);
        boolean chosenHere = file.path("place").asText().equals("THIS_MACHINE");
        return new Settings(chosenHere ? Settings.Place.THIS_MACHINE : edenAi ? Settings.Place.EDEN_AI : Settings.Place.ELSEWHERE,
                edenAi ? new Settings.EdenAi(keySourceIn(file), file.path("key").asText(""), model) : defaults.edenAi(),
                edenAi ? defaults.elsewhere() : new Settings.Elsewhere(service, file.path("key").asText(""), model),
                onThisMachine);
    }

    private static Settings.Place placeIn(String text, Settings.Place otherwise) {
        for (Settings.Place place : Settings.Place.values()) if (place.name().equals(text)) return place;
        return otherwise;
    }

    private static Settings.KeySource keySourceIn(JsonNode settings) {
        return settings.path("keySource").asText().equals("ENTERED") ? Settings.KeySource.ENTERED : Settings.KeySource.ENVIRONMENT;
    }

    /// Keeps the settings, in a file only this user can read. An entered Eden AI key is kept only
    /// while the settings say to use it; a server elsewhere's key is kept while it is entered.
    public void keep(Settings settings) throws IOException {
        write("settings.json", settingsNode(settings));
    }

    /// The settings as they are kept, in `settings.json` and for a genie's own model in `genies.json`.
    private static ObjectNode settingsNode(Settings settings) {
        Settings.EdenAi eden = settings.edenAi();
        ObjectNode file = JSON.createObjectNode().put("place", settings.place().name());
        ObjectNode edenAi = file.putObject("edenAi")
                .put("keySource", eden.keySource().name())
                .put("model", eden.model().strip());
        if (eden.keySource() == Settings.KeySource.ENTERED) edenAi.put("key", eden.key().strip());
        file.putObject("elsewhere")
                .put("address", settings.elsewhere().address().strip())
                .put("key", settings.elsewhere().key().strip())
                .put("model", settings.elsewhere().model().strip());
        file.putObject("local")
                .put("address", settings.local().address().strip())
                .put("model", settings.local().model().strip());
        return file;
    }

    /// The MCP tokens the user pasted, in `mcp-tokens.json`, a file only this user can read,
    /// as the settings with their keys are.
    public McpTokens mcpTokens() {
        return new McpTokens() {
            @Override public Map<String, Credential> of(Path lamp) throws IOException {
                Map<String, Credential> tokens = new LinkedHashMap<>();
                for (var entry : readMcpTokens().path(lamp.toAbsolutePath().normalize().toString()).properties()) {
                    var value = entry.getValue();
                    try {
                        var endpoint = java.net.URI.create(value.path("url").asText());
                        tokens.put(entry.getKey(), new Credential(endpoint, new dev.cli.CliCommand.Secret(value.path("token").asText())));
                    } catch (IllegalArgumentException invalid) {
                        throw new IOException("Invalid entry in " + MCP_TOKENS);
                    }
                }
                return Map.copyOf(tokens);
            }
            @Override public void keep(Path lamp, Map<String, Credential> tokens) throws IOException {
                synchronized (Shelf.this) {
                    ObjectNode all = readMcpTokens();
                    String key = lamp.toAbsolutePath().normalize().toString();
                    if (tokens.isEmpty()) all.remove(key);
                    else {
                        ObjectNode those = all.putObject(key);
                        tokens.forEach((name, credential) -> those.putObject(name)
                            .put("url", credential.endpoint().toString()).put("token", credential.secret().value()));
                    }
                    write(MCP_TOKENS, all);
                }
            }
        };
    }

    private static final String MCP_TOKENS = "mcp-tokens.json";

    private ObjectNode readMcpTokens() throws IOException {
        try {
            JsonNode file = JSON.readTree(Files.readString(root.resolve(MCP_TOKENS), StandardCharsets.UTF_8));
            if (file instanceof ObjectNode all) {
                for (JsonNode lamp : all) {
                    if (!lamp.isObject()) throw new IOException();
                    for (JsonNode entry : lamp)
                        if (!entry.path("url").isTextual() || !entry.path("token").isTextual()) throw new IOException();
                }
                return all;
            }
            throw new IOException();
        } catch (NoSuchFileException missing) {
            return JSON.createObjectNode();
        } catch (IOException unreadable) {
            // Parser messages may quote a portion of the secret file.
            throw new IOException("Could not read " + MCP_TOKENS);
        }
    }

    private JsonNode read(String name) {
        try {
            return JSON.readTree(Files.readString(root.resolve(name), StandardCharsets.UTF_8));
        } catch (NoSuchFileException missing) {
            return JSON.createObjectNode();
        } catch (IOException broken) {   // JacksonException is one too
            LOG.warn("Could not read {}, so Genies goes on as without it", root.resolve(name), broken);
            return JSON.createObjectNode();
        }
    }

    /// Writes a file whole or not at all, readable by this user only.
    private void write(String name, JsonNode content) throws IOException {
        Files.createDirectories(root);
        Path partial = root.resolve("." + name + ".part");
        Files.deleteIfExists(partial);
        Files.createFile(partial, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(partial, content.toPrettyString() + "\n", StandardCharsets.UTF_8);
        Files.move(partial, root.resolve(name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
