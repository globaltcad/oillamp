"""The versions of Oillamp that are compared: finding them with git, and compiling each one.

A version is compiled in a folder of its own, from the files git has for it, so neither the
repository's working files nor its branches change. What was compiled is kept, and used again for
every version with the same sources.
"""

import hashlib
import io
import os
import shutil
import subprocess
import tarfile
import tempfile
from dataclasses import dataclass
from pathlib import Path

TOOL = Path(__file__).resolve().parent
ROOT = TOOL.parent.parent
WORKING_TREE = 'worktree'

# What the compiled GUI depends on. A version that differs elsewhere needs no compiling.
SOURCES = ['src/main', 'src/gui', 'src/agui', 'build.gradle', 'settings.gradle', 'gradle', 'gradlew']


class Problem(Exception):
    """Something the user can do something about. Its text is shown to them."""


@dataclass(frozen=True)
class Version:
    name: str      # as the user gave it, such as "main"
    label: str     # as the report shows it, such as "main (2b7f22ba)"
    subject: str   # what the commit says it changes
    tree: str      # git's id for all its files
    sources: str   # the same for every version with the same SOURCES

    def bridge(self, target: Path) -> Path | None:
        """Writes the bridge this version came with to `target`, if it came with one."""
        found = git('show', f'{self.tree}:tools/visual-review/bridge/GeniesStage.groovy', check=False)
        if not found:
            return None
        target.write_bytes(found)
        return target


def git(*arguments, check=True, env=None) -> bytes:
    ran = subprocess.run(['git', *arguments], cwd=ROOT, capture_output=True, env=env)
    if ran.returncode and check:
        raise Problem(f"git {arguments[0]} failed: {ran.stderr.decode(errors='replace').strip()}")
    return b'' if ran.returncode else ran.stdout


def git_text(*arguments, **options) -> str:
    return git(*arguments, **options).decode(errors='replace').strip()


def defaults(before: str | None, after: str | None) -> tuple[str, str]:
    """What to compare when the user does not say: what they changed since the last commit, or,
    when they changed nothing in the GUI's sources, what the last commit changed."""
    if after is None:
        changed = git('--no-optional-locks', 'status', '--porcelain', '--', *SOURCES)
        after = WORKING_TREE if changed else 'HEAD'
    if before is None:
        before = 'HEAD' if after == WORKING_TREE else f'{after}~1'
    return before, after


def find(name: str) -> Version:
    if name == WORKING_TREE:
        tree, label, subject = _tree_of_working_files(), 'Working files', 'What is not committed yet'
    else:
        commit = git_text('rev-parse', '--verify', '--quiet', '--end-of-options', f'{name}^{{commit}}', check=False)
        if not commit:
            raise Problem(f'git knows no commit "{name}".')
        short = commit[:8]
        tree = git_text('rev-parse', f'{commit}^{{tree}}')
        label = short if commit.startswith(name) else f'{name} ({short})'
        subject = git_text('log', '-1', '--format=%s', commit)
    sources = hashlib.sha256(git('ls-tree', tree, '--', *SOURCES)).hexdigest()[:16]
    return Version(name, label, subject, tree, sources)


def _tree_of_working_files() -> str:
    """Has git store the working files, new ones too, as if they were committed, with a copy of
    the user's index, so that what they staged stays as it is."""
    with tempfile.TemporaryDirectory() as folder:
        copy = Path(folder) / 'index'
        index = ROOT / git_text('rev-parse', '--git-path', 'index')
        env = {**os.environ, 'GIT_INDEX_FILE': str(copy)}
        if index.exists():
            shutil.copyfile(index, copy)
        else:
            git('read-tree', 'HEAD', env=env)
        git('add', '--all', env=env)
        return git_text('write-tree', env=env)


def compiled(version: Version, cache: Path) -> tuple[str, list[str]]:
    """The java program and the classpath to run `version` with, compiling it if need be."""
    init = TOOL / 'classpath.init.gradle'
    folder = cache / hashlib.sha256(version.sources.encode() + init.read_bytes()).hexdigest()[:16]
    listed = folder / 'visual-review-classpath.txt'
    if not _usable(listed):
        print(f'Compiling {version.label} ...', flush=True)
        # In a folder of its own first, so that two runs at once do not disturb each other.
        made = Path(tempfile.mkdtemp(prefix='compiling-', dir=cache))
        try:
            _compile(version, init, made)
            text = (made / listed.name).read_text(encoding='utf-8').replace(str(made), str(folder))
            (made / listed.name).write_text(text, encoding='utf-8')
            if not _usable(listed):
                shutil.rmtree(folder, ignore_errors=True)
                made.rename(folder)
        finally:
            shutil.rmtree(made, ignore_errors=True)
    os.utime(folder)
    java, *classpath = listed.read_text(encoding='utf-8').splitlines()
    return java, classpath


def _compile(version: Version, init: Path, folder: Path):
    with tarfile.open(fileobj=io.BytesIO(git('archive', '--format=tar', version.tree))) as files:
        files.extractall(folder, filter='tar')
    script = 'gradlew.bat' if os.name == 'nt' else 'gradlew'
    ran = subprocess.run(
        [str(folder / script), '--init-script', str(init), '--console=plain', '-q', 'visualReviewClasspath'],
        cwd=folder, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL)
    if ran.returncode or not (folder / 'visual-review-classpath.txt').exists():
        log = folder.parent / 'failed.log'
        log.write_bytes(ran.stdout)
        said = '\n'.join(ran.stdout.decode(errors='replace').strip().splitlines()[:25])
        raise Problem(f'{version.label} could not be compiled. Gradle said (all of it is in {log}):\n{said}')


def tidy(cache: Path, keep: int = 8):
    """Deletes the compiled versions that were not used for the longest time."""
    folders = sorted((it for it in cache.iterdir() if (it / 'visual-review-classpath.txt').exists()), key=lambda it: it.stat().st_mtime)
    for folder in folders[:-keep]:
        shutil.rmtree(folder, ignore_errors=True)


def _usable(listed: Path) -> bool:
    """Whether the listed files are all still there: Gradle's own cache may have been emptied."""
    return listed.exists() and all(Path(it).exists() for it in listed.read_text(encoding='utf-8').splitlines())
