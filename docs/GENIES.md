# 🧞 Genies

Genies is a desktop chat app, in the spirit of Open WebUI or LM Studio, in which every
conversation partner is an AI agent with a sandboxed Linux desktop of its own. Each of these agents
is called a *genie*, and each genie lives in a lamp: an oillamp sandbox. The user can make as many
genies as they like, chat with each, give them files, take the files they make, and watch or use
their desktops.

Genies is also the test of oillamp's embedding API on a real application. It lives in the same
repository (`src/gui`, package `dev.gui`), but it uses oillamp only the way any application must:
through `dev.lamp`. `TheShapeOfTheCodeSpec` fails if it ever imports the engine, `dev.oillamp`.

Oillamp - GUI comes in oillamp's single file, which opens it:

```
oillamp gui
```

It starts in the technical tone unless the user has already chosen a tone in the app, which wins
like a chosen palette. `oillamp gui --personal` asks for the playful personal tone by default,
and `oillamp gui --technical` names the technical default explicitly. The packaged app (AppImage,
.deb, snap and flatpak) starts in the playful tone by default.

It runs as a program of its own, on oillamp's Java runtime and classpath, and the terminal waits
until its window is closed. The engine names its entry point, `dev.gui.Main`, and never imports
it. From the source, `./gradlew genies` opens it with the packaged app's playful default, while
`./gradlew run --args=gui` goes through oillamp's CLI and starts technically.

The settings offer two ways to a model. The simple way, shown first, is Ollama on this computer,
which Genies installs, starts and gives a model: see "The first start, and the simple way to a
model". The advanced way, behind a link, has three places: Eden AI's EU endpoint, with the key in
`EDENAI_API_KEY` or one the user enters; a model server elsewhere, at an `https://` address with a
key if it asks for one, such as Ollama behind a proxy; or any model server on this computer,
Ollama, LM Studio or llama.cpp's server, which needs no key. There, the Model field offers the
models the service lists, from `Lamp.models`: asked when the settings open, when another place is
chosen, and on Look up. For Eden AI these are the models served in the EU. The Settings button
stays pressed in while the page is open; pressed again, like Done, it keeps the settings and goes
back to the page they were opened over, such as the genie's chat or its history.

Under Personalization the user picks the palette, the language and the tone: *Playful*, the
genie's voice, or *Technical*, which speaks of sandboxes, agents, starting and stopping. In the
technical tone the app names itself *Oillamp - GUI*, hides the genie mascot everywhere, and
skips the waking animation. It also turns from plum, paper and amber to graphite and steel, with
the lamp, the signs and the fields etched into the surface, like the name on the wallpaper of a
lamp's desktop (`Palette.GRAPHITE` and `Palette.STEEL`). The light falls from the top left on
all of them (`Look`). Depth is for what the user works with: what can be pressed stands out, what is
on is pressed in, what can be typed in is stamped, and what is only read stays flat. The playful
tone has no shading. Language and tone take effect at once, and awake genies are given new
instructions in them without their lamps going out. So is a genie left running, when the app opens
again and joins its lamp. Each is kept in `look.json` only once the user picks it: picking a
language leaves the tone to the way the app is started, and picking a tone leaves the language to
the desktop.

**The model** in the settings is the only one that decides, for every genie and every
conversation. Genies gives it to each genie's lamp, which has every answer written by it: in a new
conversation, and in an old one that began on another model. The earlier answers keep the model
that wrote them. Changed while genies are awake, it reaches each of them when the settings are
left (`GenieRunner.useModel`, which calls `Lamp.useModel` and nothing else), for its next message
or job, in an old conversation or a new one, and its lamp stays lit, so whatever runs on its desktop goes on. That happens only for a lamp lit with the
service and key the settings now give: its relay sends every request there, and a model from
another place would not be known. A changed place, address or key needs the lamp to be lit again,
which would end what runs on its desktop, so Genies leaves all the new settings, the model with
them, for the genie's next wake. A genie Genies joined when it opened, whose service and key it
cannot know, keeps its model until then too. While genies are awake the settings say so in one
quiet line (`GeniesState.noteForAwakeGenies`). The
model is named as the service names it, which is how pi names it too: an Eden AI name such as
`azure/gpt-6.1-sol`, the name a model server lists, or `genies/<model>` on the simple way. A name
with a space, or a character outside plain ASCII, is pointed out in the settings.

## The first start, and the simple way to a model

Without genies, Genies opens on the settings, without the list of genies, and welcomes the user:
the lamp lights, a genie takes form from its flame (see "The welcome's picture"), and a few lines
say what a genie is and that
it needs a model. Then the settings appear below. Once the genies can reach their model, "Your
first genie" makes one; from then on the list of genies is there, and the settings are plain. After
the last genie is deleted, the welcome comes back.

The first time, with no `settings.json` yet, the settings start where this computer has a model:
on Ollama, if `ollama` is on the `PATH` or in Genies' own folder; otherwise at Eden AI, if
`EDENAI_API_KEY` is set; otherwise on Ollama, which Genies then installs. The settings show the
advanced way first whenever the genies use something other than Ollama at
`http://127.0.0.1:11434/v1`.

The simple way says what the computer has, whether Ollama is installed and running, and suggests a
model, which the user can change to any Ollama model. One button does what is left, in this order
(`Genies.setUpOllama`, through `OllamaKeeper`):

1. **Install Ollama**, unless it is installed or something answers at `127.0.0.1:11434`: Ollama's
   official archive, `ollama-linux-<amd64|arm64>.tar.zst` from `ollama.com/download` (about
   1.6 GB), and the `-rocm` one too with an AMD card. It is unpacked as it downloads, in Java and
   with `tar`, into `ollama.part` beside the shelf's `ollama`, which it replaces once whole. No
   password. Ollama itself keeps its models and its key in `~/.ollama`.
2. **Start Ollama**, unless it runs: `setsid ollama serve` with `OLLAMA_HOST=127.0.0.1:11434`, its
   output appended to `ollama/serve.log`. In a session of its own, it outlives Genies, so a genie
   left running keeps its model. Waking a genie that uses Ollama starts it the same way, and so
   do a message to it and a failed request of its model, as Ollama may have ended in between.
   Where Ollama is a systemd service, as its own installer sets it up, Genies first gives Linux
   10 seconds to start it again: one started by Genies would not have the service's models. A lamp
   from elsewhere that was lit outside Genies starts no Ollama.
3. **Download the model**, unless Ollama has it, through `/api/pull`. Stopped, Ollama keeps what
   it has, and the next download goes on from there. The download has no time limit, and the
   settings say about how long it still takes.
4. **Prepare it**: `/api/show` must list `tools` among its capabilities, or a genie could not work
   with it. Then `/api/create` makes `genies/<model>` from it with a context of 32,768 tokens:
   Ollama's own few thousand would overflow with a genie's instructions and its tools' output.
5. **Try it**: one word through `/api/chat`, which loads it, for up to ten minutes. Genies' other
   models are unloaded first, so that two are not in memory at once.

The settings then name `genies/<model>` at `http://127.0.0.1:11434/v1`, and are kept. A step that
fails says why under the button; Stop ends any step.

The suggestion (`Hardware.suggested`) reads the memory from `/proc/meminfo`, NVIDIA cards from
`nvidia-smi` and AMD cards from `/sys/class/drm`; a card with less than 4 GB of its own counts as
none. A model's size comes from its name: `8b` is eight billion parameters, at 4 bits each unless
the name says `q8_0`, `fp16` or the like; `a3b` means three billion of them work on each word. A
model weighs about `billions × (0.1 + 0.13 × bits)` GB and needs 1.25 times that plus 3 GB to run.
It runs on the graphics card if that fits 90 % of the card's memory, on the processor if it fits
65 % of the computer's, and is too large otherwise. Genies suggests, from `qwen3:32b`,
`qwen3:30b-a3b`, `gpt-oss:20b`, `qwen3:14b`, `qwen3:8b`, `qwen3:4b` and `qwen3:1.7b` in that
order, the first that runs on the graphics card; otherwise the first that runs on the processor
with at most 8 billion parameters working on each word; otherwise `qwen3:1.7b`. How much memory is
free does not change the suggestion, as it changes from minute to minute; the settings say it
beside what the model needs.

