package dev.gui.view;

import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;
import java.awt.font.FontRenderContext;
import java.awt.geom.RoundRectangle2D;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import dev.gui.model.Conversation;
import dev.gui.model.Entry;
import dev.gui.model.Fonts;
import dev.gui.model.Genie;
import dev.gui.model.Lang;
import dev.gui.model.Notice;
import dev.gui.model.Palette;

import sprouts.Event;
import sprouts.From;
import sprouts.Tuple;
import sprouts.Val;
import sprouts.Var;
import sprouts.Viewable;
import swingtree.ComponentMouseEventDelegate;
import swingtree.UI;
import swingtree.UIForAnySwing;
import swingtree.UIForBox;
import swingtree.UIForButton;
import swingtree.UIForPanel;
import swingtree.animation.LifeTime;
import swingtree.api.Configurator;
import swingtree.api.Layout;
import swingtree.components.JBox;
import swingtree.layout.LayoutConstraint;
import swingtree.style.ComponentStyleDelegate;
import swingtree.style.FontConf;
import swingtree.style.StyledString;
import swingtree.style.TextSelectionConf;

import static swingtree.UI.*;

/// The rows of a conversation, one per [Entry], in a column no wider than reads well.
///
/// Text is painted by SwingTree's style engine rather than by text components: wrapped to
/// whatever width the row gets, with the row as tall as its text then needs
/// (`autoPreferredHeight`). So an answer wraps while it streams in, not only after the window
/// was resized, and Markdown can be shown with its looks.
///
/// Each row is bound to its entry through a lens, so it redraws in place as the entry changes.
final class ChatRows {

    /// How wide the conversation gets, in the window's units: a comfortable line length.
    static final int COLUMN = 780;

    /// How wide a message of the user's gets at most.
    private static final int YOURS_WIDTH = 560;

    /// How long newly arrived characters take to materialise.
    private static final LifeTime FADE = LifeTime.of(0.45, TimeUnit.SECONDS);

    /// How large the genie beside an answer is: one and a half times its twenty pixels.
    private static final int GENIE_SIZE = 30;

    private final Look look;
    /// The colours and the fonts of the state, and the colours alone.
    private final Val<Theme> theme;
    private final Val<Palette> palette;
    private final Val<Lang> lang;
    private final Val<Boolean> technical;
    private final Val<Lang.Chat> words;
    private final Val<Genie> genie;
    private final Consumer<String> saveHandout;
    private final Val<Double> pulse;
    private final BiConsumer<Entry, String> askInstead;
    /// At most one bubble is editing, even if the chat shows many editable questions.
    private final Var<Optional<UUID>> editingQuestion = Var.of(Optional.empty());
    private final Consumer<String> showLeaf;
    private final SearchOverlay search;

    /// @param theme       the colours and the fonts of the state
    /// @param lang        the words of the state
    /// @param genie       the genie whose conversation this is
    /// @param saveHandout asks the user where to save the outbox file of that name
    /// @param pulse       loops from 0 to 1 while a genie works or wakes; drives the bars and the genie
    /// @param askInstead  lets the user ask one of their questions differently
    /// @param showLeaf    shows the conversation in the chat up to the entry of that id
    /// @param search      the search in the chat, whose matches the rows mark in their text
    ChatRows(
        final Look look,
        final Val<Theme> theme,
        final Val<Lang> lang,
        final Val<Genie> genie,
        final Consumer<String> saveHandout,
        final Val<Double> pulse,
        final BiConsumer<Entry, String> askInstead,
        final Consumer<String> showLeaf,
        final SearchOverlay search
    ) {
        this.look = look;
        this.theme = theme;
        this.palette = theme.viewAs(Palette.class, Theme::palette);
        this.lang = lang;
        this.technical = lang.viewAs(Boolean.class, it -> it.tone() == Lang.Tone.TECHNICAL);
        this.words = lang.viewAs(Lang.Chat.class, Lang::CHAT);
        this.genie = genie;
        this.saveHandout = saveHandout;
        this.pulse = pulse;
        this.askInstead = askInstead;
        this.showLeaf = showLeaf;
        this.search = search;
    }

    /// One block of the chat: a message, or a group of steps. Blocks and their rows are built
    /// as the conversation changes, so they enter the style sheet again.
    UIForAnySwing<?, ?> block(Var<GenieStepGroups.Block> block, GenieStepGroups stepGroups, Var<Tuple<Entry>> transcript) {
        return UI.of(UI.use(look, () -> {
            GenieStepGroups.Block initial = block.get();
            UIForAnySwing<?, ?> content;
            if (initial.hasSteps()) {
                Val<Tuple<Entry>> members = block.viewAs(Tuple.classTyped(Entry.class), GenieStepGroups.Block::entries);
                Val<Integer> inset = technical.viewAs(Integer.class, tech -> tech ? 0 : GENIE_SIZE + 8);
                content = new GenieStepGroupView(
                    block, stepGroups.open(initial.id()), open -> stepGroups.choose(initial.id(), open)
                ).view(words, theme, inset,
                    box("fillx, wrap 1, ins 0, gap 0", "[grow]").addAll("growx, wmin 0", members,
                        entry -> stepRow(members, entry, transcript))
                );
            } else {
                content = message(block.viewAs(Entry.class, it -> it.entries().first()));
            }
            return panel("fill, ins 0", "[grow, center]")
                .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
                .add("growx, wmin 0, wmax " + COLUMN, content)
                .get(JPanel.class);
        }));
    }

