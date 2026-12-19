# Server Enhanced Mod

A NeoForge server-side mod for Minecraft 1.21 and 1.21.1, designed for internal use. It provides utility features to enhance server administration and monitoring.

## Features

### Prometheus Metrics Exporter
Exposes server metrics via an HTTP endpoint (`/metrics`) in Prometheus format for monitoring and alerting.

- Configurable port (default: `9225`, set to `0` to disable)
- Zero external dependencies — uses plain Java sockets

### Player Death Notification
Sends a webhook notification (HTTP POST with JSON body) when a player dies, including the death message.

- Configurable URL and auth header

### Location Cache
In-game command system (`/location`) for saving, retrieving, and removing named coordinates — useful for quickly sharing points of interest among players.

## Configuration

On Minecraft 1.21.1, edit `config/serverenhancedmod-server.toml` in the server directory.

```toml
[living-death-notification]
url = ""
auth = ""

[prometheus]
port = 9225
```

## Use with mcmod

Add this entry under `mods` in the **modpack's** `packspec.json`. The example
assumes a multi-target release tagged `v1.0.4`. Use the exact tag of a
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
Publish one matching runtime JAR per loader and Minecraft version as a
GitHub Release asset. For NeoForge 1.21.1 the pattern above matches
`serverenhancedmod-neoforge-1.21.1-1.0.4.jar`. The `{tag}` placeholder
would include the leading `v`, so the pattern uses `*` for the mod version.
The separate `git` source reads a root `packspec.json` on `main` or
`master` to import a group of mods. This JAR repository needs no such file.

## Build and release

Use JDK 21. For a local build, pass the mod version **without** `v`.

```sh
./gradlew build -Pminecraft_version=1.21.1 -Pmod_version=1.0.4
```

### Publish from GitHub Actions

Open **Actions → Release → Run workflow** and select `main`.

- To choose an exact version, enter **`v1.0.4`** in **version**. Include
  the leading `v`. This value overrides **bump** and must exceed the highest
  existing stable `vX.Y.Z` tag.
- To increment automatically, leave **version** blank and select **bump**.
  From `v1.2.3`, `patch` (default) gives `v1.2.4`, `minor` gives `v1.3.0`
  and `major` gives `v2.0.0`.

Click **Run workflow**. Actions builds both Minecraft targets in parallel
using the numeric version. After verifying every JAR, it creates the tag
at the selected commit and publishes a GitHub Release with the JARs and
GitHub-generated release notes. No manual tagging or Gradle edits are
needed. Pushing a tag alone does not publish a release.

| Field | Example |
| --- | --- |
| Git tag, GitHub Release tag and mcmod `source.tag` | `v1.0.4` |
| Gradle `mod_version` and embedded NeoForge mod version | `1.0.4` |
| Minecraft 1.21 asset | `serverenhancedmod-neoforge-1.21-1.0.4.jar` |
| Minecraft 1.21.1 asset | `serverenhancedmod-neoforge-1.21.1-1.0.4.jar` |

The default local Minecraft target is 1.21. For a new target, add its
NeoForge version in `gradle.properties` and its Minecraft version in
`.github/workflows/build.yml`. Each JAR declares its exact target.
