package dev.lamp;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import com.fasterxml.jackson.core.JacksonException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

import sprouts.Tuple;

/// How a [LampEvent] travels between processes: one JSON object per event, on one line.
///
/// The engine writes events this way to its standard output when an application started it; the
/// application reads them back into the same values. Both ends use this class, but a follower
/// can be newer than the supervisor of an already-running session.
///
/// The format follows the records themselves, so a new kind of event needs no code here:
///
/// - a record becomes an object with one field per component, plus `"type"` (its simple name)
///   when it is one of the cases of a sealed interface, such as `{"type":"Ok","area":…,"text":…}`;
/// - a `Tuple` becomes an array, an `Optional` its value or nothing, an enum its name;
/// - a list missing from an object, as from an older engine, reads as empty;
/// - an id ([LampId]), a `Path` and a `URI` become their text, a `Duration` and an `Instant` their
///   ISO-8601 text such as `"PT1.5S"`.
///
/// Reading accepts only the types a [LampEvent] is made of, and anything it does not understand
/// (for example an event kind from a newer oillamp) is read as nothing rather than as an error.
final class InternalEventJsonUtil {

    private static final Logger LOG = LoggerFactory.getLogger(InternalEventJsonUtil.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

    private record MayBeMissing(Class<?> type, String property){}
    private static final Tuple<MayBeMissing> ALLOWED_TO_BE_MISSING = Tuple.of(
            new MayBeMissing(LampWebPort.class, "program"),
            new MayBeMissing(LampEvent.WebPortAsked.class, "program")
    );


    /// Refuses text after the value, so that `{"a":1} x` is not read as `{"a":1}`.
    private static final ObjectMapper STRICT = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    /// The longest id a message or a tool call may have, in characters.
    static final int LONGEST_ID = 256;

    /// The longest name a branch can be given.
    private static final int LONGEST_BRANCH_NAME = 64;

    private InternalEventJsonUtil() {}

    // ─── checks on what clients hand to the public types, so that a value the engine would
    //     refuse cannot be made ───────────────────────────────────────────────────────────

    /// `text` read as one JSON value, of any kind, `null` among them.
    ///
    /// @throws IllegalArgumentException when it is not exactly one JSON value
    static JsonNode requireJson(String text, String what) {
        try {
            JsonNode value = STRICT.readTree(text);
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

    /// @throws IllegalArgumentException when `name` cannot be a branch's, as [LampId.Branch] says,
    ///                                  in the words `oillamp history <dir> branch` refuses it with
    static void requireBranchName(String name) {
        if (name.length() > LONGEST_BRANCH_NAME)
            throw notABranchName(name, "a branch's name is at most " + LONGEST_BRANCH_NAME + " characters long");
        if (!name.matches("[a-z0-9][a-z0-9._-]*"))
            throw notABranchName(name, "a branch's name is made of lowercase letters, digits, '-', '_' and '.', "
                                     + "and begins with a letter or a digit");
        if (name.contains("..") || name.endsWith(".") || name.endsWith(".lock"))
            throw notABranchName(name, "a branch's name cannot hold '..', or end in '.' or '.lock', which git refuses");
    }

    private static IllegalArgumentException notABranchName(String name, String why) {
        return new IllegalArgumentException("the branch name '" + name + "': " + why);
    }

    /// @throws IllegalArgumentException when `id` is blank, longer than [#LONGEST_ID], or holds
    ///                                  white space or control characters
    static void requireId(String id, String of) {
        if (id.isEmpty() || id.length() > LONGEST_ID || !id.codePoints().allMatch(c -> c > ' ' && !Character.isISOControl(c) && !Character.isWhitespace(c)))
            throw new IllegalArgumentException("not an id " + of + " can have: \"" + id + "\"; an id is 1 to "
                    + LONGEST_ID + " characters without spaces or control characters");
    }

    // ─── events ──────────────────────────────────────────────────────────────────────────

    static String write(LampEvent event) {
        return encode(event).toString();
    }

    /// Any other value of this package in the same form, such as a [LampPrompt] on its way to the
    /// engine.
    static String writeValue(Record value) {
        return encode(value).toString();
    }

    /// Reads a value [#writeValue] wrote, checked as its constructors check it.
    ///
    /// @throws IllegalArgumentException when `json` is not such a value
    static <T extends Record> T readValue(String json, Class<T> type) {
        try {
            JsonNode node = STRICT.readTree(json);
            if (node == null || !node.isObject()) throw new IllegalArgumentException("not a JSON object");
            return type.cast(decode(node, type));
        } catch (JacksonException notJson) {
            throw new IllegalArgumentException("not a " + type.getSimpleName() + ": " + notJson.getOriginalMessage(), notJson);
        } catch (ClassCastException | NullPointerException | IllegalArgumentException wrong) {
            throw new IllegalArgumentException("not a " + type.getSimpleName() + ": " + wrong.getMessage(), wrong);
        }
    }

    static Optional<LampEvent> read(String line) {
        try {
            JsonNode node = MAPPER.readTree(line);
            return Optional.of((LampEvent) decode(node, LampEvent.class));
        } catch (JacksonException | IllegalArgumentException | ClassCastException | NullPointerException unreadable) {
            LOG.warn("Left out a line that is not a lamp event: {}", line.length() > 300 ? line.substring(0, 300) + " …" : line, unreadable);
            return Optional.empty();
        }
    }

    // ─── writing ───────────────────────────────────────────────────────────────────────────

    private static JsonNode encode(Object value) {
        return switch (value) {
            case String text          -> NODES.textNode(text);
            case Integer number       -> NODES.numberNode(number);
            case Long number          -> NODES.numberNode(number);
            case Double number        -> NODES.numberNode(number);
            case Boolean flag         -> NODES.booleanNode(flag);
            case Enum<?> constant     -> NODES.textNode(constant.name());
            case Path path            -> NODES.textNode(path.toString());
            case URI uri              -> NODES.textNode(uri.toString());
            case Duration duration    -> NODES.textNode(duration.toString());
            case Instant instant      -> NODES.textNode(instant.toString());
            case LampId id            -> NODES.textNode(id.value());
            case Tuple<?> tuple       -> {
                ArrayNode array = NODES.arrayNode();
                for (Object element : tuple) array.add(encode(element));
                yield array;
            }
            case Record record        -> encodeRecord(record);
            default -> throw new IllegalArgumentException(
                    "a LampEvent contains a " + value.getClass().getName() + ", which has no JSON form");
        };
    }

    private static ObjectNode encodeRecord(Record record) {
        ObjectNode node = NODES.objectNode();
        if (isCaseOfSealedInterface(record.getClass()))
            node.put("type", record.getClass().getSimpleName());
        for (RecordComponent component : record.getClass().getRecordComponents()) {
            Object value = componentValue(component, record);
            if (value instanceof Optional<?> optional) {
                if (optional.isPresent()) node.set(component.getName(), encode(optional.get()));
            } else {
                node.set(component.getName(), encode(value));
            }
        }
        return node;
    }

    private static Object componentValue(RecordComponent component, Record record) {
        try {
            return component.getAccessor().invoke(record);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read " + component.getName(), e);
        }
    }

    private static boolean isCaseOfSealedInterface(Class<?> type) {
        for (Class<?> implemented : type.getInterfaces())
            if (implemented.isSealed()) return true;
        return false;
    }

    // ─── reading ───────────────────────────────────────────────────────────────────────────

    private static Object decode(JsonNode node, Type type) {
        if (type instanceof ParameterizedType generic) {
            Class<?> raw = (Class<?>) generic.getRawType();
            Type element = generic.getActualTypeArguments()[0];
            if (raw == Optional.class)
                return node.isMissingNode() || node.isNull()
                        ? Optional.empty() : Optional.of(decode(node, element));
            // A list an older engine did not write yet reads as empty, so that a program can still
            // read that engine's events.
            if (raw == Tuple.class) return node.isMissingNode() ? decodeTuple(NODES.arrayNode(), element)
                                                                : decodeTuple(node, element);
            throw new IllegalArgumentException("no JSON form for " + generic);
        }
        Class<?> target = (Class<?>) type;
        if (node.isMissingNode() || node.isNull())
            throw new IllegalArgumentException("missing value for " + target.getSimpleName());
        if (target == String.class)   return node.asText();
        if (target == int.class)      return node.asInt();
        if (target == long.class)     return node.asLong();
        if (target == double.class)   return node.asDouble();
        if (target == boolean.class)  return node.asBoolean();
        if (target == Path.class)     return Path.of(node.asText());
        if (target == URI.class)      return URI.create(node.asText());
        if (target == Duration.class) return Duration.parse(node.asText());
        if (target == Instant.class)  return Instant.parse(node.asText());
        if (target.isEnum())          return enumConstant(target, node.asText());
        if (LampId.class.isAssignableFrom(target)) return idOf(target, node.asText());
        if (target.isSealed())        return decode(node, caseNamed(target, node.path("type").asText()));
        if (target.isRecord())        return decodeRecord(node, target);
        throw new IllegalArgumentException("no JSON form for " + target.getName());
    }

    private static Tuple<?> decodeTuple(JsonNode node, Type element) {
        @SuppressWarnings("unchecked")
        Class<Object> elementClass = (Class<Object>) (element instanceof ParameterizedType generic
                ? generic.getRawType() : element);
        Tuple<Object> tuple = Tuple.of(elementClass);
        for (JsonNode item : node) tuple = tuple.add(decode(item, element));
        return tuple;
    }

    private static Object decodeRecord(JsonNode node, Class<?> type) {
        RecordComponent[] components = type.getRecordComponents();
        Class<?>[] types = new Class<?>[components.length];
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            RecordComponent component = components[i];
            types[i] = component.getType();
            JsonNode value = node.path(component.getName());
            // Older supervisors did not include the listening program in web-port events.
            if (
                value.isMissingNode() &&
                ALLOWED_TO_BE_MISSING.any(it -> it.type == type && component.getName().equals(it.property) )
            ) {
                value = NODES.textNode("");
            }
            values[i] = decode(value, component.getGenericType());
        }
        try {
            Constructor<?> constructor = type.getDeclaredConstructor(types);
            return constructor.newInstance(values);
        } catch (InvocationTargetException invalid) {
            // The record's own constructor refused the values, as it would any invalid ones.
            throw new IllegalArgumentException(invalid.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("cannot build a " + type.getSimpleName(), e);
        }
    }

    /// The id `text` names. Where a whole id or a beginning of one will do, as for the conversation
    /// of [LampPrompt.Placement.In], it is read as a beginning, which names a whole id too.
    private static LampId idOf(Class<?> type, String text) {
        if (type == LampId.Conversation.class) return new LampId.Conversation.Partial(text);
        if (type == LampId.Save.class) return new LampId.Save.Partial(text);
        try {
            return (LampId) type.getDeclaredConstructor(String.class).newInstance(text);
        } catch (InvocationTargetException invalid) {
            throw new IllegalArgumentException(invalid.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException("cannot build a " + type.getSimpleName(), e);
        }
    }

    private static Class<?> caseNamed(Class<?> sealed, String name) {
        for (Class<?> permitted : sealed.getPermittedSubclasses())
            if (permitted.getSimpleName().equals(name)) return permitted;
        throw new IllegalArgumentException(sealed.getSimpleName() + " has no case called " + name);
    }

    private static Object enumConstant(Class<?> type, String name) {
        for (Object constant : type.getEnumConstants())
            if (((Enum<?>) constant).name().equals(name)) return constant;
        throw new IllegalArgumentException(type.getSimpleName() + " has no constant " + name);
    }
}
