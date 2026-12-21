#!/usr/bin/env python3
"""Draws the GUI of two versions of Oillamp in many states and window sizes, and writes a page to
compare them. See README.md in this folder."""

import argparse
import itertools
import json
import os
import re
import shutil
import subprocess
import sys
import webbrowser
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from pathlib import Path

sys.dont_write_bytecode = True  # so that running this leaves nothing in the repository

import report
import versions
from versions import ROOT, TOOL, Problem

# How long one process may draw, in seconds, before it is taken to hang.
PATIENCE = 30 * 60
# Says that a folder is one this tool writes to.
MARK = 'written-by-visual-review.txt'
# The personalization settings of the GUI, each with its choices. The first one of each is the default.
SETTINGS = {
    'theme': ['light', 'dark'],
    'tone': ['playful', 'technical'],
    'language': ['english', 'german', 'spanish', 'japanese', 'chinese'],
}
SIZES = ['420x800', '800x900', '1280x800', '1920x1080']


def categories() -> dict[str, dict]:
    """The categories, one for each file in `scenarios`, by name."""
    found = {}
    for file in sorted((TOOL / 'scenarios').glob('*.groovy')):
        about = re.search(r'''^about\s+(['"])(.*?)\1,\s*(['"])(.*?)\3\s*$''', file.read_text(encoding='utf-8'), re.M)
        if not about:
            raise Problem(f"{file} has no line `about 'Title', 'Description'`.")
        found[file.stem] = {'id': file.stem, 'title': about[2], 'description': about[4], 'file': str(file)}
    return found


def chosen(wanted: list[str]) -> list[dict]:
    """The categories the user asked for; all when they named none. "access" also stands for every
    category that begins with "access-"."""
    known = categories()
    names = [name.strip() for words in wanted for name in words.split(',') if name.strip()]
    if not names or 'all' in names:
        return list(known.values())
    picked = set()
    for name in names:
        matching = {it for it in known if it == name or it.startswith(name + '-')}
        if not matching:
            raise Problem(f'There is no category "{name}". There are: {", ".join(known)}.')
        picked |= matching
    return [it for name, it in known.items() if name in picked]


def size(text: str) -> str:
    if not re.fullmatch(r'[1-9]\d{1,3}x[1-9]\d{1,3}', text):
        raise argparse.ArgumentTypeError(f'"{text}" is no window size such as 1280x800')
    return text


def choices(setting: str):
    """Reads the choices of a setting, such as "light,dark" or "all", into a list in the usual order."""
    def read(text: str) -> list[str]:
        known, names = SETTINGS[setting], {it.strip() for it in text.split(',')}
        if 'all' in names:
            return known
        if unknown := names - set(known):
            raise argparse.ArgumentTypeError(f'there is no {setting} "{min(unknown)}". There are: {", ".join(known)}, and all')
        return [it for it in known if it in names]
    return read


