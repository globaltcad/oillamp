// The bridge to Genies: the only file of this tool that knows Genies' classes.
//
// When a change to Genies breaks the visual review, this is the file to adapt. The scenarios
// use only the words defined here (`awake`, `outbox`, `page`, ...), and the rest of the tool uses
// only `open`, `show`, `close`, `moves`, `beginsAtTop` and `pixels`.
//
// It uses little of Genies, and only what is public: the window (`GeniesView`), and the value the
// window shows (`GeniesState`, with the records in it). The window asks an app behind it, a
// `Genies`, for that value and tells it what the user does. Here that app is a stand-in that holds
// the value and does nothing else, so nothing is started, read or written. A method added to
// `Genies` needs no change here, unless the window needs an answer from it as it opens.
//
// To keep it easy to adapt, build values with their factories and `with...` methods where they
// have them: a record's constructor changes with every field it gets.

import dev.gui.Genies
import dev.gui.model.*
import dev.gui.pi.PiEvent
import dev.gui.view.GeniesView
import sprouts.Tuple
import sprouts.Var
import swingtree.UI

import javax.imageio.ImageIO
import javax.swing.JComponent
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.CompletableFuture

class GeniesStage {

    /// What the fixtures are dated by: today at 10:30.
    private final Instant now
    /// When this run began, for the one thing the window checks against the real clock: whether
    /// the lamp still waits for an answer.
    private final Instant clock
    private final Var<GeniesState> shown
    /// The state being arranged, which `show` puts into the window.
    private GeniesState state
    /// Two sleeping genies, which the window begins and ends with.
    private final GeniesState asleep

    /// @param options `theme` light or dark, `language` such as german, `tone` playful or
    ///                technical, `clock` when the run began, the same for every version drawn
    GeniesStage(Map options) {
        clock = Instant.parse(options.clock as String)
        now = clock.truncatedTo(ChronoUnit.DAYS) + Duration.ofMinutes(10 * 60 + 30)
        def lang = new Lang(
            Lang.Spoken.valueOf((options.language as String).toUpperCase(Locale.ROOT)),
            Lang.Tone.valueOf((options.tone as String).toUpperCase(Locale.ROOT)))
        state = GeniesState.of(tuple(Genie, [genieNamed('Juniper'), genieNamed('Basil')]), Settings.defaults(), Optional.of('a key'))
            .withNow(now)
            .withPalette(options.theme == 'dark' ? Palette.DARK : Palette.LIGHT)
            .withLang(lang)
        asleep = state
        shown = Var.of(state)
    }

    // ─── what the tool calls ───────────────────────────────────────────────────────────────

    /// Makes the window's content. It shows two sleeping genies until `show`.
    JComponent open() {
        GeniesView.setUpLook(state)
        new GeniesView(standIn())
    }

    /// Puts what was arranged into the window.
    void show() {
        def arranged = state
        // The window measured itself meanwhile: what it knows of its size stays.
        shown.update { it
            .withGenies(arranged.genies()).withSelected(arranged.selected()).withPage(arranged.page())
            .withSettings(arranged.settings()).withOllama(arranged.ollama()).withLookUps(arranged.lookUps())
            .withAdvanced(arranged.advanced()).withAccessTab(arranged.accessTab()) }
    }

    /// Ends what still moves in the window, which would go on for as long as this process runs.
    void close() { shown.set(asleep) }

    /// Whether something in the window keeps moving: the welcome, a genie at work or waking, or
    /// the awake genie over its lamp, which the chat shows where there is no conversation. One
    /// that is missing here only takes longer to draw.
    boolean moves() {
        def now = shown.get(), genie = now.genie()
        !now.hasGenies() || now.genies().any { it.phase() == Genie.Phase.WORKING || it.phase().isBetween() } ||
            now.page() == GeniesState.Page.CHAT && genie.phase().isAwake() && (genie.transcript().isEmpty() || genie.conversations().overview())
    }

    /// Whether what scrolls is drawn from its beginning. A conversation is not: it opens at its end.
    boolean beginsAtTop() { shown.get().page() != GeniesState.Page.CHAT }

    /// `size` in the pixels of the picture, at the scale the user interface is drawn in.
    int pixels(int size) { UI.scale(size) }

