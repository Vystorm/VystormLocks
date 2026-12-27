## 1.12.0 — 2026-12-27

- New languages: Dutch, Polish, Indonesian, Japanese, Korean, Turkish, Vietnamese and Greek. All texts are translated, 16 languages in total. Players get the language of their Minecraft client automatically or pick one with `/language`. Vystorm Core 0.92.0 has the same languages for its own menus and the language selection.
- The tip after the first lock is shown once per player, not again in every session.
- The locks menu closes when the plugin is disabled; the console warns when the config editor or the menu entry cannot be registered.

## 1.11.0 — 2026-12-26

- Needs Vystorm Core 0.91.0 or newer.
- YAML error handling now comes from Vystorm Core: a config.yml or lock file with a typo is still left as it is and reported with line and column, and a lock file that could not be read is still copied aside before it is written again.

## 1.10.1 — 2026-12-26

- The staff history (`locks-history.log`) is written in the background: granting, revoking or transferring many containers at once no longer makes the server wait for the disk, and `/vlockadmin history` reads the log without holding up the server. Everything still queued is written on shutdown.
- `/vlockadmin` messages that were English only are now translated: the radius hint for the console, the "OK" save status and the errors when the history or the repair file cannot be read. The container count line now exists in every language.

## 1.10.0 — 2026-12-20

- The Locks menu (`/vlock`) is simpler: your own container shows its everyday settings first (who else may use it, password) and "Remove protection" last.
- New button "Place unlocked" in `/vlock`: containers you place in the next 5 minutes stay unlocked, the same as `/vlock public`. While it runs the button reads "Lock new ones" and ends it early. It shows when automatic protection is on.
- Shorter texts in the menu: the hint without a container, "Not protected.", the area-rules note and the password fields (a short placeholder, the full explanation stays in the tooltip). The way back to the main menu is now simply "Menu".
- Requires Vystorm Core 0.88.0 or newer.

## 1.9.1 — 2026-12-17

- Inside: the code is split into smaller parts by feature, the way Vystorm Core is. Commands, permissions, configs and saved data stay exactly the same.
- Requires Vystorm Core 0.88.0 or newer.

## 1.9.0 — 2026-12-16

- Runs on Folia: saving, the public placement countdown, refused clicks and destroyed containers are handled on the thread of each player or region, and the lock data can be read by several regions at once. It still runs on Paper, Purpur and Spigot as before.
- Requires Vystorm Core 0.88.0 or newer.
- Deposit-only and view-only containers: in `/vlock` (or with `/vlock access private|deposit|view`) the owner chooses what everybody else may do with a locked container. Deposit-only lets others put items in but take nothing out (a donation or mail chest); view-only lets them look inside without changing anything. The owner, chest buddies and players with the password keep full access. Switch: `access-modes.enabled`.
- Doors, trapdoors and fence gates can be locked and are locked when placed, like containers. Both halves of a door share the lock, and nobody else can break the block a locked door stands on. Iron doors are protected from breaking; redstone still opens them. Switch: `doors.enabled`, block list `doors.blocks`.
- Lock limits per rank: `lock-limits.default` (0 = no limit) and `lock-limits.ranks`, given with the permission `vystormlocks.limit.<rank>` or as a number with `vystormlocks.limit.<number>`. The highest limit a player has applies. A container placed over the limit stays unlocked with a short note. Switch: `lock-limits.enabled`.
- `/vlock info` also shows who else may open this one container and what everybody else may do.
- Hoppers next to locked containers cost less: the check no longer copies the container's block state for every moved item, and double chests are recognised from the block itself.

## 1.8.3 — 2026-12-12

- Minecraft 1.20.6 only: the Locks menu (`/vlock`) works again. Its buttons did nothing, and players could take the menu items into their own inventory.
- Minecraft 1.20.6 only: every click in any chest or inventory no longer writes an error to the console, and a container that someone has open closes again when a lock change takes away their access.

## 1.8.2 — 2026-12-12

