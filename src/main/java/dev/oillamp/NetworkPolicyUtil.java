package dev.oillamp;

import java.util.Optional;

import sprouts.Tuple;

/// Decides whether the egress proxy may make one connection.
///
/// This is the whole decision, as a pure function. [Egress] resolves names and moves
/// bytes; this class only looks at values, so tests can check every case without a network.
///
/// The decision is made for each _resolved address_, not for the host name. Whoever
/// controls a domain's DNS can point any name at `127.0.0.1` or at a private network. Because
/// every address is checked against the rules' address ranges, the default deny rule catches that
/// whatever the name is. This is what makes "allow the internet by default" safe for the host.
final class NetworkPolicyUtil {

    private NetworkPolicyUtil() {}

    /// What the policy said, and which rule said it.
    ///
    /// @param rule the label of the deciding rule, or `(default)` when no rule matched. It is
    ///             quoted in the 403 body and the network log, so the agent can report why a
    ///             connection failed
    record Verdict(Decision decision, String rule, Optional<IpAddress> address) {

        boolean allowed() { return decision == Decision.ALLOW; }

        /// What the agent is told, in the one sentence it will paste into its report.
        String explain(String host, int port) {
            if (rule.equals(UNSPECIFIED))
                return "oillamp: connection to " + host + ":" + port + " denied: it is "
                     + UNSPECIFIED + ", and no rule can allow it";
            return "oillamp: connection to " + host + ":" + port + " denied by rule \""
                 + rule + "\" in oillamp.toml";
        }
    }

    /// The label used when no rule matched and `network.default` decided.
    static final String NO_RULE = "(default)";

    /// Why `host:port` is refused whatever address the name has, or empty when that depends on the
    /// address. [Egress] asks this before it looks a name up.
    ///
    /// A lookup is itself a message to the outside: DNS passes the name on to a server of whoever
    /// owns the domain. The agent chooses the name, so a lookup made for a connection that is then
    /// refused would let it send out what it likes, one name at a time, from a lamp that has no
    /// network.
    ///
    /// The rules are read in their order, with the host and the port alone. The first one that
    /// matches and names no addresses decides. One that names addresses may or may not match: if it
    /// allows, only the address can tell; if it denies, the rules below it could still allow
    /// another address, so the next one is read, unless it lists every address there is.
    static Optional<Verdict> refusalWithoutLookup(NetworkPolicy policy, String host, int port) {
        for (Rule rule : policy.rules()) {
            if (!matchesHostAndPort(rule, host, port)) continue;
            if (rule.action() == Decision.ALLOW) return Optional.empty();
            if (rule.cidrs().isEmpty() || listsEveryAddress(rule)) return Optional.of(new Verdict(Decision.DENY, rule.label(), Optional.empty()));
        }
        return policy.defaultDecision() == Decision.ALLOW ? Optional.empty()
                : Optional.of(new Verdict(Decision.DENY, NO_RULE, Optional.empty()));
    }

    /// Whether a rule has both `0.0.0.0/0` and `::/0` in its `cidrs`.
    private static boolean listsEveryAddress(Rule rule) {
        return rule.cidrs().stream().anyMatch(range -> range.prefixLength() == 0 && !range.network().ipv6())
            && rule.cidrs().stream().anyMatch(range -> range.prefixLength() == 0 && range.network().ipv6());
    }

    /// Decides a connection to `host:port`, given the addresses the host name resolved to.
    ///
    /// Each address is checked in the order the resolver returned them. The first allowed address
    /// is the one to connect to. If none is allowed, the verdict for the _first_ address is
    /// returned, so the agent is told the rule that applies to the address it would normally have
    /// used.
    static Verdict decide(NetworkPolicy policy, String host, int port, Tuple<IpAddress> candidates) {
        if (candidates.isEmpty())
            return new Verdict(policy.defaultDecision(), NO_RULE, Optional.empty());
        Verdict first = decideOne(policy, host, port, candidates.first());
        if (first.allowed()) return first;
        for (int i = 1; i < candidates.size(); i++) {
            Verdict verdict = decideOne(policy, host, port, candidates.get(i));
            if (verdict.allowed()) return verdict;
        }
        return first;
    }

    /// The label used when the address is `0.0.0.0` or `::`, which no rule can allow.
    static final String UNSPECIFIED = "the unspecified address, which means this machine";

    private static Verdict decideOne(NetworkPolicy policy, String host, int port, IpAddress address) {
        // Linux connects to the unspecified address as if it were this machine. It is never a
        // destination on the internet, so it is refused whatever the configuration says. A lamp
        // whose oillamp.toml was written before this address was added to the shipped deny rule
        // is protected as well.
        if (address.isUnspecified())
            return new Verdict(Decision.DENY, UNSPECIFIED, Optional.of(address));
        for (Rule rule : policy.rules())
            if (matches(rule, host, port, address))
                return new Verdict(rule.action(), rule.label(), Optional.of(address));
        return new Verdict(policy.defaultDecision(), NO_RULE, Optional.of(address));
    }

    /// Whether a rule matches: every criterion the rule lists must match, and a criterion it does
    /// not list is ignored. So a rule with only `cidrs`, like the default deny rule, applies to
    /// every host name and port.
    private static boolean matches(Rule rule, String host, int port, IpAddress address) {
        return matchesHostAndPort(rule, host, port)
            && (rule.cidrs().isEmpty() || rule.cidrs().stream().anyMatch(c -> c.contains(address)));
    }

    private static boolean matchesHostAndPort(Rule rule, String host, int port) {
        if (!rule.hosts().isEmpty() && rule.hosts().stream().noneMatch(p -> p.matches(host)))
            return false;
        if (!rule.ports().isEmpty() && rule.ports().stream().noneMatch(r -> r.contains(port)))
            return false;
        return true;
    }
}
