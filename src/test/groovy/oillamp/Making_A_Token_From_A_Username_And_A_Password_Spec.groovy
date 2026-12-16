package oillamp

import dev.cli.LampAguiToken
import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Title

import java.security.MessageDigest

@Title('Making an AG-UI token from a username and a password')
@Narrative('''
A random AG-UI token is 64 hexadecimal digits: easy to copy with a QR code or the clipboard, and
nearly impossible to type on a phone. So a chat app may also make the token from a username and a
password, which a person can type. The lamp's AG-UI server never learns which kind a token is: it
receives the token after `Authorization: Bearer` and compares the token's SHA-256 with the hashes
in `[agui]`. A login is kept there as the username and the SHA-256 of the token, under
`logins_as_sha256`.

`docs/AGUI.md`, "Tokens from a username and a password", is the contract between oillamp, Genies
and every chat app: the username without the white space around it and in Unicode NFC, the
password in NFC, PBKDF2-HMAC-SHA256 with 600000 rounds and the salt `agui-login-v1|<username>`,
32 bytes as lowercase hexadecimal digits. `LampAguiToken` is oillamp's one implementation of it,
which Genies uses to write a login.
''')
@Subject(LampAguiToken)
class Making_A_Token_From_A_Username_And_A_Password_Spec extends Specification {

    def 'The token and the login made from "#username" and "#password" are those of the contract\'s test vectors'() {
        reportInfo '''
            Every implementation of the contract checks the same four test vectors, so that a chat
            app and Genies make the same token from the same username and password. Here oillamp
            makes, from the username and the password as a person typed them, the token with
            `LampAguiToken.loginToken`, and the login that `logins_as_sha256` keeps with
            `LampAguiToken.Login.of`. The third vector types its letters with combining marks, so
            that only NFC makes them equal to the precomposed ones; the fourth types spaces around
            the username, which do not count, and the third ends its password in two spaces, which
            do.
        '''
        when: 'oillamp makes the token, and the login, from the username and the password as typed'
            var token = LampAguiToken.loginToken(username, password)
            var login = LampAguiToken.Login.of(username, password)

        then: 'the token is the vector\'s 64 hexadecimal digits'
            token == expectedToken

        and: 'the login keeps the vector\'s username and the SHA-256 of the token\'s text, never the token'
            login.username() == expectedUsername
            login.sha256() == expectedSha256
            login.sha256() == MessageDigest.getInstance('SHA-256').digest(token.getBytes('UTF-8')).encodeHex().toString()

        where:
            username         | password                                    || expectedToken                                                      | expectedUsername | expectedSha256
            'alice'          | 'correct horse battery staple'              || '7edcc033edaddf433e3f754cf20ede7de0032e61f70d97667c25741f778988aa' | 'alice'          | '55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037'
            'bob'            | 'bob'                                       || '269d9a78857f5dc50a7daa1ae5c1d9e198125cb05aad70465a90fc72f41141d7' | 'bob'            | '0f1c07e5f066a89fa4566660217238512ea64506583d922638b31638ed358026'
            'Zoë'      | 'pássword with spaces  '              || '9bde5b35aaaadb27b541487bc3e3b5cfe62e92fb303ff51a5b341ed25409f222' | 'Zoë'       | '40e5a792566e8ac52ad5a9cff06af1d75dff2d07dfbfccdf3fe4d1dde5f86635'
            ' carol '        | 'Tr0ub4dor&3 extra'                         || '650411b9ed8cdb764dd90bfe52ba30a16aa262999e1a98c64a8b1c6f6b213533' | 'carol'          | 'd91ff122e409a1e3da371126eb6df30e60b1f883fc9cfb052350e0a252ffc4a2'
    }

    def 'A username fits a login when it has 1 to 64 characters without the spaces around it, no `|`, and no control character: #what'() {
        reportInfo '''
            The contract counts a username's characters as Unicode code points after NFC, without
            the white space that `String.strip()` removes from both ends, so that an emoji is one
            character. A `|` is refused because the salt uses it to separate the username, and a
            control character, as `Character.isISOControl` tells one, because a person cannot see it.
            Case counts: `Alice` and `alice` are two usernames.
        '''
        expect: '`LampAguiToken.usernameFits` accepts or refuses the typed username'
            LampAguiToken.usernameFits(typed) == fits

        where:
            what                                       | typed                       || fits
            'one letter'                               | 'a'                         || true
            '64 letters'                               | 'a' * 64                    || true
            '64 emoji, each one code point'            | '😀' * 64         || true
            '64 letters with spaces around them'       | '  ' + 'a' * 64 + '\t'      || true
            '65 letters'                               | 'a' * 65                    || false
            'nothing'                                  | ''                          || false
            'spaces only'                              | '   '                       || false
            'a `|`'                                    | 'al|ce'                     || false
            'a line feed inside'                       | 'al\nce'                    || false
            'a DEL character inside'                   | 'al\u007Fce'                || false
    }

    def 'Two usernames that differ only in case, or in the spaces around them, make tokens that differ, or the same token'() {
        reportInfo '''
            The username is part of the salt, so two people with the same password still get
            different tokens, and so do `Alice` and `alice`. The spaces a person types around their
            username are left out before the salt is made, so they make no difference.
        '''
        expect: 'the tokens made with the same password differ for `Alice` and `alice`'
            LampAguiToken.loginToken('Alice', 'same password here') != LampAguiToken.loginToken('alice', 'same password here')

        and: 'they are the same for `alice` and ` alice `'
            LampAguiToken.loginToken(' alice ', 'same password here') == LampAguiToken.loginToken('alice', 'same password here')
    }

    def 'oillamp makes no token from an empty password or from a username that does not fit'() {
        reportInfo '''
            A login without a password would let in anyone who knows the username, and a username
            that does not fit could never be listed in `logins_as_sha256`. So
            `LampAguiToken.loginToken` refuses both with an `IllegalArgumentException`, before it
            spends half a second on the token.
        '''
        when: 'oillamp is asked for the token of `alice` with an empty password'
            LampAguiToken.loginToken('alice', '')

        then: 'it refuses'
            thrown(IllegalArgumentException)

        when: 'oillamp is asked for the token of the username `a|b`'
            LampAguiToken.loginToken('a|b', 'correct horse battery staple')

        then: 'it refuses too'
            thrown(IllegalArgumentException)
    }

    def 'A login shows its username and the start of its hash, never the whole hash'() {
        reportInfo '''
            A login's `toString` ends up in logs. The hash in it is no way in, but there is no reason
            to print it, so a login prints its username and the first 8 hexadecimal digits of the
            SHA-256 of its token.
        '''
        expect:
            new LampAguiToken.Login('alice', '55187a7b4dfce18b873df67e41b00699193674ed310126ce2b7fe14bb2ac3037').toString() ==
                    'Login[alice, 55187a7b…]'
    }
}
