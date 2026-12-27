package dev.gui.genie;

import java.io.BufferedReader;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.io.Serial;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import dev.gui.model.Hardware;
import dev.gui.model.Lang;
import dev.gui.model.OllamaSetup;

import io.airlift.compress.v3.zstd.ZstdInputStream;
import sprouts.Tuple;

/// Ollama on this computer: finds it, installs it, starts it, and gets a model ready for genies.
///
/// Genies installs Ollama for this user alone, into a folder of its own, [#home], from Ollama's
/// official Linux archive, without a password. Ollama itself keeps the models in `~/.ollama`. An
/// Ollama installed some other way, on the `PATH`, is used instead. Started by Genies, Ollama outlives
/// it, so a genie left running in the background keeps its model. It holds a model in memory
/// only for a few minutes after the last request.
///
/// Every method blocks, some for minutes; Genies calls them off Swing's event thread. Each one
/// that takes long gives up when its thread is interrupted.
public final class OllamaKeeper {

    private static final Logger LOG = LoggerFactory.getLogger(OllamaKeeper.class);

    private static final ObjectMapper JSON = new ObjectMapper();

    /// Where Ollama answers its own API: on this computer only.
    private static final URI ADDRESS = URI.create("http://127.0.0.1:11434");

    /// Where Ollama's archives are, one for each kind of processor, and one more with what AMD
    /// graphics cards need.
    private static final String DOWNLOADS = "https://ollama.com/download/";

    /// The context of Genies' versions of the models, in tokens. Ollama's own is a few thousand,
    /// which a genie's instructions and the output of its tools overflow: the model then forgets
    /// the start of the conversation, and its task with it.
    static final int CONTEXT = OllamaSetup.CONTEXT;

    /// How long the Ollama Genies stops to update it has to end, before it is ended forcibly.
    private static final Duration STOPPING = Duration.ofSeconds(10);

    /// How long Ollama has to answer a question about itself.
    private static final Duration ASKING = Duration.ofSeconds(5);

    /// How long Linux has to start its Ollama service again: it waits 3 seconds before it does.
    private static final Duration RESTARTING = Duration.ofSeconds(10);

    /// How long Ollama has to start.
    private static final Duration STARTING = Duration.ofSeconds(30);

    /// How long trying a model may take: its first answer loads it from the disk, which takes
    /// minutes for a large model.
    private static final Duration TRYING = Duration.ofMinutes(10);

    /// AMD's vendor number, as Linux lists a graphics card's maker.
    private static final String AMD = "0x1002";