## Where things are

| What | Where | Kept by |
|---|---|---|
| the list of genies: each one's id and name, its own model, and its lamp's address from anywhere once known | `~/.local/share/genies/genies.json` | Genies |
| the model settings: which place the model runs; Eden AI's key source, entered key and model; the server elsewhere's address, key and model; the model server on this computer's address and model | `~/.local/share/genies/settings.json`, readable by the user only | Genies |
| each genie's lamp: its home, its settings, its state | `~/.local/share/genies/lamps/<genie id>/` | oillamp |
| what went wrong that Genies did not expect, with stack traces; past 1 MB it becomes `errors.log.1` | `~/.local/share/genies/errors.log` | Genies |
| what Genies logged at information and worse, among it each genie's lamp reports, such as why a run failed; past 2 MB it becomes `genies.log.1` | `~/.local/share/genies/genies.log` | Genies |
| Ollama, when Genies installed it, and what Ollama printed when Genies started it | `~/.local/share/genies/ollama/`, with `bin/ollama` and `serve.log` | Genies |
| Ollama's models, and Genies' `genies/<model>` versions of them | `~/.ollama/models` | Ollama |
| each genie's conversations, one file each, with every branch | in its home, `.pi/agent/sessions/<folder>/*.jsonl`, inside its lamp | pi, run by the lamp's session |
| the genie's instructions, which tell it its name, `~/outbox`, `~/inbox` and that its desktop can be shown | in `GenieInstructionsUtil`; at every wake Genies gives them to the lamp with `LampDirectory.instructions`, and the lamp's engine writes them where the genie's pi reads them | Genies (the text); oillamp (the file in the genie's home) |
| the model pi starts a new conversation on | in the genie's home, as pi's default; written by the lamp's engine from the model Genies gives it with `LampDirectory.model` and `Lamp.useModel` | oillamp |
| the files a genie hands over | `~/outbox` in its home | the genie |
| the files the user gives a genie | `~/inbox` in its home | Genies puts them there |
| each genie's jobs | `.oillamp/schedule.json` in its lamp | oillamp; Genies changes it through `LampDirectory` |
| each job's past runs: which job, how it ended, what the genie said last, its conversation | the lamp's history, as `run` snapshots | oillamp |
| the moments a genie's home was saved at, which it can go back to | the lamp's history, as snapshots | oillamp; Genies saves and goes back through `LampDirectory` |
| the branches of a genie's history, each with a home of its own, and the one it lives on | the lamp's history | oillamp; the history page starts, moves to and deletes them through `LampDirectory` |
| which branch's line the history page shows, and which moment is picked | `History.line` and `History.picked`, in the window's state, while Genies runs | Genies |
| when oillamp saves a genie's home by itself: as it wakes, after it sleeps, before and after each run | `[autosave]` in its lamp's `oillamp.toml` | oillamp; the history page changes it through `LampDirectory.autosave`, only while the genie sleeps |
| how far a genie's history may grow beyond its first moment | `[history].max_growth_gb` in its lamp's `oillamp.toml` | oillamp; the history page changes it through `LampDirectory.historyMaxGrowthGb`, only while the genie sleeps |

`~/.local/share` is `$XDG_DATA_HOME` when that is set. The window itself keeps nothing: what it
shows is one value, `GeniesState`, rebuilt from the files above when Genies starts. All genies
start asleep, unless their lamp was left running: see "Closing Genies".

## What happens, and in what order

**Waking a genie** (`GenieRunner.wake`):

1. `Lamp.at(<lamp>).model(<model>).instructions(<the genie's instructions>).enableScheduling().modelService(<service>).modelKey(<key>).start()`
   starts oillamp's engine as a process of its own. The key and the instructions go into that
   process's environment; the key never reaches its command line or the lamp. The first time, the
   engine builds the sandbox image, which takes minutes; its
   progress becomes the genie's status line. While the genie wakes, a wave of the flame's colour
   runs through that line, under its name in its card and in the chat's top bar, and in the chat
   where the message box would be, one 120-unit wave each 1.2 seconds, so a step that takes long
   still shows that it goes on. `enableScheduling` turns the lamp's schedule on for
   this session, whatever its `oillamp.toml` says, so its jobs wake the genie while it is awake.
   Once the sandbox is up, and before the genie's pi starts at the first message, the engine
   writes the instructions where pi adds them to its system prompt, and the model as pi's default
   for a new conversation. Genies does not know where those are, nor that the agent is pi: it
   uses the Lamp API alone, and never writes into the genie's home itself.
2. Once the lamp runs, `mkdir -p ~/outbox ~/inbox` runs in the sandbox, over the lamp's ssh command.
3. The chat shows the conversation Genies was in, or else the user's most recent one, read with
   `Lamp.conversations`. A job's run is never opened this way: it is listed with the scheduled
   runs, and the user's next message must not land in it. With only job runs, the chat starts
    empty.

The chat's wake picture reuses the welcome's flame-to-genie animation, with that genie's own
colour and outfit. Its lamp catches and burns while the sandbox starts; once the genie is ready,
the flame turns to pixels, bursts and forms the genie. The emergence takes 2.2 seconds even for
a quick start, followed by 1.6 seconds of waving at the user. The composer becomes usable as
soon as the real genie is ready. Then its
conversation returns, or the formed genie stays above “is listening” in an empty chat. Startup
progress stays in the bottom bar. A failed wake, sleeping or selecting another genie resets the
picture. `WakeScene` is immutable presentation data and `WakePicture` advances it on SwingTree's
UI animation clock; neither changes the genie's actual lifecycle.

Clearing the selected row in either conversation tree returns to the lamp overview, even when
the transcript still contains messages. `Conversations.overview` keeps this presentation choice
separate from the actual continuation point: the conversation, draft and answer in progress
are preserved. Selecting that conversation again returns to it. Selecting a row in the other
tree clears the first tree without opening the overview. An awake overview continuously plays
the shared welcome scene after formation, with the same genie waving, blinking, floating and
changing poses. It offers “New conversation”; selecting an existing conversation restores its
composer instead. Animation continues while the awake picture is shown and pauses when the
conversation or another page takes its place.

Genies does not start pi. The lamp's session holds the genie's one pi, as it does for any lamp,
and every message, scheduled job and `oillamp agent <dir> prompt` goes through it, one run at a time.

**A message** goes to the session with `Lamp.send` and a `LampPrompt` that says where it goes:
a new conversation, after the entry the chat shows, or instead of a question. `send` returns the
run's id at once. The run's events come on the lamp's event stream: `RunProgress` with each piece
of the answer and of the model's thinking, each tool started and finished, each complete message,
and `RunFinished`. `GenieRunner` turns those of its own runs into `PiEvent` values, and `Transcript`
folds each into the chat. A message sent while the agent works in the conversation the chat shows
steers into that run, as `LampPrompt.WhileWorking.STEER`: it is delivered at the next tool boundary
and the answer continues in the same turn. A message for another conversation, or one sent before
pi has opened a new conversation, waits its turn. A background task that ends while the genie waits
wakes it in its conversation, and the chat follows that run too.

`send` starts a short-lived engine process, so a run starts about a second after the message is
sent. Its first events can arrive before `send` returns; `GenieRunner` recognises them by the
message's text.

The model requests themselves leave the sandbox through oillamp's model relay, which adds the key
on the host. Inside the sandbox there is only a placeholder. For a model server, elsewhere or on
this computer, the lamp is given its address with the path of its API, such as
`http://127.0.0.1:11434/v1`, and its key, or a stand-in when it asks for none; the relay puts the server's path in place of the sandbox's `/v3`,
and pi is offered every model the server lists, where for Eden AI it keeps only those served in
the EU.

**After each run of its own**, Genies lists `~/outbox`. A file that was not there before is announced
in the chat, with a Save button. It reads the conversation again, to learn the entries' ids and
where the conversation now stands, and the tree. A run it did not start, such as a scheduled job's,
changes only the tree.

