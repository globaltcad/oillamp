package dev.oillamp;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/// Completes a model service's list of models with what pi needs to offer them: which of Ollama's
/// models can see pictures, and an endpoint for each model of a service that knows no endpoints.
///
/// pi asks for Eden AI's `/models?view=models`, whose entries have the `endpoints` that Eden AI can
/// send a request to, and leaves out a model without any (pi-edenai, `mapCatalog` in `index.ts`).
/// Ollama and other services ignore the `view` and answer with their plain list. Without endpoints in
/// it, pi would offer none of their models.
///
/// pi shows a model pictures only when the model's entry in the service's `/models` has `"image"`
/// among its `capabilities.input_modalities`, as Eden AI's entries do (pi-edenai, `mapEdenModel` in
/// `index.ts`). Ollama's entries have no `capabilities`. Its own API says it for one model at a
/// time: `POST /api/show` answers with `"capabilities": ["completion", "vision"]`.
///
/// Pure: [Egress] asks the service, and this decides what to ask and what the answers mean. Whatever
/// is not understood leaves the list as the service wrote it.
final class ModelListUtil {

    /// The most models asked about.
    private static final int MOST_ASKED = 200;

    private ModelListUtil() {}

    /// Where the service `service` would describe its models if it is Ollama: `/api/show` beside
    /// the `/v1` its OpenAI-style API is under. Empty for a service under any other path, such as
    /// Eden AI.
    static Optional<URI> describing(URI service) {
        String path = Optional.ofNullable(service.getRawPath()).orElse("").replaceAll("/+$", "");
        if (!path.endsWith("/v1")) return Optional.empty();
        return Optional.of(service.resolve(path.substring(0, path.length() - "v1".length()) + "api/show"));
    }

    /// Whether a request for `target` on `service` asks for its list of models.
    static boolean asksForTheList(URI service, String method, String target) {
        String path = Optional.ofNullable(service.getRawPath()).orElse("").replaceAll("/+$", "");
        return method.equals("GET") && target.replaceFirst("\\?.*", "").equals(path + "/models");
    }

    /// Whether the list asked for with `target` is Eden AI's view of its models with their endpoints.
    static boolean asksForEndpoints(String target) {
        int query = target.indexOf('?');
        return query >= 0 && List.of(target.substring(query + 1).split("&", -1)).contains("view=models");
    }

    /// A list of models as a service answered with it.
    ///
    /// @param head the answer's status line and headers
    /// @param json the list
    record Answered(List<String> head, ObjectNode json) {

        /// The ids of the models whose entry does not say what they can do.
        List<String> unclear() {
            List<String> ids = new ArrayList<>();
            for (JsonNode model : json.path("data"))
                if (isUnclear(model) && ids.size() < MOST_ASKED) ids.add(model.path("id").asText());
            return ids;
        }

        private static boolean isUnclear(JsonNode model) {
            return model.isObject() && model.path("id").isTextual() && !model.has("capabilities");
        }

        /// Whether the list has models, and the service speaks of endpoints in none of them. A list
        /// that has them for some models is the service's own word on the others too.
        boolean knowsNoEndpoints() {
            boolean models = false;
            for (JsonNode model : json.path("data")) {
                if (model.has("endpoints")) return false;
                models |= model.path("id").isTextual();
            }
            return models;
        }

        /// The answer, with `seeing` among the unclear models said to take pictures, and with
        /// `endpoints`, each model as its own one endpoint.
        byte[] with(Set<String> seeing, boolean endpoints) {
            ObjectNode completed = json.deepCopy();
            for (JsonNode model : completed.path("data"))
                if (isUnclear(model) && seeing.contains(model.path("id").asText()))
                    ((ObjectNode) model).putObject("capabilities").putArray("input_modalities").add("text").add("image");
            if (endpoints)
                for (JsonNode model : completed.path("data"))
                    if (model instanceof ObjectNode entry && entry.path("id").isTextual())
                        entry.putArray("endpoints").addObject().put("id", entry.path("id").asText());
            byte[] body = completed.toString().getBytes(StandardCharsets.UTF_8);
            StringBuilder written = new StringBuilder();
            for (String line : head) {
                String name = nameOf(line);
                if (!name.equals("content-length") && !name.equals("transfer-encoding") && !name.equals("etag")) written.append(line).append("\r\n");
            }
            byte[] start = written.append("Content-Length: ").append(body.length).append("\r\n\r\n").toString().getBytes(StandardCharsets.ISO_8859_1);
            ByteArrayOutputStream whole = new ByteArrayOutputStream(start.length + body.length);
            whole.writeBytes(start);
            whole.writeBytes(body);
            return whole.toByteArray();
        }
    }

