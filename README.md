# CoreProtect 25.2

A server plugin for **Minecraft Java 26.3 and 26.4** (Paper, Spigot, Bukkit, Folia).

See who placed or broke a block, and undo griefing.

## Install

1. Download [CoreProtect-25.2.jar](https://github.com/gosho569/CoreProtect-Minecraft-Java/releases/download/v25.2/CoreProtect-25.2.jar).
2. Put it in your server's `plugins` folder.
3. Restart the server.

## Commands

| Command | What it does |
|---|---|
| `/co i` | Click a block to see who changed it |
| `/co rollback u:Steve t:2h r:20` | Undo what Steve did in the last 2 hours, within 20 blocks |
| `/co restore u:Steve t:2h r:20` | Bring those changes back |

## Source code

The Java code is in [`src`](src). It was restored from `CoreProtect-25.2.jar`, so the original comments are missing. The original source is at [PlayPro/CoreProtect](https://github.com/PlayPro/CoreProtect/tree/2d06095101a196a7a866235cc667891de104daaa).

---

Made by [PlayPro](https://github.com/PlayPro/CoreProtect), [Artistic License 2.0](LICENSE). This is not the official repo.