**Stop** cancels the run that answers the chat, with `Lamp.cancel`.

**Sleeping** closes the lamp. The engine stops the container and exits. The
genie's home stays, with the conversation in it. Each lamp's events are heard only until it is put out: its last ones,
such as its session stopping, can arrive after the genie woke again in a new lamp, and must not
break it. A lamp Genies joined (see below) is ended with
`Lamp.stop`, which is `oillamp stop`.

**Closing Genies** with genies awake or waking asks: *Put to sleep*, *Keep running* or *Cancel*.
*Put to sleep* puts every genie to sleep before the window goes. *Keep running* calls
`Lamp.leaveRunning` on each lamp: the engine keeps the sandbox, its schedule and the run in
progress going until `oillamp stop`. If Genies is killed instead, without being asked, each engine
notices that its standard input closed and shuts down by itself.

A genie still waking is not waited for, as its lamp may take minutes to start. `light` hands
`GenieRunner` the starting lamp (`LampLighter.Starting`) before it runs. Putting the genie to sleep,
from its header, its menu or its Actions page, closes it: the engine stops starting, as for a Ctrl-C,
and the genie falls asleep within seconds. So do *Put to sleep* and deleting the genie. *Keep
running* leaves it to start, and run, on its own, and Genies closes at once. Until that lamp runs,
nothing can join it: a Genies opened meanwhile shows the genie asleep, and joins the lamp once it
runs, when it looks for lamps, every minute, or when the user wakes the genie, as Wake joins any
lamp that runs already. Woken before then, the genie says its lamp is busy. A genie whose lamp is
being joined, which takes moments, offers no Sleep: its session is not Genies' to end before
Genies has joined it.

**Opening Genies** looks for a lamp left running under every genie (`LampDirectory.isRunning`) and
joins it (`LampDirectory.join`, which runs `oillamp follow <lamp> --embedded`). The session's
catch-up comes first and ends with an `AgentStatus`; `GenieRunner` holds those events back until
then. If the agent is answering a question of the user's, the chat shows that conversation as it
stood before the question, then the question, and the genie is working: the held-back run events
replay what it has written so far, and the rest arrives as it is written. Otherwise the chat shows
the conversation Genies was in, or else the user's most recent one, never a job's run. The lamp
keeps the model service, key and model it was started with until the genie is put to sleep.

**Deleting** a genie puts it to sleep, then `Lamp.at(<lamp>).remove()` has the engine delete the
lamp. The engine has to do it: part of a lamp belongs to the sandbox's own users, and neither Genies
nor `rm -rf` can delete those files. That takes a while, so it happens in the background. Closing
Genies meanwhile waits for it, up to three minutes for each lamp. If Genies is killed before a lamp
is removed, the lamp stays in `lamps` on the shelf, though its genie is gone from the list;
`oillamp remove <lamp>` removes it.

## Conversations and their branches

pi keeps a conversation as a tree. Every entry, whether a question, an answer or a tool's result,
names the entry before it. Asking a question differently adds a new question after the same entry
the old one followed, so the conversation forks there, and pi keeps both sides. Each conversation
is a file of pi's; a genie can have any number of them.

Under each genie's card are two trees, each opened by a line saying how many it holds, and each
starting closed: the scheduled runs, one conversation per run of a job, and below them the
conversations the user had, whose line ends in ＋ for a new one while the genie is awake. Delete…, under both trees while
either is open, deletes the conversation the genie is in, whichever tree holds it. `LampConversation.job()` says which conversations a job's run had; oillamp names those
after the run and the job, such as `run-12 (job-3)`. The line for scheduled runs shows only once
there is one. Each tree is SwingTree's `UI.trees(..)`, bound to its conversations as one value: a
row per conversation, and below it a row per branch. A branch is a run of questions in which
nothing was asked differently, titled by its first question; below it are the alternatives where
it ends. A conversation that never forked is a single row. The row the genie is on is selected, in
whichever tree it is.

An open tree sits in an area that scrolls when the tree is taller. A grip under the area, a line
with a handle, makes it taller or shorter when dragged, from nothing up to 900 units; a tree
shorter than that takes only its own height. Let go with the area dragged to nothing, and the tree
closes; it opens again as tall as it was before that drag. Each tree keeps its height while
Genies runs.

While a genie is not awake, the top right corner of its card, where the genie stands while it is
awake, has an arrow that folds both trees away into the card, and shows them again. Awake, the
trees are always shown, and the fold waits for the genie to sleep again. Like the trees' heights,
the fold lasts while Genies runs. When Genies starts, every genie is asleep, so every card starts
folded.

A card lights halfway to selected under the pointer, the row of a tree under the pointer is
underlaid across the tree's width, and the line that opens a tree brightens. Cards stand 4 units
apart, so the borders of two lit cards never touch.

Every button lights up under the pointer while it can be clicked, and darkens while pressed. The
style sheet (`Look`) paints this for each kind of button: a painter that reads the button's
rollover and pressed state each time Swing paints the button, which it does as the pointer comes
and goes, so no button needs a listener of its own.

| The user | What happens |
|---|---|
| clicks a row | the chat shows the way to that row's last entry, and the next message goes after it. A sleeping genie stays asleep. While the genie wakes, the chat shows that row at once, and stays there once the genie is awake |
| clicks a row while the genie answers | the chat shows that row; nothing can be sent from there until the answer is done. The conversation being answered keeps growing out of sight, and going back to it shows the answer so far. An answer that ends meanwhile leaves the chat where the user is |
| points at a message or focuses it by clicking or pressing Tab | the actions below it appear without moving the chat. Only focus adds a thin outline |
| selects part of a message and presses Ctrl+C (Cmd+C on macOS) | copies the selected text as shown, in either a question or an answer |
| presses Copy under a message | copies the entire message as written, including its Markdown |
| presses Edit under a question of theirs | the bubble becomes a text field with the original Markdown; Return inserts a new line |
| presses Cancel or Escape while editing | the original question is shown again, with no change to the conversation |
| presses Send and fork | the revised question starts a new branch; the original question and what followed it remain available |
| presses ‹ or › beside "2 / 3" under an edited message | the chat shows the previous or next conversation version, up to its most recently written entry, the same as clicking that branch in the tree. Disabled while the genie wakes, and while it answers in that conversation |
| presses Shift and Return while writing | a new line in the message; Return alone sends it |
| presses ＋ | the chat empties, and the next message starts a new conversation; the others stay |
| presses Delete… | after asking, the conversation the genie is in is deleted for good, with all its branches, and the genie starts a new one |

Moving within a conversation happens in the session, when the next message is asked: its
`LampPrompt` names the conversation, and the entry to continue after or the question to ask
instead of. The session opens the conversation in pi and moves there first. Going to a row only
changes what the chat shows and where the next message goes.

While the genie answers and the chat shows another conversation, `Conversations.aside` holds the
one being answered: where in it the genie is, and its transcript, to which the run's events go.
Going back to it takes the transcript back. pi writes a new conversation to disk only once there
is an answer in it, so until then the aside has no file, and the user's tree shows it as a "New
conversation" row at the top.

**Where the tree comes from.** `Lamp.conversations(<lamp>)` reads pi's files from the genie's
home in its lamp, on this computer, so the tree is there while the genie sleeps. It follows no
link, leaves out files over 64 MB, and skips lines that are not entries. `Lamp.forget` deletes one.

Genies remembers where the user went only while it runs: after Genies starts again, a genie wakes
in its most recent conversation, at its end.

## Files, both ways

Files travel through the lamp's ssh command, as the bytes of a command's input or output:

| Direction | Command in the sandbox | On the host |
|---|---|---|
| genie → user | `cat -- "$HOME/outbox/<name>"` | written where the user chose in a file dialog, which asks before it replaces a file (`SaveFileChooser`), first under a temporary name |
| user → genie | `cat > "$HOME/inbox/<name>"` | read from the file the user picked |

Nothing of the host is mounted into the sandbox for this, and a genie cannot write anywhere on the
host: a file it hands over lands only where the user saves it. File names that are paths, or that
hold control characters, are refused.

