package dev.lamp;

/// Something a client tells the agent for one run besides its question, such as the page a person
/// is looking at. Given with [LampPrompt#withContext]; the agent receives it with the question,
/// but the question keeps the text the client wrote, and the conversation keeps no message for it.
///
/// @param description what the value is, such as `the page the person is looking at`
/// @param value       the value, such as `/orders/1042`
public record LampContext(String description, String value) {
    /// @throws IllegalArgumentException when `description` is blank
    public LampContext {
        if (description.isBlank()) throw new IllegalArgumentException("context needs a description of its value");
    }
}