def arguments(given: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        prog='visual_review.py', description='Draws the GUI of two versions in many states and sizes, and writes a page to compare them.')
    parser.add_argument('category', nargs='*', help='what to draw, such as "chat" or "chat,schedule"; everything by default')
    parser.add_argument('--list', action='store_true', help='list the categories, and draw nothing')
    parser.add_argument('--before', help='the older version: a commit, branch or tag')
    parser.add_argument('--after', help=f'the newer version, or "{versions.WORKING_TREE}" for the working files')
    parser.add_argument('--sizes', type=lambda text: [size(it.strip()) for it in text.split(',')], default=SIZES,
                        help=f'window sizes, for scenarios that name none themselves (default: {",".join(SIZES)})')
    for setting, known in SETTINGS.items():
        parser.add_argument(f'--{setting}', type=choices(setting), default=known[:1], metavar='CHOICES',
                            help=f'{", ".join(known)}, several such as "{known[0]},{known[1]}", or all; the page switches between them (default: {known[0]})')
    parser.add_argument('--scale', type=float, default=1, help='how large the user interface is drawn, such as 2 for a HiDPI screen')
    parser.add_argument('--jobs', type=int, default=max(1, min(5, (os.cpu_count() or 2) // 3)), help='processes per version')
    parser.add_argument('--out', type=Path, default=ROOT / 'build' / 'visual-review', help='where to write (default: build/visual-review)')
    parser.add_argument('--open', action='store_true', help='open the page in the browser when it is done')
    options = parser.parse_intermixed_args(given)
    if options.jobs < 1:
        parser.error('--jobs must be at least 1')
    if not 0.5 <= options.scale <= 4:
        parser.error('--scale must be from 0.5 to 4')
    return options


def groovy(compiled: tuple[str, list[str]], script: str, *given, memory: str, properties=()) -> list[str]:
    java, classpath = compiled
    # A process lives for a minute at most: thorough optimising would cost more than it gains.
    return [java, f'-Xmx{memory}', '-XX:TieredStopAtLevel=1', '-XX:+UseSerialGC', '--enable-native-access=ALL-UNNAMED', *properties, '-cp', os.pathsep.join(classpath),
            'groovy.ui.GroovyMain', '--encoding', 'UTF-8', str(TOOL / 'draw' / script), *map(str, given)]


def draw(side: str, version: versions.Version, compiled, options, settings: dict[str, str], picked: list[dict], clock: str, out: Path) -> list[dict]:
    """Draws the scenarios with `version` in `settings`, into the folder `out/side`."""
    folder = out / side
    folder.mkdir(parents=True)
    own = version.bridge(folder / 'GeniesStage.groovy')
    # The bridge as it is now comes first. A version whose API it does not fit any more may
    # still fit the bridge it came with.
    bridges = [str(TOOL / 'bridge' / 'GeniesStage.groovy')] + ([str(own)] if own else [])
    config = {
        'bridges': bridges, 'scenarios': [it['file'] for it in picked], 'sizes': options.sizes, 'parts': options.jobs, 'out': str(folder),
        'options': {**settings, 'clock': clock},
    }
    properties = ['-Duser.timezone=UTC', '-Duser.language=en', '-Duser.country=US', '-Dsun.java2d.uiScale=1',
                  f'-Dflatlaf.uiScale={options.scale:g}', f'-Dswingtree.uiScale={options.scale:g}']

    def part(number: int) -> list[dict]:
        written = folder / f'config-{number}.json'
        written.write_text(json.dumps({**config, 'part': number}), encoding='utf-8')
        log = folder / f'log-{number}.txt'
        with log.open('wb') as output:
            try:
                ran = subprocess.run(groovy(compiled, 'Draw.groovy', written, memory='2g', properties=properties), cwd=folder,
                                     stdout=output, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, timeout=PATIENCE)
            except subprocess.TimeoutExpired:
                raise Problem(f'Drawing {version.label} took longer than {PATIENCE // 60} minutes, and was stopped. {log} says how far it came.')
        results = folder / f'results-{number}.json'
        if ran.returncode or not results.exists():
            said = '\n'.join(log.read_text(errors='replace').strip().splitlines()[-15:])
            raise Problem(f'Drawing {version.label} failed. The end of {log}:\n{said}')
        return json.loads(results.read_text(encoding='utf-8'))

    with ThreadPoolExecutor(options.jobs) as pool:
        return [result for results in pool.map(part, range(options.jobs)) for result in results]


def compare(compiled, out: Path, results: dict[str, list[dict]]) -> dict[str, dict]:
    """Where each picture both versions have differs, by the picture's file name."""
    shots = {side: {shot['file']: shot for it in results[side] for shot in it['shots']} for side in results}
    both = sorted(shots['before'].keys() & shots['after'].keys())
    pairs = [{'before': str(out / 'before' / it), 'after': str(out / 'after' / it),
              'movingBefore': shots['before'][it]['moving'], 'movingAfter': shots['after'][it]['moving'],
              'pixels': shots['after'][it]['width'] * shots['after'][it]['height']} for it in both]
    (out / 'pairs.json').write_text(json.dumps(pairs), encoding='utf-8')
    ran = subprocess.run(groovy(compiled, 'Compare.groovy', out / 'pairs.json', out / 'differences.json', memory='4g', properties=['-Djava.awt.headless=true']),
                         cwd=out, capture_output=True, text=True)
    if ran.returncode:
        raise Problem(f'Comparing the pictures failed:\n{ran.stdout}{ran.stderr}')
    return dict(zip(both, json.loads((out / 'differences.json').read_text(encoding='utf-8'))))


def prepare(out: Path):
    """Deletes what the last run wrote to `out`, and nothing that someone else put there."""
    # All but the first two are where earlier versions of this tool wrote to.
    made = [out / it for it in ('index.html', 'pictures', 'before', 'after', 'pairs.json', 'differences.json')]
    if not (out / MARK).exists() and any(it.exists() for it in made):
        raise Problem(f'{out} holds files with the names this tool uses, which it did not write. Choose another folder with --out.')
    for it in made:
        shutil.rmtree(it) if it.is_dir() else it.unlink(missing_ok=True)
    out.mkdir(parents=True, exist_ok=True)
    (out / MARK).write_text('`visual_review.py` replaces its files in this folder each time it runs.\n', encoding='utf-8')


def review(options) -> int:
    picked = chosen(options.category)
    before, after = (versions.find(it) for it in versions.defaults(options.before, options.after))
    print(f'Before: {before.label}  {before.subject}\nAfter:  {after.label}  {after.subject}', flush=True)
    if before.sources == after.sources:
        print('Both have the same sources, so the pictures should be the same.')
    out = options.out.resolve()
    prepare(out)
    cache = ROOT / 'build' / 'visual-review' / 'compiled'
    cache.mkdir(parents=True, exist_ok=True)
    with ThreadPoolExecutor() as pool:
        one_each = {it.sources: pool.submit(versions.compiled, it, cache) for it in (before, after)}
        compiled = {'before': one_each[before.sources].result(), 'after': one_each[after.sources].result()}
    versions.tidy(cache)

    print(f'Drawing {", ".join(it["id"] for it in picked)} ...', flush=True)
    clock = datetime.now(timezone.utc).strftime('%Y-%m-%dT%H:%M:00Z')
    # One combination of settings after the other: on a computer that is too busy, windows settle
    # late, and views seem to have changed that did not.
    combinations = [dict(zip(SETTINGS, it)) for it in itertools.product(*(getattr(options, setting) for setting in SETTINGS))]
    drawn = []
    for number, settings in enumerate(combinations, 1):
        if len(combinations) > 1:
            print(f'{number} of {len(combinations)}: {", ".join(settings.values())} ...', flush=True)
        folder = out / 'pictures' / '-'.join(settings.values())
        with ThreadPoolExecutor(2) as pool:
            drawing = {side: pool.submit(draw, side, it, compiled[side], options, settings, picked, clock, folder) for side, it in (('before', before), ('after', after))}
            results = {side: it.result() for side, it in drawing.items()}
        drawn.append(report.Drawn(settings, folder, results, compare(compiled['after'], folder, results)))

    page = out / 'index.html'
    summary = report.write(page, before, after, options.scale, picked, drawn)
    print(summary)
    print(f'Open {page.as_uri()}')
    if options.open:
        webbrowser.open(page.as_uri())
    # A scenario the older version cannot show is no failure; one the newer cannot show is.
    return 1 if any(it['error'] for them in drawn for it in them.results['after']) else 0


def main() -> int:
    options = arguments()
    try:
        if options.list:
            for it in categories().values():
                print(f'{it["id"]:<16}{it["title"]} - {it["description"]}')
            return 0
        return review(options)
    except Problem as problem:
        print(problem, file=sys.stderr)
        return 2


if __name__ == '__main__':
    sys.exit(main())
