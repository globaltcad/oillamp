# Visual review

Draws the GUI of two versions of Oillamp in many states and window sizes, and writes one HTML page
to compare them. It is for people who look at a change to the GUI. It decides nothing, and no build
or test depends on it.

```bash
./gradlew visualReview                              # your changes, or else the last commit
./gradlew visualReview --category=chat              # only the chat; quicker
./gradlew visualReview --category=chat,access --before=main --after=HEAD
./gradlew visualReview --list                       # what there is to draw
./gradlew visualReview --theme=dark --show          # opens the page when it is done
./gradlew visualReview --theme=all --tone=all       # one page, with switches for theme and tone
```

The page is `build/visual-review/index.html`. It holds all its pictures, so it can be moved or sent
as it is. `./gradlew clean` deletes it.

It needs Python 3.12, git and a display (on a computer without one, `xvfb-run` provides one). No
window appears. The first run compiles both versions; what was compiled is used again as long as
the sources of a version stay the same. Everything together takes a few minutes, one category well
under one.

`python3 tools/visual-review/visual_review.py --help` lists every option. The Gradle task passes
its options on to that script.

## What is compared

- `--before` and `--after` name commits, branches or tags. `worktree` stands for the files as they
  are now, new ones included.
- Without them, the working files are compared to `HEAD`. When nothing that is compiled into
  Oillamp changed since `HEAD`, its build files included, `HEAD` is compared to the commit before it.
- Each version is compiled in a folder of its own in `build/visual-review/compiled`, which keeps
  the last 8. Your files,
  branches and what you staged stay as they are.
- The scenarios are the ones in your working files, for both versions.
- A version must compile, and have the package `dev.gui` in the source set `gui`. Some older commits
  do not compile on their own. The visual review then says so, with what the compiler said.

## Themes, tones and languages

`--theme`, `--tone` and `--language` each take one choice, several such as `light,dark`, or `all`.
Everything is then drawn in every combination of them, and the one page has a switch for each
setting with more than one choice, with the number of views that changed beside each choice.
Switching stays at the same view, and each note belongs to the settings it was written in.

The combinations are drawn one after the other, so four take four times as long as one, and the page
grows as much. Do not run the tool several times at once instead: on a computer that is too busy,
views seem to have changed that did not. Without these options, only the light theme, the playful
tone and English are drawn.

## Categories and scenarios

Each file in `scenarios/` is a category. To add a category, add a file; to add a scenario, add a
line:

```groovy
about 'Schedule', 'The jobs a genie does by itself.'

scenario('Six jobs')                          { awake(); jobs(6, 8); page('schedule') }
scenario('In a low window', sizes: ['1280x520']) { awake(); jobs(6); page('schedule') }
```

`awake`, `jobs` and `page` come from the bridge, `bridge/GeniesStage.groovy`, where each is
explained. `sizes` replaces the usual window sizes for one scenario. `after: 5` lets an animation
play for at least 5 seconds first. A page longer than the window is cut off, as on the screen, so
give it a scenario with a tall window too.

## How it is built

```
visual_review.py            the command: chooses, draws, compares
 ├─ versions.py             finds versions with git, and compiles them
 ├─ draw/Draw.groovy        draws the scenarios of one version into PNG files
 │   ├─ scenarios/*.groovy  what to draw, in the words of the bridge
 │   └─ bridge/GeniesStage.groovy   the only file that knows Genies
 ├─ draw/Compare.groovy     finds what differs between two pictures
 └─ report.py, report.html  the page
```

When a change to Genies breaks the visual review, `bridge/GeniesStage.groovy` is the file to
adapt. It uses only public classes: `GeniesView`, and the state it shows. The app behind the window
is a stand-in, so no lamp is started and nothing is read from or written to your genies.

The bridge is compiled only when it runs, so `./gradlew build` never fails because of it. A
scenario that a version cannot show fails alone, and the page says why. If the bridge of your
working files does not fit an older version, the bridge that version came with is tried, and the
page says so.

## What to know when looking at the pictures

- What moves in both versions, such as a genie at work, does not count as a change, and neither
  does what is within 16 pixels of it. Where the pictures differ only there, the page says "same
  but for what moves" and still shows both. What moves in one version only counts as a change.
- A difference of up to 3 in a pixel's red, green or blue (of 255) is ignored, as SwingTree's
  painting varies by as much from run to run.
- The window's title bar, dialogs, menus and tooltips are not drawn, and neither is what a genie's
  desktop shows.
- The welcome's animation plays in real time and is never drawn at quite the same moment, so its views
  can show a small change where there is none.
- Comparing a version to itself shows whether the tool can be trusted: nothing should have changed,
  the welcome's animation aside.
  `./gradlew visualReview --before=HEAD --after=HEAD`
