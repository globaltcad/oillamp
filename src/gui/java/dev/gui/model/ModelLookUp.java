package dev.gui.model;

import java.util.Optional;

import sprouts.Tuple;

/// What asking a model service for its models found.
///
/// @param place   the place in the settings it was asked for
/// @param service the address it was asked at
/// @param models  the models it offers, by the names genies use for them, in alphabetical order
/// @param state   whether it is still asking, was answered, or failed; empty before it was asked
public record ModelLookUp(Settings.Place place, String service, Tuple<String> models, Optional<State> state) {
    public static final ModelLookUp NOT_YET = new ModelLookUp(Settings.Place.EDEN_AI, "", Tuple.of(String.class), Optional.empty());

    /// Whether the service is still being asked, answered, or could not be asked.
    public sealed interface State {
        /// The service is being asked for its models.
        record Asking() implements State {}
        /// The service answered with [#models].
        record Answered() implements State {}
        /// The service could not be asked, and `why`, as oillamp said it.
        record Failed(String why) implements State {}
    }

    /// What happened, in `lang`: how many models were found, or why none were. Nothing before
    /// it was asked.
    public String note(Lang lang) {
        Lang.SettingsPage words = lang.SETTINGS_PAGE();
        boolean edenAi = place == Settings.Place.EDEN_AI;
        return state.map(it -> switch (it) {
            case State.Asking _ -> words.ASKING_FOR_THE_MODELS();
            case State.Answered _ when models.isEmpty() -> edenAi
                ? words.EDEN_AI_OFFERS_NO_MODELS_IN_THE_EU_JUST_NOW()
                : words.THE_MODEL_SERVER_OFFERS_NO_MODELS_YET_PULL_ONE_FIRST();
            case State.Answered _ -> edenAi
                ? words.EDEN_AI_OFFERS_MODELS_IN_THE_EU(models.size())
                : words.THE_MODEL_SERVER_OFFERS_MODELS(models.size());
            case State.Failed failed -> failed.why();
        }).orElse("");
    }

    /// Whether this is the answer for the service the settings name now. After the place or
    /// the address changed, it is not, and the settings do not offer its models.
    public boolean isFor(Settings settings) {
        return place == settings.place() && service.equals(settings.service());
    }
}
