package dev.oillamp;

import dev.cli.CliCommand;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.lamp.LampJobAuthor;

import sprouts.Tuple;

/// A lamp's schedule: its jobs, and the rules for changing them.
///
/// Kept in `.oillamp/schedule.json`, beside the history and out of the agent's reach, and saved
/// with every snapshot, so that a restore brings back the jobs the lamp had then. The agent asks
/// for changes through the session, and every change, whoever asks, goes through the methods
/// here. They decide; [ScheduleBook] reads and writes the file.
///
/// The user's jobs have no limits. The agent's have those in `[schedule]`: how many it may have,
/// how often one may run, and how long one may stay. The agent may not change or remove the
/// user's jobs.
///
/// Runs are not numbered here. Their numbers come from the history, which a restore never
/// takes back: a number kept in this file would go back with it, and be handed out twice.
///
/// @param paused  whether the user paused the whole schedule
/// @param nextJob the number the next job gets, so that no id is used twice on the schedule.
///                It goes back with a restore, like the jobs it counts
record Schedule(boolean paused, int nextJob, Tuple<ScheduledJob> jobs) {

    static Schedule empty() { return new Schedule(false, 1, Tuple.of(ScheduledJob.class)); }

    /// A job someone asked for, as they wrote it, before the rules have judged it.
    ///
    /// @param when    a cron expression, for a job that repeats, or a time, for one that runs once
    /// @param expires when to take it off the schedule, or empty for no end (the agent's jobs
    ///                always get one)
    record Request(CliCommand.Agent.Schedule.When when, String prompt, Optional<Instant> expires) {}

    /// When a job runs, from the `cron` expression or the time `at`, as the user or the agent
    /// wrote them; exactly one of the two is given. A time such as `in 2h` counts from `now`.
    static Result<CliCommand.Agent.Schedule.When> readWhen(Optional<String> cron, Optional<String> at, Instant now, ZoneId zone) {
        if (cron.isPresent() == at.isPresent())
            return refused("a job either repeats, with a cron expression such as \"0 9 * * 1-5\", or runs once, "
                         + "at a time such as \"2026-10-01 09:00\"; give one of the two");
        if (cron.isPresent()) return Result.ok(new CliCommand.Agent.Schedule.When.Repeat(cron.get()));
        Optional<Instant> read = TimeNotationUtil.parse(at.get(), now, zone);
        if (read.isEmpty())
            return refused("\"" + at.get() + "\" is not a time oillamp can read; give " + TimeNotationUtil.FORMS);
        return Result.ok(new CliCommand.Agent.Schedule.When.Once(read.get()));
    }

    /// When a job ends, from `expires` as the user or the agent wrote it, or empty for no end.
    static Result<Optional<Instant>> readEnd(Optional<String> expires, Instant now, ZoneId zone) {
        if (expires.isEmpty()) return Result.ok(Optional.empty());
        Optional<Instant> read = TimeNotationUtil.parse(expires.get(), now, zone);
        if (read.isEmpty())
            return refused("\"" + expires.get() + "\" is not a time oillamp can read as the end of the job; "
                         + "give " + TimeNotationUtil.FORMS);
        return Result.ok(read);
    }

    /// The schedule after a change, and the job it was about.
    record Changed(Schedule schedule, ScheduledJob job) {}

    Optional<ScheduledJob> job(String id) {
        return jobs.stream().filter(job -> job.id().equals(id.strip())).findFirst();
    }

    Tuple<ScheduledJob> byAgent() { return jobs.retainIf(job -> job.author() == LampJobAuthor.AGENT); }

