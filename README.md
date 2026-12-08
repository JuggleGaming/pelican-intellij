# Pelican Panel Integration for IntelliJ (unofficial)

Work with game servers on a [Pelican Panel](https://pelican.dev) directly from IntelliJ-based IDEs.
This plugin is not affiliated with or endorsed by the Pelican project.

## Features

- **Power controls:** start, restart, stop and kill servers
- **Live console** with command input and history, CPU/RAM status
- **Remote files:** browse, open, edit, upload (also via drag & drop), rename, delete and download server files
- **Pelican Deploy run configuration:** upload a build artifact (e.g. your plugin JAR) and restart the server
  or send a console command in one click; add a Gradle/Maven task under *Before launch* to build first
- **"Open in IntelliJ"** button in the panel's file manager (requires the `intellij-open` panel plugin),
  which signs in automatically and opens the file or folder in the IDE

## Getting started

1. Install the plugin and open the **Pelican** tool window (bottom bar) or **Tools → Open Pelican Server…**.
2. Add your panel: enter its URL and a client API key (panel → *Profile → API Keys*, starts with `pacc_`).
   Alternatively click **Open in IntelliJ** in the panel, which creates a key for you.
3. Pick a server.

Panels and keys are managed under **Settings → Tools → Pelican Panel**. API keys are stored in the IDE's password safe.

### Editing server files

Opened files are cached locally and uploaded when you save. By default, only an explicit save
(⌘S / Ctrl+S) uploads; the IDE's auto-save skips server files. If a file was changed on the server
in the meantime, you are asked whether to overwrite it or compare the versions first.

## Requirements

- IntelliJ-based IDE, build 263 (2026.3) or newer
- A Pelican Panel reachable over HTTPS (plain HTTP is only allowed for `localhost`)

## Building

```sh
./gradlew buildPlugin   # plugin ZIP in build/distributions
./gradlew runIde        # start a sandbox IDE with the plugin
```

## License

Copyright (C) 2026 JuggleGaming

This program is free software: you can redistribute it and/or modify it under the terms of the
[GNU Affero General Public License](LICENSE) as published by the Free Software Foundation,
either version 3 of the License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
See the GNU Affero General Public License for more details.

The server icon is from [Tabler Icons](https://tabler.io/icons) (MIT License).
