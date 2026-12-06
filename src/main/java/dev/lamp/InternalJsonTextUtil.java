package dev.lamp;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/// Checks on the JSON text and the ids that clients hand to the public types, so that a value
/// the engine would refuse cannot be made.
final class InternalJsonTextUtil {

    /// Refuses text after the value, so that `{"a":1} x` is not read as `{"a":1}`.
    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /// The longest id a message or a tool call may have, in characters.
    static final int LONGEST_ID = 256;

    private InternalJsonTextUtil() {}

    /// `text` read as one JSON value, of any kind, `null` among them.
    ///
    /// @throws IllegalArgumentException when it is not exactly one JSON value
    static JsonNode requireJson(String text, String what) {
        try {
            JsonNode value = MAPPER.readTree(text);
            if (value == null || value.isMissingNode()) throw new IllegalArgumentException(what + " is not JSON: it is empty");
            return value;
        } catch (JacksonException notJson) {
            throw new IllegalArgumentException(what + " is not JSON: " + notJson.getOriginalMessage(), notJson);
        }
    }

    /// @throws IllegalArgumentException when `text` is not one JSON object
    static void requireObject(String text, String what) {
        if (!requireJson(text, what).isObject()) throw new IllegalArgumentException(what + " must be a JSON object");
    }

    /// @throws IllegalArgumentException when `id` is blank, longer than [#LONGEST_ID], or holds
    ///                                  white space or control characters
    static void requireId(String id, String of) {
        if (id.isEmpty() || id.length() > LONGEST_ID || !id.codePoints().allMatch(c -> c > ' ' && !Character.isISOControl(c) && !Character.isWhitespace(c)))
            throw new IllegalArgumentException("not an id " + of + " can have: \"" + id + "\"; an id is 1 to "
                    + LONGEST_ID + " characters without spaces or control characters");
    }
}
