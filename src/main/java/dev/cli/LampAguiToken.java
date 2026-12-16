package dev.cli;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.spec.InvalidKeySpecException;
import java.text.Normalizer;
import java.util.HexFormat;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/// A token a client of a lamp's AG-UI server may send, as `[agui]` in the lamp's `oillamp.toml`
/// keeps it: its SHA-256 only, and for a token made from a username and a password, that
/// username, which tells a person and Genies the logins apart. The server ignores the username:
/// it compares the SHA-256 of a request's token with every hash it has.
///
/// `docs/AGUI.md`, "Tokens from a username and a password", is the contract the logins follow,
/// for oillamp, Genies and every client alike. Changing it is a new version, never an edit.
public sealed interface LampAguiToken {

    /// The most characters a username has, counted as Unicode code points in its
    /// [normal form][#username(String)].
    int USERNAME_MOST = 64;

    /// How many rounds of PBKDF2 a login's token takes.
    int ROUNDS = 600_000;

    /// What every login's salt starts with, before the username.
    String SALT_PREFIX = "agui-login-v1|";

    /// The SHA-256 of the token's text in UTF-8, as 64 lowercase hexadecimal digits.
    String sha256();

    /// A random token, as `tokens_as_sha256` lists it: its SHA-256 alone.
    ///
    /// @param sha256 64 lowercase hexadecimal digits
    record Random(String sha256) implements LampAguiToken {
        public Random {
            if (!isSha256(sha256)) throw new IllegalArgumentException("expected 64 lowercase hexadecimal digits: " + sha256);
        }
    }

    /// A login, as `logins_as_sha256` lists it: the username, and the SHA-256 of the token that
    /// the username and a password make. Neither the password nor the token is kept.
    ///
    /// @param username in its [normal form][#username(String)], and [fitting][#usernameFits(String)]
    /// @param sha256   64 lowercase hexadecimal digits
    record Login(String username, String sha256) implements LampAguiToken {
        public Login {
            if (!usernameFits(username) || !username.equals(LampAguiToken.username(username)))
                throw new IllegalArgumentException("not a login's username: \"" + username + "\"");
            if (!isSha256(sha256)) throw new IllegalArgumentException("expected 64 lowercase hexadecimal digits: " + sha256);
        }

        /// The login that `username` and `password` make, both as the person typed them. Takes
        /// about half a second: never call it on a UI thread.
        ///
        /// @throws IllegalArgumentException when the username does not [fit][#usernameFits(String)],
        ///                                  or the password is empty
        public static Login of(String username, String password) {
            return new Login(LampAguiToken.username(username), LampAguiToken.sha256(loginToken(username, password)));
        }

        /// The username and the first 8 digits of the hash; never the whole hash.
        @Override public String toString() { return "Login[" + username + ", " + sha256.substring(0, 8) + "…]"; }
    }

    /// The token that `username` and `password` make, both as typed: 64 lowercase hexadecimal
    /// digits, as a client sends it after `Authorization: Bearer`. It is PBKDF2-HMAC-SHA256 of the
    /// password in Unicode NFC, with [#ROUNDS] rounds and the salt [#SALT_PREFIX] followed by the
    /// [username][#username(String)], both in UTF-8, 32 bytes long. Takes about half a second:
    /// never call it on a UI thread.
    ///
    /// @throws IllegalArgumentException when the username does not [fit][#usernameFits(String)],
    ///                                  or the password is empty
    static String loginToken(String username, String password) {
        if (!usernameFits(username)) throw new IllegalArgumentException("not a login's username: \"" + username + "\"");
        if (password.isEmpty()) throw new IllegalArgumentException("a login's password is never empty");
        String normal = Normalizer.normalize(password, Normalizer.Form.NFC);
        byte[] salt = (SALT_PREFIX + username(username)).getBytes(StandardCharsets.UTF_8);
        PBEKeySpec spec = new PBEKeySpec(normal.toCharArray(), salt, ROUNDS, 256);
        try {
            return HexFormat.of().formatHex(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded());
        } catch (NoSuchAlgorithmException | InvalidKeySpecException impossible) {
            throw new IllegalStateException("every Java runtime has PBKDF2WithHmacSHA256", impossible);
        } finally {
            spec.clearPassword();
        }
    }

    /// A username as a login uses it: the typed text without the white space around it, as
    /// [String#strip()] removes it, in Unicode NFC.
    static String username(String typed) {
        return Normalizer.normalize(typed.strip(), Normalizer.Form.NFC);
    }

    /// Whether `typed` makes a username a login can have: 1 to [#USERNAME_MOST] code points in
    /// its [normal form][#username(String)], with no `|`, and no control character, which
    /// [Character#isISOControl(int)] tells. Case counts: `Alice` is not `alice`.
    static boolean usernameFits(String typed) {
        String username = username(typed);
        int length = username.codePointCount(0, username.length());
        return length >= 1 && length <= USERNAME_MOST && username.indexOf('|') < 0
                && username.codePoints().noneMatch(Character::isISOControl);
    }

    /// The SHA-256 of `token`'s text in UTF-8, as 64 lowercase hexadecimal digits.
    static String sha256(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("every Java runtime has SHA-256", impossible);
        }
    }

    /// Whether `text` is a SHA-256 as these keep it: 64 lowercase hexadecimal digits.
    static boolean isSha256(String text) {
        return text.matches("[0-9a-f]{64}");
    }
}