    private UIForAnySwing<?, ?> stepRow(Val<Tuple<Entry>> members, Entry initial, Var<Tuple<Entry>> transcript) {
        UUID id = initial.id();
        Val<Entry> entry = members.viewAs(Entry.class, it -> {
            for (Entry member : it) if (member.id().equals(id)) return member;
            return initial;
        });
        // Only the transcript owns individual row state. The projection will update the row.
        Runnable toggle = () -> transcript.update(From.VIEW, entries -> {
            for (int at = 0; at < entries.size(); at++) {
                Entry current = entries.get(at);
                if (current.id().equals(id)) return entries.setAt(at, current.withExpanded(!current.expanded()));
            }
            return entries;
        });
        return UI.of(UI.use(look, () ->
            (initial.kind() == Entry.Kind.THINKING ? thought(entry, toggle) : tool(entry, toggle)).get(JPanel.class)
        ));
    }

    private UIForAnySwing<?, ?> message(Val<Entry> entry) {
        return switch (entry.get().kind()) {
            case YOU -> yours(entry);
            case GENIE -> answer(entry);
            case FILE -> file(entry);
            case NOTICE -> notice(entry);
            case THINKING, TOOL -> throw new IllegalArgumentException("A step needs its own row");
        };
    }

    /// The text the row of `entry` shows, character for character, in `lang`, as the search in
    /// the chat looks through it: what the user wrote and what the genie answered without their
    /// Markdown signs, a thought or what a tool printed only while the user unfolded it, and what
    /// the app says. Empty for what the search leaves out: a folded thought or tool, a tool's
    /// command, and a file.
    static String searchedText(Entry entry, Lang lang) {
        return switch (entry.kind()) {
            case YOU, GENIE -> {
                StringBuilder shown = new StringBuilder();
                for (MarkdownParsingUtil.Run run : MarkdownParsingUtil.parse(entry.text())) shown.append(run.text());
                yield shown.toString();
            }
            case THINKING -> entry.expanded() ? entry.text() : "";
            case TOOL -> entry.expanded() ? entry.detail() : "";
            case NOTICE -> entry.words(lang);
            case FILE -> "";
        };
    }

    /// Lets the search find `text` as the one that shows the text of the entry `id`.
    private static void showsEntry(JComponent text, UUID id) {
        text.putClientProperty(SearchOverlay.SHOWS_ENTRY, id);
    }

    // ─── what the user wrote ───────────────────────────────────────────────────────────────

    void cancelEdit() {
        editingQuestion.set(From.VIEW, Optional.empty());
    }

    /// A bubble on the right, with a text editor in place of its Markdown while editing.
    /// The draft is local to the row: neither the transcript nor the composer changes as the
    /// user types. Only sending it starts another branch.
    private UIForAnySwing<?, ?> yours(Val<Entry> entry) {
        UUID id = entry.get().id();
        Val<Boolean> editable = Viewable.of(Boolean.class, genie, entry, Genie::canAskInstead);
        Val<Boolean> editing = editingQuestion.viewAs(Boolean.class, current -> current.filter(id::equals).isPresent());
        Val<Boolean> noEditor = editingQuestion.viewAs(Boolean.class, Optional::isEmpty);
        Var<String> draft = Var.of("");
        Val<String> replacement = draft.viewAsString(String::strip);
        Val<Boolean> revised = Viewable.of(Boolean.class, entry, replacement, (question, changed) ->
            !changed.isEmpty() && !changed.equals(question.text().strip())
        );
        Val<Boolean> canFork = Viewable.of(Boolean.class, editable, revised, (allowed, changed) -> allowed && changed);
        MessageActions actions = new MessageActions();
        Event focusText = Event.create();
        Runnable cancel = () -> {
            cancelEdit();
            focusText.fire();
        };
        return
            panel("fillx, ins 8 60 8 0", "[grow]")
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .add("align right, wmin 0, wmax " + YOURS_WIDTH,
                actions.area(box("fillx, wrap 1, ins 0, gap 2, hidemode 3", "[grow]"))
                .add("align right, wmin 0", questionBubble(entry, editing, draft, cancel, actions, focusText))
                // Reserve the action strip's space so hovering does not move the chat.
                .add("align right, wmin 0",
                    box("ins 0, gap 0, hidemode 0").isVisibleIfNot(editing)
                    .add(questionActions(entry, editable, noEditor, draft, actions))
                )
                .add("align right, wmin 0", forkActions(entry, editing, replacement, canFork, cancel))
            );
    }

    private UIForBox<JBox> questionBubble(
        Val<Entry> entry, Val<Boolean> editing, Var<String> draft, Runnable cancel,
        MessageActions actions, Event focusText
    ) {
        return
            box("fillx, wrap 1, ins 0, gap 6, hidemode 3", "[grow]").withMinSize(0, 0)
            .withStyle(Themed.of(actions.focused, theme), (themed, it) -> {
                Palette p = themed.palette();
                return it.backgroundColor(p.YOURS())
                    .border(1, themed.item() ? p.SELECTION_EDGE() : ContrastUtil.rim(p.YOURS(), p.NIGHT(), 64))
                    .borderRadius(16)
                    .padding(9, 14, 9, 14);
            })
            .onMousePress(it -> {
                if (!editing.get() && SwingUtilities.isLeftMouseButton(it.getEvent())) focusText.fire();
            })
            .add("growx, wmin 0", attachmentPreviews(entry))
            .add("growx, wmin 0",
                actions.focusWithin(questionText(entry.get()).isVisibleIfNot(editing))
                .onView(focusText.observable(), it -> UI.runLater(() -> it.getComponent().requestFocusInWindow()))
            )
            .add("growx, wmin 0", editing, open ->
                open ? questionEditor(entry.get().id(), draft, cancel) : box().isVisibleIf(false)
            );
    }