    private final Path home;
    /// See the constructor.
    private final URI address;
    /// See the constructor.
    private final String searchPath;
    /// See the constructor.
    private final Path services;
    /// Held while Genies replaces the Ollama it installed, and while it starts Ollama, so that
    /// a genie that wakes meanwhile does not start the Ollama being replaced.
    private final ReentrantLock swapping = new ReentrantLock();
    private final HttpClient http = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(10)).build();

    /// @param home the folder Genies installs Ollama into, and writes what it says into
    public OllamaKeeper(Path home) {
        this(home, ADDRESS, Optional.ofNullable(System.getenv("PATH")).orElse(""), Path.of("/etc/systemd/system"));
    }

    /// @param address    where Ollama answers, and is started to answer, such as `http://127.0.0.1:11434`
    /// @param searchPath the directories to look for an installed `ollama` in, between colons
    public OllamaKeeper(Path home, URI address, String searchPath) {
        this(home, address, searchPath, home.resolve("no services"));
    }

    /// @param services the folder in which systemd keeps which services Linux starts
    public OllamaKeeper(Path home, URI address, String searchPath, Path services) {
        this.home = home;
        this.address = address;
        this.searchPath = searchPath;
        this.services = services;
    }

    /// Setting Ollama up failed, as [#failure] says. Its message says it in English, for the
    /// error log; the settings say it in the language Genies speaks.
    public static final class Failed extends IOException {
        @Serial private static final long serialVersionUID = 1L;

        private final transient OllamaSetup.Failure failure;

        Failed(OllamaSetup.Failure failure) {
            super(failure.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)));
            this.failure = failure;
        }

        Failed(OllamaSetup.Failure failure, Throwable cause) {
            super(failure.words(new Lang(Lang.Spoken.ENGLISH, Lang.Tone.PLAYFUL)), cause);
            this.failure = failure;
        }

        public OllamaSetup.Failure failure() { return failure; }
    }

    /// How far a download is: `done` bytes of `total`, which is 0 while unknown.
    @FunctionalInterface
    public interface Progress {
        void at(long done, long total);
    }

    /// Whether Ollama is installed, whether it runs, the models it has, and what the computer has
    /// for running them.
    public OllamaSetup.Found look() throws InterruptedException {
        String version = "";
        Tuple<String> models = Tuple.of(String.class);
        try {
            version = get("version").path("version").asText("");
            for (JsonNode model : get("tags").path("models")) models = models.add(model.path("name").asText());
        } catch (IOException notRunning) {
            // Then there is no version and there are no models.
        }
        Optional<Path> program = program();
        return new OllamaSetup.Found(program.map(Path::toString).orElse(""), version, models, hardware(), program.equals(own()));
    }

    /// Installs Ollama into [#home], replacing what was there only once the new one is whole. A
    /// computer with an AMD graphics card gets a second archive, with what Ollama needs for it,
    /// whose download `forAmd` follows.
    public void install(Progress progress, Progress forAmd) throws IOException, InterruptedException {
        swapIn(download(progress, forAmd));
    }

    /// Downloads the newest Ollama, and unpacks it beside [#home], where it waits to replace it.
    /// What was unpacked of a download that fails, or is stopped, is deleted.
    private Path download(Progress progress, Progress forAmd) throws IOException, InterruptedException {
        String processor = System.getProperty("os.arch").equals("aarch64") ? "arm64" : "amd64";
        Path partial = Path.of(home + ".part");
        deleteAll(partial);
        Files.createDirectories(partial);
        try {
            unpack(URI.create(DOWNLOADS + "ollama-linux-" + processor + ".tar.zst"), partial, OllamaSetup.Failure.DownloadFailed::new, progress);
            if (!amdCards().isEmpty()) unpack(URI.create(DOWNLOADS + "ollama-linux-" + processor + "-rocm.tar.zst"), partial,
                            OllamaSetup.Failure.AmdDownloadFailed::new, forAmd);
        } catch (IOException | InterruptedException | RuntimeException failed) {
            // What was unpacked so far can be gigabytes, and is of no use to anyone.
            try {
                deleteAll(partial);
            } catch (IOException stillThere) {
                failed.addSuppressed(stillThere);
            }
            throw failed;
        }
        return partial;
    }

    /// Replaces [#home] with the Ollama unpacked in `partial`, keeping what Ollama said when it last ran.
    private void swapIn(Path partial) throws IOException {
        Path log = home.resolve("serve.log");
        if (Files.exists(log)) Files.move(log, partial.resolve("serve.log"), StandardCopyOption.REPLACE_EXISTING);
        deleteAll(home);
        Files.move(partial, home, StandardCopyOption.ATOMIC_MOVE);
    }

    /// Updates the Ollama Genies installed to the newest. It downloads the newest first, while the
    /// Ollama there goes on answering; only then does it stop that one, put the newest in its
    /// place, and start it. Whatever fails, and if the user stops it, Genies starts Ollama again,
    /// the new one or the old. Any other Ollama is left as it is: one that still answers once
    /// Genies stopped its own fails the update.
    ///
    /// Meanwhile, Ollama is not started for a genie that wakes ([#start]): that waits until the
    /// new one is in place.
    ///
    /// @param stopping told once Ollama is being stopped
    public void update(Runnable stopping, Progress progress, Progress forAmd) throws IOException, InterruptedException {
        Optional<Path> own = own();
        if (own.isEmpty() || !program().equals(own)) throw new Failed(new OllamaSetup.Failure.NotInstalled());
        String before = version().orElse("");
        Path partial = download(progress, forAmd);
        swapping.lockInterruptibly();
        Exception failure = null;
        try {
            try {
                stopping.run();
                stop(own.get());
                if (isRunning()) throw new Failed(new OllamaSetup.Failure.AnotherOllamaAnswers());
                swapIn(partial);
            } catch (IOException | InterruptedException | RuntimeException failed) {
                failure = failed;
            }
            try {
                deleteAll(partial);
            } catch (IOException stillThere) {
                if (failure != null) failure.addSuppressed(stillThere);
            }
            // Ollama answers again, whatever happened: the genies need it. Stopped by the user,
            // the thread is interrupted, which waiting for Ollama to start would not survive.
            boolean interrupted = Thread.interrupted();
            try {
                serve();
            } catch (IOException | InterruptedException notStarted) {
                if (failure != null) failure.addSuppressed(notStarted);
                else failure = notStarted;
            }
            if (interrupted) Thread.currentThread().interrupt();
        } finally {
            swapping.unlock();
        }
        switch (failure) {
            case null -> {}
            case IOException it -> throw it;
            case InterruptedException it -> throw it;
            case RuntimeException it -> throw it;
            default -> throw new IllegalStateException(failure);
        }
        String after = version().orElse("");
        if (!before.isEmpty() && !OllamaSetup.isNewer(after, before)) throw new Failed(new OllamaSetup.Failure.NotUpdated(after));
    }

    /// Ends every `ollama serve` that runs the program `program`, gently first. A process is
    /// taken to run it when its program is the same file, however either path reaches it.
    private static void stop(Path program) throws InterruptedException {
        List<ProcessHandle> serving = ProcessHandle.allProcesses()
            .filter(it -> it.info().command().map(command -> sameFile(command, program)).orElse(false))
            .filter(it -> it.info().arguments().map(arguments -> List.of(arguments).contains("serve")).orElse(false))
            .toList();
        for (ProcessHandle process : serving) process.destroy();
        Instant until = Instant.now().plus(STOPPING);
        for (ProcessHandle process : serving) {
            while (process.isAlive() && Instant.now().isBefore(until)) Thread.sleep(100);
            if (process.isAlive()) process.destroyForcibly();
        }
        // Once ended, Ollama lets go of its port a moment later.
        Instant free = Instant.now().plus(STOPPING);
        while (!serving.isEmpty() && Instant.now().isBefore(free) && serving.stream().anyMatch(ProcessHandle::isAlive)) Thread.sleep(100);
    }

    private static boolean sameFile(String command, Path program) {
        try {
            return Files.isSameFile(Path.of(command), program);
        } catch (IOException | RuntimeException unreadable) {
            return false;
        }
    }

    /// The version of the Ollama answering on this computer, if one answers.
    private Optional<String> version() throws InterruptedException {
        try {
            String version = get("version").path("version").asText("");
            return version.isEmpty() ? Optional.empty() : Optional.of(version);
        } catch (IOException notRunning) {
            return Optional.empty();
        }
    }

    /// Starts Ollama, unless it runs already, and waits until it answers.
    ///
    /// Where Linux itself runs Ollama as a service, as Ollama's own installer sets it up, Linux
    /// starts it again some seconds after it ended. That one is waited for first: its models are
    /// the service's, and an Ollama started by Genies meanwhile would take its address, and have
    /// none of them.
    public void start() throws IOException, InterruptedException {
        swapping.lockInterruptibly();
        try {
            if (isAService()) awaitAnswer(RESTARTING);
            serve();
        } finally {
            swapping.unlock();
        }
    }

    private void serve() throws IOException, InterruptedException {
        if (isRunning()) return;
        Path program = program().orElseThrow(() -> new Failed(new OllamaSetup.Failure.NotInstalled()));
        Files.createDirectories(home);
        Path log = home.resolve("serve.log");
        // In a session of its own, so that closing the terminal Genies was started from does not
        // end it too.
        ProcessBuilder serve = new ProcessBuilder("setsid", program.toString(), "serve")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        serve.environment().put("OLLAMA_HOST", address.getAuthority());
        try {
            serve.start();
        } catch (IOException noSetsid) {
            serve.command(program.toString(), "serve").start();
        }
        if (!awaitAnswer(STARTING)) throw new Failed(new OllamaSetup.Failure.DidNotStart(STARTING.toSeconds(), log.toString()));
    }

    /// Waits until Ollama answers, for at most `time`.
    ///
    /// @return whether it does
    private boolean awaitAnswer(Duration time) throws InterruptedException {
        Instant until = Instant.now().plus(time);
        while (Instant.now().isBefore(until)) {
            if (isRunning()) return true;
            Thread.sleep(500);
        }
        return false;
    }

    /// Whether Linux starts Ollama by itself, as a service of systemd's that is switched on:
    /// systemd keeps a link to each in the folder of what wants it.
    private boolean isAService() {
        try (DirectoryStream<Path> wanting = Files.newDirectoryStream(services, "*.wants")) {
            for (Path folder : wanting) if (Files.exists(folder.resolve("ollama.service"), LinkOption.NOFOLLOW_LINKS)) return true;
        } catch (IOException | DirectoryIteratorException noSystemd) {
            // Then nothing but Genies starts it.
        }
        return false;
    }

    /// Downloads `model` into Ollama. Ollama keeps what it downloaded of a model that was
    /// stopped, and goes on from there the next time.
    public void pull(String model, Progress progress) throws IOException, InterruptedException {
        // Without a timeout: it would cover the whole answer, which goes on for as long as the
        // download does. The user can stop it.
        HttpResponse<InputStream> response = send(post("pull", JSON.createObjectNode().put("model", model)).build(),
                                                  HttpResponse.BodyHandlers.ofInputStream());
        Map<String, long[]> layers = new HashMap<>();
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            for (String line = lines.readLine(); line != null; line = lines.readLine()) {
                if (Thread.interrupted()) throw new InterruptedException();
                JsonNode said = JSON.readTree(line);
                String error = said.path("error").asText("");
                if (error.contains("file does not exist"))
                    throw new Failed(new OllamaSetup.Failure.NoSuchModel(model));
                if (!error.isEmpty()) throw new Failed(new OllamaSetup.Failure.CouldNotDownload(model, error));
                if (said.path("status").asText().equals("success")) return;
                if (said.has("total")) layers.put(said.path("digest").asText(), new long[] { said.path("completed").asLong(), said.path("total").asLong() });
                long done = layers.values().stream().mapToLong(it -> it[0]).sum();
                long all = layers.values().stream().mapToLong(it -> it[1]).sum();
                if (all > 0) progress.at(done, all);
            }
        } catch (Failed said) {
            throw said;
        } catch (InterruptedIOException stopped) {
            throw stopped;
        } catch (IOException brokeOff) {
            throw new Failed(new OllamaSetup.Failure.StoppedDownloading(model), brokeOff);
        }
        throw new Failed(new OllamaSetup.Failure.StoppedDownloading(model));
    }

    /// Makes Genies' version of `model`, named [OllamaSetup#PREFIX] and the model, with a context
    /// large enough for a genie, once it is sure the model can use tools, as a genie must.
    public void prepare(String model) throws IOException, InterruptedException {
        JsonNode shown = ask(post("show", JSON.createObjectNode().put("model", model), ASKING));
        boolean tools = false;
        for (JsonNode capability : shown.path("capabilities")) tools |= capability.asText().equals("tools");
        if (!tools) throw new Failed(new OllamaSetup.Failure.CannotUseTools(model));
        ObjectNode create = JSON.createObjectNode().put("model", OllamaSetup.PREFIX + model).put("from", model).put("stream", false);
        create.putObject("parameters").put("num_ctx", CONTEXT);
        ask(post("create", create, Duration.ofMinutes(2)));
    }

    /// Asks `model` for one word, to be sure it loads and answers. Genies' other models are
    /// unloaded first: Ollama keeps a model in memory for minutes after its last answer, and two
    /// at once may be more than the computer has room for. One that a genie still answers with
    /// finishes that answer first, and is loaded again for the next.
    public void tryOut(String model) throws IOException, InterruptedException {
        try {
            for (JsonNode loaded : get("ps").path("models")) {
                String name = loaded.path("name").asText();
                if (name.startsWith(OllamaSetup.PREFIX) && !name.equals(model))
                    ask(post("generate", JSON.createObjectNode().put("model", name).put("keep_alive", 0), ASKING));
            }
        } catch (IOException notUnloaded) {
            // Then Ollama unloads it by itself in some minutes. The new model may fit all the same.
            LOG.debug("Could not unload the model used until now", notUnloaded);
        }
        ObjectNode chat = JSON.createObjectNode().put("model", model).put("stream", false);
        chat.putArray("messages").addObject().put("role", "user").put("content", "Say hello.");
        chat.putObject("options").put("num_predict", 1);
        ask(post("chat", chat, TRYING));
    }

    // ─── what the computer has ─────────────────────────────────────────────────────────────

    /// The computer's memory, how much of it is free, and its best graphics card that a model can run on.
    static Hardware hardware() throws InterruptedException {
        long memory = 0;
        long free = 0;
        try {
            String meminfo = Files.readString(Path.of("/proc/meminfo"));
            memory = memoryIn(meminfo);
            free = memoryIn(meminfo, "MemAvailable:");
        } catch (IOException unreadable) {
            // Then the memory is unknown, and Genies says so.
        }
        List<Hardware.Graphics> cards = new ArrayList<>(nvidiaIn(output("nvidia-smi", "--query-gpu=name,memory.total", "--format=csv,noheader,nounits")));
        cards.addAll(amdCards());
        Optional<Hardware.Graphics> best = cards.stream().max(Comparator.comparingLong(Hardware.Graphics::memory));
        return new Hardware(memory, best, free);
    }

    /// The AMD graphics cards with memory of their own, enough to run a model, as Linux lists them.
    private static List<Hardware.Graphics> amdCards() {
        List<Hardware.Graphics> cards = new ArrayList<>();
        try (DirectoryStream<Path> drm = Files.newDirectoryStream(Path.of("/sys/class/drm"), "card[0-9]*")) {
            for (Path card : drm) {
                Path device = card.resolve("device");
                if (!Files.isReadable(device.resolve("mem_info_vram_total"))
                        || !Files.readString(device.resolve("vendor")).strip().equals(AMD)) continue;
                long memory = Long.parseLong(Files.readString(device.resolve("mem_info_vram_total")).strip());
                Path product = device.resolve("product_name");
                String name = Files.isReadable(product) ? Files.readString(product).strip() : "";
                if (memory >= Hardware.LEAST_GRAPHICS_MEMORY) cards.add(new Hardware.Graphics(name.isEmpty() ? "AMD Radeon" : name, memory));
            }
        } catch (IOException | NumberFormatException unreadable) {
            // A card that cannot be read counts as none.
        }
        return cards;
    }

    /// The memory in `/proc/meminfo`, in bytes, or 0.
    static long memoryIn(String meminfo) {
        return memoryIn(meminfo, "MemTotal:");
    }

    /// What `/proc/meminfo` says for `label`, in bytes, or 0: `MemAvailable:` is what programs
    /// can still take, with what Linux only keeps files in counted as free.
    static long memoryIn(String meminfo, String label) {
        for (String line : meminfo.lines().toList())
            if (line.startsWith(label)) return Long.parseLong(line.replaceAll("\\D", "")) * 1024;
        return 0;
    }

    /// The cards with enough memory to run a model, of those that `nvidia-smi
    /// --query-gpu=name,memory.total --format=csv,noheader,nounits` lists one on each line, such
    /// as `NVIDIA GeForce RTX 4070, 12282`, in mebibytes.
    static List<Hardware.Graphics> nvidiaIn(String output) {
        List<Hardware.Graphics> cards = new ArrayList<>();
        for (String line : output.lines().toList()) {
            int comma = line.lastIndexOf(',');
            if (comma < 0) continue;
            try {
                long memory = Long.parseLong(line.substring(comma + 1).strip()) << 20;
                if (memory >= Hardware.LEAST_GRAPHICS_MEMORY) cards.add(new Hardware.Graphics(line.substring(0, comma).strip(), memory));
            } catch (NumberFormatException notACard) {
                // nvidia-smi said something else, such as that it found no driver.
            }
        }
        return cards;
    }

    // ─── the rest ──────────────────────────────────────────────────────────────────────────

    /// The `ollama` program Genies installed, if it did.
    private Optional<Path> own() {
        Path own = home.resolve("bin").resolve("ollama");
        return Files.isExecutable(own) ? Optional.of(own) : Optional.empty();
    }

    /// The `ollama` program: one installed on the `PATH`, or else Genies' own.
    public Optional<Path> program() {
        for (String directory : searchPath.split(":", -1)) {
            if (directory.isEmpty()) continue;
            Path found = Path.of(directory, "ollama");
            if (Files.isExecutable(found)) return Optional.of(found);
        }
        Path own = home.resolve("bin").resolve("ollama");
        return Files.isExecutable(own) ? Optional.of(own) : Optional.empty();
    }

    private boolean isRunning() throws InterruptedException {
        try {
            get("version");
            return true;
        } catch (IOException notRunning) {
            return false;
        }
    }

    /// Downloads the archive at `archive` and unpacks it into `into` as it arrives, with `tar`.
    /// When the download breaks off, `brokeOff` says so, with why.
    private void unpack(URI archive, Path into, Function<String, OllamaSetup.Failure> brokeOff, Progress progress)
            throws IOException, InterruptedException {
        HttpResponse<InputStream> response;
        try {
            response = http.send(HttpRequest.newBuilder(archive).build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (ConnectException | HttpConnectTimeoutException notReached) {
            throw new Failed(new OllamaSetup.Failure.OllamaComNotReached(), notReached);
        }
        if (response.statusCode() != 200) {
            response.body().close();
            throw new Failed(new OllamaSetup.Failure.ArchiveRefused(response.statusCode(), archive.toString()));
        }
        long total = response.headers().firstValueAsLong("content-length").orElse(0);
        long[] arrived = { 0 };
        Process tar = new ProcessBuilder("tar", "-x", "-C", into.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        // Read as it comes: on a full disk tar complains once for every file, and a pipe nobody
        // reads fills up and stops tar, and with it the download, for good.
        FutureTask<String> said = new FutureTask<>(() -> new String(tar.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).strip());
        Thread.ofVirtual().name("tar-errors").start(said);
        try (InputStream counted = new FilterInputStream(response.body()) {
                 @Override public int read(byte[] buffer, int offset, int length) throws IOException {
                     int read = super.read(buffer, offset, length);
                     if (read > 0) arrived[0] += read;
                     return read;
                 }
             };
             InputStream unpacked = new ZstdInputStream(counted);
             OutputStream toTar = tar.getOutputStream()) {
            byte[] buffer = new byte[1 << 16];
            long shown = -1;
            for (int read = unpacked.read(buffer); read >= 0; read = unpacked.read(buffer)) {
                if (Thread.interrupted()) {
                    // Ended before anyone deletes what it unpacked, or it would go on writing there.
                    tar.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
                    throw new InterruptedException();
                }
                toTar.write(buffer, 0, read);
                // Once for each megabyte, which is often enough to look smooth.
                if (arrived[0] >> 20 != shown) {
                    shown = arrived[0] >> 20;
                    progress.at(arrived[0], total);
                }
            }
        } catch (IOException failed) {
            // Ended before anyone deletes what it unpacked, or it would go on writing there.
            tar.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            // A tar that stopped on its own, as on a full disk, makes the write fail with a broken
            // pipe, which says nothing; what tar said is the reason.
            String complaints = lastComplaints(said);
            throw new Failed(brokeOff.apply(complaints.isEmpty()
                    ? Optional.ofNullable(failed.getMessage()).orElse(failed.toString()) : complaints), failed);
        }
        if (tar.waitFor() == 0) return;
        throw new Failed(new OllamaSetup.Failure.UnpackingFailed(lastComplaints(said)));
    }

    /// The last lines tar wrote on its error output, once it has ended: on a full disk the same
    /// complaint comes for every file.
    private static String lastComplaints(FutureTask<String> said) throws InterruptedException {
        String complaints;
        try {
            complaints = said.get(10, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException unreadable) {
            return "";
        }
        List<String> lines = complaints.lines().toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - 5), lines.size()));
    }

    private JsonNode get(String path) throws IOException, InterruptedException {
        return ask(HttpRequest.newBuilder(URI.create(address + "/api/" + path)).timeout(ASKING).build());
    }

    /// A request to Ollama with `body`, whose whole answer must have arrived within `timeout`.
    private HttpRequest post(String path, ObjectNode body, Duration timeout) {
        return post(path, body).timeout(timeout).build();
    }

    /// A request to Ollama with `body`, whose answer may take as long as it takes.
    private HttpRequest.Builder post(String path, ObjectNode body) {
        return HttpRequest.newBuilder(URI.create(address + "/api/" + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
    }

    /// Ollama's answer to `request`; when Ollama refuses, what it said, or its status.
    private JsonNode ask(HttpRequest request) throws IOException, InterruptedException {
        HttpResponse<String> response = send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        JsonNode answer = JSON.readTree(response.body().isBlank() ? "{}" : response.body());
        if (response.statusCode() / 100 != 2)
            throw new Failed(answer.hasNonNull("error") ? new OllamaSetup.Failure.Said(answer.path("error").asText())
                                                        : new OllamaSetup.Failure.Answered(response.statusCode()));
        return answer;
    }

    private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> body) throws IOException, InterruptedException {
        try {
            return http.send(request, body);
        } catch (ConnectException notRunning) {
            throw new Failed(new OllamaSetup.Failure.NotAnswering(), notRunning);
        }
    }

    /// What `command` printed, or nothing when it is not there or fails.
    private static String output(String... command) throws InterruptedException {
        try {
            Process process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            // What it prints is short, so it ends without anyone reading it; one that hangs is let go.
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroy();
                return "";
            }
            return process.exitValue() == 0 ? new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8) : "";
        } catch (IOException notThere) {
            return "";
        }
    }

    private static void deleteAll(Path directory) throws IOException {
        if (!Files.exists(directory)) return;
        try (Stream<Path> all = Files.walk(directory)) {
            for (Path path : all.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }
}
