"""Writes the page that shows the pictures of both versions: one HTML file, with everything in it.

The pictures are inside the file because some browsers may not read other files beside it, such as
a Firefox installed as a snap when the folder is a hidden one. It also makes the page easy to send
to someone.
"""

import base64
import hashlib
import json
from dataclasses import dataclass
from pathlib import Path

TEMPLATE = Path(__file__).resolve().parent / 'report.html'


@dataclass
class Drawn:
    """What was drawn in one combination of settings, such as the dark theme with the technical tone."""
    settings: dict[str, str]
    folder: Path
    results: dict[str, list[dict]]
    differences: dict[str, dict]


def write(page: Path, before, after, scale: float, picked: list[dict], drawn: list[Drawn]) -> str:
    """Writes the page, and returns a summary in words."""
    pictures: dict[str, str] = {}
    combinations, lines = [], []
    for it in drawn:
        categories, count = arranged(it, scale, picked, pictures)
        combinations.append({'id': '-'.join(it.settings.values()), 'settings': it.settings, 'categories': categories})
        lines += summary(categories, count, ', '.join(it.settings.values()) + ': ' if len(drawn) > 1 else '')

    data = {
        'before': {'label': before.label, 'subject': before.subject}, 'after': {'label': after.label, 'subject': after.subject},
        'key': f'{before.sources}-{after.sources}-{scale:g}', 'scale': scale, 'combinations': combinations,
    }
    html = TEMPLATE.read_text(encoding='utf-8')
    head, tail = html.split('<!-- DATA -->')
    with page.open('w', encoding='utf-8') as file:
        file.write(head)
        # "<" is escaped so that no text in the data can end the script element.
        file.write(f'<script type="application/json" id="data">{json.dumps(data).replace("<", chr(92) + "u003c")}</script>\n')
        for key, encoded in pictures.items():
            file.write(f'<script type="text/plain" id="{key}">{encoded}</script>\n')
        file.write(tail)

    return '\n'.join([*lines, f'The page is {page.stat().st_size / 1e6:.0f} MB.'])


def arranged(drawn: Drawn, scale: float, picked: list[dict], pictures: dict[str, str]) -> tuple[list[dict], dict[str, int]]:
    """The categories with their scenarios and views, as the page wants them, and how many views are in
    each state. Adds the pictures they show to `pictures`."""

    def picture(side: str, file: str) -> str:
        data = (drawn.folder / side / file).read_bytes()
        key = 'p' + hashlib.sha256(data).hexdigest()[:20]
        if key not in pictures:
            pictures[key] = base64.b64encode(data).decode()
        return key

    def view(size: str, shots: dict) -> dict:
        one = next(iter(shots.values()))
        # The size of the picture as the window's own units have it, which the page shows it at.
        shown = {'size': size, 'file': one['file'], 'width': one['width'] / scale, 'height': one['height'] / scale}
        if len(shots) < 2:
            side = next(iter(shots))
            return {**shown, 'state': f'only-{side}', side: picture(side, one['file']), 'boxes': []}
        found = drawn.differences[one['file']]
        # "moving" is a view that differs only where something moves in both versions.
        state = 'changed' if found['pixels'] else 'moving' if found['leftOut'] else 'same'
        newer = picture('after', one['file'])
        return {**shown, 'state': state, 'after': newer, 'before': newer if state == 'same' else picture('before', one['file']),
                'boxes': found['boxes'], 'share': found['pixels'] / (one['width'] * one['height']), 'leftOut': found['leftOut']}

    shown, count = [], {'changed': 0, 'same': 0, 'moving': 0, 'only-before': 0, 'only-after': 0, 'failed': 0, 'warned': 0}
    for category in picked:
        by_index: dict[int, dict] = {}
        for side in ('before', 'after'):
            for it in drawn.results[side]:
                if it['category'] == category['id']:
                    by_index.setdefault(it['index'], {})[side] = it
        scenarios = []
        for _, sides in sorted(by_index.items()):
            sizes: dict[str, dict] = {}
            for side, it in sides.items():
                for shot in it['shots']:
                    sizes.setdefault(shot['size'], {})[side] = shot
            views = [view(size, shots) for size, shots in sizes.items()]
            errors = {side: it['error'] for side, it in sides.items() if it['error']}
            for it in views:
                count[it['state']] += 1
            count['failed'] += len(errors)
            warnings = {side: it['warnings'] for side, it in sides.items() if it['warnings']}
            count['warned'] += len(warnings)
            scenarios.append({'name': next(iter(sides.values()))['name'], 'views': views, 'errors': errors, 'warnings': warnings,
                              'ownBridge': [side for side, it in sides.items() if it['shots'] and it['bridge']]})
        shown.append({'id': category['id'], 'title': category['title'], 'description': category['description'], 'scenarios': scenarios})

    return shown, count


def summary(categories: list[dict], count: dict[str, int], where: str) -> list[str]:
    """What the user is told about one combination of settings, each line beginning with `where`."""
    words = [f'{count["changed"]} of {count["changed"] + count["same"] + count["moving"]} views changed']
    if count['moving']:
        words.append(f'{count["moving"]} differ only where something moves')
    if count['only-before'] or count['only-after']:
        words.append(f'{count["only-before"] + count["only-after"]} could be drawn in one version only')
    lines = [f'{where}{", ".join(words)}.']
    for category in categories:
        for scenario in category['scenarios']:
            for side, warnings in scenario['warnings'].items():
                lines.append(f'{where}Something went wrong inside the window {side}: {category["id"]}, "{scenario["name"]}": {warnings[0]}')
            for side, error in scenario['errors'].items():
                lines.append(f'{where}Not drawn {side}: {category["id"]}, "{scenario["name"]}": {error}')
    return lines
