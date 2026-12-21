# Server Enhanced Mod

A NeoForge server-side mod for Minecraft 1.21.1, designed for internal use. It provides utility features to enhance server administration and monitoring.

## Features

### Prometheus Metrics Exporter
Exposes server metrics via an HTTP endpoint (`/metrics`) in Prometheus format for monitoring and alerting.

### Online Player API
Serves `GET /players` with the current online player
count and account names. A successful response looks like
`{"count":2,"players":["Alice","Bob"]}`. An empty server returns
`{"count":0,"players":[]}`. The endpoint returns HTTP 503 when the server
cannot provide a snapshot.

### Player Death Notification
Sends a webhook notification (HTTP POST with JSON body) when a player dies, including the death message.

- Configurable URL and auth header

### Location Cache
In-game command system (`/location`) for saving, retrieving, and removing named coordinates — useful for quickly sharing points of interest among players.

### Task Board

Open `http://<server>:9225/tasks` on your LAN to create and edit tasks and groups, assign players, change progress, or send reminders. The page and its unauthenticated management API use the configured HTTP port.

In game, `/task` and `/task list` show a tree of groups, main tasks, and subtasks in vanilla chat. Click a group to open its tree or click a task number to open its details. `/task mine` shows your assigned tasks in the same tree, with parent tasks kept for context. Use the open, done, and all filters or the page links in chat. Players can see all tasks and update tasks assigned to them. Management commands require OP level 2 and also work in the server console.

Chat rows use `[ ]` for to-do and `[x]` for completed. Long titles are shortened in the tree. A shared task shows its first assignee and the number of additional assignees. The task details show the full title and assignee list.

```text
/task group create Base construction
/task create North gate
/task group move 1 1
/task subtask 1 Build the west wall
/task assign 2 @Alex @Steve
/task assign 2 @a[team=builders] Alex
/task unassign 2 @Steve
/task list done
/task remind task 2
/task remind player @Alex
```

- Groups organize main tasks. Use `/task group rename <group id> <title>` to rename a group and `/task group ungroup <task id>` to move a task out of its group.
- Finish a task with no subtasks using `/task done <id>`. Any assignee can finish a shared task. Administrators can reopen it with `/task reopen <id>`. A task with subtasks becomes complete when its last unfinished subtask is done. If its last subtask is deleted, the main task returns to the to-do state.
- Use `/task rename <id> <title>` and `/task describe <id> set <description>` to edit a task. Delete with `/task delete <id>`, or use `/task delete <id> recursive` to include its subtasks. To include all tasks when deleting a group, use `/task group delete <group id> recursive`.
- `assign` adds assignees and deduplicates by player UUID. Plain names and `@names` can match known offline players. Vanilla selectors match online players. `/task unassign <id>` with no targets clears the assignee list.
- Online players receive a private message when they are assigned to or removed from a task. Players with open assignments receive a private summary on login. Administrators can also send an immediate reminder by task or by player. Blue text in these messages opens task details or the task list. Tasks and groups persist in the world save across a server restart.

## Configuration

On Minecraft 1.21.1, edit `config/serverenhancedmod-server.toml` in the server directory.
The shared HTTP listener uses the existing `prometheus.port` setting for metrics, the online-player API, and the task board.
It defaults to `9225`. Set it to `0` to disable the listener.

```toml
[living-death-notification]
url = ""
auth = ""

[prometheus]
port = 9225
```

## Use with mcmod

Add this entry under `mods` in the **modpack's** `packspec.json`. The example
assumes a release tagged `v1.0.4`. Use the exact tag of a
published release. The server also needs Kotlin for Forge 5.10 or newer.

```json
{
  "server-enhanced-mod": {
    "name": "Server Enhanced Mod",
    "scope": "server",
    "loader": ["neoforge"],
    "source": {
      "type": "github-release",
      "repo": "orangeboyChen/mc-server-enhanced-mod",
      "tag": "v1.0.4",
      "assetPattern": "serverenhancedmod-{loader}-{mcVersion}-*.jar"
    }
  }
}
```

For the existing **v1.0.3** release, use `"tag": "v1.0.3"` and
`"assetPattern": "serverenhancedmod-*.jar"`. That release has one JAR
built for Minecraft 1.21. Its filename cannot select a Minecraft version.

Run these commands from the modpack directory after choosing a release.

```sh
mcmod validate
mcmod lock
mcmod build --target server
```

The `github-release` source requires `repo`, `tag` and `assetPattern`.
Each release provides one runtime JAR. For NeoForge 1.21.1 the pattern
above matches
`serverenhancedmod-neoforge-1.21.1-1.0.4.jar`. The `{tag}` placeholder
would include the leading `v`, so the pattern uses `*` for the mod version.
The separate `git` source reads a root `packspec.json` on `main` or
`master` to import a group of mods. This JAR repository needs no such file.

## Build and release

Local builds, CI and releases use the same Minecraft and NeoForge versions
from `gradle.properties`. To upgrade, update `minecraft_version`, `neo_version`
and the matching `parchment_mappings_version`, then verify the mod against
the new API.

Use JDK 21 and the Bun version pinned in `package.json`. Gradle uses Bun to install dependencies, run the TypeScript checks, and bundle the task board into the JAR. The headless Minecraft client tests also run as TypeScript on Bun. For a local build, pass the mod version **without** `v`.

```sh
./gradlew build -Pmod_version=1.0.4
```

### Publish from GitHub Actions

Open **Actions → Release → Run workflow** and select `main`.

- To choose an exact version, enter **`v1.0.4`** in **version**. Include
  the leading `v`. This value overrides **bump** and must exceed the highest
  existing stable `vX.Y.Z` tag.
- To increment automatically, leave **version** blank and select **bump**.
  From `v1.2.3`, `patch` (default) gives `v1.2.4`, `minor` gives `v1.3.0`
  and `major` gives `v2.0.0`.

Click **Run workflow**. Actions builds one JAR for the configured Minecraft
version, checks the embedded mod and platform versions, then publishes
the tag and GitHub Release with that JAR and GitHub-generated notes.
Pushing a tag alone does not publish a release.

| Field | Example |
| --- | --- |
| Git tag, GitHub Release tag and mcmod `source.tag` | `v1.0.4` |
| Gradle `mod_version` and embedded NeoForge mod version | `1.0.4` |
| Minecraft 1.21.1 asset | `serverenhancedmod-neoforge-1.21.1-1.0.4.jar` |
