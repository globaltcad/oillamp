package dev.gui.genie;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import dev.gui.model.Genie;
import dev.gui.model.History;
import dev.gui.model.Notice;
import dev.lamp.Lamp;
import dev.cli.LampEvent;
import dev.lamp.LampClient;
import dev.cli.CliCommand;
import dev.cli.LampConfig;
import dev.lamp.LampFailedException;
import dev.cli.LampId;
import dev.cli.LampSave;

import sprouts.Tuple;

/// Reads a genie's history from its lamp, with every branch, and saves its home there as a new
/// moment, awake or asleep. Also starts and deletes branches, which works awake or asleep too, and
/// asks the lamp first what deleting a branch, resetting one or keeping the history within its
/// size would throw away. Going back to a moment, moving to another branch and resetting one are
/// [GenieRunner#goBackTo], [GenieRunner#switchTo] and [GenieRunner#reset], which change the
/// genie's home and so need its lamp out.
///
/// Also reads and writes when oillamp saves by itself, and how far the history may grow, through
/// [LampSettingsPage]; writing needs the genie asleep, and the page only offers it then.
///
/// Each call starts an engine process that ends by itself, which takes a moment, so the work is
/// done one piece after the other on a thread of its own, and the calls return at once. Each
/// reading is numbered as it starts, and [History#readAs] shows only one newer than what it shows.
public final class HistoryKeeper {