## The chat

Answers are Markdown as models write it: headings, emphasis, lists, quotes, links, inline code,
fenced code blocks and tables, whose columns are lined up (`MarkdownParsingUtil`, pure), set in the lamp's
colours (`MarkdownStylingUtil`) and painted by
SwingTree's style engine, which wraps them to the room they get while they stream in. The newest
characters of a streaming answer fade in. A genie that works with nothing streaming yet shows a
moving bar that says what the user waits for: that the genie thinks, or, while a job of its
schedule runs, that it does that job first, with the job's title and how long it has run. A message
sent meanwhile waits for the job, since the lamp runs one thing at a time; a job the genie missed
while asleep runs as soon as it wakes. The line under the genie's name then says "doing a scheduled
job". Both come from `Genie.waitingOn` and `Genie.status`, which read `Schedule.running`. A model that shares its thoughts gets a row of its own, which opens to watch them, as
a tool's row opens to show what the tool printed. Consecutive calls of the same tool, or
consecutive thought rows, share a compact group. The current group grows open and folds into a
count when another kind of row arrives or the run ends. It stays open if one of its rows is
expanded then, or if the user has scrolled back in the chat. `GenieStepGroups` decides which groups are
open. A single row has no group control.
Open a folded group to see the same rows, with their individual details as you left them.
Chat search opens a group when you navigate to a match in one of those details.

A genie that hands parts of its task to subagents, with its tool `spawn_agents`, shows them on that
tool's row while they work. The lamp reports each change of them as `SubagentsChanged`, which
`LampApiConversionUtil.chatEventFor` turns into `PiEvent.Subagents` for the chat. The row's line then counts them, such as
`✓ 2/5 · ✗ 1 · ◐ tests (bash), docs`, in place of the call's arguments, and what the row opens to
is one line per subagent: `○` waiting, `◐` running with the tool it used last, `✓` done, `✗`
failed with why, `■` stopped (`SubagentLinesUtil`). Marks rather than words, so they read the
same in every language; the row's "running…" is in the user's. Once the call is done, the row
opens to the call's result, each subagent's report, and keeps its last count.

The chat's scroll position is set by `FollowTheEnd`.
Only the user's input changes it: the mouse wheel or touchpad over the chat, and the scroll bar.
Scrolling up by any amount stops following the bottom; scrolling down to within 48 units of the
bottom follows it again. After any other change to the chat's content or visible height, such as
a row added or growing, the thinking bar appearing under the chat, or the composer growing,
`FollowTheEnd` sets the scroll position back: to the bottom while following it, otherwise to where
the user last scrolled to. Sending a message, editing one and clicking a row of the tree scroll to
the bottom. Switching conversation versions rebuilds only the rows from the edited message down:
the rows above it are the same components, so they do not move on screen.

SwingTree measures a row's text height (`autoPreferredHeight`) only when it computes the row's
style, which it does when the row is painted, and Swing paints only rows in the visible part of the
chat. So `ChatRows` recomputes the style of each row whenever the row gets a new width. Without
that, a new row outside the visible part has the height of an empty row until the user scrolls to
it: the scroll bar's length is wrong, and the row grows under the user. A new row is still painted
once at that height before it is measured, because Swing reports its new width as a queued event
that runs after the paint. For that frame, the chat is shorter than it will be, and the scroll
position can show a jump.

When the model cannot answer, the chat says why as a problem in red, in plain words, from the
error pi got (`Transcript.explained`): oillamp could not reach the model service, the connection
to it broke off, or the service refused the key, took no more requests, refused the request, or
had trouble of its own, each with the service's own message. A refused request names the model it
was for, such as "tensorx/deepseek/deepseek-v4.1-flash refused the request (400): …", since the
same request may suit another model. A retry pi makes by itself adds
"Trying again, 1 of 3." A genie the user stopped ends with a grey notice instead. A conversation
read again from pi's session file shows its failures the same way, and keeps for each answer
whether the genie used tools after it; it leaves out the tools and thoughts themselves.

Pointing at an answer shows which model wrote it, "Written by azure/gpt-6.1-sol", as a tooltip
(`Entry.writtenBy`), and nothing else in the chat says it. The model comes with the answer as it
is written (`LampAgentProgress.Answered.model`), and from pi's session file when a conversation is
read again (`LampConversation.Entry.model`), so a conversation that changed model says it answer
by answer.

Genies brings its own fonts, Inter for text and JetBrains Mono for code, so it looks the same
whatever font the desktop uses. Where JetBrains Mono is also installed on the desktop, in weights
that make Java draw it bold, Genies uses Roboto Mono, which it also brings, instead.

The chat and the desktop share the area: side by side from 660 units wide, the desktop under the
chat below that. A grip between them, drawn like the grips under the lists but along the split,
gives one more room and the other less. Until the user drags it, Genies picks the share: beside the
desktop, the chat gets five twelfths of the width but at most 560 units, so on a wide screen the
rest goes to the desktop; above it, three fifths of the height. Once dragged, the chat keeps its
share as the window changes, one share for each arrangement, and a double click on the grip lets
Genies pick again. The chat never gets less than 280 units along the split, the desktop never less
than 240; a shorter area scrolls. While the grip is held, the desktop may shrink to nothing. Let go
with less than half of its 240 units, the desktop closes, and opens again as large as before that
drag. The share is `Split`, in the window's state.

The settings form is a grid. Its settings come in two halves, side by
side once the card is wider than 760 units: what this computer has and the model, or where the
model runs and how to reach it. Each half is a grid of its own, with its labels above the fields
when the half is narrow. The link that switches between the simple and the advanced way is in the
card's top right corner, beside its title, once the card is that wide; in a narrower card it is
under the card's description. Either way, both ways have it in the same place.

A window narrower than 820 units is one column, as on a phone: the list of genies on top, the
selected genie below. Crossing the line takes a margin of a tenth either way, so dragging the
window's edge across it does not flicker. Becoming narrow folds the list away. Open, the list is
a row with New and the settings, then the genies' cards in an area 180 units tall, which scrolls;
a grip under the area makes it taller or shorter, as under a tree of conversations, and dragged
to nothing, folds the list away. A window wide again has the list beside the genie, shown.

Genies draws its window's title bar itself, with FlatLaf, in the sidebar's colour, as it does its
dialogs': ☰, the lamp and "Genies" on the left, the window's buttons on the right. Its empty part
moves the window, as any title bar does. ☰ shows and hides the list, in either arrangement. Being
in the title bar, it is always in the window's top left corner, so it stays under the pointer,
and pressing it again undoes the first press. When something went wrong that Genies did not
expect, anywhere in it, the list says so; while the list is hidden, a red ⚠ with the count does,
first in the genie's header, and pressed, shows what happened.

## The schedule

Each genie has pages beside its chat, switched to in its header: its schedule, its history (see
below), its host access, and its actions: renaming it, a new conversation, saving now, sleeping or
waking, and deleting it, each a tile with a button large enough for a finger. The name is renamed
where it stands: Rename makes it editable, Enter or Save keeps the new one, Escape or Cancel the
old. Starting a new conversation goes to the chat. The header's buttons
have a sign beside their words, and it makes room in steps: below 900 units of width, the buttons
and the switch show their signs alone; below 580, the switch nests into Chat and Manage (upright
faders, unlike the lying sliders of the settings every genie shares). On any page Manage gathers,
those pages stand in a row of their own under the header, with their words from 460 units. A
narrow header has no Sleep button; the Actions page has it. A right-click on the genie's card opens
a menu with the same actions. Menus open as their button is pressed, and a second press closes
them.

The jobs on the schedule wake the genie at their times, but only while it is awake; a job whose
time came while it slept runs once, as soon as it wakes. The page says which of these holds.

**Reading it.** When the page comes on show, `ScheduleKeeper` asks the lamp for its schedule
(`LampDirectory.schedule()`) and its history (`history()`), awake or asleep: the schedule lives in
the lamp, not in the sandbox. Each call starts a short-lived engine process, so a reading takes a
second or two. While the genie is awake, the lamp's events keep the page current: `RunStarted` of a
job shows it running, and `RunFinished`, `JobAdded`, `JobRemoved` or `ScheduleChanged` read it again.

