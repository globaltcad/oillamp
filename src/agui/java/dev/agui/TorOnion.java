package dev.agui;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.EdECPrivateKey;
import java.security.interfaces.EdECPublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/// The local control session owns an ephemeral onion service. A launcher must keep this
/// connection open and stop/reap its Tor process on close. This class does not start Tor.
final class TorOnion {
    private static final String BASE32 = "abcdefghijklmnopqrstuvwxyz234567";
    private static final int CONTROL_TIMEOUT = 2_000;

    private TorOnion() {}

    /// Registers exactly one fixed, already-bound local upstream. The returned name is checked
    /// against the JDK public key, not taken on trust from the control response. The caller owns
    /// this dedicated child's control socket and must close it even if registration fails.
    static String register(Socket control, byte[] cookie, KeyPair identity, InetSocketAddress local) throws IOException {
        if (control.getInetAddress() == null || !control.getInetAddress().isLoopbackAddress() || cookie.length != 32)
            throw new IllegalArgumentException("Tor control requires a loopback socket and a 32-byte cookie");
        if (local.getAddress() == null || !local.getAddress().isLoopbackAddress() || local.getPort() == 0)
            throw new IllegalArgumentException("Tor must forward to a bound loopback listener");
        // Only the dedicated child may be given to this controller; TAKEOWNERSHIP ends it when
        // the control socket disconnects. No service secret goes in a command line or log.
        String expected = expected(identity);
        if (!(identity.getPrivate() instanceof EdECPrivateKey privateKey) || !privateKey.getParams().getName().equals("Ed25519"))
            throw new IllegalArgumentException("Tor requires an Ed25519 private key");
        byte[] seed = privateKey.getBytes().orElseThrow();
        byte[] expanded;
        try {
            if (seed.length != 32) throw new IllegalArgumentException("Tor requires a 32-byte Ed25519 seed");
            expanded = digest("SHA-512").digest(seed);
        } finally { Arrays.fill(seed, (byte) 0); }
        expanded[0] &= (byte) 248;
        expanded[31] = (byte) ((expanded[31] & 63) | 64);
        try {
            byte[] cookieHex = new byte[64];
            for (int i = 0; i < cookie.length; i++) {
                cookieHex[2 * i] = (byte) HexFormat.of().toLowHexDigit(cookie[i] >>> 4);
                cookieHex[2 * i + 1] = (byte) HexFormat.of().toLowHexDigit(cookie[i]);
            }
            try { command(control, "AUTHENTICATE ", cookieHex, "", false); }
            finally { Arrays.fill(cookieHex, (byte) 0); }
            command(control, "TAKEOWNERSHIP", new byte[0], "", false);

            String target = local.getAddress().getHostAddress();
            if (target.contains(":")) target = "[" + target + "]";
            byte[] encoded = Base64.getEncoder().encode(expanded);
            try {
                String name = command(control, "ADD_ONION ED25519-V3:", encoded,
                        " Flags=DiscardPK Port=80," + target + ":" + local.getPort(), true);
                if (!name.equals(expected)) throw new IOException("Tor reported a different onion service identity");
                return name + ".onion";
            } finally {
                Arrays.fill(encoded, (byte) 0);
            }
        } finally {
            Arrays.fill(expanded, (byte) 0);
        }
    }

    private static String command(Socket control, String prefix, byte[] secret, String suffix, boolean addOnion) throws IOException {
        var out = control.getOutputStream();
        out.write(prefix.getBytes(StandardCharsets.US_ASCII));
        out.write(secret);
        out.write((suffix + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        var in = control.getInputStream();
        String service = "";
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(CONTROL_TIMEOUT);
        // The pinned daemon returns plain 250 OK, or exactly one ServiceID followed by 250 OK.
        for (int i = 0; i < (addOnion ? 2 : 1); i++) {
            var line = new ByteArrayOutputStream();
            for (;;) {
                long left = deadline - System.nanoTime();
                if (left <= 0) throw new IOException("Tor control reply timed out");
                control.setSoTimeout((int) (1 + java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(left)));
                int next = in.read();
                if (next < 0) throw new EOFException("Tor closed its control socket");
                if (next == '\n') break;
                if (line.size() == 1024) throw new IOException("Tor control reply was too long");
                line.write(next);
            }
            if (System.nanoTime() - deadline >= 0) throw new IOException("Tor control reply timed out");
            String reply = line.toString(StandardCharsets.US_ASCII);
            if (addOnion && i == 0 && reply.matches("250-ServiceID=[a-z2-7]{56}\\r")) service = reply.substring(14, 70);
            else if ((!addOnion || i == 1) && reply.equals("250 OK\r")) return service;
            else break;
        }
        throw new IOException("Tor refused a control command or sent an invalid response");
    }

    private static String expected(KeyPair key) {
        if (!(key.getPublic() instanceof EdECPublicKey publicKey) || !publicKey.getParams().getName().equals("Ed25519"))
            throw new IllegalArgumentException("Tor requires an Ed25519 public key");
        byte[] encoded = publicKey.getEncoded();
        byte[] header = HexFormat.of().parseHex("302a300506032b6570032100");
        if (encoded == null || encoded.length != header.length + 32 ||
                !Arrays.equals(encoded, 0, header.length, header, 0, header.length))
            throw new IllegalArgumentException("Tor requires a JDK X.509 Ed25519 public key");
        byte[] address = new byte[35];
        System.arraycopy(encoded, encoded.length - 32, address, 0, 32);
        address[34] = 3;
        var digest = digest("SHA3-256");
        digest.update(".onion checksum".getBytes(StandardCharsets.US_ASCII));
        digest.update(address, 0, 32);
        digest.update(address[34]);
        var checksum = digest.digest();
        address[32] = checksum[0];
        address[33] = checksum[1];
        StringBuilder name = new StringBuilder(56);
        int buffer = 0, bits = 0;
        for (byte b : address) {
            buffer = (buffer << 8) | (b & 255);
            bits += 8;
            while (bits >= 5) {
                bits -= 5;
                name.append(BASE32.charAt((buffer >>> bits) & 31));
            }
        }
        return name.toString();
    }

    private static MessageDigest digest(String algorithm) {
        try { return MessageDigest.getInstance(algorithm); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException(unavailable); }
    }
}