    private UIForBox<JBox> questionActions(
        Val<Entry> entry, Val<Boolean> editable, Val<Boolean> noEditor, Var<String> draft, MessageActions actions
    ) {
        return
            box("ins 0, gap 0, hidemode 3").isVisibleIf(actions.revealed)
            .add(versions(entry, actions))
            .add(actions.focusWithin(copyButton(entry, Lang.Chat::COPY_YOUR_MESSAGE_AS_YOU_WROTE_IT)))
            .add(actions.focusWithin(
                iconButton(words.viewAsString(it -> "✎  " + it.EDIT()))
                .isVisibleIf(editable)
                .isEnabledIf(noEditor)
                .withTooltip(words.viewAsString(Lang.Chat::ASK_THIS_DIFFERENTLY_WHAT_FOLLOWED_IS_KEPT_AS_A_BRANCH))
                .onClick(_ -> {
                    if (!noEditor.get() || !editable.get()) return;
                    draft.set(From.VIEW, entry.get().text());
                    editingQuestion.set(From.VIEW, Optional.of(entry.get().id()));
                })
            ));
    }

    private UIForBox<JBox> forkActions(
        Val<Entry> entry, Val<Boolean> editing, Val<String> replacement, Val<Boolean> canFork, Runnable cancel
    ) {
        return
            box("ins 0, gap 6").isVisibleIf(editing)
            .add(
                button(lang.viewAsString(it -> it.DIALOGS().CANCEL())).group(Skin.QUIET_BUTTON)
                .onClick(_ -> cancel.run())
            )
            .add(
                button(words.viewAsString(Lang.Chat::SEND_AND_FORK)).group(Skin.FLAME_BUTTON)
                .isEnabledIf(canFork)
                .withStyle(Themed.of(canFork, theme), (themed, it) -> {
                    Palette p = themed.palette();
                    return themed.item()
                        ? it
                        : Look.level(p, it).backgroundColor(p.RAISED())
                            .foregroundColor(p.SUBTEXT())
                            .componentFont(f -> f.color(p.SUBTEXT()))
                            .cursor(UI.Cursor.DEFAULT);
                })
                .withTooltip(words.viewAsString(Lang.Chat::ASK_THIS_DIFFERENTLY_WHAT_FOLLOWED_IS_KEPT_AS_A_BRANCH))
                .onClick(_ -> {
                    if (!editing.get() || !canFork.get()) return;
                    String changed = replacement.get();
                    cancelEdit();
                    askInstead.accept(entry.get(), changed);
                })
            );
    }

    private UIForBox<JBox> questionText(Entry entry) {
        String text = entry.text();
        var runs = MarkdownParsingUtil.parse(text);
        Remembered<Themed<SearchOverlay.Marks>, Bubble> bubble = new Remembered<>();
        return
            box().withMinSize(0, 0).peek(it -> showsEntry(it, entry.id()))
            .withStyle(Themed.of(search.marksOf(entry.id()), theme), (themed, it) -> {
                Bubble made = bubble.of(themed, from -> {
                    Theme now = new Theme(from.palette(), from.fonts());
                    return new Bubble(
                        Math.min(YOURS_WIDTH, widthOf(now.fonts(), text) * 1.08 + 36),
                        SearchOverlay.marked(
                            MarkdownStylingUtil.of(now, now.palette().YOURS(), runs, 1), from.item(), now.palette()
                        )
                    );
                });
                return it
                    .prefWidth(made.width() - 30)
                    .text(t -> t
                        .content(made.content())
                        .placement(UI.Placement.TOP_LEFT).wrapLines(true).autoPreferredHeight(true)
                        .selection(s -> selection(s, themed.palette()))
                    );
            })
            .withTextSelection()
            .isFocusableIf(true)
            .onMousePress(ChatRows::focusOnLeftPress);
    }

    private UIForAnySwing<?, ?> questionEditor(UUID id, Var<String> draft, Runnable cancel) {
        // Create the text component only when needed. Its document owns the raw Markdown;
        // the one-way text notification is enough to enable and submit the fork.
        return
            scrollPane().withEmptyBorder(0).withMinSize(0, 0).withPrefSize(YOURS_WIDTH - 30, 104)
            .withHorizontalScrollBarPolicy(UI.Active.NEVER)
            .withStyle(palette, (p, it) -> it.backgroundColor(p.YOURS()))
            .peek(it -> showsEntry(it, id))
            .add(
                textArea(draft.get()).peek(ViewPartsUtil::softWrap)
                .withStyle(theme, (now, it) -> it
                    .backgroundColor(now.palette().YOURS())
                    .padding(0)
                    .componentFont(f -> f
                        .family(now.fonts().FONT()).size(MarkdownStylingUtil.BODY).color(now.palette().TEXT())
                        // FlatLaf's default selection has the same colour as the bubble.
                        .selectionColor(now.palette().SELECTION_EDGE())
                    )
                )
                .withTooltip(words.viewAsString(Lang.Chat::EDIT))
                .onTextChange(it -> draft.set(From.VIEW, it.getComponent().getText()))
                .onKeyPress(it -> {
                    if (it.getEvent().getKeyCode() != KeyEvent.VK_ESCAPE) return;
                    it.getEvent().consume();
                    cancel.run();
                })
                .makeFocused()
            );
    }

    private UIForAnySwing<?, ?> attachmentPreviews(Val<Entry> entry) {
        var images = entry.viewAs(Tuple.classTyped(dev.gui.model.ChatAttachment.class), Entry::attachments);
        return ViewPartsUtil.attachmentStrip()
                .isVisibleIf(images.viewAs(Boolean.class, it -> !it.isEmpty()))
                .add(box("ins 0, gap 6")
                .addAll(images, file -> ViewPartsUtil.attachment(theme, file)));
    }