- Transferring many locks at once (`/vlockadmin transfer`, a restore) no longer freezes the server: an edit across hundreds of map areas froze it for over 35 seconds, close to the point where Paper stops a server. The edit is now saved as one file first, and the lock files of each area are updated in the background. Several such edits in a row queue up behind each other instead of waiting. If the server stops in between, the next start finishes them in order.
- Clearer log messages when a lock file of one area is unreadable: they name the world and block range and say that all other locks keep working.

## 1.8.1 — 2026-12-10

- Everything is on by default again (with Vystorm Core 0.85.0 or newer): a new install starts with all features on, exactly as shipped, and there is no "click to set it up" line any more. Switch off what you do not want in `/vadmin features VystormLocks` or in the setup wizard (`/vadmin setup VystormLocks`), which is now optional. Noisy chat messages are off by default. A server that installed this plugin with Core 0.84.0 and never changed it gets its features switched on once when Core 0.85.0 starts; anything you chose yourself stays as it is.

## 1.8.0 — 2026-12-09

- New installs start with all gameplay features off. They switch on when you run the setup wizard: Vystorm Core shows admins a "Click to set it up" line when they join, or type `/vadmin setup VystormLocks` (from the console `/vadmin setup VystormLocks all`). Existing servers keep their current settings. The new setup offers container locks (with buddies, passwords and protection from hoppers, pistons, mobs, fire and explosions) and locking on placing; "Locks only by hand" leaves out the automatic locking.
- Requires Vystorm Core 0.84.0 or newer.

## 1.7.3

- Requires Vystorm Core again (the no-Core Lite mode was removed).

## 1.7.2 — 2026-12-06

- Locks now saves each world's 32 by 32 chunk regions separately under `parts/<world UUID>/r.<x>.<z>.yml`. Buddies and pending notices use `parts/players.yml`. Each file has an atomic snapshot, a last-good copy and a replay journal. If both copies of a region fail, containers there stay protected while other regions keep working. If player data fails, buddy access waits for repair.
- `/vlockadmin status` names damaged parts. Place the corresponding `*.repaired.yml` beside the part, then run `/vlockadmin validate` and `/vlockadmin restore`. Repair one part at a time.
- The first start imports the old `locks.yml` and its journal and keeps them in place. A downgrade reads that migration-time state. Changes made in the split store are available only to versions that support it. Back up the entire plugin data directory before downgrading.
- An empty first boot now leaves migration open. If you supply `locks.yml` while the server is stopped and before the first split-store write, its locks take effect on restart.

## 1.7.1

- Lock and buddy changes survive a restart between saves. Locks keeps a last-good copy, preserves damaged files, and reports save failures and recovery. Staff can validate and restore repaired locks in game. A broken configuration uses the last validated settings.
- Password changes revoke previous grants, and removing access closes affected inventories. Owners can opt into a short password grant across reconnects or share selected containers. Offline buddies receive a join notice and can see who shares storage with them.
- Connected copper chests share protection. Separate chests no longer interfere with placement. Sneaking players can place blocks against locked containers. Repeated placement and denial messages are quieter.
- Public placement can be enabled for five minutes. Staff can review unclaimed storage, reserve public sites, find or transfer ownership, preview material filters, and search lock history.
- Environmental protection can be overridden separately for explosions, fire, mobs, pistons and hoppers. Permitted destruction removes obsolete locks. Locked hoppers can push into their public output.
- The tutorial follows the active settings and refreshes on reload. Command hints use the viewer’s language.

## 1.7.0

- Locks now shows when area rules allow a saved lock to be opened or broken. Opening Locks from the main menu keeps the selected container through password prompts and buddy selection.
- Removing a lock asks for confirmation and warns that its password will be lost. Using `/vlock password` opens a password field. Text entered there is literal, including `clear`.
- Use `/chestbuddy` for buddy controls and `/chestbuddy list` for chat. The chest menu pages through all buddies, and adding a buddy from the player menu asks before sharing every locked container.
- Both Locks menus offer a way back to the main menu. Tutorials and access messages point to the available controls, and buddy name suggestions exclude yourself and current buddies.

- Added standalone Lite mode for automatic container locking when Vystorm Core is missing or older than 0.65.0. Both modes use the same saved locks.

## 1.6.0 — 2026-11-29