    /// Adds a job, if the rules allow it.
    Result<Changed> add(Request request, LampJobAuthor author, Instant now, ZoneId zone, LampTomlConfig.Schedule limits) {
        boolean agent = author == LampJobAuthor.AGENT;
        String prompt = request.prompt().strip();
        if (prompt.isEmpty()) return refused("a job needs a prompt: what the agent is asked when it wakes");
        if (prompt.length() > ScheduledJob.MAX_PROMPT)
            return refused("the prompt is " + prompt.length() + " characters long; a job's prompt may have at most "
                         + ScheduledJob.MAX_PROMPT + ". Put the details in a file and point to it");
        if (agent && byAgent().size() >= limits.maxAgentJobs())
            return refused("the agent may have " + limits.maxAgentJobs() + " jobs on this lamp's schedule at "
                         + "once, and has " + byAgent().size() + "; remove one first");

        Instant longest = now.plus(limits.maxAgentLife());
        Optional<Instant> expires = request.expires();
        if (expires.isPresent() && !expires.get().isAfter(now))
            return refused("the job would end at " + TimeNotationUtil.show(expires.get(), zone) + ", which has already passed");
        // The agent's jobs always end, at the latest after the configured number of days.
        if (agent) expires = Optional.of(expires.filter(end -> end.isBefore(longest)).orElse(longest));

        ScheduledJob.When when;
        switch (request.when()) {
            case CliCommand.Agent.Schedule.When.Once(Instant at) -> {
                if (!at.isAfter(now))
                    return refused(TimeNotationUtil.show(at, zone) + " has already passed; a job runs in the future");
                if (agent && at.isAfter(longest))
                    return refused("the agent may schedule at most " + limits.maxAgentDays() + " days ahead, until "
                                 + TimeNotationUtil.show(longest, zone));
                when = new ScheduledJob.When.Once(at);
            }
            case CliCommand.Agent.Schedule.When.Repeat(String written) -> {
                Result<CronExpression> read = CronExpression.parse(written);
                if (!(read instanceof Result.Ok<CronExpression>(CronExpression cron, var _)))
                    return Result.err(read.problems());
                if (cron.nextAfter(now, zone).isEmpty())
                    return refused("\"" + cron.text() + "\" names no time in the next few years, such as the 30th of February");
                // The agent's jobs always have an end, which bounds how far the search goes.
                Optional<Duration> gap = agent ? cron.shortestGap(now, expires.get(), zone) : Optional.empty();
                if (gap.isPresent() && gap.get().compareTo(limits.minAgentInterval()) < 0)
                    return refused("\"" + cron.text() + "\" runs every " + describe(gap.get()) + " at times; the agent's "
                                 + "jobs may run at most every " + limits.minAgentIntervalMinutes() + " minutes");
                when = new ScheduledJob.When.Repeating(cron);
            }
        }

        ScheduledJob job = new ScheduledJob("job-" + nextJob, when, prompt, author, now, expires, true, Optional.empty());
        Optional<Instant> first = job.next(zone);
        if (expires.isPresent() && first.isPresent() && !first.get().isBefore(expires.get()))
            return refused("the job would end at " + TimeNotationUtil.show(expires.get(), zone) + ", before it first runs at "
                         + TimeNotationUtil.show(first.get(), zone));
        return Result.ok(new Changed(new Schedule(paused, nextJob + 1, jobs.add(job)), job));
    }

    /// Takes a job off the schedule. The agent may only remove its own.
    Result<Changed> remove(String id, LampJobAuthor by, Path lamp) {
        Optional<ScheduledJob> found = job(id);
        if (found.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchJob(id, lamp));
        if (by == LampJobAuthor.AGENT && found.get().author() == LampJobAuthor.USER)
            return refused(found.get().id() + " is one of the user's jobs; only the user can remove it");
        return Result.ok(new Changed(without(found.get().id()), found.get()));
    }

    /// Switches a job on or off. Only the user does this.
    Result<Changed> enable(String id, boolean on, Instant now, Path lamp) {
        Optional<ScheduledJob> found = job(id);
        if (found.isEmpty()) return Result.err(ProblemCatalogUtil.noSuchJob(id, lamp));
        ScheduledJob changed = found.get().enabled(on, now);
        return Result.ok(new Changed(replace(changed), changed));
    }

    /// Paused or resumed. Resuming counts every repeating job as if it had just run, as switching
    /// one job back on does: a pause stops jobs on purpose, so the times it covered are not runs
    /// they missed, and none of them runs at once on resume. A job that runs once keeps its time,
    /// because it has no later one to wait for; found too late, it is missed like any late run.
    Schedule paused(boolean pause, Instant now) {
        if (pause || !paused) return new Schedule(pause, nextJob, jobs);
        return new Schedule(false, nextJob, jobs.map(job -> job.when() instanceof ScheduledJob.When.Repeating ? job.ranAt(now) : job));
    }

    /// The jobs whose time has come, oldest first. None while the schedule is paused.
    Tuple<ScheduledJob> due(Instant now, ZoneId zone) {
        if (paused) return Tuple.of(ScheduledJob.class);
        return jobs.retainIf(job -> job.dueAt(now, zone))
                   .sort((a, b) -> a.next(zone).orElse(now).compareTo(b.next(zone).orElse(now)));
    }