    private Genies standIn() {
        InvocationHandler answer = { proxy, method, args ->
            if (method.name == 'state') return shown
            if (method.name == 'documents') return Path.of('/home/you/Documents')
            switch (method.returnType) {
                case Path:     return Path.of('/home/you/.local/share/genies')
                case Optional: return Optional.empty()
                case CompletableFuture: return new CompletableFuture()
                case boolean:  return false
                case int:      return 0
                case long:     return 0L
                case double:   return 0d
                case String:   return 'the visual review'
                default:       return null
            }
        }
        Proxy.newProxyInstance(Genies.classLoader, [Genies] as Class[], answer) as Genies
    }

    // ─── the words for scenarios: the window ───────────────────────────────────────────────

    /// Opens a page: chat, actions, schedule, history, host access, notifications or settings.
    void page(String name) { state = state.withPage(constant(GeniesState.Page, name)) }

    /// Opens a part of the access page: host, web, mcp, agui, acp or model.
    void access(String part) {
        page('host access')
        state = state.withAccessTab(constant(GeniesState.AccessTab, part))
        genie { it.withHostAccess(accessOf(it)) }
    }

    void noGenies() {
        state = state.withGenies(tuple(Genie, [])).withSelected(GeniesState.NONE).withPage(GeniesState.Page.SETTINGS)
    }

    /// Adds sleeping genies until there are `count`.
    void genies(int count) {
        def names = ['Saffron', 'Clove', 'Marjoram', 'Sorrel', 'Tarragon', 'Anise', 'Lovage', 'Caraway', 'Fennel', 'Chervil', 'Rosemary the Research Assistant', 'Nutmeg']
        while (state.genies().size() < count)
            state = state.withGenies(state.genies().add(genieNamed(names[(state.genies().size() - 2) % names.size()])))
    }

    // ─── the genie ─────────────────────────────────────────────────────────────────────────

    void asleep() { genie { it.asleep() } }
    void waking() { genie { it.waking().lampSays(new Genie.Activity.StartingTheSandbox()) } }
    void awake()  { genie { it.waking().awake().withTokens(48210) } }

    void thinking() { awake(); genie { it.withPhase(Genie.Phase.WORKING).withActivity(new Genie.Activity.Thinking()) } }

    void broken(String reason) { genie { it.waking().broken(new Genie.Broke.Failed(reason)) } }

    void desktop() { genie { it.withDesktopShown(true) } }

    // ─── the chat ──────────────────────────────────────────────────────────────────────────

    void conversation() {
        def sent = tuple(ChatAttachment, [image('sketch.png', 0xC8783C), new ChatAttachment.OtherFile('requirements.pdf')])
        says(Transcript.empty().gave('sales-2026.csv')
            .you('I put the sales figures in your inbox. Can you chart them by quarter and write me a short summary?', 'q1', sent)
            .hear(new PiEvent.Said('''I'll read the file first, then draw the chart.

## What I found

- Q1 was the **strongest quarter**, driven by two large renewals
- Q3 dipped by about 8%, mostly in the north region
- Q4 recovered, and is the best place to look for growth

The longer explanation is in the report. This paragraph shows how a line of ordinary prose wraps in the conversation column, and how the composer underneath lines up with it.

| Quarter | Revenue | Change |
|---|---|---|
| Q1 | 412,000 | +12% |
| Q2 | 388,500 | -6% |

```
python3 chart.py --by quarter --out ~/outbox/chart.png
```
''')).settled()
            .handedOver(new Handout('chart.png', 84211)).handedOver(new Handout('summary.pdf', 231000))
            .you('Great, thanks!'))
    }

    /// A question the genie used its tools for: one worked, one failed, one is still running.
    void toolSteps() {
        says(Transcript.empty().you('Run the tests and fix what fails.')
            .hear(new PiEvent.Thinking('The tests come first, then the failure they show.'))
            .hear(new PiEvent.Said('I start with the tests.'))
            .hear(new PiEvent.Answered('I start with the tests.', '', 1200, 'mistral/mistral-small-latest'))
            .hear(new PiEvent.ToolStarted('t1', 'read', 'build.gradle', '{"path": "build.gradle"}'))
            .hear(new PiEvent.ToolFinished('t1', false, "plugins {\n    id 'java'\n}"))
            .hear(new PiEvent.ToolStarted('t2', 'bash', './gradlew test', '{"command": "./gradlew test"}'))
            .hear(new PiEvent.ToolFinished('t2', true, 'ShopSpec > the total includes shipping FAILED\n    12 != 17'))
            .hear(new PiEvent.Said('One test fails. The total leaves out the shipping.'))
            .hear(new PiEvent.ToolStarted('t3', 'bash', 'grep -rn shipping src', '{"command": "grep -rn shipping src"}')))
    }