- With Vystorm Core 0.74.0 or newer and Vystorm Protect, the **Plugins** section of Protect's area menu lets you turn off three features independently in each area. You can let players open or break locked containers, leave newly placed containers unlocked, or let explosions, hoppers, pistons, withers and fire affect locked containers.
- Without these area rules, protection works as before. Vystorm Locks still runs with Core 0.65.0 or newer.

## 1.5.1 — 2026-11-29

- Fixed: a locked container that a big edit removed (for example a `//set` or `//replace` over more than 512 blocks in Vystorm Build, or any plugin that writes blocks through Vystorm Core's block writer) left its lock behind in `locks.yml`. A chest placed on that spot later was then locked to the old owner. Locks now listens to Vystorm Core's "blocks edited" message: when the edit removed the container (or turned it into another kind of block), its lock is deleted, and when one half of a locked double chest was removed the lock moves to the remaining half, as it does when a player breaks it. A container that is still there after the edit keeps its lock. Only the locks of the edited chunk are checked, and no chunk is loaded for it.
- An undo of such an edit brings the container back but does not bring its lock back: the container is unprotected until its owner locks it again (`/vlock on`) or places it anew.
- This needs Vystorm Core 0.69.0 or newer. The plugin itself still runs with Vystorm Core 0.65.0 or newer; with an older Core bulk edits are not watched, as before.
- New for plugin developers: other plugins can ask whether a block is protected and by whom through the Bukkit services manager (`LocksService`, see the README). Nothing changes for players.
- `locks.yml` and `config.yml` are unchanged.

## 1.5.0 — 2026-11-27

- New menu: plain `/vlock` (or `/lock`) now opens it, and it is listed in Core's main menu `/vmenu`. It shows the container you look at (owner, whether it has a password) with buttons to protect it, remove the protection, set or remove a password, or enter the password of someone else's container, and your chest buddies with a remove button each and "Add buddy". Nobody has to type `/chestbuddy add NAME` or `/vlock password WORD` any more; the buttons run the same code, with the same limits and messages.
- "Add buddy" opens Vystorm Core's player picker (online, nearby, recent and search) on Core 0.71.0 or newer. With an older Core it asks for the name in a text window. The menu works as a Vystorm Screen and as a chest menu (Spigot, Paper 1.20.6, screens off); in the chest a buddy is removed with a second click.
- Core's player menu (sneak and right-click a player) has a new entry to add that player as chest buddy or remove them again.
- The info line that plain `/vlock` showed before is now `/vlock info` (it was already there). Where no menu can open, plain `/vlock` still shows the info line. All commands stay as they were.
- Still runs with Vystorm Core 0.65.0 or newer. `locks.yml` and `config.yml` are unchanged.

## 1.4.0 — 2026-11-22

- New ranking `locks:containers`: the players with the most protected containers. Vystorm Boards shows it on a board with `{type: top, source: "locks:containers", rows: 10}`, and the same values are placeholders, for example `%vystorm_locks_top_containers_1_name%` and `%vystorm_locks_rank_containers%`. It counts the locks that `locks.yml` already holds, so players who are offline are listed from the first start. It shows names and counts only, never where a container stands.
- The ranking needs Vystorm Core 0.67.0 or newer, and Vystorm Boards 1.21.0 or newer to show it on a board. The plugin itself still runs with Vystorm Core 0.65.0 or newer; with an older Core it offers no ranking and everything else works as before.
- New switch `rankings.enabled`, on by default and listed in `/vadmin features` as "Rankings" in seven languages. Off, or with `locks.enabled` off, the ranking is not offered; the change applies at once without a restart.
- The file format of `locks.yml` is unchanged.

## 1.3.2 — 2026-11-20

- Placing or breaking a container no longer writes the whole `locks.yml` again on the server thread. Changes are collected and written together at most every 5 seconds by a background thread, so large storage rooms and hopper sorters no longer cost a short stall with every block placed.
- A normal server stop writes every change. After a crash, at most the changes of the last 5 seconds are lost: containers placed in that time are unprotected again and can be locked with `/vlock on`.
- The file format is unchanged, so 1.3.1 reads the file as before.

## 1.3.1 — 2026-11-20

- A damaged `locks.yml` no longer loses the locks: a file with a YAML syntax error is no longer replaced by a nearly empty file. The console names the line and column of the error; the file stays as it is until a lock or buddy changes, and is then first copied to `locks.yml.broken-<date>` (named in the console), so the saved locks can be recovered. While the file is broken its locks are not loaded, so fix it and restart.
- Reloading `config.yml` through `/vadmin` with a YAML syntax error keeps the last working settings instead of falling back to the defaults; the console names the line and column. The file is never changed.
- `/vadmin features` shows every switch of the plugin with a readable name in the admin's language, for example "Automatic protection" and "Wither and mob protection", instead of a name built from the config key such as "Auto protect". The names exist in all seven languages.
- A command that needs `locks.enabled` now names the switch in full: "This needs “Container protection” (locks.enabled), which is switched off on this server."
- README: names the platforms the plugin was tested on (Paper and Purpur 26.2, Paper 1.20.6, Spigot 26.2) instead of saying that no Spigot start was recorded.

## 1.3.0 — 2026-11-18

- Requires Vystorm Core 0.65.0 or newer. Update Core before you update this plugin.
- Every feature can be switched off on its own, now really every one. All switches are on by default, so a server that updates keeps working as before; the new keys are added to your existing `config.yml` with their comments. Each switch is listed in Core's `/vadmin features` with a one-line description in seven languages and applies at once, without a restart (only `tutorial.enabled` needs one).
  - The whole plugin: `locks.enabled`. Off: no container is protected and `/vlock` and `/chestbuddy` are switched off; every lock stays saved and protects again when it is back on.
  - New switches: `piston-protection.enabled`, `wither-protection.enabled` (withers and other mobs that change blocks), `fire-protection.enabled`, `manual-locks.enabled` (`/vlock`, `/vlock on`, `/vlock off`), `tutorial.enabled` (needs a restart). Before, pistons, withers and fire were always blocked.
  - The five switches of 1.1.0 keep their names: `auto-protect`, `chest-buddies`, `passwords`, `hopper-protection`, `explosion-protection`.
- A switched-off feature answers one shared message, "This feature is switched off on this server.", and its commands are hidden from help and tab completion. A command whose own switch is on while `locks.enabled` is off names that switch.
- Tab completion and help follow a switch at once, without registering the command again.
- Placeholders: the plugin registers its values with Vystorm Core under the namespace `locks`: containers the player protected, the player's chest buddies and all protected blocks on the server. Examples: `%vystorm_locks_locks_count%` (the player's protected containers) and `{locks:locks_total}`. `/vadmin placeholders locks` lists them. A value of a switched-off feature is empty.
- README: Java 21 named, pistons, withers and fire listed, and the Spigot claim replaced by what the build checks.

## 1.2.0 — 2026-11-17

- Requires Vystorm Core 0.64.0 or newer. Update Core before you update this plugin.
- The order in which Vystorm plugins react to the same event is now set in one place, Vystorm Core (`event-order` in Core's `config.yml`). The container protection (opening, breaking, pistons, fire, explosions and hoppers) now denies before other plugins act.
- Lighter on the server: the `protect` material patterns are prepared once when the config is loaded, and only chests are checked for a double-chest partner.
- License: GPL-3.0 from this version. Earlier versions stay under the MIT License.

## 1.1.0 — 2026-11-16

- **Every feature can be switched off on its own:** new switches `chest-buddies` and `passwords` next to `auto-protect`, `hopper-protection` and `explosion-protection`. With a feature off its commands say so and it gives no access; saved buddy lists and passwords stay.
- The config is in Core's editor now (`/vadmin config VystormLocks`), and with Core 0.60.0 the five switches are in `/vadmin features`. Changes apply at once, without a restart.
- Core's update check knows the SpigotMC page of this plugin.

## 1.0.0 — 2026-11-15

- First version: automatic protection of placed containers, chest buddies (`/chestbuddy`), passwords (`/vlock password`, `/vlock unlock`), hopper and explosion protection, 7 languages, tutorial.
