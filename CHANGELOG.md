# Changelog

## 1.0.3

- "Open in IntelliJ" now uses the shared `/open-in-ide/exchange` endpoint (falls back to `/api/intellij-open/exchange` on older panels).

## 1.0.2

- Fixed: servers no longer show up twice in the "Open Pelican Server" dialog.

## 1.0.1

- Fixed: the server console no longer stays disconnected after its token expires (`token expired` / `jwt error`).
- Tool window icon is now visible in light themes (separate light and dark variants).
- Added a plugin icon for the Marketplace and the Plugins dialog.

## 1.0.0

- Initial release: server power controls, live console, remote file browser and editor,
  "Pelican Deploy" run configuration, and "Open in IntelliJ" links from the panel.
