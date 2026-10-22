package dev.gui.genie;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import dev.gui.model.Genie;
import dev.gui.model.History;
import dev.lamp.Lamp;
import dev.lamp.LampEvent;
import dev.lamp.LampDirectory;
import dev.lamp.LampFailedException;
import dev.lamp.LampSave;

import sprouts.Tuple;

/// Reads a genie's history from its lamp, and saves its home there as a new moment, awake or
/// asleep. Going back to a moment is [GenieRunner#goBackTo], which puts the lamp out first. Also
/// reads and writes when oillamp saves by itself, with [LampDirectory#autosave()] and
/// [LampDirectory#autosave(Lamp.Autosave)]; writing needs the genie asleep, and the page only
/// offers it then.
///
/// Each call starts an engine process that ends by itself, which takes a moment, so the work is
/// done one piece after the other on a thread of its own, and the calls return at once.
public final class HistoryKeeper {

    private final Path directory;
    private final LampDirectory lamp;
    private final Consumer<UnaryOperator<Genie>> changes;
    private final ExecutorService work = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("history").factory());
    /// Whether a reading waits its turn already; one reading then covers every change before it.
    private final AtomicBoolean readingQueued = new AtomicBoolean();
    /// Whether the history was ever asked for. Until then, nothing shows it, and news from the
    /// lamp does not make the keeper read it.
    private volatile boolean watched;

    /// @param lamp the genie's lamp, unlit: [LampLighter#unlit]
    public HistoryKeeper(Path directory, LampDirectory lamp, Consumer<UnaryOperator<Genie>> changes) {
        this.directory = directory;
        this.lamp = lamp;
        this.changes = changes;
    }

    public void read() {
        watched = true;
        if (!readingQueued.compareAndSet(false, true)) return;
        work.execute(() -> {
            readingQueued.set(false);
            // A genie that never woke has no lamp yet, and so nothing saved.
            if (Lamp.agentHome(directory).isEmpty()) {
                change(it -> it.readAs(Tuple.of(History.Moment.class)));
                return;
            }
            try {
                var moments = LampApiConversionUtil.moments(lamp.history());
                change(it -> it.readAs(moments));
            } catch (IOException | LampFailedException failed) {
                change(it -> it.withProblem("The history could not be read: " + reason(failed)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Reads when oillamp saves by itself from the lamp's file. A genie that never woke has no
    /// lamp yet, and so nothing to read. Apart from [#read], which follows every save: these
    /// change only when the user changes them, or when the genie goes back.
    public void readAutosave() {
        work.execute(() -> {
            if (Lamp.agentHome(directory).isEmpty()) {
                change(it -> it.withAutosave(Optional.empty()));
                return;
            }
            try {
                Lamp.Autosave read = lamp.autosave();
                change(it -> it.withAutosave(Optional.of(asShown(read))));
            } catch (IOException | LampFailedException failed) {
                change(it -> it.withProblem("When it saves by itself could not be read: " + reason(failed)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Writes `wanted` into the lamp's file. The page shows it at once, then what the file has,
    /// or, when it could not be written, what it had and why.
    public void autosave(History.Autosave wanted) {
        change(it -> it.withAutosave(Optional.of(wanted)).withProblem(""));
        work.execute(() -> {
            try {
                Lamp.Autosave written = lamp.autosave(new Lamp.Autosave(wanted.waking(), wanted.sleeping(),
                                                                         wanted.beforeRun(), wanted.afterRun(), 0));
                change(it -> it.withAutosave(Optional.of(asShown(written))));
            } catch (IOException | LampFailedException failed) {
                change(it -> it.withProblem("oillamp could not change when it saves: " + reason(failed)));
                readAutosave();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static History.Autosave asShown(Lamp.Autosave lamps) {
        return new History.Autosave(lamps.startup(), lamps.shutdown(), lamps.beforeRun(), lamps.afterRun());
    }

    /// Saves the genie's home as a new moment, which is then picked. When nothing changed since
    /// the newest moment, oillamp saves nothing; the newest moment is picked, and the note says why.
    /// The chat says what came of it too, since the user may have saved from there.
    ///
    /// @param message what to remember the moment by; may be empty
    public void save(String message) {
        change(it -> it.withBusy("Saving…").withNote("").withProblem(""));
        work.execute(() -> {
            try {
                Optional<LampSave> saved = lamp.save(message.strip());
                String nothingChanged = "Nothing changed since the newest moment, so it holds how the genie is now already.";
                change(it -> saved.isPresent() ? it.withBusy("").withPicked(saved.get().id().value())
                        : it.withBusy("").withPicked(it.moments().isEmpty() ? "" : it.moments().first().id()).withNote(nothingChanged));
                String told = saved.isEmpty() ? nothingChanged
                        : "Saved as a moment of the history" + (message.isBlank() ? "" : ": " + message.strip())
                          + ". The history page brings the genie back to it.";
                changes.accept(genie -> genie.withTranscript(genie.transcript().notice(told)));
            } catch (IOException | LampFailedException failed) {
                change(it -> it.withBusy("").withProblem("oillamp could not save: " + reason(failed)));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        read();
    }

    /// While the genie is awake: a save, or a run's end, which saves too, adds a moment.
    void onLampEvent(LampEvent event) {
        switch (event) {
            case LampEvent.Saved ignored -> { if (watched) read(); }
            case LampEvent.RunFinished ignored -> { if (watched) read(); }
            default -> { }
        }
    }

    /// The genie's lamp went out, and saved its home as it did. A genie that woke for the first
    /// time has a lamp now, and so a file that says when oillamp saves.
    void wentOut() {
        if (!watched) return;
        read();
        readAutosave();
    }

    private void change(UnaryOperator<History> change) {
        changes.accept(genie -> genie.withHistory(change.apply(genie.history())));
    }

    private static String reason(Exception failed) {
        if (failed instanceof LampFailedException refused) return refused.problem().whatHappened();
        return Optional.ofNullable(failed.getMessage()).filter(message -> !message.isBlank()).orElse(failed.toString());
    }
}
