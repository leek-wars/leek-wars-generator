# Leek Wars Generator

[![CI](https://github.com/leek-wars/leek-wars-generator/actions/workflows/build.yml/badge.svg)](https://github.com/leek-wars/leek-wars-generator/actions/workflows/build.yml)

The fight engine of [Leek Wars](https://leekwars.com): it checks the players' AIs and plays
fights between them. AIs are written in [LeekScript](https://github.com/leek-wars/leekscript)
(a submodule of this repository), JavaScript, TypeScript or Python
([JavaScript and Python AIs](doc/javascript-python.md)).

The `master` branch of this repository is what the game servers run. Since the end of 2026 it needs a
version of LeekScript that is not public: **`master` can be read, but no longer built, from the public
repositories**. The last commit that builds is `58606f4e` (December 24, 2026), used below. Tags
(`v3.06`…) mark the game updates.

## Platforms

| | LeekScript AIs | JavaScript, TypeScript, Python AIs |
|---|---|---|
| Linux x86-64 | yes | yes |
| macOS, Windows, Linux ARM | yes | no (use Docker, below) |
| Docker | yes | yes (`linux/amd64` image, emulated on Apple Silicon) |

JavaScript, TypeScript and Python AIs run in a GraalVM native library built for linux-amd64
only ([leek-wars-graal-isolate](https://github.com/leek-wars/leek-wars-graal-isolate)).

## Requirements

- Java 25, a JDK (LeekScript AIs are compiled with `javac`)
- Gradle 9.x, or the wrapper `./gradlew`
- `sh`, `curl` and `sha256sum` (or `shasum`) for `libs/fetch-isolate.sh` (on Windows: Git Bash or WSL)

## Get the sources

```sh
git clone --filter=blob:none https://github.com/leek-wars/leek-wars-generator
cd leek-wars-generator
git checkout 58606f4e       # last commit that builds with the public leekscript
git submodule update --init --recursive
```

`--filter=blob:none` skips the history of large files (an old 59 MB binary). With an older
clone whose submodule still points to `git@github.com:`, run `git submodule sync` first.

## Build

The isolate image (native library of the JavaScript and Python engines, 127 MB) is not in the
repository: `fetch-isolate.sh` downloads the release pinned in `libs/isolate-image.txt` and checks
its sha256. The jar embeds it, even for LeekScript only.

```sh
sh libs/fetch-isolate.sh
./gradlew jar          # builds generator.jar
./gradlew :test        # tests (a few minutes)
```

## Command line

```sh
java -jar generator.jar test/scenario/scenario1.json                 # play a fight, print its report (JSON)
java -jar generator.jar --batch --jobs=3 fights/*.json               # play many fights in a single JVM (x.json -> x.out)
java -jar generator.jar --analyze test/ai/basic.leek test/ai/basic.js # check AIs, print their problems (JSON)
java -jar generator.jar --test --root=my_ais util/test/heap.test.leek # run LeekScript test modules
java -jar generator.jar --help
```

| Option | |
|---|---|
| `--analyze` | check the given AIs (`.leek`, `.js`, `.mjs`, `.ts`, `.py`) instead of playing a fight |
| `--test` | run LeekScript test modules (`*.test.leek`), paths relative to `--root` |
| `--batch` | play several scenarios in a single JVM and write the report of `x.json` in `x.out`; `@<file>` reads their paths from a file, `@-` from stdin |
| `--jobs=<n>` | fights played at the same time with `--batch` (default: 1) |
| `--noram` | do not count the RAM of LeekScript AIs nor apply its limit: faster and lighter, for benchmarks |
| `--root=<dir>` | folder that includes and imports can read (default: the folder that contains all the AIs); root of the test modules with `--test` |
| `--nocache` | do not read nor write the compiled AI cache |
| `--verbose` | log progress on stderr |

Only the result (JSON) goes to stdout; messages and errors go to stderr. Exit code: 0 if
everything is fine, 1 if an AI has errors or the fight failed, 2 for a bad command line.

To play many fights, `--batch` needs far less memory and CPU than one run per fight: the AIs are
compiled, loaded and warmed up once. A small heap and the serial GC are enough:

```sh
java -XX:+UseSerialGC -XX:+UseCompactObjectHeaders -Xmx400m -jar generator.jar --batch --jobs=3 --noram @fights.txt
```

Paths of AIs (in a scenario or after `--analyze`) are read from the current folder, otherwise
from the folder of the scenario; absolute paths work too. Includes and imports stay inside the
folder that contains all the AIs, or inside `--root`.

The game data (`data/*.json`: weapons, chips, summons, components) is read from the current
folder, or from `data/` next to `generator.jar`.

Compiled LeekScript AIs are cached in the user cache folder: `$XDG_CACHE_HOME/leekwars-generator`,
`~/.cache/leekwars-generator` (Linux), `~/Library/Caches/leekwars-generator` (macOS) or
`%LOCALAPPDATA%\leekwars-generator` (Windows). Delete it to free space.

## Docker

The image contains the generator, its isolate and the game data: nothing else to install.

```sh
docker build -t leek-wars-generator .

# The current folder, read-only, on /ai
docker run --rm -v "$PWD":/ai:ro leek-wars-generator --analyze /ai/my_ai.js
docker run --rm -v "$PWD":/ai:ro leek-wars-generator /ai/scenario.json
```

`ghcr.io/leek-wars/leek-wars-generator` holds the images published until December 2026 (tags `latest`
and `sha-<commit>`). Depending on the organization settings, pulling it may need
`docker login ghcr.io`; `docker build` above always works.

## Scenario format

A fight is described by a JSON file: see `test/scenario/scenario1.json` (LeekScript, 2 against 2)
and `test/scenario/polyglot.json` (JavaScript against Python).

| Field | | |
|---|---|---|
| `farmers` | required | `[{ "id", "name", "country" }]`, the players |
| `teams` | required | `[{ "id", "name" }]` |
| `entities` | required | one array of entities per team, `[[team 1…], [team 2…]]` |
| `random_seed` | | seed of the fight: same seed, same fight. Random if absent (printed on stderr) |
| `max_turns` | | 64 by default |
| `map` | | custom map: `{ "obstacles": { "<cell>": true, … }, "team1": [cells], "team2": [cells] }`, the starting cells of each team (a list of cells is also accepted for `obstacles`) |
| `type` | | fight type: 0 solo, 1 farmer, 2 team, 5 war, 7 colossus |
| `context` | | 0 test, 1 challenge, 2 garden, 3 tournament |
| `boss`, `fight_id` | | boss number, fight id (as seen by the AIs) |
| `draw_check_life` | | on a draw, the leek with the most life wins |
| `loadouts` | | `false`: imposed leeks, `setLoadout()` refused (AI tournaments) |
| `anonymous` | | `true`: AIs cannot see the names, farmers and AIs of the other players |

An entity is a leek:

| Field | | |
|---|---|---|
| `name` | required | |
| `id`, `farmer`, `team` | | `farmer` and `team` refer to the arrays above |
| `ai` | | path of its AI (`.leek`, `.js`, `.mjs`, `.ts`, `.py`); no AI: the leek passes its turns |
| `level`, `life`, `tp`, `mp`, `strength` | required | |
| `agility`, `frequency`, `wisdom`, `resistance`, `science`, `magic`, `cores`, `ram` | | |
| `weapons` | | item ids, e.g. `37` (pistol): `jq -r 'to_entries[] \| "\(.value.item) \(.value.name)"' data/weapons.json` |
| `chips` | | chip ids: `jq -r 'to_entries[] \| "\(.key) \(.value.name)"' data/chips.json` |
| `cell` | | starting cell, used only with a custom `map` that has an `id` |

### Unreleased LeekScript version

`// @version:5` is reserved to the farmers listed in the environment variable
`LEEKSCRIPT_UNRELEASED_FARMERS` (ids separated by commas, `1` by default).

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md), and [SECURITY.md](SECURITY.md) to report a vulnerability.

![AI analysis task](doc/compilation_task.svg)

![Fight generation task](doc/fight_task.svg)

## License

[MIT](LICENSE), see [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md) for the bundled components.
Developed by Dawyde & Pilow © 2012-2026.
