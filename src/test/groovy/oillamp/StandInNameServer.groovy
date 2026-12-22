package oillamp

import groovy.transform.CompileStatic

import java.net.spi.InetAddressResolver
import java.net.spi.InetAddressResolverProvider
import java.util.concurrent.CopyOnWriteArrayList
import java.util.stream.Stream

/**
 * Plays the DNS servers of the internet, and writes down every name it is asked for.
 *
 * <p>A DNS lookup is a message to a stranger: the question for `anything.attacker.test` is passed
 * on until it reaches the name server that whoever owns `attacker.test` runs, and that server can
 * keep the name it was asked for. {@link #ASKED} is that server's notebook.
 *
 * <p>Java finds this class through `META-INF/services` in the test resources and uses it for every
 * lookup in the scenarios' JVM. Names that end in `.test`, a domain reserved for tests, are
 * answered here with 127.0.0.1, so nothing leaves this machine. Every other name, such as
 * `localhost`, goes to the resolver Java comes with.
 */
@CompileStatic
class StandInNameServer extends InetAddressResolverProvider {

    /** Every name that was looked up, in order. */
    static final List<String> ASKED = new CopyOnWriteArrayList<>()

    @Override InetAddressResolver get(Configuration configuration) {
        InetAddressResolver usual = configuration.builtinResolver()
        return new InetAddressResolver() {
            @Override Stream<InetAddress> lookupByName(String host, InetAddressResolver.LookupPolicy policy) {
                ASKED.add(host)
                if (host.endsWith('.test'))
                    return Stream.of(InetAddress.getByAddress(host, [127, 0, 0, 1] as byte[]))
                return usual.lookupByName(host, policy)
            }
            @Override String lookupByAddress(byte[] address) { usual.lookupByAddress(address) }
        }
    }

    @Override String name() { 'the stand-in name server of the scenarios' }
}
