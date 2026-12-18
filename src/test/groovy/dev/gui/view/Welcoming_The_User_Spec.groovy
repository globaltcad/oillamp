package dev.gui.view

import spock.lang.Narrative
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Title

@Title('The settings cards wait for the welcome once, and then stay')
@Narrative('''

While there are no genies, Genies opens on its settings page with a welcome on top. In the playful
tone the welcome is a short animation: a genie rises from its lamp, and the cards with the
settings appear below it when it has. In the technical tone there is no animation to wait for.

One of these cards holds the box in which the user picks the tone. So the cards must not go away
because of what the user picks there. These scenarios hand `WelcomeCards` the seconds the
animation has played, instead of waiting for them.

''')
@Subject(WelcomeCards)
class Welcoming_The_User_Spec extends Specification {

    def 'In the playful tone, the settings cards appear once the welcome animation has shown the genie'() {
        reportInfo """
            Let's consider a user who starts Genies for the first time, in the playful tone. The
            settings cards stay hidden while the genie rises from its lamp, and appear after 8.2
            seconds. In a wide window the genie then moves aside to make room for the welcome's
            words, so there the cards appear after 9.8 seconds.
        """
        expect: 'the cards are hidden as the animation begins'
            !WelcomeCards.of(true, false, 0, wide).shown()

        and: 'they are still hidden just before their time, and shown from then on'
            !WelcomeCards.of(true, false, appearAt - 0.1, wide).shown()
            WelcomeCards.of(true, false, appearAt, wide).shown()

        where:
            wide  || appearAt
            false || 8.2
            true  || 9.8
    }

    def 'Picking the playful tone on the first start leaves the settings cards where they are, although the welcome animation begins'() {
        reportInfo """
            Let's consider a user without genies who starts Genies in the technical tone. The
            settings cards are there at once, and in one of them the user changes the tone from
            "Technical" to "Playful". This starts the welcome animation, from its first second.

            The cards must stay while it plays. They once waited for the animation here too, so
            the box the user had just used vanished under the pointer, together with all other
            settings, and came back only 8 to 10 seconds later.
        """
        given: 'the welcome in the technical tone, whose cards are shown at once'
            var cards = WelcomeCards.of(true, true, 0, wide)
            assert cards.shown()

        when: 'the user picks the playful tone, and the animation begins'
            var asItBegins = cards.follow(true, false, 0, wide)

        then: 'the cards are still shown'
            asItBegins.shown()

        and: 'they are shown throughout the animation'
            (1..10).inject(asItBegins) { shown, second ->
                var next = shown.follow(true, false, second, wide)
                assert next.shown()
                next
            }

        where: 'the window is narrow, or wide'
            wide << [false, true]
    }

    def 'After the last genie is deleted, the settings cards wait for the welcome animation again'() {
        reportInfo """
            Let's consider a user in the playful tone who deletes their only genie. While there was
            one, the settings page had no welcome, and its cards were always shown. Now the
            page welcomes the user as on the first start: the animation plays from its beginning,
            and the cards appear when it has shown the genie, not before.
        """
        given: 'a settings page without a welcome, as there is a genie'
            var cards = WelcomeCards.of(false, false, 0, false)
            assert cards.shown()

        when: 'the genie is deleted, and the welcome animation begins'
            var welcomed = cards.follow(true, false, 0, false)

        then: 'the cards are hidden'
            !welcomed.shown()

        and: 'they appear after 8.2 seconds'
            !welcomed.follow(true, false, 8.1, false).shown()
            welcomed.follow(true, false, 8.2, false).shown()
    }
}