    private final Path directory;
    private final LampClient client;
    private final LampSettingsPage settings;
    private final Consumer<UnaryOperator<Genie>> changes;
    private final ExecutorService work = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("history").factory());
    /// Whether a reading waits its turn already; one reading then covers every change before it.
    private final AtomicBoolean readingQueued = new AtomicBoolean();
    /// The number of the newest reading started.
    private final AtomicLong readings = new AtomicLong();
    /// Whether the history was ever asked for. Until then, nothing shows it, and news from the
    /// lamp does not make the keeper read it.
    private volatile boolean watched;

    /// @param client sends the commands to the genie's lamp, unlit: [LampLighter#client]. What the
    ///               engine reports while it works for the keeper, such as a save that deleted old
    ///               moments, is heard too
    public HistoryKeeper(Path directory, LampClient client, Consumer<UnaryOperator<Genie>> changes) {
        this.directory = directory;
        this.client = client.onEvent(this::onLampEvent);
        this.settings = new LampSettingsPage(this.client, directory);
        this.changes = changes;
    }

    /// The client for the genie's lamp, unlit, for the runner's changes to the history: what the
    /// engine reports while it makes them reaches the keeper.
    LampClient client() { return client; }

    /// The genie's lamp.
    Path directory() { return directory; }

    /// Reads the history, on the keeper's thread, after whatever waits there already. A reading
    /// that waits its turn already covers this one too. A change the keeper makes reads the
    /// history itself, right after it, so a reading that waited before the change cannot be
    /// the last one.
    public void read() {
        watched = true;
        if (!readingQueued.compareAndSet(false, true)) return;
        work.execute(() -> {
            readingQueued.set(false);
            readNow();
        });
    }

    /// Reads the history on the keeper's thread, now.
    private void readNow() {
        long reading = readings.incrementAndGet();
        // A genie that never woke has no lamp yet, and so nothing saved.
        if (Lamp.agentHome(directory).isEmpty()) {
            change(it -> it.readAs(reading, Tuple.of(History.Branch.class), Tuple.of(History.Moment.class)));
            return;
        }
        try {
            var branches = LampApiConversionUtil.branches(client.run(new CliCommand.History.Branches(directory)));
            var moments = LampApiConversionUtil.moments(client.run(new CliCommand.History.List.All(directory)));
            change(it -> it.readAs(reading, branches, moments));
        } catch (IOException | LampFailedException failed) {
            change(it -> it.withProblem(new History.Problem.CouldNotRead(reason(failed))));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /// Reads the lamp's file: when oillamp saves by itself, and how far the history may grow. A
    /// genie that never woke has no lamp yet, and so nothing to read. Apart from [#read], which
    /// follows every save: these change only when the user changes them, or when the genie goes
    /// back or moves to another branch, which brings another file.
    public void readSettings() {
        work.execute(() -> {
            if (Lamp.agentHome(directory).isEmpty()) {
                change(it -> it.withAutosave(Optional.empty()).withMaxGrowthGb(Optional.empty()));
                return;
            }
            try {
                LampConfig read = settings.config();
                change(it -> it.withAutosave(Optional.of(asShown(read.autosave()))).withMaxGrowthGb(Optional.of(read.history().maxGrowthGb())));
            } catch (IOException | LampFailedException failed) {
                change(it -> it.withProblem(new History.Problem.CouldNotReadSettings(reason(failed))));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Writes `wanted` into the lamp's file. The page shows it at once, then what the file has,
    /// or, when it could not be written, what it had and why.
    public void autosave(History.Autosave wanted) {
        change(it -> it.withAutosave(Optional.of(wanted)).noProblem());
        work.execute(() -> {
            try {
                LampConfig.Autosave written = settings.autosave(new LampConfig.Autosave(wanted.waking(), wanted.sleeping(),
                                                                         wanted.beforeRun(), wanted.afterRun(),
                                                                         wanted.chatQuietMinutes()));
                change(it -> it.withAutosave(Optional.of(asShown(written))));
            } catch (IOException | LampFailedException failed) {
                change(it -> it.withProblem(new History.Problem.CouldNotChangeAutosave(reason(failed))));
                readSettings();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    /// Writes how far the history may grow beyond its first moment into the lamp's file, as
    /// [#autosave] does. Nothing is deleted until the next save, or [#prune].
    ///
    /// @param gb from 0 to 10000; 0 never deletes a moment
    public void maxGrowth(double gb) {
        change(it -> it.withMaxGrowthGb(Optional.of(gb)).noProblem());
        work.execute(() -> {
            try {
                double written = settings.historyMaxGrowthGb(gb);
                change(it -> it.withMaxGrowthGb(Optional.of(written)));
            } catch (IOException | LampFailedException | IllegalArgumentException failed) {
                change(it -> it.withProblem(new History.Problem.CouldNotChangeMaxGrowth(reason(failed))));
                readSettings();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static History.Autosave asShown(LampConfig.Autosave lamps) {
        return new History.Autosave(lamps.startup(), lamps.shutdown(), lamps.beforeRun(), lamps.afterRun(),
                                    lamps.chatQuietMinutes());
    }

    /// Saves the genie's home as a new moment, which is then picked. When nothing changed since
    /// the newest moment, oillamp saves nothing; the newest moment is picked, and the note says why.
    /// The chat says what came of it too, since the user may have saved from there.
    ///
    /// @param message what to remember the moment by; may be empty
    public void save(String message) {
        watched = true;
        change(it -> it.withBusy(new History.Busy.Saving()).noNote().noProblem());
        work.execute(() -> {
            try {
                Optional<LampSave> saved = client.run(new CliCommand.History.Save(directory, message.strip()));
                change(it -> saved.isPresent() ? it.notBusy().withPicked(saved.get().id().value())
                        : it.notBusy().withPicked(it.moments().isEmpty() ? "" : it.moments().first().id()).withNote(History.Note.NOTHING_CHANGED));
                Notice told = saved.isEmpty() ? new Notice.HistoryNote(History.Note.NOTHING_CHANGED) : new Notice.Saved(message);
                changes.accept(genie -> genie.withTranscript(genie.transcript().notice(told)));
            } catch (IOException | LampFailedException failed) {
                change(it -> it.notBusy().withProblem(new History.Problem.CouldNotSave(reason(failed))));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            readNow();
        });
    }

    // ─── branches ──────────────────────────────────────────────────────────────────────────

    /// Starts the branch `name` at the moment `moment`, or, when that is empty, at the newest
    /// moment of the branch the genie lives on. The genie stays on its branch, awake or asleep.
    public void startBranch(String name, String moment) {
        watched = true;
        change(it -> it.withBusy(new History.Busy.StartingBranch(name)).noNote().noProblem().withPlan(Optional.empty()));
        work.execute(() -> {
            try {
                client.run(new CliCommand.History.Branch(directory, new LampId.Branch(name),
                        moment.isEmpty() ? Optional.empty() : Optional.of(new LampId.Save.Full(moment))));
                change(it -> it.notBusy());
            } catch (IOException | LampFailedException | IllegalArgumentException failed) {
                change(it -> it.notBusy().withProblem(new History.Problem.CouldNotStartBranch(name, reason(failed))));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            readNow();
        });
    }

    /// Asks the lamp how many moments only the branch `name` holds, which deleting it would lose,
    /// for the page to ask the user.
    public void planDeletingBranch(String name) {
        plan(new History.Busy.LookingAtBranch(name), reason -> new History.Problem.CouldNotLookAtBranch(name, reason), () -> {
            LampEvent.BranchDeletePlanned planned = client.run(new CliCommand.History.Branch.Delete(directory, new LampId.Branch(name)));
            return Optional.of(new History.Plan.DeleteBranch(planned.branch().value(), planned.snapshots()));
        });
    }

    /// Deletes the branch `name`, which the genie does not live on. The user confirmed.
    public void deleteBranch(String name) {
        watched = true;
        change(it -> it.withBusy(new History.Busy.DeletingBranch(name)).noProblem().withPlan(Optional.empty()));
        work.execute(() -> {
            try {
                client.run(new CliCommand.History.Branch.Delete.Yes(directory, new LampId.Branch(name)));
                change(it -> it.notBusy());
            } catch (IOException | LampFailedException | IllegalArgumentException failed) {
                change(it -> it.notBusy().withProblem(new History.Problem.CouldNotDeleteBranch(name, reason(failed))));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            readNow();
        });
    }

    /// Asks the lamp what resetting the branch the genie lives on back to `moment` would throw
    /// away, for the page to ask the user. Only while the genie sleeps.
    public void planReset(String moment) {
        plan(new History.Busy.LookingAtReset(), History.Problem.CouldNotLookAtReset::new, () -> {
            LampEvent.ResetPlanned planned = client.run(new CliCommand.History.Reset(directory, new LampId.Save.Full(moment)));
            return Optional.of(new History.Plan.Reset(planned.target().id().value(), planned.snapshots(), planned.unsaved()));
        });
    }

    // ─── its size ──────────────────────────────────────────────────────────────────────────

    /// Asks the lamp which moments keeping the history within its size would delete now, for the
    /// page to ask the user; when none, the page says so instead. Only while the genie sleeps.
    public void planPruning() {
        plan(new History.Busy.LookingAtWhatDoesNotFit(), History.Problem.CouldNotLookAtWhatDoesNotFit::new, () -> {
            Optional<LampEvent.HistoryPrunePlanned> planned = client.run(new CliCommand.History.Prune(directory));
            Optional<History.Plan> pruning = planned.filter(it -> !it.removed().isEmpty()).map(LampApiConversionUtil::pruning);
            if (pruning.isEmpty())
                change(it -> it.withNote(History.Note.NOTHING_TO_DELETE));
            return pruning;
        });
    }

    /// Deletes the moments saved longest ago, to keep the history within its size. The user
    /// confirmed. Only while the genie sleeps.
    public void prune() {
        watched = true;
        change(it -> it.withBusy(new History.Busy.DeletingOldMoments()).noProblem().withPlan(Optional.empty()));
        work.execute(() -> {
            try {
                client.run(new CliCommand.History.Prune.Yes(directory));
                change(it -> it.notBusy());
            } catch (IOException | LampFailedException failed) {
                change(it -> it.notBusy().withProblem(new History.Problem.CouldNotDeleteOldMoments(reason(failed))));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
            readNow();
        });
    }

    /// What a change would throw away, as the lamp says.
    @FunctionalInterface
    private interface Asking {
        Optional<History.Plan> ask() throws IOException, InterruptedException, LampFailedException;
    }

    /// Asks the lamp what a change would throw away, saying `busy` meanwhile, and shows it as the
    /// plan the user confirms or drops; `refused` says what failed if the lamp refuses, and why.
    private void plan(History.Busy busy, Function<String, History.Problem> refused, Asking asking) {
        change(it -> it.withBusy(busy).noNote().noProblem().withPlan(Optional.empty()));
        work.execute(() -> {
            try {
                Optional<History.Plan> plan = asking.ask();
                change(it -> it.notBusy().withPlan(plan));
            } catch (IOException | LampFailedException | IllegalArgumentException failed) {
                change(it -> it.notBusy().withProblem(refused.apply(reason(failed))));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    // ─── news ──────────────────────────────────────────────────────────────────────────────

    /// What the lamp reports, while the genie is awake and while the keeper works: a save, or a
    /// run's end, which saves too, adds a moment; a save past the history's size deletes old ones.
    void onLampEvent(LampEvent event) {
        switch (event) {
            case LampEvent.Saved _ -> { if (watched) read(); }
            case LampEvent.RunFinished _ -> { if (watched) read(); }
            case LampEvent.HistoryPruned pruned -> {
                change(it -> it.withPruned(Optional.of(LampApiConversionUtil.pruned(pruned))));
                if (watched) read();
            }
            default -> { }
        }
    }

    /// The genie's lamp went out, and saved its home as it did. A genie that woke for the first
    /// time has a lamp now, and so a file with the history's settings.
    void wentOut() {
        if (!watched) return;
        read();
        readSettings();
    }

    private void change(UnaryOperator<History> change) {
        changes.accept(genie -> genie.withHistory(change.apply(genie.history())));
    }

    static String reason(Exception failed) {
        if (failed instanceof LampFailedException refused) return refused.problem().whatHappened();
        return Optional.ofNullable(failed.getMessage()).filter(message -> !message.isBlank()).orElse(failed.toString());
    }
}