    /// What Genies says between the messages when something goes wrong.
    void problems() {
        says(Transcript.empty().you('Please summarise the report.')
            .problem(new Notice.ModelServiceUnreachable('api.eu.edenai.run', 'connection timed out'))
            .you('Try once more.')
            .problem(new Notice.ModelServiceRefused(429, 'mistral/mistral-small-latest', 'Rate limit reached. Try again in 20 seconds.'))
            .notice(new Notice.Stopped()))
    }

    private void says(Transcript transcript) { genie { it.withTranscript(transcript) } }

    void draft(String text) { genie { it.withDraft(text) } }

    /// Attaches `count` files to the draft, pictures and documents.
    void attachments(int count) {
        def files = (0..<count).collect {
            def file = it % 3 == 0 ? image("photo-${it + 1}.png", 0x3C8CC8 + it * 0x0F0000) : new ChatAttachment.OtherFile("document-number-${it + 1}.pdf")
            new ChatAttachment.Draft(id("attachment $it"), file, bytes([1] as byte[]), false)
        }
        genie { it.withDraftImages(new Genie.DraftImages(tuple(ChatAttachment.Draft, files), 0, false, false)) }
    }

    void outbox(int count) {
        def names = ['chart.png', 'summary.pdf', 'sales-by-quarter-cleaned.csv', 'notes.md', 'raw-export.zip', 'forecast-2027.xlsx',
                     'script.py', 'a-file-with-quite-a-long-descriptive-name-final-v2.pdf', 'logo.png', 'budget.ods']
        def files = (0..<count).collect { new Handout(it < names.size() ? names[it] : "page-${it}.pdf", 1000L * (it * 37 + 3)) }
        genie { it.withHandouts(tuple(Handout, files)) }
    }

    // ─── the conversations ─────────────────────────────────────────────────────────────────

    /// The list of the genie's conversations: `count` the user began, the first with a fork in
    /// it, and `jobs` that scheduled jobs had.
    void conversations(int count, int jobs = 0) {
        def titles = ['Chart the sales by quarter', 'Why does the build fail on Windows?', 'Plan the trip to Lisbon', 'Translate the leaflet',
                      'Compare three note-taking apps, and say which one keeps its files in a format other programs can read', 'Rename the photos', 'Regex for dates']
        def all = (0..<count).collect { int n ->
            def steps = [asked("u$n-1", '', titles[n % titles.size()]), answered("a$n-1", "u$n-1"), asked("u$n-2", "a$n-1", 'And now shorter, please'), answered("a$n-2", "u$n-2")]
            if (n == 0) steps += [asked('u0-3', 'a0-1', 'As a table instead'), answered('a0-3', 'u0-3')]
            new Conversation("chat-$n", file("chat-$n"), '', daysAgo(n).toString(), tuple(Conversation.Step, steps), '')
        } + (0..<jobs).collect { int n ->
            new Conversation("run-$n", file("run-$n"), '', daysAgo(n).toString(), tuple(Conversation.Step, [asked("r$n", '', 'Summarise the news'), answered("s$n", "r$n")]), 'job-1')
        }
        genie {
            it.withConversations(it.conversations().withAll(tuple(Conversation, all)).withHere(count ? new Conversations.Here(file('chat-0'), 'a0-2') : Conversations.Here.UNKNOWN)
                .withChatsFold(Fold.CLOSED.withShown(count > 0)).withJobsFold(Fold.CLOSED.withShown(jobs > 0)))
        }
    }

    /// Shows the genie's lamp instead of a conversation.
    void overview() { genie { it.withConversations(it.conversations().withOverview(true)) } }

    /// The genie answers in a conversation other than the one shown.
    void answeringElsewhere() {
        thinking()
        def aside = new Conversations.Aside(Conversations.Here.UNKNOWN, Transcript.empty())
        genie { it.withConversations(it.conversations().withAside(Optional.of(aside))) }
    }

    private static String file(String conversation) { ".pi/agent/sessions/${conversation}.jsonl" }
    private static Conversation.Step asked(String id, String parent, String text) { new Conversation.Step(id, parent, true, text) }
    private static Conversation.Step answered(String id, String parent) { new Conversation.Step(id, parent, false, '') }

    // ─── the schedule ──────────────────────────────────────────────────────────────────────

