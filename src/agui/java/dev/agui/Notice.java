package dev.agui;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.databind.JsonNode;

/// What a client wants this server to post, and where, once the agent has answered or asks the person
/// something.
///
/// In AG-UI, a client learns of an answer only over the connection of its own request, or when it opens
/// the thread again. A server has no way to reach a client that is not connected.
///
/// An agent may work for minutes or hours, and the client is often not running by then: a phone freezes
/// or ends apps that are not in front, a browser tab is closed, a laptop sleeps. Then nothing on the
/// person's side can notice the answer. The only program that is running and knows of it is this server.
///
/// Phones have push services for this, each with a format and keys of its own. The client knows its
/// service, and this server need not: the client says in advance what to post and where.
///
/// This server runs on the person's computer, outside the sandbox, and so may reach what the client
/// cannot, such as a router in the home network. So it posts only to `https` addresses on the public
/// internet. The check and the connection each look the host's name up, and a name could lead into the home
/// network the second time; `https` covers that, as a machine there has no certificate for the name.
///
/// @param url  where to post it
/// @param body the JSON object to post. This server adds nothing to it
record Notice(URI url, String body) {

    private static final Logger LOG = LoggerFactory.getLogger(Notice.class);

    /// The system property with one more address that may be posted to, whatever it is. For trials only,
    /// such as with a receiver on this machine.
    private static final String TRIAL_URL = "oillamp.agui.trial_notify_url";

    private static final int LONGEST_URL = 1000;
    private static final int LARGEST_BODY = 4096;
    private static final int TRIES = 3;
    private static final Duration BETWEEN_TRIES = Duration.ofSeconds(5);
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(20);

    /// The notice in a run's options. Empty when there is none, or none that could be posted: the
    /// person's message should reach the agent all the same.
    static Optional<Notice> read(JsonNode notify) {
        if (notify.isMissingNode() || notify.isNull()) return Optional.empty();
        String url = notify.path("url").asText("");
        String body = notify.path("body").toString();
        if (notify.path("body").isObject() && body.length() <= LARGEST_BODY && url.length() <= LONGEST_URL) {
            try {
                return Optional.of(new Notice(URI.create(url), body));
            } catch (IllegalArgumentException notAnAddress) {
                // As for any other that cannot be posted.
            }
        }
        LOG.warn("Ignored a client's `notify`: it needs a `url`, and a `body` that is a JSON object of at most {} characters", LARGEST_BODY);
        return Optional.empty();
    }

    /// Posts this notice, and returns at once. One that is refused or cannot be posted is lost, with a
    /// line in the log: the person finds the answer when they open the thread.
    void send() {
        Thread.startVirtualThread(() -> {
            try (HttpClient http = HttpClient.newBuilder().connectTimeout(LONGEST_WAIT).followRedirects(HttpClient.Redirect.NEVER).build()) {
                String failure = "";
                for (int tried = 0; tried < TRIES; tried++) {
                    if (tried > 0) Thread.sleep(BETWEEN_TRIES);
                    try {
                        if (!isAllowed()) {
                            LOG.warn("Refused to post a client's notice to {}: only https addresses on the public internet are allowed", url.getHost());
                            return;
                        }
                        int status = http.send(HttpRequest.newBuilder(url).timeout(LONGEST_WAIT).header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.discarding()).statusCode();
                        if (status / 100 == 2) return;
                        failure = "it answered " + status;
                    } catch (IOException unreachable) {
                        failure = unreachable.toString();
                    }
                }
                LOG.warn("Could not post a client's notice to {}: {}", url.getHost(), failure);
            } catch (InterruptedException closing) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// @throws UnknownHostException when the host's name leads nowhere
    private boolean isAllowed() throws UnknownHostException {
        if (url.toString().equals(System.getProperty(TRIAL_URL))) return true;
        if (!"https".equalsIgnoreCase(url.getScheme()) || url.getHost() == null || url.getRawUserInfo() != null || url.getPort() > 65535) return false;
        for (InetAddress address : InetAddress.getAllByName(url.getHost())) if (!isPublic(address)) return false;
        return true;
    }

    private static boolean isPublic(InetAddress address) throws UnknownHostException {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        // Not 0/8, the shared 100.64/10 of internet providers, or the reserved 240/4.
        if (bytes.length == 4) return first != 0 && !(first == 100 && second >= 64 && second < 128) && first < 240;
        // 64:ff9b::/96 and 2002::/16 carry an IPv4 address. Java itself turns ::ffff:0:0/96 into one.
        if (address.getHostAddress().startsWith("64:ff9b:0:0:0:0:")) return isPublic(InetAddress.getByAddress(Arrays.copyOfRange(bytes, 12, 16)));
        if (first == 0x20 && second == 0x02) return isPublic(InetAddress.getByAddress(Arrays.copyOfRange(bytes, 2, 6)));
        // All public IPv6 addresses are in 2000::/3, so this leaves out fc00::/7 and the like.
        return first >> 5 == 1;
    }

    /// Without the body, which may hold what lets anyone send the person notices.
    @Override public String toString() { return "Notice[" + url.getHost() + "]"; }
}
