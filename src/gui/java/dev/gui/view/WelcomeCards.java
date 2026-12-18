package dev.gui.view;

/// Whether the settings' cards are shown under the welcome, which the settings page has while
/// there are no genies. An immutable value, which the page has follow the welcome as it plays.
///
/// In the playful tone, the cards wait until the welcome's picture has had its moment. In the
/// technical tone, which has no picture, they are there at once. Without a welcome, they are
/// always there.
///
/// Once shown, they stay for as long as the welcome does, even when the picture plays from its
/// start again: the user picks the tone, which starts it, in one of them.
///
/// @param welcome whether the welcome is on the page
/// @param shown   whether the cards are
record WelcomeCards(boolean welcome, boolean shown) {

    /// When the cards appear, in seconds of the welcome's play: below its picture, and in a wide
    /// welcome, whose picture first moves aside to make room for the words.
    static final double BELOW_AT = 8.2;
    static final double BESIDE_AT = 9.8;

    /// The cards as the page opens. See [#follow] for the parameters.
    static WelcomeCards of(boolean welcome, boolean technical, double seconds, boolean wide) {
        return new WelcomeCards(false, false).follow(welcome, technical, seconds, wide);
    }

    /// The cards a moment later.
    ///
    /// @param welcome   whether the welcome is on the page now
    /// @param technical whether Genies speaks in the technical tone
    /// @param seconds   how long the welcome has played
    /// @param wide      whether the welcome's words stand beside its picture
    WelcomeCards follow(boolean welcome, boolean technical, double seconds, boolean wide) {
        boolean due = technical || seconds >= (wide ? BESIDE_AT : BELOW_AT);
        return new WelcomeCards(welcome, !welcome || due || (this.welcome && shown));
    }
}