    /// Up to 6 jobs of different kinds, the first with `runs` runs that ended.
    void jobs(int count, int runs = 0) {
        def all = [
            job(1, 'Summarise the news about electric bicycles', new Recurrence.Weekdays(LocalTime.of(9, 0)), 22.5, false, true),
            job(2, 'Check whether the website answers, and tell me when it does not', new Recurrence.Hourly(15), 0.75, true, true),
            job(3, 'Tidy up the workspace', new Recurrence.Daily(LocalTime.of(22, 0)), 11.5, true, false),
            job(4, 'Remind me to send the invoices to the accountant, with the list of the ones that are still open', null, 28, false, true),
            job(5, 'Back up the notes', new Recurrence.Custom('*/20 8-18 * * 1-5'), 0.2, false, true),
            job(6, 'Weekly report', new Recurrence.Daily(LocalTime.of(17, 0)), 6.5, true, true),
        ].take(count)
        def outcomes = Schedule.Outcome.values()
        def ended = (0..<runs).collect {
            new Schedule.Run("run-$it", 'job-1', daysAgo(it + 1), outcomes[it % outcomes.length], it % outcomes.length == 0 ? 'Three articles were new. The summary is in the outbox.' : '', Optional.empty())
        }
        schedule { it.readAs(false, ZoneOffset.UTC, tuple(Schedule.Job, all), tuple(Schedule.Run, ended)) }
    }

    void pickJob(int number) { schedule { it.pick("job-$number") } }
    void schedulePaused() { schedule { it.withPaused(true) } }
    void scheduleFails(String reason) { schedule { it.withProblem(new Schedule.Problem.CouldNotAdd(reason)) } }

    /// Opens the form for a new job, or for changing job `number`.
    void writeJob(int number = 0) {
        schedule { number ? it.change("job-$number", state.localNow()) : it.writeNew(state.localNow()) }
    }

    /// Fills in the job's form.
    void jobSays(String prompt) { schedule { it.withDraft(it.draft().map { form -> form.withPrompt(prompt) }) } }
    void jobRepeats(String repeat) {
        schedule { it.withDraft(it.draft().map { form -> form.withRepeats(true).withRepeat(constant(JobDraft.Repeat, repeat)) }) }
    }

    private Schedule.Job job(int number, String prompt, Recurrence repeats, double inHours, boolean byGenie, boolean enabled) {
        def next = now + Duration.ofMinutes(inHours * 60 as long)
        def upcoming = repeats == null ? [next] : (0..<4).collect { next + Duration.ofHours(24 * it) }
        new Schedule.Job("job-$number", Optional.ofNullable(repeats), repeats ? Optional.empty() : Optional.of(next),
            enabled ? Optional.of(next) : Optional.empty(), tuple(Instant, enabled ? upcoming : []), prompt, byGenie, Optional.empty(), enabled)
    }

    private void schedule(Closure<Schedule> change) { genie { it.withSchedule(change(it.schedule())) } }

    // ─── the history ───────────────────────────────────────────────────────────────────────

    /// `count` saved moments, on a branch of their own from the middle on when `branched`.
    void moments(int count, boolean branched = false) {
        def kinds = [History.Kind.WOKE, History.Kind.CHATTED, History.Kind.SAVED, History.Kind.RAN, History.Kind.SLEPT]
        def all = (0..<count).collect { int n ->
            def kind = kinds[n % kinds.size()]
            def ran = kind == History.Kind.RAN
            def on = !branched ? ['main'] : n < count.intdiv(2) ? ['rust-rewrite'] : ['main', 'rust-rewrite']
            new History.Moment("moment-${count - n}", now - Duration.ofHours(5 * n + 1), kind,
                kind == History.Kind.SAVED ? 'Before the big clean-up' : ran ? 'job-1\n\nThree articles were new. The summary is in the outbox.' : '',
                ran ? "run-$n" : '', ran ? 'job-1' : '', ran ? Optional.of(Schedule.Outcome.FINISHED) : Optional.empty(), '', tuple(String, on))
        }
        def newest = count ? "moment-$count" : ''
        def branches = branched
            ? [new History.Branch('main', false, "moment-${count - count.intdiv(2)}"), new History.Branch('rust-rewrite', true, newest)]
            : [new History.Branch('main', true, newest)]
        history {
            it.readAs(1, tuple(History.Branch, branches), tuple(History.Moment, all))
              .withAutosave(Optional.of(new History.Autosave(true, true, true, true, 10))).withMaxGrowthGb(Optional.of(5.0d))
        }
    }

