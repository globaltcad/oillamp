package dev.cli;


import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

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
///   ISO-8601 text such as `"PT1.5S"`; the content of a [LampAttachment] becomes base64.
///
/// Reading accepts only the types a [LampEvent] is made of, and anything it does not understand
/// (for example an event kind from a newer oillamp) is read as nothing rather than as an error.
final class InternalEventJsonUtil {

    /// What a property that is not there reads as, apart from one that is `null`.
    private static final Object MISSING = new Object();

    private record MayBeMissing(Class<?> type, String property){}
    private static final Tuple<MayBeMissing> ALLOWED_TO_BE_MISSING = Tuple.of(
            new MayBeMissing(LampWebPort.class, "program"),
            new MayBeMissing(LampEvent.WebPortAsked.class, "program"),
            new MayBeMissing(LampPrompt.class, "acceptsFiles"),
            new MayBeMissing(LampPrompt.class, "whileWorking"),
            new MayBeMissing(LampEvent.RunAccepted.class, "joined"),
            new MayBeMissing(LampPrompt.Placement.Fresh.class, "tags"),
            new MayBeMissing(LampPrompt.Placement.Importing.class, "tags"),
            new MayBeMissing(LampConversation.class, "tags")
    );

    private InternalEventJsonUtil() {}

    // ─── checks on what clients hand to the public types, so that a value the engine would
    //     refuse cannot be made ───────────────────────────────────────────────────────────

    /// `text` read as one JSON value, of any kind, `null` among them: an object is a `Map`, an
    /// array a `List`, a number a `Long` or a `Double`, and `null` is `null`.
    ///
    /// @throws IllegalArgumentException when it is not exactly one JSON value
    static Object requireJson(String text, String what) {
        try {
            return new JsonReader(text).readWhole();
        } catch (IllegalArgumentException notJson) {
            throw new IllegalArgumentException(what + " is not JSON: " + notJson.getMessage(), notJson);
        }
    }

    /// `text` read as one JSON object.
    ///
    /// @throws IllegalArgumentException when `text` is not one JSON object
    @SuppressWarnings("unchecked")
    static Map<String, Object> requireObject(String text, String what) {
        if (!(requireJson(text, what) instanceof Map<?, ?> object))
            throw new IllegalArgumentException(what + " must be a JSON object");
        return (Map<String, Object>) object;
    }

    // ─── events ──────────────────────────────────────────────────────────────────────────

    static String write(LampEvent event) {
        StringBuilder json = new StringBuilder();
        encode(event, json);
        return json.toString();
    }

    /// Any other value of this package in the same form, such as a [LampPrompt] on its way to the
    /// engine.
    static String writeValue(Record value) {
        return write(value);
    }

    private static String write(Record value) {
        StringBuilder json = new StringBuilder();
        encode(value, json);
        return json.toString();
    }

    /// Reads a value [#writeValue] wrote, checked as its constructors check it.
    ///
    /// @throws IllegalArgumentException when `json` is not such a value
    static <T extends Record> T readValue(String json, Class<T> type) {
        try {
            if (!(new JsonReader(json).readWhole() instanceof Map<?, ?> object))
                throw new IllegalArgumentException("not a JSON object");
            return type.cast(decode(object, type));
        } catch (ClassCastException | NullPointerException | IllegalArgumentException wrong) {
            throw new IllegalArgumentException("not a " + type.getSimpleName() + ": " + wrong.getMessage(), wrong);
        }
    }

    /// The event `line` holds, or nothing when it holds none this oillamp understands, such as an
    /// event of a newer oillamp.
    static Optional<LampEvent> read(String line) {
        try {
            return Optional.of((LampEvent) decode(new JsonReader(line).readWhole(), LampEvent.class));
        } catch (IllegalArgumentException | ClassCastException | NullPointerException unreadable) {
            return Optional.empty();
        }
    }

    // ─── writing ───────────────────────────────────────────────────────────────────────────

    private static void encode(Object value, StringBuilder json) {
        switch (value) {
            case String text          -> quote(text, json);
            case Integer number       -> json.append(number);
            case Long number          -> json.append(number);
            case Double number        -> json.append(number);
            case Boolean flag         -> json.append(flag);
            case Enum<?> constant     -> quote(constant.name(), json);
            case Path path            -> quote(path.toString(), json);
            case URI uri              -> quote(uri.toString(), json);
            case Duration duration    -> quote(duration.toString(), json);
            case Instant instant      -> quote(instant.toString(), json);
            case LampId id            -> quote(id.value(), json);
            case LampAttachment.Content content -> json.append("{\"type\":\"Content\",\"base64\":\"").append(content.base64()).append("\"}");
            case Tuple<?> tuple       -> {
                json.append('[');
                boolean first = true;
                for (Object element : tuple) {
                    if (!first) json.append(',');
                    first = false;
                    encode(element, json);
                }
                json.append(']');
            }
            case Record record        -> encodeRecord(record, json);
            default -> throw new IllegalArgumentException(
                    "a LampEvent contains a " + value.getClass().getName() + ", which has no JSON form");
        }
    }