    /// "‹ 2 / 3 ›" under an edited user message: the chat shows conversation version 2 of 3.
    /// ‹ and › show the previous or next version up to its most recently written entry, the same
    /// as clicking that branch in the tree. Hidden for a message that was never edited. Disabled
    /// while the genie wakes, and while it answers in this conversation, because the chat does
    /// not switch then.
    private UIForAnySwing<?, ?> versions(Val<Entry> entry, MessageActions actions) {
        Val<Conversation.Versions> versions = Viewable.of(Conversation.Versions.class, genie, entry, (it, question) ->
            it.conversations().current()
            .map(conversation -> conversation.versionsOf(question.ref()))
            .orElse(Conversation.Versions.NONE)
        );
        Val<Boolean> movable = genie.viewAs(Boolean.class, it ->
            !it.phase().isBetween() &&
            (it.phase() != Genie.Phase.WORKING || it.conversations().aside().isPresent())
        );
        Val<Boolean> hasEarlier = Viewable.of(Boolean.class, movable, versions, (on, it) -> on && it.at() > 0);
        Val<Boolean> hasLater = Viewable.of(Boolean.class, movable, versions, (on, it) -> on && it.at() < it.leaves().size() - 1);
        return
            box("ins 0, gap 0")
            .isVisibleIf(versions.viewAs(Boolean.class, it -> it.leaves().size() > 1))
            .add(
                actions.focusWithin(button("‹").group(Skin.ICON_BUTTON).isEnabledIf(hasEarlier)
                    .withTooltip(words.viewAsString(Lang.Chat::PREVIOUS_CONVERSATION_VERSION))
                    .onClick(_ -> showLeaf.accept(versions.get().leaves().get(versions.get().at() - 1)))
                )
            )
            .add(
                label(versions.viewAsString(it -> (it.at() + 1) + " / " + it.leaves().size()))
                .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(11).color(now.palette().SUBTEXT())))
            )
            .add(
                actions.focusWithin(button("›").group(Skin.ICON_BUTTON).isEnabledIf(hasLater)
                    .withTooltip(words.viewAsString(Lang.Chat::NEXT_CONVERSATION_VERSION))
                    .onClick(_ -> showLeaf.accept(versions.get().leaves().get(versions.get().at() + 1)))
                )
            );
    }

    // ─── what the genie answered ───────────────────────────────────────────────────────────

    /// The answer as a page of text next to the genie, the way chat apps show a model's answer:
    /// no bubble, the full column. While it streams in, its newest characters fade in.
    ///
    /// Which model wrote it shows only when the user points at the answer, so the chat stays as
    /// plain as a chat between two people.
    private UIForAnySwing<?, ?> answer(Val<Entry> entry) {
        Val<Boolean> copyable = entry.viewAs(Boolean.class, it -> !it.isWriting());
        Val<String> writtenBy = Viewable.of(String.class, entry, lang, Entry::writtenBy);
        UUID id = entry.get().id();
        var entryMarkdown =
            entry.viewAsString(Entry::text)
            .viewAs(Tuple.classTyped(MarkdownParsingUtil.Run.class), MarkdownParsingUtil::parse);
        Val<SearchOverlay.Marks> marks = search.marksOf(id);
        Remembered<Shown, Tuple<StyledString>> shown = new Remembered<>();
        MessageActions actions = new MessageActions();
        Val<Boolean> showCopy = Viewable.of(Boolean.class, copyable, actions.revealed, (done, open) -> done && open);
        return
            panel(technical.viewAs(Layout.class, tech -> columns("ins 10 0 10 0", 12, !tech)))
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .add("top",
                picture(
                    it -> answers(it, id) ? GenieSvgUtil.poseOf(it) : GenieSvgUtil.poseBeside(entry.get()),
                    it -> answers(it, id)
                )
            )
            .add("growx, wmin 0",
                actions.area(box("fill, wrap 1, ins 0, gap 4, hidemode 0", "[grow]"))
                .add("growx, wmin 0", actions.focusWithin(
                    box().withMinSize(0, 0).peek(it -> showsEntry(it, id))
                    // Restarts on every change: each new piece fades in from its arrival. The theme
                    // and the search's marks are read as the style is gathered, which it is anew
                    // when either changes, rather than followed, so that neither fades the answer in
                    // again.
                    .withStyle(entryMarkdown, FADE, (it, animation, style) -> {
                        Theme now = theme.get();
                        Palette p = now.palette();
                        return sheet(p, actions.focused.get(), style)
                            .text(t -> t
                                .content(shown.of(new Shown(it, now, marks.get(), animation.progress()), from -> {
                                    Palette fp = from.theme().palette();
                                    var pieces = MarkdownStylingUtil.of(from.theme(), fp.isDark() ? fp.NIGHT() : fp.CARD(), from.runs(), from.settled());
                                    return SearchOverlay.marked(pieces, from.marks(), fp);
                                }))
                                .placement(UI.Placement.TOP_LEFT)
                                .wrapLines(true)
                                .autoPreferredHeight(true)
                                .selection(s -> selection(s, p))
                            );
                    })
                    // Changes nothing itself: has the style above gathered anew, with the new marks.
                    .withStyle(marks, (_, style) -> style)
                    .withStyle(actions.focused, (_, style) -> style)
                    .withTextSelection()
                    .isFocusableIf(true)
                    .onMousePress(ChatRows::focusOnLeftPress)
                    .withTooltip(writtenBy)
                ))
                .add("left", actions.focusWithin(
                    copyButton(entry, Lang.Chat::COPY_THE_ANSWER_AS_THE_GENIE_WROTE_IT).isVisibleIf(showCopy)
                ))
            );
    }

    // ─── what the genie thinks ─────────────────────────────────────────────────────────────

    /// The genie's thoughts, when its model shares them: a bar like a tool's, moving while it
    /// thinks. Click it to watch the thoughts as they come, or to read them afterwards.
    private UIForPanel<JPanel> thought(Val<Entry> entry, Runnable toggle) {
        UUID id = entry.get().id();
        Val<SearchOverlay.Marks> marks = search.marksOf(id);
        Val<Boolean> writing = entry.viewAs(Boolean.class, Entry::isWriting);
        Val<Boolean> expanded = entry.viewAs(Boolean.class, Entry::expanded);
        Remembered<Themed<Marked>, Tuple<StyledString>> thoughtsShown = new Remembered<>();
        return
            strip(
                picture(_ -> GenieSvgUtil.Pose.THINKING, _ -> entry.get().isWriting()),
                box("fill, ins 0, gap 8, hidemode 3", "[][grow][]")
                .add(
                    label(Viewable.of(String.class, entry, words, (it, chat) -> "✦ " + (it.isWriting() ? chat.THINKING() : chat.THOUGHT())))
                    .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(12).weight(2f).color(now.palette().BRASS())))
                )
                .add("growx, wmin 0, h 4!", progress(writing))
                .add(
                    label(entry.viewAsString(it -> it.expanded() ? "▾" : "▸"))
                    .withStyle(palette, (p, it) -> it.componentFont(f -> f.size(12).color(p.SUBTEXT())))
                ),
                6,
                box().withMinSize(0, 0).isVisibleIf(expanded).peek(it -> showsEntry(it, id))
                .withStyle(Themed.of(Viewable.of(Marked.class, entry.viewAsString(Entry::text), marks, Marked::new), theme), (themed, it) -> {
                    Palette p = themed.palette();
                    return it
                        .padding(6, 2, 2, 2)
                        .borderAt(UI.Edge.TOP, 1, p.BORDER())
                        .text(t -> t
                            .content(thoughtsShown.of(themed, from ->
                                from.item().styled(f -> f.family(from.fonts().FONT()).size(12).posture(0.14f).color(from.palette().SUBTEXT()), from.palette())
                            ))
                            .placement(UI.Placement.TOP_LEFT)
                            .wrapLines(true)
                            .autoPreferredHeight(true)
                        );
                })
            )
            .withTooltip(Viewable.of(String.class, entry, words, (it, chat) ->
                it.expanded() ? chat.CLICK_TO_FOLD_THE_THOUGHTS_AWAY() : chat.CLICK_TO_SEE_WHAT_THE_GENIE_THINKS()
            ))
            .onMouseClick(_ -> toggle.run());
    }

    /// A bar that says what the user waits for while nothing of the answer has come yet: the
    /// genie thinks, or it does a scheduled job first. So a user can tell a genie that works
    /// from one that is stuck. The job's time stands after the moving bar, where a long title
    /// cannot push it out of sight.
    UIForAnySwing<?, ?> waiting(Val<Genie.Waiting> waiting, Val<Boolean> shown) {
        return UI.of(UI.use(look, () ->
            panel("fill, ins 0", "[grow, center]")
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .isVisibleIf(shown)
            .add("growx, wmin 0, wmax " + COLUMN,
                box("fill, ins 4 18 4 18", "[grow]")
                .add("growx, wmin 0",
                    strip(
                        picture(GenieSvgUtil::poseOf, _ -> true),
                        box("fill, ins 0, gap 8, hidemode 3", "[][grow][]")
                        .add("wmin 0",
                            label(waiting.viewAsString(it -> "✦ " + it.what()))
                            .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(12).weight(2f).color(now.palette().BRASS())))
                        )
                        .add("growx, wmin 60, h 4!", progress(Val.of(true)))
                        // As wide as "59:59", so the bar keeps its length while the digits change.
                        .add("w 40!",
                            label(waiting.viewAsString(Genie.Waiting::time))
                            .withHorizontalAlignment(UI.HorizontalAlignment.RIGHT)
                            .isVisibleIf(waiting.viewAs(Boolean.class, it -> !it.time().isEmpty()))
                            .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(12).color(now.palette().SUBTEXT())))
                        ),
                        6,
                        box().isVisibleIf(Val.of(false))
                    )
                    .withTooltip(Viewable.of(String.class, waiting, words, (it, chat) ->
                        it.time().isEmpty()
                            ? it.what()
                            : chat.YOUR_MESSAGE_WAITS_UNTIL_THIS_JOB_IS_DONE(it.what())
                    ))
                )
            )
            .get(JPanel.class)
        ));
    }

    /// The genie in the pose `pose` gives it. Thinking and working move with the pulse while
    /// `moves` says so, and otherwise stand still in their last frame, as a picture of what the
    /// genie did then. A picture in the style, not a component of its own.
    private UIForAnySwing<?, ?> picture(Function<Genie, GenieSvgUtil.Pose> pose, Predicate<Genie> moves) {
        record Mascot(Genie genie, boolean technical) {}
        Val<Mascot> mascot = Viewable.of(Mascot.class, genie, technical, (g, tech) -> new Mascot(g, tech));
        Val<GenieSvgUtil.Picture> picture = Viewable.of(GenieSvgUtil.Picture.class, mascot, pulse, (it, progress) -> {
            if (it.technical()) return GenieSvgUtil.Picture.NOBODY;
            Genie genie = it.genie();
            GenieSvgUtil.Pose shown = pose.apply(genie);
            int frame = moves.test(genie) ? GenieSvgUtil.frameAt(shown, progress) : shown.frames - 1;
            return GenieSvgUtil.Picture.of(GenieSvgUtil.appearanceOf(genie.id()), shown, frame);
        });
        Val<Integer> size = technical.viewAs(Integer.class, tech -> tech ? 0 : GENIE_SIZE);
        return
            box().withPrefSize(size, size).withMinSize(size, size).isVisibleIfNot(technical)
            // On the night of the chat, outlined there as much as it needs.
            .withStyle(Themed.of(picture, theme), (themed, it) ->
                it.image(img -> img.image(themed.item().on(themed.palette().NIGHT())).fitMode(UI.FitComponent.MIN_DIM))
            );
    }

    /// Two columns for a row beside the genie, or one for a row without it, as the technical
    /// tone hides the mascot and gives its room to the words.
    private static Layout columns(String insets, int gap, boolean withGenie) {
        int actualGap = withGenie ? gap : 0;
        return Layout.mig(
            // A hidden genie keeps its column, or the words would move into it, which has no width.
            LayoutConstraint.of("fill, " + insets + ", gap " + actualGap + ", hidemode 2"),
            LayoutConstraint.of((withGenie ? "[" + GENIE_SIZE + "!]" : "[0!]") + "[grow]"),
            LayoutConstraint.of("")
        );
    }

    /// The ground under an answer in `p`. In the dark, none: the answer is text on the night,
    /// lit by the lamp. By day, text on the bare page floats, with nothing to say where an answer
    /// begins and ends; so there it is on a sheet of the cards' paper, with a rim as strong as the
    /// sheet lacks contrast with the chat around it.
    private static ComponentStyleDelegate<JBox> sheet(Palette p, boolean focused, ComponentStyleDelegate<JBox> style) {
        if (p.isDark()) return style
            .borderRadius(8)
            .border(1, focused ? p.SELECTION_EDGE() : p.TRANSPARENT())
            .padding(2, 0, 2, 0);
        return style
            .backgroundColor(p.CARD())
            .border(1, focused ? p.SELECTION_EDGE() : ContrastUtil.rim(p.CARD(), p.NIGHT(), 70))
            .borderRadius(14)
            .padding(10, 16, 10, 16);
    }

    /// Whether the answer with id `answer` is the one `genie` writes now: the last of its answers
    /// since the user's last message, while it or a tool after it is being written. The genie
    /// beside it thinks and works; while a thought is written, the genie beside the thought does.
    private static boolean answers(Genie genie, UUID answer) {
        Tuple<Entry> entries = genie.transcript().entries();
        if (
            genie.conversations().aside().isPresent() ||
            entries.isEmpty() ||
            !entries.last().isWriting() ||
            entries.last().kind() == Entry.Kind.THINKING
        )
            return false;
        for (int i = entries.size() - 1; i >= 0; i--) {
            Entry it = entries.get(i);
            if (it.kind() == Entry.Kind.YOU) return false;
            if (it.kind() == Entry.Kind.GENIE) return it.id().equals(answer);
        }
        return false;
    }

    /// A slim track with a glow travelling along it while `moving`, and nothing once it stops.
    private UIForAnySwing<?, ?> progress(Val<Boolean> moving) {
        return
            box().withMinSize(0, 4).isVisibleIf(moving)
            .withStyle(Themed.of(Viewable.of(Glow.class, moving, pulse, Glow::new), theme), (themed, it) -> {
                var glow = themed.item();
                Palette p = themed.palette();
                int length = it.componentWidth();
                int thickness = it.componentHeight();
                int glowLength = Math.max(1, length / 3);
                int at = (int) Math.round((length + glowLength) * glow.at()) - glowLength;
                return
                    it.backgroundColor(p.RAISED()).borderRadius(2)
                    .painter(UI.Layer.CONTENT, g -> {
                        // Only the part of the glow on the track: the gradient repeats, and
                        // painted further it would start a second glow behind the first.
                        int from = Math.max(0, at);
                        int to = Math.min(length, at + glowLength);
                        if (!glow.moving() || to <= from) return;
                        g.setPaint(new GradientPaint(at, 0, p.TRANSPARENT(), at + glowLength / 2f, 0, p.FLAME(), true));
                        // Round at its ends, as the track is, where it enters and leaves.
                        g.fill(new RoundRectangle2D.Float(from, 0, to - from, thickness, thickness, thickness));
                    });
            });
    }

    /// Whether a progress bar moves, and where its glow is along it, from 0 to 1.
    private record Glow(boolean moving, double at) {}

    /// A plain text a row shows in one look, with the places the search found in it.
    private record Marked(String text, SearchOverlay.Marks marks) {

        /// The text in `look`, the places found marked in the colours of `p`.
        Tuple<StyledString> styled(Configurator<FontConf> look, Palette p) {
            return SearchOverlay.marked(Tuple.of(new StyledPiece(look, text)), marks, p);
        }
    }

    /// Your message as its bubble shows it: how wide the bubble would like to be, and the text in it.
    private record Bubble(double width, Tuple<StyledString> content) {}

    /// What an answer's text is shown from: its pieces, in which colours and fonts, with which
    /// places found, and how far its newest characters have faded in. The pieces are the same
    /// tuple for as long as the answer's text does not change, so comparing them is cheap.
    private record Shown(Tuple<MarkdownParsingUtil.Run> runs, Theme theme, SearchOverlay.Marks marks, double settled) {}

    /// The shape of a tool's or a thought's row: a line of its own, on smoke, with an optional
    /// part below that shows when it is expanded, `gap` below the line. Left of it, under the
    /// genies beside the answers, stands `beside`: the genie, or nothing.
    private UIForPanel<JPanel> strip(UIForAnySwing<?, ?> beside, UIForAnySwing<?, ?> line, int gap, UIForAnySwing<?, ?> below) {
        return
            panel(technical.viewAs(Layout.class, tech -> columns("ins 0", 8, !tech)))
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .withCursor(UI.Cursor.HAND)
            .add("top", beside)
            .add("growx, wmin 0",
                panel("fill, wrap 1, ins 5 10 5 10, gap " + gap + ", hidemode 3", "[grow]")
                .withStyle(palette, (p, it) -> it.backgroundColor(p.SMOKE()).borderRadius(8).margin(2, 0, 2, 0))
                .add("growx, wmin 0", line)
                .add("growx, wmin 0", below)
            );
    }

    // ─── a tool the genie used ─────────────────────────────────────────────────────────────

    /// One line saying what the tool does, and how it went. Click it to see what the tool
    /// printed, right there in the conversation. A fine line then separates the two: click it
    /// to read all of what the tool does, such as a command too long for its line, and click it
    /// again to cut it short.
    private UIForPanel<JPanel> tool(Val<Entry> entry, Runnable toggle) {
        UUID id = entry.get().id();
        Val<SearchOverlay.Marks> marks = search.marksOf(id);
        Val<Boolean> expanded = entry.viewAs(Boolean.class, it -> it.expanded() && !it.detail().isBlank());
        Val<Boolean> hasDetail = entry.viewAs(Boolean.class, it -> !it.detail().isBlank());
        Var<Boolean> wholeChosen = Var.of(false);
        Val<Boolean> whole = Viewable.of(Boolean.class, wholeChosen, expanded, (chosen, open) -> chosen && open);
        Var<Boolean> lineHovered = Var.of(false);
        Remembered<Themed<Marked>, Tuple<StyledString>> detailShown = new Remembered<>();
        return
            strip(
                box(),
                // At the top, beside all of what the tool does, on as many lines as it takes.
                box("fill, ins 0, gap 8, hidemode 3", "[][grow][][]", "[top]")
                .add(
                    label("⚙ " + entry.get().title())
                    .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(12).weight(2f).color(now.palette().BRASS())))
                )
                .add("growx, wmin 0",
                    box("fill, wrap 1, ins 0, gap 0, hidemode 3", "[grow]")
                    .add("growx, wmin 0",
                        label(entry.viewAsString(Entry::text)).isVisibleIf(whole.viewAs(Boolean.class, it -> !it))
                        .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().MONO()).size(12).color(now.palette().SUBTEXT())))
                    )
                    .add("growx, wmin 0",
                        // All of it as the genie wrote it, its own line breaks kept.
                        box().withMinSize(0, 0).isVisibleIf(whole)
                        .withStyle(Themed.of(entry.viewAsString(Entry::input), theme), (themed, it) -> it
                            .text(t -> t
                                .content(StyledString.of(f -> f.family(themed.fonts().MONO()).size(12).color(themed.palette().SUBTEXT()), themed.item()))
                                .placement(UI.Placement.TOP_LEFT)
                                .wrapLines(true)
                                .autoPreferredHeight(true)
                            )
                        )
                    )
                )
                .add(
                    label(Viewable.of(String.class, entry, words, (it, chat) -> switch (it.state()) {
                        case WRITING -> chat.RUNNING();
                        case FAILED -> "✗ " + chat.FAILED();
                        case DONE -> "✓";
                    }))
                    .withStyle(Themed.of(entry.viewAs(Entry.State.class, Entry::state), theme), (themed, it) -> {
                        var state = themed.item();
                        Palette p = themed.palette();
                        return it
                            .componentFont(f -> f
                                .family(themed.fonts().FONT())
                                .size(12)
                                .color(state == Entry.State.FAILED ? p.TROUBLE() : state == Entry.State.WRITING ? p.FLAME() : p.CONTENT())
                            );
                    })
                )
                .add(
                    label(entry.viewAsString(it -> it.expanded() ? "▾" : "▸")).isVisibleIf(hasDetail)
                    .withStyle(palette, (p, it) -> it.componentFont(f -> f.size(12).color(p.SUBTEXT())))
                ),
                // No gap: the fine line's box reaches up to the line above, and down to what the
                // tool printed, so it is easy to click, and takes no more room than a gap, a line
                // and the padding under it did.
                0,
                box("fill, wrap 1, ins 0, gap 0", "[grow]").isVisibleIf(expanded)
                .add("growx, h 13!",
                    // The fine line, 6 below the row's first line, stronger under the pointer,
                    // which it takes from the row: a click on it shows all of what the tool does,
                    // or cuts it short again.
                    box()
                    .withStyle(Themed.of(lineHovered, theme), (themed, it) -> themed.item()
                        ? it.margin(5, 0, 0, 0).borderAt(UI.Edge.TOP, 2, themed.palette().BRASS())
                        : it.margin(6, 0, 0, 0).borderAt(UI.Edge.TOP, 1, themed.palette().BORDER())
                    )
                    .withTooltip(Viewable.of(String.class, wholeChosen, words, (it, chat) ->
                        it ? chat.CLICK_TO_CUT_IT_SHORT_AGAIN() : chat.CLICK_TO_SEE_ALL_OF_WHAT_IT_DOES()
                    ))
                    .onMouseEnter(_ -> lineHovered.set(From.VIEW, true))
                    .onMouseExit(_ -> lineHovered.set(From.VIEW, false))
                    .onMouseClick(_ -> wholeChosen.update(From.VIEW, it -> !it))
                )
                .add("growx, wmin 0",
                    box().withMinSize(0, 0).peek(it -> showsEntry(it, id))
                    .withStyle(Themed.of(Viewable.of(Marked.class, entry.viewAsString(Entry::detail), marks, Marked::new), theme), (themed, it) -> {
                        return it
                            .padding(0, 2, 2, 2)
                            .text(t -> t
                                .content(detailShown.of(themed, from ->
                                    from.item().styled(f -> f.family(from.fonts().MONO()).size(12).color(from.palette().SUBTEXT()), from.palette())
                                ))
                                .placement(UI.Placement.TOP_LEFT)
                                .wrapLines(true)
                                .autoPreferredHeight(true)
                            );
                    })
                )
            )
            .withTooltip(Viewable.of(String.class, entry, words, (it, chat) ->
                it.detail().isBlank() ? it.title() + ": " + it.text() : chat.CLICK_TO_SEE_WHAT_IT_PRINTED()
            ))
            .onMouseClick(_ -> toggle.run());
    }

    // ─── a file ────────────────────────────────────────────────────────────────────────────

    private UIForAnySwing<?, ?> file(Val<Entry> entry) {
        boolean handed = entry.get().notice().filter(Notice.HandedOver.class::isInstance).isPresent();
        return
            panel("fill, ins 6 38 6 0", "[grow]")
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .add("growx, wmin 0",
                panel("fill, ins 8 12 8 10, gap 12", "[][grow][]")
                .withStyle(palette, (p, it) -> it.backgroundColor(p.RAISED()).border(1, p.BORDER()).borderRadius(12))
                .add(label("🗎").withStyle(palette, (p, it) -> it.componentFont(f -> f.size(22).color(p.FLAME()))))
                .add("growx, wmin 0",
                    box("fill, wrap 1, ins 0, gap 0")
                    .add("growx, wmin 0",
                        label(entry.get().title())
                        .withStyle(theme, (now, it) -> it.componentFont(f -> f.family(now.fonts().FONT()).size(13).weight(2f).color(now.palette().TEXT())))
                    )
                    .add("growx, wmin 0", label(lang.viewAsString(it -> entry.get().words(it))).group(Skin.META))
                )
                .add(
                    handed
                        ? button(words.viewAsString(it -> "⤓  " + it.SAVE_ELLIPSIS())).group(Skin.QUIET_BUTTON).onClick(_ -> saveHandout.accept(entry.get().title()))
                        : box()
                )
            );
    }

    // ─── what the app says ─────────────────────────────────────────────────────────────────

    /// What the app says, in grey; or a problem, in red, beside the dizzy genie.
    private UIForAnySwing<?, ?> notice(Val<Entry> entry) {
        boolean failed = entry.get().isFailed();
        UUID id = entry.get().id();
        Val<Marked> text = Viewable.of(Marked.class, lang.viewAsString(it -> entry.get().words(it)), search.marksOf(id), Marked::new);
        Remembered<Themed<Marked>, Tuple<StyledString>> shown = new Remembered<>();
        return
            panel(technical.viewAs(Layout.class, tech -> columns("ins 6 0 6 0", 8, !tech)))
            .withStyle(palette, (p, it) -> it.backgroundColor(p.TRANSPARENT()))
            .add("top", failed ? picture(_ -> GenieSvgUtil.Pose.DIZZY, _ -> false) : box())
            .add("growx, wmin 0",
                box().withMinSize(0, 0).peek(it -> showsEntry(it, id))
                .withStyle(Themed.of(text, theme), (now, it) -> it
                    .backgroundColor(failed ? now.palette().TROUBLE_WASH() : now.palette().TRANSPARENT())
                    .border(failed ? 1 : 0, now.palette().TROUBLE())
                    .borderRadius(8)
                    .padding(6, 10, 6, 10)
                    .text(t -> t
                        .content(shown.of(now, from -> from.item().styled(
                            f -> f.family(from.fonts().FONT()).size(12).posture(failed ? 0f : 0.14f).color(failed ? from.palette().TROUBLE() : from.palette().SUBTEXT()),
                            from.palette()
                        )))
                        .placement(UI.Placement.TOP_LEFT)
                        .wrapLines(true)
                        .autoPreferredHeight(true)
                    )
                )
            );
    }

    // ─── small helpers ─────────────────────────────────────────────────────────────────────

    /// About how wide `text` is in `fonts` at the body size, in the window's units: its longest line. The
    /// font painted may be a little wider than the one measured, hence the slack where it is used.
    private static int widthOf(Fonts fonts, String text) {
        Font font = new Font(fonts.FONT(), Font.PLAIN, MarkdownStylingUtil.BODY);
        FontRenderContext context = new FontRenderContext(null, true, true);
        double widest = 0;
        for (String line : text.lines().toList())
            widest = Math.max(widest, font.getStringBounds(line, context).getWidth());
        return (int) Math.ceil(widest);
    }

    private static TextSelectionConf selection(TextSelectionConf selection, Palette p) {
        return selection
            .color(p.SELECTION())
            .border(1, p.SELECTION_EDGE())
            .unfocusedColor(p.SELECTION_ASIDE())
            .unfocusedBorderColor(p.TRANSPARENT())
            .mergeLines(true)
            .convexRadius(5)
            .concaveRadius(4);
    }

    private UIForButton<JButton> iconButton(Val<String> text) {
        return button(text).group(Skin.ICON_BUTTON)
            .withStyle(theme, (now, it) -> it.componentFont(f -> f
                .family(now.fonts().FONT()).size(11).color(now.palette().SUBTEXT())
            ));
    }

    private UIForButton<JButton> copyButton(Val<Entry> entry, Function<Lang.Chat, String> tooltip) {
        return iconButton(words.viewAsString(it -> "⧉  " + it.COPY()))
            .withTooltip(words.viewAsString(tooltip))
            .onClick(_ -> copy(entry.get().text()));
    }

    private static void focusOnLeftPress(ComponentMouseEventDelegate<JBox> press) {
        if (SwingUtilities.isLeftMouseButton(press.getEvent())) press.getComponent().requestFocusInWindow();
    }

    /// The pointer can travel from the text to its actions without hiding them. Keyboard focus
    /// can likewise move from the text to a button without hiding the action strip in between.
    private static final class MessageActions {
        private final Var<Boolean> hovered = Var.of(false);
        private final Var<Boolean> focused = Var.of(false);
        private final Val<Boolean> revealed = Viewable.of(Boolean.class, hovered, focused, (over, in) -> over || in);

        UIForBox<JBox> area(UIForBox<JBox> box) {
            return box.isFocusableIf(false)
                .onMouseEnter(UI.ComponentArea.ALL, _ -> hovered.set(From.VIEW, true))
                .onMouseExit(UI.ComponentArea.ALL, _ -> hovered.set(From.VIEW, false));
        }

        <I extends UIForAnySwing<I, C>, C extends JComponent> I focusWithin(I component) {
            return component.peek(it -> it.putClientProperty(MessageActions.class, this))
                .onFocusGain(_ -> focused.set(From.VIEW, true))
                .onFocusLoss(it -> {
                    var next = ((FocusEvent) it.getEvent()).getOppositeComponent();
                    if (!(next instanceof JComponent sibling) || sibling.getClientProperty(MessageActions.class) != this)
                        focused.set(From.VIEW, false);
                });
        }
    }

    private static void copy(String text) {
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);
    }
}
