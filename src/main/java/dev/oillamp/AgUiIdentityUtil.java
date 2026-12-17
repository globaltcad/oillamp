package dev.oillamp;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Optional;

/// The lamp's identity for AG-UI with `serve = "anywhere"` (`docs/AGUI.md`): an Ed25519 key pair in
/// `.oillamp/keys/agui_ed25519` (PKCS#8, mode 0600) and `agui_ed25519.pub` (X.509), made with the
/// JDK's own algorithm. Its public key is the lamp's address for the person's other devices.
///
/// The pair is made only when both files are missing. A pair that exists but cannot be used is
/// reported, never replaced: a new key is a new address, which every device would have to learn again.
final class AgUiIdentityUtil {

    private AgUiIdentityUtil() {}

    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz234567";

    /// The pair in the lamp's key files, made first when both are missing.
    ///
    /// @return the pair, or the problem `OIL-AGUI-002` when a file is missing, unreadable, or the two do not match
    static Result<KeyPair> loadOrMake(LampLayout layout) { return load(layout, true); }

    /// The identity of the pair in the lamp's key files, when both are there and match. Never
    /// makes a key: for [dev.cli.CliCommand.Config.ShowEffective], which only reads.
    static Optional<String> existingIdentity(LampLayout layout) {
        return load(layout, false) instanceof Result.Ok<KeyPair> ok ? Optional.of(identityOf(ok.value())) : Optional.empty();
    }

    private static Result<KeyPair> load(LampLayout layout, boolean mayMake) {
        var privateFile = layout.aguiKey();
        var publicFile = layout.aguiKeyPub();
        boolean hasPrivate = FilesystemUtil.exists(privateFile);
        boolean hasPublic = FilesystemUtil.exists(publicFile);
        try {
            if (!hasPrivate && !hasPublic && !mayMake) return unusable(layout, "there is none yet");
            if (!hasPrivate && !hasPublic) {
                KeyPair made = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                FilesystemUtil.createDirectories(layout.keysDir(), PosixMode.PRIVATE_DIR);
                FilesystemUtil.writeBytes(privateFile, made.getPrivate().getEncoded(), PosixMode.PRIVATE_FILE);
                FilesystemUtil.writeBytes(publicFile, made.getPublic().getEncoded(), PosixMode.PUBLIC_FILE);
                return Result.ok(made);
            }
            if (!hasPrivate || !hasPublic)
                return unusable(layout, (hasPrivate ? publicFile : privateFile).getFileName() + " is missing");
            KeyFactory keys = KeyFactory.getInstance("Ed25519");
            KeyPair pair = new KeyPair(
                    keys.generatePublic(new X509EncodedKeySpec(FilesystemUtil.readBytes(publicFile).orElseThrow())),
                    keys.generatePrivate(new PKCS8EncodedKeySpec(FilesystemUtil.readBytes(privateFile).orElseThrow())));
            byte[] proof = {'o', 'i', 'l', 'l', 'a', 'm', 'p'};
            Signature signing = Signature.getInstance("Ed25519");
            signing.initSign(pair.getPrivate());
            signing.update(proof);
            byte[] signature = signing.sign();
            Signature checking = Signature.getInstance("Ed25519");
            checking.initVerify(pair.getPublic());
            checking.update(proof);
            if (!checking.verify(signature)) return unusable(layout, "the public key is not the private key's");
            return Result.ok(pair);
        } catch (IOException | GeneralSecurityException | RuntimeException failed) {
            return unusable(layout, hasPrivate || hasPublic ? "it could not be read: " + ProblemCatalogUtil.reason(failed)
                    : "it could not be made: " + ProblemCatalogUtil.reason(failed));
        }
    }

    private static <T> Result<T> unusable(LampLayout layout, String why) {
        return Result.err(ProblemCatalogUtil.aguiKeyUnusable(layout.aguiKey(), layout.aguiKeyPub(), why));
    }

    /// The pair's public key as [dev.cli.LampConfig.Agui#identity()] has it: its 32 raw bytes, the
    /// last 32 of the X.509 encoding, in lowercase RFC 4648 base32 without padding, 52 characters.
    static String identityOf(KeyPair pair) {
        byte[] encoded = pair.getPublic().getEncoded();
        return base32(Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length));
    }

    private static String base32(byte[] bytes) {
        StringBuilder text = new StringBuilder();
        int buffer = 0, bits = 0;
        for (byte one : bytes) {
            buffer = (buffer << 8) | (one & 0xff);
            bits += 8;
            while (bits >= 5) {
                text.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31));
                bits -= 5;
            }
            buffer &= (1 << bits) - 1;
        }
        if (bits > 0) text.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
        return text.toString();
    }
}