**The week** is a timeline (`Timeline`, pure), day by day: the last runs of the week, with how each
ended, what the genie said last, and a link that opens its conversation in the chat; now; and each
time a job runs over the coming seven days, as oillamp lists them in `LampJob.upcoming`. A
job that runs four times or more on one day is one line for that day. Clicking a time or a job's
tile picks the job: its times stand out and the others step back.

**The jobs** are tiles beside the timeline, or under it in a narrow window: when each runs in words
(`Recurrence.describe`), its task, when it runs next, and a switch that turns it off without taking
it off the schedule. Its menu changes or removes it.

**The editor** takes the whole page, with the task beside when it runs, or above it when narrow. A
job runs once, on a day picked in a calendar or with a quick pick such as "Tomorrow morning", or
again and again: every hour, every day, weekdays, some days of the week, or a cron expression
written by hand. A repeating job can end on a day. `JobDraft` says in a sentence what still stands
in the way and, once the time can be read, when the job will first run. Saving adds the job with
`LampDirectory.once` or `repeat`; changing one adds the new job, then removes the old one, so a job
oillamp refuses leaves the old one, and the editor says why in oillamp's words.

## The history

oillamp saves a genie's home, its files with its conversations, and the lamp's `oillamp.toml`
as they are: when the lamp is lit, before a run if something changed since the last save, after
every run, when the lamp goes out, and when the user saves by hand. A save that finds nothing
changed makes nothing. Each save is a moment the genie can go back to. Its schedule is part
of one: going back, or moving to another branch, brings back the jobs of then. A job that runs once
and already has does not run again.

**The page** lists the moments newest first, day by day, under "now", on a rail like the
schedule's week: what each was, such as "Answered: Plot the sales figures", "before the big
refactor" or "Woke up", and, after a run, what the genie said last. A run is titled by its
conversation, or a job's run by its job. The newest 40 show; a button shows the rest.
The lines scroll in an area of their own, at most three fifths of the page's height (never less
than 260 units nor more than 900), so the header, its banners and the settings are always near,
also in a narrow window, where the settings stand below the lines. At either end of that area,
the mouse wheel moves the page instead, so it never stops dead. Resizing the window changes only
that height; the rows stay as they are.

**Reading it.** When the page comes on show, `HistoryKeeper` asks the lamp for its branches
(`LampDirectory.branches()`) and every moment on them, each with the branches it is on
(`historyOfAllBranches()`), awake or asleep, then for its settings, `autosave()` and
`historyMaxGrowthGb()`; and `ScheduleKeeper` for the schedule, for the jobs' titles. While the
genie is awake, `Saved`, `RunFinished` and `HistoryPruned` read it again, and so does the lamp
going out. Each reading is numbered as it starts, and `History.readAs` takes only one newer than
what the page shows: readings are engine processes, and one that finishes late cannot put older
moments back. A reading equal to what is shown leaves the state equal, so nothing is drawn anew.
Each change the keeper makes, a save, a branch started or deleted, old moments deleted, reads
the history right after it on the keeper's thread, so a reading that waited before the change is
never the last word. The titles, tooltips and banners are worded from the history, the
conversations, the jobs and the day alone, not anew with each piece of an answer the genie
writes.

**Branches.** A branch is a line of moments with a home of its own, its schedule and its lamp's
settings included. The genie lives on one branch at a time, and every save goes to it; the first
is `main`. With one branch, the page looks as it always did. With several, a row of chips above
the lines names them, each with its colour, and two things are told apart:

- the branch the page **shows**: its chip is lit, and its line is the one with words, down the
  middle. Clicking a chip, or a line, shows that branch (`History.showLine`). That only changes
  what the page shows, and is kept in the window's state, not in the lamp.
- the branch the genie **lives on**: its chip has a flame-coloured edge and the genie's lamp, the
  "now" node is on its line, and that line, when it is not the one shown, has a faint glow of the
  flame.

Every other branch with moments of its own is a lane to the left of the shown line (`Lines`,
pure): a thin line in the branch's colour, a dot for each of its own moments, and no words; a
tooltip names the branch and the moment. A moment on several branches, such as one from before a
branch was started, is drawn once: on the shown line when it is on it, and otherwise on the
leftmost lane of a branch it is on. A lane ends by bending into the moment its branch was started
at. The other branches' moments saved between two moments of the shown line share one row
between them, at most 72 units tall however many there are, so the shown line keeps its rhythm. A
branch with no moment of its own yet has no lane; the card of the moment it stands at names it.
When the shown line folds its older moments away, what the other branches saved before those is
left out too, and the lanes that reach there go on past the bottom. Lanes stand in alphabetical
order. Each branch's colour follows from its name, so it keeps it as others come and go: the
flame's brightness and saturation at one of eight hues, none nearer the flame than a ninth of the
circle (`Palette.branch`). When another line is shown, the rows settle in from the night over
0.22 seconds; the rows themselves are already the new ones. Rows are values, so a new moment adds
its row and leaves the others' components as they are.

"New branch…", beside "Save now…", starts a branch at the newest moment of the branch the genie
lives on (`LampDirectory.branch(name)`); "Start a branch here…", under a picked moment, starts
one there, on any branch (`branch(name, snapshot)`). Both work awake or asleep, and the genie
stays where it lives. The name is checked as oillamp checks it (`History.branchNameProblem`):
lowercase letters, digits, `-`, `_` and `.`, beginning with a letter or a digit, at most 64
characters, and not taken; the dialog asks again, saying what is wrong, until it is.

**Moving the genie** to the branch shown is a button of its own under the chips, "Move Jafar to
rust-rewrite…", offered only while the genie sleeps. After asking, `Genies.switchBranch` has the
runner call `LampDirectory.switchTo`; oillamp saves what changed on the branch it leaves first.
The genie's home, its lamp's file and its schedule are the other branch's then, so the
conversations, the history, its settings, the schedule and the host access are read again, and
the page follows the genie's branch again.

**Deleting a branch.** "Delete rust-rewrite…" under the chips, for a branch the genie does not live
on, first asks the lamp what would go (`wouldDeleteBranch`), and a banner says it: how many
moments are on that branch alone. Only its Delete button calls `deleteBranch`.

**Saving by hand.** "Save now…", on the page, on the Actions page and in the genie's menu, asks for a few words to
remember the moment by, which may be left out, and calls `LampDirectory.save`. The page picks the
new moment, and the chat says it was saved; when nothing changed, both say so instead.

**Going back.** Clicking a moment opens it, with "Go back to this moment…" and, after a run whose
conversation is still there, a link that opens it in the chat. Going back works only to a moment
of the branch the genie lives on, as oillamp's restore does; on another branch's moment, the card
offers to start a branch there instead. After asking, `Genies.goBack` has the genie's runner put
its lamp out, since oillamp restores no lamp that is lit, and call `LampDirectory.restore`.
oillamp saves the home first, if it changed, so nothing is lost. The conversations are read
again; the chat stays in its conversation if it is still there, and goes to the most recent one
otherwise. A genie that was awake wakes again. Going back is not offered while the genie wakes or
works, or a job's run is going.

**Resetting.** "Reset to here…", on a picked moment of the branch the genie lives on, while it
sleeps, asks the lamp first (`wouldReset`), and a banner with a red edge says what it answered:
how many moments would leave the branch, and whether changes no moment holds would be lost; that
a reset keeps no copy and cannot be undone; and that going back keeps how it is now. It offers
"Go back instead" beside the reset. Only "Reset main" calls `reset`, which reads the genie's home
again as moving it does.

**Undoing.** While going back is the last thing that changed the genie, a banner above the moments
says where it went, with Undo: going back to the moment that was the newest before. Waking,
sleeping and a save before a run do not count; an answer or a save by hand ends the offer.
Undoing is itself a going back: it adds a moment "Undid going back to …", and the banner does not
come back for it, since both ways are now moments to go back to. A going back counts as an undo
when it goes to the moment the newest going back left.

