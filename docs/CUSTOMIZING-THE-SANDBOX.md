# Customizing the sandbox for your stack

Every lamp's sandbox comes with the same tools. If you work in Go, Rust, Python with uv or
anything else the sandbox lacks, this guide shows you how to add it, so that the agent finds it
there from the first session. The guide ends with profiles, so that a new lamp can start set up
for one kind of project.

- [What is already there](#what-is-already-there)
- [Why the agent cannot just install it](#why-the-agent-cannot-just-install-it)
- [The three settings, and when each applies](#the-three-settings-and-when-each-applies)
- [Recipes](#recipes): Go, uv, Rust, a third-party apt repository, a company CA certificate
- [Profiles: a set-up lamp in one command](#profiles-a-set-up-lamp-in-one-command)
- [Checking what you set](#checking-what-you-set)
- [When something goes wrong](#when-something-goes-wrong)

## What is already there

Check this list before you add anything:

- **Debian 13** "trixie", with the everyday shell tools (`git`, `curl`, `jq`, `ripgrep`, `vim`,
  `tmux`, `htop`, …)
- **C and C++**: `build-essential` (gcc, g++, make), `cmake`, `pkg-config`, `gdb`, `strace`
- **Java**: one JDK (`image.jdk_package`, Temurin 25 by default), plus SDKMAN for any other JDK,
  Gradle, Maven, Groovy, Kotlin or sbt
- **Node.js** (`image.node_version`, 24 by default) and npm
- **Python 3** with `venv` and `pip`
- **Firefox**, and the agent harnesses `opencode` and `pi`

SDKMAN, npm, pip and Maven install into the agent's home, so what they install lasts. Ask the
agent to install those things itself.

## Why the agent cannot just install it

The sandbox's root filesystem is read-only, and there is no `sudo` and no `apt`. Only the
agent's home, `/home/agent`, survives a session. Anything outside it comes from the **image**,
which oillamp builds. That way every session starts from a known state, and the agent cannot
change its own system tools.

So system tools are added to the image, through settings in the lamp's `oillamp.toml`. oillamp
still builds the image itself. Your additions run at a fixed point in that build, and oillamp's
own steps run after them.

## The three settings, and when each applies

```toml
[image]
extra_apt_packages = ["clang", "golang-go"]
extra_setup_script = '''
curl -fsSL https://go.dev/dl/go1.25.5.linux-amd64.tar.gz | tar -C /usr/local -xz
'''

[environment]
prepend_to_path = ["/usr/local/go/bin"]
variables       = { GOTOOLCHAIN = "local" }
```

| Setting | What it is | When it takes effect |
|---|---|---|
| `image.extra_apt_packages` | Debian packages, installed with `apt-get install` | the next start **builds a new image** |
| `image.extra_setup_script` | a bash script, run as root while the image is built | the next start **builds a new image** |
| `environment.prepend_to_path` | directories put in front of the agent's `PATH` | the next start, **no new image** |
| `environment.variables` | environment variables in the agent's shells | the next start, **no new image** |

Which one to use:

1. **Debian packages it?** Use `extra_apt_packages`. This is the simplest and most robust way.
   Search for packages at [packages.debian.org](https://packages.debian.org/trixie/). Debian's
   versions are stable, which sometimes means older.
2. **Debian does not package it, or the version is too old?** Install it with
   `extra_setup_script`.
3. **Installed it somewhere that is not on `PATH`?** List the directory in `prepend_to_path`.
4. **Does the tool need a variable set?** Use `variables`.

### `image.extra_apt_packages`

A list of Debian package names. They are installed together with the image's own developer
tools. A misspelt name fails the build, and `apt` names the package.

To keep the image small, packages are installed without their translations (`/usr/share/locale`,
except English) and without their documentation in `/usr/share/doc`, except copyright files. Manual
pages are installed.

So a documentation package such as `python3-doc` installs almost empty here, without an error. If
you need one, install it in `extra_setup_script` instead, after removing the rule that leaves the
files out:

```toml
[image]
extra_setup_script = """
rm /etc/dpkg/dpkg.cfg.d/oillamp-smaller-image
apt-get update
apt-get install -y --no-install-recommends python3-doc
rm -rf /var/lib/apt/lists/*
"""
```

### `image.extra_setup_script`

A bash script. While the image is built, oillamp runs it:

- **as root**, so it may write anywhere: `/usr/local`, `/opt`, `/etc`;
- **with `bash -euxo pipefail`**: it stops at the first command that fails, also inside a
  pipeline such as `curl … | tar …`; it stops at an unset variable; and it prints every command
  before running it, so the build's output shows which one failed;
- **after** the image's own tools and the harnesses are installed, and **before** oillamp creates
  the sandbox's users, copies its own files and removes every setuid bit. So the script cannot
  replace oillamp's entrypoint, and installing `sudo` gives the agent nothing.

Keep in mind:

- **Do not install into `/home/agent`.** The agent's home is mounted over it when the sandbox
  runs, so whatever the image put there is hidden. Use `/usr/local` or `/opt`. Many installers,
  such as rustup's, default to the home: point them elsewhere (see the recipes).
- **`/usr/local/bin` is already on `PATH`.** A single program placed there needs no
  `prepend_to_path`.
- **Run `apt-get update` before `apt-get install`.** The image keeps no package lists.
- **A failing script fails the build.** `oillamp at` then reports that `image.extra_setup_script`
  failed, with its exit code, and starts nothing. A lamp that had an image keeps it.
- **No secrets.** The script is stored in the image's history (`podman history`) and printed in
  the build's output.
- **Downloads during the build do not go through the lamp's network rules.** The rules apply to
  the running sandbox, not to the build.
- **Each change builds a new image**, which takes a few minutes. Only the script's own step and
  the steps after it run again: the toolchain and the harnesses stay cached.
- **`oillamp update <lamp>` runs the script again too**, because its step comes after the
  harnesses'. A script that downloads "the latest" gets a newer version each time. Name an
  exact version if that matters.
- **Mind the CPU architecture.** `dpkg --print-architecture` prints `amd64` or `arm64`, which
  most download sites name their files after.

### `environment.prepend_to_path`

A shell finds a command such as `go` by looking through the directories in `PATH`, in order.
If your script unpacked Go into `/usr/local/go`, the program is `/usr/local/go/bin/go`, and
that directory is not on `PATH`: the agent gets "command not found" although Go is installed.

```toml
[environment]
prepend_to_path = ["/usr/local/go/bin", "/opt/cargo/bin"]
```

puts those directories in front of `PATH`, the first listed first. A Go there is found before
an older one that Debian's `golang-go` would put in `/usr/bin`. Only the agent's own
`~/.local/bin` stays in front of them, so that what the agent installs for itself still comes
first.

You cannot set `PATH` in `variables`: replacing it would drop the directories the sandbox needs.
The directories must be absolute and must not contain `:`, spaces, `$` or `~`.

### `environment.variables`

```toml
[environment]
variables = { GOTOOLCHAIN = "local", RUSTUP_HOME = "/opt/rustup" }
```

These are set in every shell of the agent: the terminal, ssh, and the runs of the harnesses.

- **Values are taken literally.** `"$HOME/go"` stays the text `$HOME/go`, so write
  `/home/agent/go`.
- **The sandbox's own variables are refused**, and `oillamp config <dir> check` names the line.
  That covers `PATH`, the proxy variables (`HTTP_PROXY`, `http_proxy`, …), `OILLAMP_…`,
  `EDENAI_…`, `XDG_…`, the display, and bash's own variables such as `UID`, `IFS` and `BASH_ENV`.
- **Only the agent's shells read them.** The sandbox's own processes, which run the desktop and
  the recorder, never do.
- **One is set by default:** `OPENCODE_DISABLE_FREE_MODELS = "1"`. opencode comes with free models
  of its own, which need no key and send what the agent reads to `opencode.ai`, not to the
  service under `[model]`. The variable hides them. Your variables add to it; to offer the free
  models again, set it to `"0"`. It is a default, not a barrier: the agent can unset it.

## Recipes

Each recipe is a complete `[image]` and `[environment]` block. To combine recipes, put their
scripts into one `extra_setup_script`, and their directories into one `prepend_to_path`.

### Go, a current release

```toml
[image]
extra_setup_script = '''
arch=$(dpkg --print-architecture)
curl -fsSL "https://go.dev/dl/go1.25.5.linux-${arch}.tar.gz" | tar -C /usr/local -xz
'''

[environment]
prepend_to_path = ["/usr/local/go/bin"]
variables       = { GOTOOLCHAIN = "local" }   # use this Go, do not download another one
```

`GOPATH` stays at its default, `~/go`, in the agent's home, so downloaded modules and
`go install`ed tools persist. Put `/home/agent/go/bin` into `prepend_to_path` too if the agent
should find those tools by name. Downloading modules goes through the sandbox's proxy, so the
lamp's network rules must allow `proxy.golang.org`, which the default policy does.

If Debian's Go is new enough, `extra_apt_packages = ["golang-go"]` is all you need.

### uv, for Python projects

```toml
[image]
extra_setup_script = '''
curl -LsSf https://astral.sh/uv/install.sh | env UV_INSTALL_DIR=/usr/local/bin UV_NO_MODIFY_PATH=1 sh
'''
```

`/usr/local/bin` is already on `PATH`, so nothing else is needed. uv keeps its cache, the Python
versions it installs and its tools in the agent's home, so they persist.

### Rust, through rustup

rustup installs into the home by default, which is hidden at run time. So the toolchain goes to
`/opt`. Cargo still needs a writable place for the crates it downloads, so `CARGO_HOME` points
into the home when the sandbox runs:

```toml
[image]
extra_setup_script = '''
curl -fsSL https://sh.rustup.rs \
  | RUSTUP_HOME=/opt/rustup CARGO_HOME=/opt/cargo sh -s -- -y --no-modify-path --profile minimal
'''

[environment]
prepend_to_path = ["/opt/cargo/bin"]
variables       = { RUSTUP_HOME = "/opt/rustup", CARGO_HOME = "/home/agent/.cargo" }
```

`/opt/rustup` is read-only when the sandbox runs, so the agent cannot add toolchains or
components with `rustup`. Install those in the script. For a fixed version, add
`--default-toolchain 1.90.0`.

### A package from a third-party apt repository

`extra_apt_packages` is installed before your script runs, so packages from a repository the
script adds must be installed by the script:

```toml
[image]
extra_setup_script = '''
install -d -m 0755 /etc/apt/keyrings
curl -fsSL https://example.com/apt/key.gpg | gpg --dearmor -o /etc/apt/keyrings/example.gpg
echo "deb [signed-by=/etc/apt/keyrings/example.gpg] https://example.com/apt trixie main" \
  > /etc/apt/sources.list.d/example.list
apt-get update
apt-get install -y --no-install-recommends example-tool
rm -rf /var/lib/apt/lists/*
'''
```

### Your company's CA certificate

If your network inspects TLS, tools in the sandbox need your company's CA certificate. Paste it
into the script. The certificate is public, so it is fine in the image's history:

```toml
[image]
extra_setup_script = '''
cat > /usr/local/share/ca-certificates/company-root.crt <<'EOF'
-----BEGIN CERTIFICATE-----
...
-----END CERTIFICATE-----
EOF
update-ca-certificates
'''

[environment]
variables = { NODE_EXTRA_CA_CERTS = "/usr/local/share/ca-certificates/company-root.crt" }
```

`update-ca-certificates` adds it to the system's list, which `curl`, `git` and most other tools
read. Some tools keep their own list, such as Node.js, which reads `NODE_EXTRA_CA_CERTS`.

## Profiles: a set-up lamp in one command

oillamp reads settings from three places, each overriding the one before:

1. its built-in defaults;
2. **`~/.config/oillamp/config.toml`**: yours, for every lamp. oillamp never writes to it, so it
   survives updates of oillamp;
3. the lamp's own **`oillamp.toml`**.

**Settings for every lamp** go into `~/.config/oillamp/config.toml`. For example, your own name
on the agent's commits:

```toml
[git]
identity = "host"     # your global user.name and user.email, read at every start
```

**A profile** is a TOML file with the settings for one kind of project. Keep profiles wherever
you like, for example as `~/.config/oillamp/profiles/go.toml`, with the [Go](#go-a-current-release)
and [uv](#uv-for-python-projects) recipes in it. Then give it to a new lamp:

```sh
oillamp at ~/lamps/my-service --apply-config ~/.config/oillamp/profiles/go.toml
```

`--apply-config` writes the profile's settings into the lamp's `oillamp.toml`. The lamp keeps
them, even if you change the profile later. For an existing lamp:

```sh
oillamp config ~/lamps/my-service apply ~/.config/oillamp/profiles/go.toml
```

How settings from several places combine:

- **Tables merge by key.** `environment.variables` from your user-wide file and from the lamp
  both apply, and the lamp's value wins for a name both set.
- **Lists replace.** If both set `extra_apt_packages` or `prepend_to_path`, the lamp's list wins
  as a whole. So a profile lists everything it needs.
- **Texts replace.** A lamp's `extra_setup_script` replaces the one in your user-wide file.

Lamps with the same image settings share one image, so ten Go lamps cost one build. Every
different combination is an image of its own, about 2.8 GB, and old images are not removed by
themselves. `podman images localhost/oillamp/sandbox` lists them, and `podman rmi` removes one.

## Checking what you set

```sh
oillamp config ~/lamps/my-service check            # every mistake at once, with its key
oillamp config ~/lamps/my-service show-effective   # the merged settings, in short
oillamp at ~/lamps/my-service --dry-run --verbose  # the planned `podman build` and its arguments
```

`show-effective` has an `image` line with your packages and whether there is a setup script, and
an `environment` line with the variables' names and the directories in front of `PATH`.

The agent is told too. Each session writes `~/AGENTS.md`, the guide the agent reads, with a
section "Added for this lamp" that names the packages, says that a setup script ran, and names
the directories and the variables. To try it yourself, open the sandbox's terminal and run
`command -v go` or `echo $PATH`.

## When something goes wrong

| Symptom | Cause, and what to do |
|---|---|
| "The lamp's setup script failed while the image was built" | The output above the message shows each command of the script, the failing one last. Fix it, or remove it, in `image.extra_setup_script`. |
| `E: Unable to locate package …` in the script | The script ran `apt-get install` without `apt-get update` first. |
| The build failed and named an apt package | A name in `extra_apt_packages` is wrong, or Debian trixie does not have it. |
| `command not found`, although the script installed the tool | Its directory is not on `PATH`: add it to `prepend_to_path`, or install into `/usr/local/bin`. |
| The tool is there in the build output but missing in the sandbox | The script installed it into `/home/agent`, which the agent's home hides. Install into `/usr/local` or `/opt`. |
| `Read-only file system` when a tool runs | The tool writes next to itself, under `/opt` or `/usr/local`. Point its cache or data directory into the home with a variable, as `CARGO_HOME` in the Rust recipe. |
| `oillamp config check` refuses a variable | The sandbox sets it itself. For `PATH`, use `prepend_to_path`. |
| A value such as `$HOME/go` arrives as that text | Values are literal: write `/home/agent/go`. |
| A change to `[environment]` does not show | It applies at the next start: stop the lamp and run `oillamp at` again. |
