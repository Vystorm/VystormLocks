# Vystorm Locks

Free container protection for Paper 1.20.6–26.x, Java 21 or newer (the build compiles it against the Paper 1.20.6 API). Tested on Paper and Purpur 26.2, Paper 1.20.6 and Spigot 26.2. It needs [Vystorm Core](https://www.spigotmc.org/resources/vystorm-core.139848/) 0.91.0 or newer (free).

- **Automatic protection:** chests, barrels, shulker boxes, furnaces, hoppers, dispensers, droppers and brewing stands you place are protected right away. Double chests share the protection.
- **Chest buddies:** Open the buddy controls with `/chestbuddy`. `/chestbuddy add NAME`, `remove NAME` and `list` manage friends who may open all your protected containers.
- **Passwords:** Open the password field with `/vlock password`, or remove a password with `/vlock password clear`. `/vlock password WORD` puts a password on a container. Others use `/vlock unlock WORD` for the session. The owner can use `/vlock remember MINUTES` to allow a grant lasting up to 60 minutes across reconnects. Zero restores session-only access. Only a salted hash is stored.
- **Menu (1.5.0):** `/vlock` (or `/lock`, also in `/vmenu`) opens a menu with the container you look at (protect, remove, set or enter a password) and your chest buddies (remove, "Add buddy" through Vystorm Core's player picker on Core 0.71.0 or newer, else a name prompt). Works as a Vystorm Screen and as a chest menu. Sneak and right-click a player for "Add as chest buddy".
- **Manage protection:** `/vlock info` shows the owner, `/vlock on` protects a container by hand, and `/vlock off` asks before removing the lock and its password.
- **Deposit-only and view-only:** `/vlock access private|deposit|view` (or the button in `/vlock`) decides what everybody without full access may do with a locked container: nothing, put items in only, or look inside only.
- **Doors:** doors, trapdoors and fence gates (`doors.blocks`) are locked when placed; both halves of a door share the lock, and the block under a locked door cannot be broken by others.
- **Lock limits:** `lock-limits.default` (0 = no limit) and `lock-limits.ranks`; permission `vystormlocks.limit.<rank>` or `vystormlocks.limit.<number>`, the highest applies.
- **No loopholes:** strangers cannot break protected containers, hoppers cannot pull items out (unless they belong to the same owner), and explosions, pistons, withers and fire do not get them either.
- **Permissions:** `vystormlocks.use` (default true) and `vystormlocks.bypass` (op).
- **Languages:** 16 languages (English, German, French, Spanish, Italian, Brazilian Portuguese, Russian, Simplified Chinese, Dutch, Polish, Indonesian, Japanese, Korean, Turkish, Vietnamese and Greek) through the Vystorm Core language system, with a tutorial in `/vmenu`.

Settings are in `config.yml`: `protect` (block list, `*` wildcards), `max-buddies` and the switches.

## Switches

Every feature has an on/off switch, all on by default, listed in Core's `/vadmin features` with a one-line description. They apply at once. A switched-off feature answers "This feature is switched off on this server." and its placeholders are empty; locks, passwords and buddy lists stay saved.

- `locks.enabled`: the container protection itself (off: nothing is protected, `/vlock` and `/chestbuddy` are off).
- `auto-protect`, `manual-locks.enabled` (`/vlock`, `/vlock on`, `/vlock off`), `chest-buddies`, `passwords`.
- `hopper-protection`, `explosion-protection`, `piston-protection.enabled`, `wither-protection.enabled`, `fire-protection.enabled`.
- `doors.enabled`, `access-modes.enabled`, `lock-limits.enabled`.
- `tutorial.enabled`.
- `rankings.enabled`: the ranking `locks:containers` (needs Vystorm Core 0.67.0 or newer).

## Area flags

With Vystorm Core 0.74.0 or newer and Vystorm Protect, open **Plugins** in Protect's area menu to set these flags for an area.

- `container-locks` controls whether a lock stops a player from opening or breaking the container or joining another chest to it.
- `auto-lock` controls whether placing a container automatically locks it for the player.
- `lock-world-protection` controls whether locked containers resist explosions, pistons, withers, fire and hopper extraction.

The server-wide switches still apply. Without area rules, locks work as before.

## Placeholders

Namespace `locks`, listed by `/vadmin placeholders locks`: `%vystorm_locks_locks_count%` (containers the player protected), `%vystorm_locks_buddies_count%` and `%vystorm_locks_locks_total%`. Short form in Vystorm texts: `{locks:locks_count}`.

## Rankings (1.4.0)

With Vystorm Core 0.67.0 or newer the plugin offers one ranking: `locks:containers`, protected containers per player (offline players included, no locations). Vystorm Boards 1.21.0 or newer shows it on a board; put a text element above it as heading:

```yaml
elements:
  - {type: text, text: "<gold>Most protected containers", x: 16, y: 12, size: 22}
  - {type: top, source: "locks:containers", x: 16, y: 48, width: 480, rows: 10, highlight: true}
```

| Placeholder | Value |
| --- | --- |
| `%vystorm_locks_top_containers_<n>_name%` | Name on place n (1 to 100), empty if nobody holds it |
| `%vystorm_locks_top_containers_<n>_value%` | Containers on place n, formatted in the viewer's language (`_raw` for the plain number) |
| `%vystorm_locks_rank_containers%` | The viewer's place, `-` if none |
| `%vystorm_locks_value_containers%` | The viewer's containers, `-` if none |

Short form in Vystorm texts: `{locks:top_containers:1:name}`, `{locks:rank_containers}`. `/vadmin placeholders rankings` lists the ranking. Switch: `rankings.enabled`. With an older Core the plugin offers no ranking and works as before.

## For other plugins (1.5.1)

Ask Locks through the Bukkit services manager; the answer is null while Locks is not running. Server thread only; a double chest answers for both halves.

```java
LocksService locks = Bukkit.getServicesManager().load(at.esoren.vystormlocks.api.LocksService.class);
if (locks != null && locks.isLocked(block)) { Optional<UUID> owner = locks.owner(block); }
```

Bulk edits that write blocks without a break event (Vystorm Build over 512 cells, anything using Vystorm Core's block writer, Core 0.69.0 or newer) are watched through Core's `BlocksEditedEvent`: a lock whose container the edit removed is deleted (a double chest hands it to the remaining half). Undoing the edit does not bring the lock back.

## Build
`./gradlew build -PvystormCoreJar=/path/to/Vystorm_Core.jar`

## License

Copyright (c) 2026 Esoren / Vystorm

Versions after 1.1.0 are licensed under the GNU General Public License v3.0 (GPL-3.0), see [LICENSE](LICENSE).
Version 1.1.0 and earlier were released under the MIT License ([LICENSE-MIT-until-1.1.0.txt](LICENSE-MIT-until-1.1.0.txt)) and stay available under those terms.

### Storage and access controls

- Use `/vlock public` to place public containers for five minutes. Run it again to end early. Disconnecting ends the mode.
- Use `/vlock select` while looking at each owned container, then `/vlock grant PLAYER` or `/vlock revoke PLAYER`. Selecting a container twice removes it from the selection. The buddy switch governs these grants. Global buddy and password access still apply independently.
- `/vlockadmin review` lists unclaimed storage in the loaded chunks around you. Look at a container and use `/vlockadmin assign OWNER` or `/vlockadmin reserve`. Reserving a public site again releases it.
- `/vlockadmin find OWNER [RADIUS]` previews ownership. `/vlockadmin transfer OWNER SUCCESSOR [RADIUS]` transfers the matching locks together and preserves passwords. Owners can be specified by UUID. The optional radius is measured in blocks around the staff player. The preview shows the total and the first 50 locations.
- `/vlockadmin materials [PATTERNS]` previews comma-separated material patterns and counts saved locks outside the list. Unloaded locations are counted separately. Disable `listed-only.enabled` to keep enforcing saved locks after removing materials from `protect`.
- `/vlockadmin` shows storage status. `/vlockadmin history [TERM]` shows the last 50 matching entries from the current and previous 1 MiB history files. These commands require `vystormlocks.admin` (operators by default).
- Use `/vlockadmin status` to find a damaged part and its expected repair filename. Put the repaired YAML beside that part, then run `/vlockadmin validate` and `/vlockadmin restore`. A region repair replaces that region’s locks and public reservations. A player-file repair replaces buddies and pending notices.
- To replace the entire healthy database, supply `locks.repaired.yml` as before. The command saves the previous state in `locks.before-restore.yml`. Back up the entire `parts/` directory, including its journals, along with the retained legacy files. Stop the server or use a consistent filesystem snapshot for the backup.
- Area overrides for individual effects inherit `lock-world-protection` until explicitly set. Inspect a hopper with `/vlock info` to see its configured output and whether Locks permits the push.

## Support

Questions, bug reports and update news: [Vystorm Discord](https://discord.gg/U9DK6Huv7z)