    void pickMoment(int number) { history { it.pick("moment-$number") } }
    void saving() { history { it.withBusy(new History.Busy.Saving()) } }
    void historyFails(String reason) { history { it.withProblem(new History.Problem.CouldNotSave(reason)) } }

    private void history(Closure<History> change) { genie { it.withHistory(change(it.history())) } }

    // ─── the access page ───────────────────────────────────────────────────────────────────

    /// What the agent may do on this computer: nothing, read, read change, or read change run.
    /// Not saved yet with `unsaved`.
    void agentMay(String what, boolean unsaved = false) {
        changeRules(unsaved) { it.withMay(constant(HostAccess.May, what)).withReadAllowlist('~/Documents\n~/Projects').withChangeAllowlist('~/Projects/shop')
            .withCheckerInstructions('Never touch anything that looks like a password or a key.') }
    }

    /// Who judges a request: allowlists, allowlists checker, or allowlists checker user.
    void guards(String which) {
        changeRules { it.withGuards(constant(HostAccess.Guards, which)) }
    }

    void networkRules(int count) {
        def rules = (0..<count).collect {
            new HostAccess.Rule(['Package servers', 'Our own services', 'No social media', 'Large downloads'][it % 4], constant(HostAccess.Decision, it % 2 ? 'deny' : 'allow'),
                it % 4 == 3 ? '' : '*.example.com\nregistry.npmjs.org', it % 4 == 1 ? '443\n8000-8100' : '', it % 4 == 3 ? '203.0.113.0/24' : '')
        }
        changeRules { it.withNetwork(it.network().withRules(tuple(HostAccess.Rule, rules))) }
    }

    /// Everything is refused but what the rules allow.
    void networkClosed() { changeRules { it.withNetwork(it.network().withByDefault(HostAccess.Decision.DENY)) } }

    void mcpServers(int count) {
        def servers = (0..<count).collect {
            HostAccess.McpServer.NEW.withName(['tickets', 'wiki', 'calendar'][it % 3] + (it < 3 ? '' : "-$it")).withUrl("https://mcp-${it}.example.com/mcp")
                .withDescription(it % 2 ? '' : 'Finds and opens tickets of the support team').withTokenEnv(it % 2 ? 'WIKI_TOKEN' : '')
        }
        changeRules { it.withMcpServers(tuple(HostAccess.McpServer, servers)) }
    }

    /// Other chat apps may talk to the genie: off, local, anywhere or open, with a token made.
    void otherApps(String serving) {
        changeRules { it.withAgui(it.agui().withServe(constant(HostAccess.Serving, serving)).withToken('9f86d081' * 8).withHosts(serving == 'open' ? 'genie.example.com' : '')) }
    }

    /// What an editor may do with the genie: all it can be allowed, or none, as it may not connect.
    void editors(String which) {
        changeRules { it.withAcp(which == 'none' ? it.acp().withConnect(false)
            : it.acp().withConversations(HostAccess.AcpConversations.ALL).withMcpServers('jetbrains_air_ide')) }
    }

    /// The genie uses a model of its own rather than the shared one.
    void ownModel() {
        genie { it.withOwnModel(Optional.of(elsewhere())) }
        state = state.withAdvanced(true)
    }

    private void changeRules(boolean unsaved = false, Closure<HostAccess.Rules> change) {
        genie {
            def access = accessOf(it)
            def changed = change(access.draft())
            it.withHostAccess(unsaved ? access.withDraft(changed) : access.withSaved(changed).withDraft(changed))
        }
    }

    /// The genie's access settings, as read from its lamp.
    private static HostAccess accessOf(Genie genie) {
        genie.hostAccess().read() ? genie.hostAccess() : genie.hostAccess().readAs(true, HostAccess.Rules.DEFAULTS)
    }

    // ─── the notifications ─────────────────────────────────────────────────────────────────

    /// The lamp asks whether a command may run on the user's computer, and waits for the answer.
    void askedToRun(String command) {
        notifications { it.asked(new Notifications.HostTool('question-1', 'host_bash', command), clock + Duration.ofHours(1)) }
    }

    /// A web server the agent opened, which the user can visit.
    void webServerOpened() {
        notifications { it.published(new Notifications.Published('preview', 5173, URI.create('http://127.0.0.1:49213/'), true), now - Duration.ofMinutes(9)) }
    }

