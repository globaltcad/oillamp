package dev.oillamp;

import java.net.URI;
import java.util.Optional;

/// Where a session's model requests go, and the key they go with: the model service and the key
/// oillamp read on the host for it. The model relay ([Egress]) and the host-access checker
/// ([HostAccessChecker]) both send their requests this way, and ask for the route anew for every
/// request, so that both follow it when it changes.
///
/// Its text never shows the key, so that no log line, problem or debugger view built from it
/// can leak it.
///
/// @param service the model service's address, as `[model]` or `--model-service` say
/// @param keyEnv  the variable the key was read from, named in an answer when there is no key
/// @param key     the key, read on the host; empty when the variable is not set
record ModelRoute(URI service, String keyEnv, Optional<String> key) {

    @Override public String toString() {
        return "ModelRoute[" + service + ", key from " + keyEnv + ", "
             + (key.isPresent() ? "held" : "missing") + "]";
    }
}