    private static void encodeRecord(Record record, StringBuilder json) {
        json.append('{');
        boolean first = true;
        if (isCaseOfSealedInterface(record.getClass())) {
            json.append("\"type\":");
            quote(record.getClass().getSimpleName(), json);
            first = false;
        }
        for (RecordComponent component : record.getClass().getRecordComponents()) {
            Object value = componentValue(component, record);
            if (value instanceof Optional<?> optional) {
                if (optional.isEmpty()) continue;
                value = optional.get();
            }
            if (!first) json.append(',');
            first = false;
            quote(component.getName(), json);
            json.append(':');
            encode(value, json);
        }
        json.append('}');
    }

    private static void quote(String text, StringBuilder json) {
        json.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"'  -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                case '\b' -> json.append("\\b");
                case '\f' -> json.append("\\f");
                default -> {
                    if (c < 0x20) json.append(String.format("\\u%04x", (int) c));
                    else json.append(c);
                }
            }
        }
        json.append('"');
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

    private static boolean isAbsent(Object node) {
        return node == MISSING || node == null;
    }

    private static String textOf(Object node) {
        return node instanceof Map<?, ?> || node instanceof List<?> ? node.toString() : String.valueOf(node);
    }

    private static Number numberOf(Object node) {
        if (node instanceof Number number) return number;
        try {
            return Double.valueOf(textOf(node));
        } catch (NumberFormatException notANumber) {
            throw new IllegalArgumentException("not a number: " + textOf(node));
        }
    }

    private static Object property(Object node, String name) {
        return node instanceof Map<?, ?> object && object.containsKey(name) ? object.get(name) : MISSING;
    }

    private static Object decode(Object node, Type type) {
        if (type instanceof ParameterizedType generic) {
            Class<?> raw = (Class<?>) generic.getRawType();
            Type element = generic.getActualTypeArguments()[0];
            if (raw == Optional.class)
                return isAbsent(node) ? Optional.empty() : Optional.of(decode(node, element));
            // A list an older engine did not write yet reads as empty, so that a program can still
            // read that engine's events.
            if (raw == Tuple.class) return node == MISSING ? decodeTuple(List.of(), element)
                                                           : decodeTuple(node, element);
            throw new IllegalArgumentException("no JSON form for " + generic);
        }
        Class<?> target = (Class<?>) type;
        if (isAbsent(node))
            throw new IllegalArgumentException("missing value for " + target.getSimpleName());
        if (target == String.class)   return textOf(node);
        if (target == int.class)      return numberOf(node).intValue();
        if (target == long.class)     return numberOf(node).longValue();
        if (target == double.class)   return numberOf(node).doubleValue();
        if (target == boolean.class)  return node instanceof Boolean flag ? flag : Boolean.parseBoolean(textOf(node));
        if (target == Path.class)     return Path.of(textOf(node));
        if (target == URI.class)      return URI.create(textOf(node));
        if (target == Duration.class) return Duration.parse(textOf(node));
        if (target == Instant.class)  return Instant.parse(textOf(node));
        if (target.isEnum())          return enumConstant(target, textOf(node));
        if (target == LampAttachment.Content.class) return LampAttachment.Content.ofBase64(textOf(property(node, "base64")));
        if (LampId.class.isAssignableFrom(target)) return idOf(target, textOf(node));
        if (target.isSealed())        {
            Object name = property(node, "type");
            return decode(node, caseNamed(target, isAbsent(name) ? "" : textOf(name)));
        }
        if (target.isRecord())        return decodeRecord(node, target);
        throw new IllegalArgumentException("no JSON form for " + target.getName());
    }

    private static Tuple<?> decodeTuple(Object node, Type element) {
        @SuppressWarnings("unchecked")
        Class<Object> elementClass = (Class<Object>) (element instanceof ParameterizedType generic
                ? generic.getRawType() : element);
        Tuple<Object> tuple = Tuple.of(elementClass);
        if (node instanceof List<?> items)
            for (Object item : items) tuple = tuple.add(decode(item, element));
        return tuple;
    }

    private static Object decodeRecord(Object node, Class<?> type) {
        RecordComponent[] components = type.getRecordComponents();
        Class<?>[] types = new Class<?>[components.length];
        Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            RecordComponent component = components[i];
            types[i] = component.getType();
            Object value = property(node, component.getName());
            // Older supervisors did not include the listening program in web-port events, and older
            // clients do not say whether they accept files. Read as a boolean, this is `false`. Tags
            // from an older engine read as none.
            if (
                value == MISSING &&
                ALLOWED_TO_BE_MISSING.any(it -> it.type == type && component.getName().equals(it.property) )
            ) {
                value = type == LampPrompt.class && component.getName().equals("whileWorking")
                        ? LampPrompt.WhileWorking.QUEUE.name() : "";
            }
            // An older engine named only the job that woke a run, or none.
            if (value == MISSING && type == LampRun.class && component.getName().equals("cause")) {
                Object job = property(node, "job");
                values[i] = isAbsent(job) ? new LampRun.Cause.Asked() : new LampRun.Cause.JobDue(new LampId.Job(textOf(job)));
                continue;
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

    // ─── JSON text ─────────────────────────────────────────────────────────────────────────

    /// Reads one JSON value, strictly: nothing but white space may come after it.
    private static final class JsonReader {
        private final String text;
        private int at = 0;

        JsonReader(String text) { this.text = text; }

        Object readWhole() {
            skipWhiteSpace();
            if (at >= text.length()) throw new IllegalArgumentException("it is empty");
            Object value = readValue();
            skipWhiteSpace();
            if (at < text.length()) throw new IllegalArgumentException("unexpected text after the value, at " + at);
            return value;
        }

        private Object readValue() {
            skipWhiteSpace();
            if (at >= text.length()) throw new IllegalArgumentException("the text ends inside a value");
            char c = text.charAt(at);
            return switch (c) {
                case '{' -> readObject();
                case '[' -> readArray();
                case '"' -> readString();
                case 't' -> literal("true", Boolean.TRUE);
                case 'f' -> literal("false", Boolean.FALSE);
                case 'n' -> literal("null", null);
                default  -> readNumber();
            };
        }

        private Object literal(String word, Object value) {
            if (!text.startsWith(word, at)) throw new IllegalArgumentException("unexpected text at " + at);
            at += word.length();
            return value;
        }

        private Map<String, Object> readObject() {
            Map<String, Object> object = new LinkedHashMap<>();
            at++;
            skipWhiteSpace();
            if (peek() == '}') { at++; return object; }
            while (true) {
                skipWhiteSpace();
                if (peek() != '"') throw new IllegalArgumentException("a property name was expected at " + at);
                String name = readString();
                skipWhiteSpace();
                expect(':');
                object.put(name, readValue());
                skipWhiteSpace();
                if (peek() == ',') { at++; continue; }
                expect('}');
                return object;
            }
        }

        private List<Object> readArray() {
            List<Object> array = new ArrayList<>();
            at++;
            skipWhiteSpace();
            if (peek() == ']') { at++; return array; }
            while (true) {
                array.add(readValue());
                skipWhiteSpace();
                if (peek() == ',') { at++; continue; }
                expect(']');
                return array;
            }
        }

        private String readString() {
            StringBuilder string = new StringBuilder();
            at++;
            while (true) {
                if (at >= text.length()) throw new IllegalArgumentException("a string is not closed");
                char c = text.charAt(at++);
                if (c == '"') return string.toString();
                if (c < 0x20) throw new IllegalArgumentException("a string holds a control character");
                if (c != '\\') { string.append(c); continue; }
                if (at >= text.length()) throw new IllegalArgumentException("a string is not closed");
                char escaped = text.charAt(at++);
                switch (escaped) {
                    case '"', '\\', '/' -> string.append(escaped);
                    case 'n' -> string.append('\n');
                    case 'r' -> string.append('\r');
                    case 't' -> string.append('\t');
                    case 'b' -> string.append('\b');
                    case 'f' -> string.append('\f');
                    case 'u' -> {
                        if (at + 4 > text.length()) throw new IllegalArgumentException("a \\u escape is cut short");
                        try {
                            string.append((char) Integer.parseInt(text.substring(at, at + 4), 16));
                        } catch (NumberFormatException notHex) {
                            throw new IllegalArgumentException("a \\u escape is not hexadecimal, at " + at);
                        }
                        at += 4;
                    }
                    default -> throw new IllegalArgumentException("unknown escape \\" + escaped);
                }
            }
        }

        private Number readNumber() {
            int begin = at;
            while (at < text.length() && "+-0123456789.eE".indexOf(text.charAt(at)) >= 0) at++;
            String number = text.substring(begin, at);
            if (number.isEmpty()) throw new IllegalArgumentException("unexpected text at " + begin);
            try {
                if (number.indexOf('.') < 0 && number.indexOf('e') < 0 && number.indexOf('E') < 0)
                    return Long.valueOf(number);
                return Double.valueOf(number);
            } catch (NumberFormatException notANumber) {
                throw new IllegalArgumentException("not a number: " + number);
            }
        }

        private char peek() {
            if (at >= text.length()) throw new IllegalArgumentException("the text ends inside a value");
            return text.charAt(at);
        }

        private void expect(char c) {
            if (peek() != c) throw new IllegalArgumentException("'" + c + "' was expected at " + at);
            at++;
        }

        private void skipWhiteSpace() {
            while (at < text.length() && " \t\n\r".indexOf(text.charAt(at)) >= 0) at++;
        }
    }
}