    /// One notification of each kind that needs nothing of the user any more, `times` over.
    void toldAlready(int times = 1) {
        // The oldest first, in the order they came.
        (times - 1..0).each { int n ->
            def at = { int minutes -> daysAgo(n) - Duration.ofMinutes(minutes) }
            notifications {
                it.told(new Notifications.Judged('host_read_file', '~/Documents/plan.md', true, 'low', 'Reading a plan is what the user asked for.'), at(90))
                  .told(new Notifications.Judged('host_bash', 'rm -rf ~/Projects/shop/build', false, 'high', 'It deletes files, and nothing the user said calls for that.'), at(70))
                  .told(new Notifications.Refused('host_write_file', '~/.ssh/config is outside the folders the agent may change'), at(50))
                  .told(new Notifications.Warned('The disk is almost full', 'The home folder has 1.2 GB left.'), at(30))
            }
        }
    }

    private void notifications(Closure<Notifications> change) { genie { it.withNotifications(change(it.notifications())) } }

    // ─── the settings ──────────────────────────────────────────────────────────────────────

    /// Shows the simple settings. This computer has a graphics card and memory, and Ollama with
    /// the given models, the first in use, or no Ollama. A model named `genies/...` is one that
    /// Genies set up.
    void ollamaWith(String... models) {
        def hardware = new Hardware(32L << 30, Optional.of(new Hardware.Graphics('NVIDIA GeForce RTX 4070', 12L << 30)))
        def found = new OllamaSetup.Found(models ? '/usr/local/bin/ollama' : '', models ? '0.12.3' : '', tuple(String, models as List), hardware, true)
        if (models) state = state.withSettings(state.settings().withPlace(Settings.Place.THIS_MACHINE)
            .withLocal(state.settings().local().withAddress(Settings.OLLAMA).withModel(models[0])))
        state = state.withOllama(state.ollama().found(found, state.settings()).at(OllamaSetup.Step.IDLE, 0)).withAdvanced(false)
    }

    void ollamaDownloading(String model, double part) {
        def size = 5_200_000_000L
        state = state.withOllama(state.ollama().withWanted(model).at(OllamaSetup.Step.DOWNLOADING, part, new OllamaSetup.Says.DownloadingModel(model, size * part as long, size)))
    }

    void ollamaFails(String reason) {
        state = state.withOllama(state.ollama().at(OllamaSetup.Step.FAILED, 0, new OllamaSetup.Says.Failed(new OllamaSetup.Failure.DownloadFailed(reason))))
    }

    /// Opens the advanced settings, with a model service in use: eden ai, elsewhere or this machine.
    void modelFrom(String place) {
        def settings = elsewhere().withPlace(constant(Settings.Place, place))
        state = state.withSettings(settings).withAdvanced(true)
    }

    private static Settings elsewhere() {
        def settings = Settings.defaults()
        settings.withPlace(Settings.Place.ELSEWHERE)
            .withElsewhere(settings.elsewhere().withAddress('https://models.example.com/v1').withModel('qwen2.5:32b'))
    }

    // ─── small helpers ─────────────────────────────────────────────────────────────────────

    /// Changes the selected genie.
    private void genie(Closure<Genie> change) { state = state.withGenie(change(state.genie())) }

    /// Always the same id for the same name, as the window draws each genie by its id.
    private static UUID id(String name) { UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)) }
    private static Genie genieNamed(String name) { Genie.asleep(id(name), name) }

    private Instant daysAgo(int days) { now - Duration.ofDays(days) }

    private static <T> Tuple<T> tuple(Class<T> type, Collection items) { Tuple.of(type, items as List) }

    /// The constant of `type` a scenario means, such as "host access" for `HOST_ACCESS`.
    private static <T extends Enum<T>> T constant(Class<T> type, String words) {
        Enum.valueOf(type, words.toUpperCase(Locale.ROOT).replace(' ', '_'))
    }

    private static Tuple<Byte> bytes(byte[] bytes) { tuple(Byte, bytes.toList()) }

    private static ChatAttachment image(String name, int colour) {
        def picture = new BufferedImage(96, 64, BufferedImage.TYPE_INT_RGB)
        def graphics = picture.createGraphics()
        graphics.paint = new GradientPaint(0, 0, new Color(colour & 0xFFFFFF), 96, 64, Color.DARK_GRAY)
        graphics.fillRect(0, 0, 96, 64)
        graphics.dispose()
        def png = new ByteArrayOutputStream()
        ImageIO.write(picture, 'png', png)
        new ChatAttachment.Image(name, bytes(png.toByteArray()))
    }
}