    /// How much of an answer has arrived.
    enum Arrived {
        /// More has to come, or the end of the connection.
        A_PART,
        /// All of it, by its own account, so that nobody has to wait for the end of the connection.
        ALL,
        /// Enough to know that it is no list that [#read(byte[])] could read.
        SOMETHING_ELSE
    }

    static Arrived arrived(byte[] soFar) {
        String text = new String(soFar, StandardCharsets.ISO_8859_1);
        int end = text.indexOf("\r\n\r\n");
        if (end < 0) return Arrived.A_PART;
        List<String> head = List.of(text.substring(0, end).split("\r\n", -1));
        if (!isReadable(head)) return Arrived.SOMETHING_ELSE;
        String rest = text.substring(end + 4);
        boolean all = header(head, "transfer-encoding").isPresent()
                ? unchunked(rest).isPresent()
                : header(head, "content-length").filter(length -> length.equals(String.valueOf(rest.length()))).isPresent();
        return all ? Arrived.ALL : Arrived.A_PART;
    }

    private static boolean isReadable(List<String> head) {
        return head.getFirst().matches("HTTP/1\\.[01] 200( .*)?") && header(head, "content-encoding").isEmpty();
    }

    /// Reads the bytes of a whole HTTP answer. Empty when it is not a list of models that could be
    /// read, such as an error, or one that is compressed or cut short.
    static Optional<Answered> read(byte[] answer) {
        // ISO-8859-1 has one character for each byte, so positions in the text are positions in the bytes.
        String text = new String(answer, StandardCharsets.ISO_8859_1);
        int end = text.indexOf("\r\n\r\n");
        if (end < 0) return Optional.empty();
        List<String> head = List.of(text.substring(0, end).split("\r\n", -1));
        if (!isReadable(head)) return Optional.empty();
        String rest = text.substring(end + 4);
        Optional<String> body;
        if (header(head, "transfer-encoding").isPresent())
            body = header(head, "transfer-encoding").filter("chunked"::equalsIgnoreCase).flatMap(chunked -> unchunked(rest));
        else body = Optional.of(rest).filter(all -> header(head, "content-length").map(length -> length.equals(String.valueOf(all.length()))).orElse(true));
        return body.flatMap(all -> JsonUtil.parse(new String(all.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8)))
                .filter(ObjectNode.class::isInstance).map(json -> new Answered(head, (ObjectNode) json))
                .filter(list -> list.json().path("data").isArray());
    }

    /// A body sent in chunks, put together.
    private static Optional<String> unchunked(String chunks) {
        StringBuilder body = new StringBuilder();
        int at = 0;
        while (true) {
            int line = chunks.indexOf("\r\n", at);
            if (line < 0) return Optional.empty();
            String size = chunks.substring(at, line).replaceFirst(";.*", "").strip();
            if (!size.matches("[0-9A-Fa-f]{1,7}")) return Optional.empty();
            int length = Integer.parseInt(size, 16);
            if (length == 0) return Optional.of(body.toString());
            int from = line + 2;
            if (from + length + 2 > chunks.length()) return Optional.empty();
            body.append(chunks, from, from + length);
            at = from + length + 2;
        }
    }

    private static Optional<String> header(List<String> head, String name) {
        return head.stream().skip(1).filter(line -> nameOf(line).equals(name)).map(line -> line.substring(line.indexOf(':') + 1).strip()).findFirst();
    }

    private static String nameOf(String line) {
        return line.indexOf(':') < 0 ? "" : line.substring(0, line.indexOf(':')).strip().toLowerCase(Locale.ROOT);
    }

    /// What `/api/show` is asked about a model.
    static String question(String model) { return JsonUtil.object().put("model", model).toString(); }

    /// What a service said about one model.
    enum Description {
        /// The model can see pictures.
        SEES,
        /// Ollama answered, but not that the model sees: it does not, or Ollama could not say.
        NO_PICTURES,
        /// The answer is not Ollama's.
        NOT_OLLAMA
    }

    static Description description(String answer) {
        JsonNode json = JsonUtil.parse(answer).orElse(JsonUtil.object());
        for (JsonNode capability : json.path("capabilities")) if (capability.asText().equals("vision")) return Description.SEES;
        // Ollama's errors are a text. Those of other services are an object, or have another name.
        return json.path("capabilities").isArray() || json.path("error").isTextual() ? Description.NO_PICTURES : Description.NOT_OLLAMA;
    }
}
