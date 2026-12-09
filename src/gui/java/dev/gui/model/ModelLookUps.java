package dev.gui.model;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import sprouts.Tuple;

/// What asking the model services for their models found, one answer for each service.
///
/// The settings every genie shares and the settings of a genie's own model may name different
/// services, and each shows what its own service offered. So an answer is filed under the service
/// that gave it, and is shown to the settings that name that service, whichever way it was asked
/// for, and never to settings that name another one.
///
/// @param found the answers, each under the service that gave it
public record ModelLookUps(Map<Service, ModelLookUp> found) {

    /// A model service, by the place it is in the settings and the address it is asked at: what
    /// [ModelLookUp#isFor] compares.
    ///
    /// @param place   the place in the settings
    /// @param address the address model requests go to, as [Settings#service] says it
    public record Service(Settings.Place place, String address) {
        /// The service `settings` name.
        public static Service of(Settings settings) {
            return new Service(settings.place(), settings.service());
        }
    }

    /// No answers, as before anything was asked.
    public static final ModelLookUps NONE = new ModelLookUps(Map.of());

    public ModelLookUps {
        found = Map.copyOf(found);
    }

    /// What the service `settings` name offered when last asked: nothing, if it was not asked.
    public ModelLookUp of(Settings settings) {
        return Optional.ofNullable(found.get(Service.of(settings))).orElse(ModelLookUp.NOT_YET);
    }

    /// With `answer` filed under the service that gave it, in place of an earlier one.
    public ModelLookUps with(ModelLookUp answer) {
        Map<Service, ModelLookUp> filed = new LinkedHashMap<>(found);
        filed.put(new Service(answer.place(), answer.service()), answer);
        return new ModelLookUps(filed);
    }

    /// With the service `settings` name being asked for its models. It keeps the models it
    /// offered when last asked, so the list does not vanish while it is asked again.
    public ModelLookUps asking(Settings settings) {
        Tuple<String> known = of(settings).models();
        return with(new ModelLookUp(settings.place(), settings.service(), known, Optional.of(new ModelLookUp.State.Asking())));
    }

    /// Only the answers of the services that `inUse` name; the rest nobody shows any more.
    public ModelLookUps keeping(Collection<Settings> inUse) {
        if (found.isEmpty()) return this;
        Map<Service, ModelLookUp> kept = new LinkedHashMap<>();
        for (Settings settings : inUse) {
            Service service = Service.of(settings);
            if (found.containsKey(service)) kept.put(service, found.get(service));
        }
        return kept.equals(found) ? this : new ModelLookUps(kept);
    }
}