    /// The jobs to take off the schedule now: those past their end, and those that ran once and
    /// will never run again.
    Tuple<ScheduledJob> finished(Instant now, ZoneId zone) {
        return jobs.retainIf(job -> job.expiredAt(now) || job.next(zone).isEmpty());
    }

    /// Records that a job ran, or began to, or was passed over at `at`: it is not due again
    /// until its next time after that.
    Schedule ran(String id, Instant at) {
        return job(id).map(job -> replace(job.ranAt(at))).orElse(this);
    }

    Schedule without(String id) {
        return new Schedule(paused, nextJob, jobs.removeIf(job -> job.id().equals(id)));
    }

    private Schedule replace(ScheduledJob changed) {
        return new Schedule(paused, nextJob, jobs.map(job -> job.id().equals(changed.id()) ? changed : job));
    }

    private static <T> Result<T> refused(String why) {
        return Result.err(ProblemCatalogUtil.scheduleRefused(why));
    }

    private static String describe(Duration gap) {
        long minutes = gap.toMinutes();
        return minutes == 1 ? "minute" : minutes < 120 ? minutes + " minutes" : gap.toHours() + " hours";
    }

    // ─── the file ──────────────────────────────────────────────────────────────────────────

    String render() {
        ObjectNode root = JsonUtil.object();
        root.put("paused", paused);
        root.put("next_job", nextJob);
        ArrayNode list = root.putArray("jobs");
        for (ScheduledJob job : jobs) {
            ObjectNode node = list.addObject();
            node.put("id", job.id());
            switch (job.when()) {
                case ScheduledJob.When.Once once -> node.put("at", once.at().toString());
                case ScheduledJob.When.Repeating repeating -> node.put("cron", repeating.cron().text());
            }
            node.put("prompt", job.prompt());
            node.put("author", job.author().name().toLowerCase(Locale.ROOT));
            node.put("created", job.created().toString());
            job.expires().ifPresent(end -> node.put("expires", end.toString()));
            node.put("enabled", job.enabled());
            job.lastRun().ifPresent(last -> node.put("last_run", last.toString()));
        }
        return JsonUtil.readable(root) + "\n";
    }

    /// Reads the file [#render] wrote. A file from an older oillamp also holds `next_run`, a
    /// counter of runs; it is read past, and gone the next time the file is written.
    static Result<Schedule> parse(String text, Path file) {
        Optional<JsonNode> parsed = JsonUtil.parse(text);
        if (parsed.isEmpty() || !parsed.get().isObject())
            return Result.err(ProblemCatalogUtil.scheduleDamaged(file, "it is not a JSON object"));
        JsonNode root = parsed.get();
        try {
            Tuple<ScheduledJob> jobs = Tuple.of(ScheduledJob.class);
            for (JsonNode node : root.path("jobs")) {
                ScheduledJob.When when;
                if (node.hasNonNull("cron")) {
                    Result<CronExpression> cron = CronExpression.parse(node.path("cron").asText());
                    if (!(cron instanceof Result.Ok<CronExpression>(CronExpression expression, var _)))
                        throw new IllegalArgumentException("the job " + node.path("id").asText() + " has an unreadable cron expression");
                    when = new ScheduledJob.When.Repeating(expression);
                } else {
                    when = new ScheduledJob.When.Once(Instant.parse(node.path("at").asText()));
                }
                jobs = jobs.add(new ScheduledJob(node.path("id").asText(), when, node.path("prompt").asText(),
                        node.path("author").asText().equals("agent") ? LampJobAuthor.AGENT : LampJobAuthor.USER,
                        Instant.parse(node.path("created").asText()),
                        optionalInstant(node, "expires"), node.path("enabled").asBoolean(true),
                        optionalInstant(node, "last_run")));
            }
            return Result.ok(new Schedule(root.path("paused").asBoolean(false),
                    Math.max(1, root.path("next_job").asInt(1)), jobs));
        } catch (RuntimeException unreadable) {
            return Result.err(ProblemCatalogUtil.scheduleDamaged(file, ProblemCatalogUtil.reason(unreadable)));
        }
    }

    private static Optional<Instant> optionalInstant(JsonNode node, String field) {
        return node.hasNonNull(field) ? Optional.of(Instant.parse(node.path(field).asText())) : Optional.empty();
    }
}
