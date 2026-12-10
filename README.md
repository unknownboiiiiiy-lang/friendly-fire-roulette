# Friendly Fire Roulette (Fabric mod, Minecraft 26.3)

Every few minutes each player gets a new random chaos rule. Fully **server-side**, so it works in
**singleplayer, LAN and on dedicated servers**. On a dedicated server your friends join with plain
vanilla clients. In singleplayer/LAN only the host needs the mod.

Targets Minecraft **26.3** (Java 25, Fabric Loader 0.19.5, Fabric API 0.161.0+26.3, Mojang mappings).

## Get the jar without installing anything

1. Create a GitHub repo and upload everything in this folder (keep the `.github` and `gradle` folders).
2. Open the repo's **Actions** tab, pick **Build mod**, click **Run workflow** (it also runs on every push).
3. When it finishes, open the run and download the **FriendlyFireRoulette-Fabric** artifact.
   Unzip it and use `friendly-fire-roulette-1.0.0.jar`.

Local build instead: install JDK 25, then `./gradlew build` (jar ends up in `build/libs/`).

## Install

- **Dedicated server:** Fabric Loader + Fabric API for 26.3, then the jar into `mods/`.
- **Singleplayer / LAN:** install Fabric + Fabric API in your launcher, jar into `mods/`.
  Friends joining your LAN world don't need the mod.
- Then run `/roulette start`.

## Commands

| Command | What it does |
|---|---|
| `/roulette start` / `stop` / `skip` | Control pacing |
| `/roulette timer 180s` | Change the interval (`180`, `5m`, `2m30s` also work) |
| `/roulette set <rule> [player]` | Force a rule, handy for retakes |
| `/roulette status` | Who has what, time left |
| `/roulette reload` | Reload the config file |

**Who can use them** is set by `command-access` in the config:
`auto` (default) = operators on a dedicated server, everybody in singleplayer/LAN (no cheats needed);
`ops` = operators only; `everyone`.

## Config: `config/friendly-fire-roulette.json`

Same toggles, weights and per-rule options as the old `config.yml`. Created on first start; any
missing option is added automatically. Edit, then `/roulette reload`. A broken file is reported in
chat and the previous settings are kept.

## Bugs fixed in the port

1. **Block Tax** no longer wipes the victim's invulnerability frames: damage is applied without
   resetting or granting i-frames, so existing mob/lava i-frames stay exactly as they were.
2. **Anti-Gravity** fall immunity (when `no-fall-damage` is on) ends the moment the launched player
   touches the ground or water, not after a flat 15 seconds.
3. **Hot Potato** no longer loses a second on the tick it's handed out: 20s really is 20s.

## Behaviour notes (Fabric has no equivalent of some Bukkit events)

- **Anti-Gravity** detects crouching by checking each tick, so it triggers the tick you start crouching.
- **Block Tax** hooks block placement with one small mixin (`BlockItemMixin`).
- **Vampiric** "no natural regen" undoes small unexplained health gains (food regen). Golden apples,
  potions, Regeneration and rule heals still work. You may see a one-tick heart flicker.
- **Glass Cannon** cancels a hit and re-deals it at the multiplied damage.
- **Swap Places** swaps with players in the same dimension.
- **Shared Health** food-regen gains are divided between members so the pool refills at normal speed.

## If the build fails after a Minecraft/Fabric update

All vanilla calls whose names change between versions live in
`src/main/java/com/friendlyfire/roulette/McCompat.java`. Fix there first.
Versions are in `gradle.properties` (see https://fabricmc.net/develop/).