**How large it may grow.** Beside the moments, the page says how far the history may grow beyond
its first moment, on all branches together, as `[history].max_growth_gb` says (2 GB unless the
lamp's file says otherwise), and offers 0.5, 1, 2, 5 and 10 GB and "Never delete", which write it
with `historyMaxGrowthGb(gb)` while the genie sleeps. Past that size, each save deletes the
moments saved longest ago; each branch keeps its newest. When oillamp did, a `HistoryPruned`
event, from the lamp's session or from a save Genies asked for, puts a quiet line under the sizes:
how many moments went, what that freed, and how much the history takes of what it may.
"Tidy up now…", while the genie sleeps, asks `wouldPruneHistory()`, says when nothing would go,
and otherwise asks in a banner before `pruneHistory()` deletes.

Every change that throws something away is asked about the same way: the lamp's preview becomes
`History.plan`, the banner shows it, and the change waits for its button. The numbers hold only
for the history the lamp counted them in, so a reading with other moments or branches drops the
banner, and the user clicks the button again to see what the change would throw away now.

## Access settings

Open **Access** on a genie to find its tabs, with **Host** selected by default. A dot marks a
tab with unsaved edits. **Save** and **Undo changes** affect only that tab. The lamp reads its
settings when it wakes; put the genie to sleep before saving. The tabs sit at the top right.
As the page gets narrower, they show only icons, then the title moves below them. The layout
allows for the longest title in your language and for a scrollbar so that switching tabs
keeps the same arrangement.

On the ACP tab, whether editors may connect stands on top. The settings that depend on it follow,
three side by side on a wide page, two on a narrower one, and one under the other on a narrow one.

| Tab | What it changes |
|---|---|
| Host | What the genie may do on this computer (`[host_access]`). |
| Web | The fallback network decision, first-match rules, forwards and logging (`[network]`), plus browser publishing (`[web]`). Forwards bypass those rules. |
| MCP | The lamp's own MCP servers (`[[network.mcp]]`). User-wide servers are shown separately, read-only. A pasted token is kept in Genies' private shelf, bound to the server name and URL; an environment variable can be used instead. |
| AG-UI | Whether other chat clients can reach the genie, and on which port, with allowed web origins and host names (`[agui]`). Copy or scan the new token before saving: only its SHA-256 hash is written. Open mode needs HTTPS in front of oillamp. Anywhere (`serve = "anywhere"`) is for the user's own devices: choose it, make a new token and save, and the link and QR code `lamp:<identity>#token=<token>` appear at once, asleep too. Saving makes the lamp's key, and the lamp's configuration (`LampConfig.Agui.identity()`) gives the address, which the status card shows as `lamp:<identity>`; Genies keeps no copy of it. The new token stays on show until the user leaves the page. |
| ACP | What a code editor that works with the genie through `oillamp acp` may do (`[acp]`): connect at all, which conversations it sees, send pictures and file contents, ask you about host access, and which of its MCP servers the genie may use. The page warns while it names any of these, as they run outside the sandbox. The `?` shows the command to add to the editor. [ACP.md](ACP.md) explains each setting. |
| Model | The model the genie answers with: the app default, or its own. Genies keeps this itself, so there is nothing to save. |

### Host access

A genie may be let reach this computer: read a document, write a file, run a command. Genies has
no permission system of its own: the page only writes down the five settings a person decides on
in the `[host_access]` table of the genie's lamp, and oillamp enforces them
([HOST-ACCESS.md](HOST-ACCESS.md)).

**The Host tab** reads top to bottom in the order of the file, under its title:

| On the page | In the lamp's file |
|---|---|
| "What may Jafar do on this computer?": Nothing, Read, Read & change, or Read, change & run commands | `may`, a ladder |
| "What guards each request?": Allowlists, Allowlists + checker, or Allowlists + checker + you | `guards`, a chain |
| "Folders it may read", one per line | `read_allowlist` |
| "Folders it may read and change", one per line | `change_allowlist` |
| "Instructions for the checker", free text | `checker_instructions` |

Each choice is a switch whose parts stand in a row on a page wide enough for them in every
language, and one under the other on a narrower one; under it, what the chosen part means, and
the others say it as a tooltip. On a wide page the two choices stand side by side, each in a
column of its own, and so do the two allowlists. The
instructions are the user's own words, kept as they wrote them: the checker, another AI model,
reads them with every request. With the allowlists alone no checker reads them, and the page
says so and dims them, but keeps them. A `?` beside the title unfolds how a request travels: the
allowlists, which oillamp checks itself, the checker, the user where asked, and then it happens;
and that a command, once allowed, is not fenced by the allowlists beyond the folder it starts
in.

Commands with the allowlists alone as their guard, `read_change_run` with `allowlists`, run with
nothing judging them. The page allows it, as oillamp does, and shows a red warning under the
guards while it is chosen (`HostAccess.Rules.runsCommandsUnchecked`).

Save writes changed settings with `Config.Apply` and a `LampConfig.Patch`, the allowlists as
lists of folders, and the page then shows what the file has. What oillamp would refuse, the page
says beside Save instead of sending it (`HostAccess.Rules.mistake`): a line that is not `~`,
`~/…` or an absolute folder, a folder with a colon, or no instructions while a checker is among
the guards of a genie that may do something. A lamp an older Genies wrote has the JSON it once
built as its instructions; the page shows it as the text it is.

**Only while it sleeps.** A lamp reads its file as it wakes, so while the genie is awake, or
waking, the page shows the rules greyed and cannot change them, and a banner says to send it to
sleep. A genie
that never woke has no lamp yet, and the page says to wake it once first. `HostAccessKeeper`
reads the rules when the page comes on show, and for every genie as Genies starts, so that a
genie's card can say "may reach this computer".

**Requests for permission.** With "Allowlists + checker + you", the user decides too, after the
checker allowed a request: about every command, and about a path outside the allowlists. The lamp
reports a `HostAccessAsked`; a banner under the header, on every page of that genie, shows the
request with Allow and Refuse, which call `Lamp.decidePermission`. The card says "asks you to
allow something" meanwhile. The lamp refuses a request nobody decided about within a minute, and
the banner lets it go then.

## The desktop

The desktop is served by wayvnc inside the sandbox, on a Unix socket that `Lamp.desktop()` names.
Only the user can open that socket, so it asks for no password. Genies draws it with a VNC client
of its own, `RfbConnection` (RFB 3.8, about 300 lines), because the protocol is simple for a local
socket: raw 32-bit pixels in exactly the layout of a Java image, copy-rect, and desktop resizes.
The pointer and keys go back as RFB events, keys as X11 key symbols (`X11KeysymUtil`).

The bar above the desktop says how it is shown:

| Choice | What happens |
|---|---|
| **Panel**, the default | The desktop takes the size of the panel, in the screen's own pixels, and is drawn pixel for pixel. `DesktopScreen` asks for that size with RFB's "set desktop size" once the panel kept its size for 250 ms, and the bar shows the size, such as `644 × 728`. A fullscreen window on the desktop follows by itself. Never smaller than 400 × 300: a smaller panel shows the desktop shrunk |
| **Fit** | The desktop at its own size, shrunk into the panel |
| −, + | The desktop at its own size, at a scale from 50% to 300%, in a scroll pane; also Control and the mouse wheel on it. Not offered at the panel's size, where there is nothing to zoom |

The desktop gets its own size back, `display.width` × `display.height` from `SessionOpened`, when
it is no longer shown at the panel's size: on Fit or a scale, when the panel closes, when another
genie is shown, and when Genies closes with the genies kept running. The connection stays until the
desktop has that size, or for 3 s, because wayvnc finishes a change of size only while a viewer is
connected. A recorded desktop keeps its size (wayvnc answers "not allowed"); it is then drawn
fitted, and the bar says "Recorded, so it keeps its own size".

Clicking the desktop gives it the keyboard, and a flame-coloured frame says so. When it loses the
keyboard, or another desktop takes its place, every key it still holds down is let go of on the
desktop. Without this, Alt+Tab left Alt held there, and every key typed afterwards was a shortcut.
On the desktop, Ctrl+Super with F makes the window with the keyboard fullscreen and back, with Q
closes it and with M minimizes it; with N it brings every minimized window back. **Keys**, at the
right end of the bar above the desktop, opens a list of these under it, its right edge on the
button's, and closes it again; in a narrow window the button shows its sign alone.

**A genie shows the user something** by opening it on its desktop, fullscreen where it can, and
running `lamp show "what it is"`. Its instructions say so. The lamp reports
`LampEvent.LookAtDesktop`; `GenieRunner` turns it into `Genie.shows(what)`, which opens the genie's
desktop next to the chat, with a line above it: "Rex shows you: the chart you asked for". A genie
that is not on screen says it on its card in the sidebar, until the user is at its chat. Closing
the desktop forgets it.

## The genie's picture

Each genie is drawn as Pip, a pixel spirit twenty pixels square with a big head, two big eyes,
short arms and a tail (`GenieSvgUtil`, SVG text that SwingTree draws). Its body colour, one of
eight, and what it wears follow from its id, so nothing about its looks is kept: a hat three times
in four (a turban, a fez, a topknot or a flame), and a vest, cuffs and an earring, each once in
three.

Its pose follows from its phase:

| Phase | Pose |
|---|---|
| asleep or waking | asleep: eyes shut, a z above its head |
| ready | awake |
| working, while the newest entry of the chat is a tool that runs | working: it looks down and raises one arm, then the other, with a sparkle |
| working, otherwise | thinking: it looks up while dots rise |
| broken | dizzy: crossed eyes and stars |

Working and thinking are animations, moved by the loop that moves the thinking bars, which runs
while any genie works. Where the genie shows what it did earlier, they stand still in their last
frame.

| Where | What it shows |
|---|---|
| beside the answer it writes now, the last since the user's last message, 30 units square | its pose, moving |
| beside each older answer | working, when it used tools after that answer, which then said what it was doing; awake otherwise |
| beside each of its thoughts | thinking, moving while the thought is written |
| beside a problem in the chat, such as a model that could not answer | dizzy |
| beside the bar that says what the user waits for | its pose |
| the top right corner of its card, 40 units square, painted on the card | its pose, while it is ready or working; asleep, waking or broken it is in its lamp, and the card shows only the lamp |

Everywhere else, the header, the empty chat and the window's icon, the lamp stays.

One more pose, waving, is only the welcome's: the genie looks at the user and waves one hand.

### The welcome's picture

`WelcomeScene` paints the welcome from the moment alone: its picture, 360 units tall, with the
lamp in the middle, 25 of the genie's pixels wide, the genie's pixels a 50th of the picture's
height; and its light, painted on the whole page behind the welcome, so that only the window's
edges cut it off. In a narrow window the picture's empty top is cut: none of it while the welcome
is 760 units wide or wider, 100 units once it is 360 or narrower, evenly in between; the lamp and
the genie keep their size and place at the bottom. The page's clock moves it from when the welcome
is shown for as long as it is shown.

The welcome is as wide as the settings' card, and lays out its words and its picture on a grid of
its own, whose reference width is 760 units. From four fifths of that on, it is wide: at 8.0 seconds
the lamp and the genie move, over one second, from the middle to the right five twelfths, the
words fade in on the left from 8.8 seconds over 1.2, and the settings' card appears at 9.8.
Narrower, the words fade in below the picture from 7.4 seconds over 0.8, and the card appears at
8.2. Past 760 units, the words grow as much larger as the welcome is wider, up to 1.35 times their
size. When the window changes width later, the picture moves aside or back at the same pace, and
the words beside it wait until it has moved more than halfway.

| Seconds | What happens |
|---|---|
| 0 – 1.0 | the lamp fades in, dark and cold, with a wisp of smoke |
| 1.2 – 3.6 | the flame catches on the wick, slowly, and lights the lamp |
| 3.6 – 4.6 | the flame burns calmly, in the lamp's amber |
| 4.6 – 6.0 | the flame turns to pixels on the genie's own grid, which grow to the genie's size; until 6.2, the flame, its light and the lamp's shine turn from amber to the genie's colour |
| 6.1 – 6.4 | the flame draws itself in |
| 6.4 – 6.9 | it bursts, and sparks fly |
| 6.7 – 7.7 | the genie takes form from the flame, its pixels fading in from its tail up |
| 7.8 on | the genie lives: its tail is a flame on the wick, its body flickers in the flame's colours above it; it floats a pixel up and down every 0.8 seconds, sways a pixel left and right every 7, blinks, and waves, thinks, works and rests by turns |

The light comes from the flame, and then from the genie: a round glow, a touch wider than tall,
whose middle is the flame's middle, rising as the flame grows, and then the genie's, as it takes
form, floats and sways. Its radius is 2.4 times the flame's height, flicker and all; the genie
shines as a flame of 12 of its pixels, its flicker too.

Each play has a genie of its own, from a random id, as a new genie has. Once it has taken form, a
click on it or on the lamp makes it vanish: dizzy, in a flash, its pixels fly apart in a puff of
smoke, which clears in 1.1 seconds. The next play then begins with another genie, the lamp
already there; the words and the card stay.

The lamp is drawn as SVG, without its flame (`LampSvgUtil.cold`), darkened while no flame burns
and shining in the flame's colour, strongest at the wick. Per-pixel chances come from a hash of the
pixel and the moment: Java's `Random`, seeded with neighbouring numbers, starts with nearly the
same number, and whole rows would flicker alike.

Gradients are painted once, into pictures that are kept, and each moment draws the pictures,
stretched and faded as needed: the light, the lamp's shine, the lamp itself, dark and not, and the
poof's flash. On screen, Java hands a kept picture to the graphics system from its second
drawing on, after which drawing it costs next to nothing; a gradient painted anew each moment
over the whole welcome took about 48 ms, longer than a frame, and made the window slow to
resize. So the light and the shine never take a colour between amber and the genie's, which
would be a new picture each moment: the amber one fades out as the genie's fades in. Painted
over the welcome at 1400 by 720 pixels, a moment now takes under 1 ms, 3 at most. The genie's pixels are
painted without smoothing, which does nothing for squares on whole pixels but slow them down.

## How the code is arranged

| Package | What is in it | Touches the outside world |
|---|---|---|
| `dev.gui.model` | `GeniesState`, `Genie`, `Transcript`, `Entry`, `Settings`, `OllamaSetup` and `Hardware` for the simple way to a model, `Handout`, `Conversations`, `Conversation` and `Talk` for the tree, `Fold` for the trees and the list of genies above a narrow window's genie, `Schedule`, `JobDraft`, `Recurrence`, `Timeline` and `DateWordingUtil` for the schedule, and `History` and `Lines` for the history: records with withers, every change a pure method | no |
| `dev.gui.pi` | `PiEvent` (what the chat is told) | no |
| `dev.gui.desktop` | `RfbConnection`, `X11KeysymUtil`, `Desktop` (its socket and its own size) | `RfbConnection` only |
| `dev.gui.genie` | `GenieRunner` (one genie's life), `LampLighterImpl` (lamps through `dev.lamp`), `GenieFileTransferUtil` (files), `LampApiConversionUtil` (Lamp events and conversations as `PiEvent` values and tree rows), `GenieInstructionsUtil` (what a genie is told about living in Genies), `ScheduleKeeper` (the schedule, through the lamp), `HistoryKeeper` (the history and its branches, read, saved to and changed through the lamp), `OllamaKeeper` (Ollama found, installed, started, and a model readied), `Shelf` (what is kept on disk) | yes |
| `dev.gui.view` | `GeniesView` (the window, bound to `Var<GeniesState>` through lenses), `SchedulePage`, `HistoryPage`, `SettingsPage`, `DesktopScreen`, the look | Swing only |
| `dev.gui` | `Main` (the entry point, which gives the app its window), `Genies` (the app, as the window calls it) and `GeniesBackend` (which it is) | ties it together |

The window never changes a genie by itself. It changes `GeniesState` through lenses (a draft, the
settings, the selected genie), and asks `Genies` for everything that starts, stops or moves
something. A `GenieRunner` never touches the window: it reports each change as a function
`Genie → Genie`, which `Genies` applies to the state on Swing's event thread. So every change goes
through one place, one at a time.

## Releasing

`./gradlew geniesRelease` builds Genies four ways, into `build/dist`. Each also has its own task.

| Task | File | Installed with |
|---|---|---|
| `geniesAppImage` | `Genies-<version>-x86_64.AppImage`, one executable file with the icon in it | nothing: mark it executable and run it |
| `geniesDeb` | `genies_<version>_amd64.deb`, into `/opt/genies`, with `genies` on the path | `sudo apt install ./genies_<version>_amd64.deb` |
| `geniesSnap` | `genies_<version>_amd64.snap` | `sudo snap install --classic --dangerous genies_<version>_amd64.snap` |
| `geniesFlatpak` | `Genies-<version>-x86_64.flatpak`; needs podman to build | `flatpak install --user Genies-<version>-x86_64.flatpak` |

All four hold the same files, which `geniesApp` puts together in `build/genies/app/genies`:

- Genies' and oillamp's jars, and the libraries they use.
- A Java runtime cut down to the modules Genies needs.
- `bin/genies`, the program that starts it.
- The menu entry and the icon. The icon is `src/gui/resources/dev/gui/genies.svg`, which is also
  the window's icon.

They are for x86_64 computers. The Java runtime uses the computer's X11 libraries, which every
Linux desktop has; the .deb names them as its dependencies.

The packaging files are in `src/packaging/genies`. Its `copyright` lists the licenses of Genies
and of everything it brings along; every package installs it as `share/doc/genies/copyright`.

Two of the packages are not sandboxed, because Genies starts podman, Ollama and vncviewer on the
computer:

- **The snap** is classic, without confinement.
- **The flatpak's** launcher starts Genies outside the flatpak's sandbox.

What Genies downloads later, when it needs it:

- **The sandbox image**, built by podman when a genie first wakes. It is Debian, with a desktop,
  a browser, build tools, a JDK, Node.js, and pi, the agent program a genie runs on. It is built
  once, and again only when what goes into it changes.
- **Ollama and a model**, on the simple way to a model, into `~/.local/share/genies/ollama` and
  `~/.ollama/models`.

Genies installs nothing else on the computer: podman must be there already, with the programs it
needs. The .deb depends on them, so `apt` installs them along.

An AppImage's files are there only while it runs, but a genie may keep running after Genies was
closed. So Genies starts a lamp's engine from a copy of the AppImage's Java runtime and jars, in
`~/.cache/oillamp/appimage-<fingerprint>`. Copies of other versions are deleted once no lamp runs
from them.

## Tests

| Spec | What it pins |
|---|---|
| `FollowingAConversationSpec` | how events become the chat, editing a message, and switching conversation versions reusing the entries above the edited message |
| `BranchingAConversationSpec` | how pi's entries become the tree of conversations and branches, and the conversation versions at an edited message |
| `FollowingTheEndOfAChatSpec` | the chat scrolling to the bottom as it changes while the user is there, and never moving after the user scrolled up |
| `Grouping_What_A_Genie_Does_Spec` | consecutive tool calls sharing a group, which is open while it grows, then folds, and stays open while the user reads in it |
| `ReadingAGeniesMarkdownSpec` | Markdown as models write it, and the fade of a streaming answer |
| `DrawingAGenieSpec` | a genie's appearance from its id, its pose from its phase, that every appearance, pose and frame can be drawn, and the welcome's picture at moments of its play |
| `ZoomingIntoAGeniesDesktopSpec` | the panel's size as the default, and the zoom steps |
| `SharingTheRoomWithTheDesktopSpec` | the share Genies picks for the chat and the desktop, dragging the grip between them, and closing the desktop with it |
| `KeepingManyGeniesSpec` | the list of genies, the settings for the three places and their model lists, a narrow window |
| `KeepingGeniesBetweenRunsSpec` | the shelf |
| `Getting_A_Model_Ready_Spec` | a download longer than any time limit, and unloading the models used until now, against a stand-in Ollama |
| `Keeping_Ollama_Running_Spec` | starting Ollama again when it ended while a genie is awake, and the settings following |
| `Showing_How_Far_A_Sandbox_Is_Made_Spec` | the build's steps under a genie's name |
| `SettingUpAModelSpec` | model sizes and where they run, the suggestion, the welcome's page, and what setting up Ollama has left to do |
| `FindingOllamaSpec` | the memory and NVIDIA cards, read as Linux and `nvidia-smi` print them |
| `WatchingAGeniesDesktopSpec` | the VNC client, against a stand-in desktop playing wayvnc's part byte by byte, asking for a size and being told no included |
| `ChoosingTheGeniesModelSpec` | what Genies hands the lamp and what it leaves to it; the settings' model reaching each genie's lamp in all four ways to a model, changing it while a genie is awake without putting its lamp out, in an old chat and a new one, which model wrote each answer on hover, a refused request naming the model, and the note in the settings |
| `KeepingAGenieAliveSpec` | a genie's life through the Lamp API, from the model, instructions and key its lamp is lit with, with oillamp's engine in the test's JVM on a simulated machine and a stand-in pi that writes conversations as pi does; `lamp show` opening its desktop |
| `PlanningAGeniesWeekSpec` | the ways a job repeats and their cron expressions, the editor's checks and sentence, and the timeline |
| `KeepingAGeniesScheduleSpec` | the schedule read and changed through the lamp, asleep and awake, and a job's run followed on the page, against the engine in the test's JVM |
| `KeepingAGeniesHistorySpec` | the history read and saved to, going back and undoing it, branches started, shown, moved to and deleted, a reset asked first, and the history's size read, changed and kept, against the engine in the test's JVM; how a long history folds, and when undo is offered |
| `DrawingAGeniesBranchesSpec` | how the branches are drawn as lines, which branch is shown, readings that finish out of order, branch names, and the branches' colours |
| `RunningARealGenieSpec` (spike) | the same with a real lamp, real pi, real wayvnc and, with a key, the real model |
| `UsingGeniesForRealSpec` (spike) | the app's actions as the buttons call them, against real lamps, and with Ollama when it has the spike's model |

## What it does not do yet

- Only pi is used as the harness; opencode would need its own protocol (ACP).
- A model server elsewhere must be reached over `https://`; plain `http://` on the local network
  is refused, because the key would cross it readable.
- A genie's token count starts from zero each time Genies starts.
- Use **+** in the composer to choose files, paste a clipboard image or files copied from your file manager, or drop files onto the chat composer. Images with a supported raster format get a thumbnail; other files get a card with an icon and file name. Remove an attachment with ×, or send it with or without text. The sent message shows the attachments again when the conversation is reopened, while the files are present. If a preview is unavailable, for example for a write-protected image, Genies still shows the file name.
- Genies accepts up to eight attachments per message, at most 16 MiB each. If more files are added, the composer says that the extra files were not attached. Local files keep their contents and names; duplicate names get a suffix so neither file overwrites the other.
- Chat attachments live in `~/inbox/conversations/<conversation-key>/<message-id>/` (an older conversation uses its Lamp ID). A fork shares the attachments of its common messages; deleting a conversation in Genies removes its attachment directory. To give a file without attaching it to a message, right-click the genie's card and choose **Put a file directly in the inbox…**, or drop the file on the chat outside the composer. Either action puts the file directly in `~/inbox`.
- An attachment sent during an earlier answer waits for that turn to settle so it continues the same conversation. Switching chats or putting the genie to sleep cancels a transfer that has not yet been submitted and leaves the draft available to retry.
- The agent gets attachment paths in the prompt's context, not native image blocks sent to the model.
- A question is changed in a dialog, not in place in the chat.
- Conversations cannot be renamed from Genies; one named in pi is titled by its name.
- A job's run cannot be followed live in the chat; its conversation opens there once it ended.
- The timeline looks one week ahead and one week back.
- Going back brings the whole home back; a single file cannot be taken from a moment. A moment
  cannot be renamed or deleted from Genies, nor a branch renamed.
