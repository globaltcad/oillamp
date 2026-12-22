package dev.acp;

import java.net.URI;
import java.util.Base64;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;

import dev.cli.LampAttachment;

import sprouts.Tuple;

/// What a person wrote in the editor, as the agent is given it.
///
/// @param text     the text, with each link to a file in it at the place the editor put it
///                 and after it the contents of the files the editor sent whole
/// @param pictures the pictures that go with it
/// @param files    the other files that go with it and are not text
/// @param hasFileContents whether the editor sent the contents of a file, in `text`, `pictures` or `files`
record Prompt(String text, Tuple<LampAttachment> pictures, Tuple<LampAttachment> files, boolean hasFileContents) {

    /// Reads the content blocks of a `session/prompt`.
    ///
    /// @throws Refused for blocks that are not as ACP says, or of a kind this server did not say it takes
    static Prompt of(JsonNode blocks, PathMapping paths) throws Refused {
        if (!blocks.isArray()) throw Refused.params("`prompt` must be a list of content blocks");
        StringBuilder text = new StringBuilder();
        Tuple<LampAttachment> pictures = Tuple.of(LampAttachment.class);
        Tuple<LampAttachment> files = Tuple.of(LampAttachment.class);
        // After the person's own words, which would be hard to find between them.
        StringBuilder contents = new StringBuilder();
        boolean hasFileContents = false;
        boolean lastWasText = false;
        for (JsonNode block : blocks) {
            String type = block.path("type").asText();
            switch (type) {
                case "text" -> {
                    append(text, required(block, "text"), lastWasText ? "\n" : " ");
                    lastWasText = true;
                }
                case "resource_link" -> {
                    append(text, "[" + required(block, "name") + "](" + paths.linkInTheSandbox(required(block, "uri")) + ")", " ");
                    lastWasText = false;
                }
                case "resource" -> {
                    JsonNode file = block.path("resource");
                    String uri = required(file, "uri");
                    String link = "[" + nameIn(uri) + "](" + paths.linkInTheSandbox(uri) + ")";
                    append(text, link, " ");
                    lastWasText = false;
                    hasFileContents = true;
                    if (file.path("text").isTextual()) {
                        contents.append("\n\n").append(link).append(", as the editor has it:\n\n").append(Translation.fenced(file.path("text").textValue()));
                    } else {
                        String mediaType = file.path("mimeType").asText("application/octet-stream");
                        LampAttachment attachment = LampAttachment.of(nameIn(uri), mediaType, decoded(required(file, "blob")));
                        // As the attachment has it, which writes `IMAGE/PNG` as `image/png`.
                        if (attachment.mediaType().startsWith("image/")) pictures = pictures.add(attachment);
                        else files = files.add(attachment);
                    }
                }
                case "image" -> {
                    String mediaType = required(block, "mimeType");
                    if (!mediaType.startsWith("image/")) throw Refused.params("a picture has a media type such as image/png, not \"" + mediaType + "\"");
                    pictures = pictures.add(LampAttachment.of("picture-" + (pictures.size() + 1) + ending(mediaType), mediaType,
                            decoded(required(block, "data"))));
                }
                default -> throw Refused.params("this agent takes text, files, links to files and pictures, not content of the type \"" + type + "\"");
            }
        }
        if (text.toString().isBlank() && pictures.isEmpty()) throw Refused.params("the prompt says nothing");
        return new Prompt(text.append(contents).toString(), pictures, files, hasFileContents);
    }

    /// The name of the file at `uri`, such as `App.java`.
    private static String nameIn(String uri) {
        String path = uri.replaceAll("[?#].*", "").replaceAll("/+$", "");
        String name = path.substring(path.lastIndexOf('/') + 1);
        try {
            name = Optional.ofNullable(URI.create(name).getPath()).orElse(name);
        } catch (IllegalArgumentException notEncoded) {
            // Then it is the name as it is.
        }
        name = name.replaceAll("[\\p{Cntrl}/\\[\\]]+", " ").strip();
        return name.isEmpty() ? "file" : name;
    }

    /// Adds `more`, and `between` only where the two would run into each other: an editor cuts one
    /// sentence into blocks around a link, with its spaces.
    private static void append(StringBuilder text, String more, String between) {
        if (!text.isEmpty() && !more.isEmpty() && !Character.isWhitespace(text.charAt(text.length() - 1))
                && !Character.isWhitespace(more.charAt(0)) && !isPunctuation(more.charAt(0))) text.append(between);
        text.append(more);
    }

    /// Whether `c` is what a sentence goes on with right after a link, without a space.
    private static boolean isPunctuation(char c) { return ".,;:!?)]}\"'".indexOf(c) >= 0; }

    private static String required(JsonNode block, String field) throws Refused {
        if (!block.path(field).isTextual()) throw Refused.params("a content block needs `" + field + "`, as text");
        return block.path(field).textValue();
    }

    private static byte[] decoded(String data) throws Refused {
        try {
            return Base64.getDecoder().decode(data);
        } catch (IllegalArgumentException notBase64) {
            throw Refused.params("a picture's `data` and a file's `blob` must be Base64");
        }
    }

    private static String ending(String mediaType) {
        return switch (mediaType) {
            case "image/png" -> ".png";
            case "image/jpeg" -> ".jpg";
            case "image/gif" -> ".gif";
            case "image/webp" -> ".webp";
            default -> "";
        };
    }
}
