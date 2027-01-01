# Immersive Portals

A Minecraft mod for Fabric (26.4.1) that makes nether portals and end portals see-through.
You can look through a portal, reach and interact through it, and walk through it without a loading screen — the client loads both sides at once and keeps them in sync.

![immptl.png](https://i.loli.net/2021/09/30/chHMG45dsnZNqep.png)

## What this fork does differently

The vanilla end stuff is immersive here too:

- The end return portal on the obsidian platform turns into a real portal you can see through. Going back lands you at your own respawn point (your bed if one is set, world spawn otherwise). Mobs and other non-players land at world spawn.
- Drop into an end portal and you drift down slowly instead of plummeting — no fall damage, and it stops the moment you land. Falling straight through a portal into another one won't hurt you either.
- End gateways come in linked pairs you can see through both ways, instead of a blind teleport to open ground. Going through doesn't bounce you straight back.
- Nether portals here are quiet. The hiss is gone.

Travel has been smoothed out in a few other spots:

- Ender pearls thrown through a portal teleport you seamlessly — including into another dimension. No respawn screen, no world reload. Same for cross-dimension `/tp`.
- Mobs behave properly around portals. Hit one through a portal and it knows it was you and chases you back through. Hostile mobs can spot you through a portal, animals come to food you're holding through one, and you can feed them through it.
- Leads work through portals too. A leashed mob follows you through upright portals the same way it does through floor ones, instead of waiting on the other side.
- Sounds carry through portals, and you can break blocks on the other side.

## What's not in here

This fork is trimmed down to the portals themselves:

- No custom portal wand, command stick, or helper blocks — those were cut.
- No NeoForge build. Fabric only.
- No gravity-changing portals, and no extra library mods to download. DimLib and Cloth Config are built into the mod now, so Fabric API is the only thing required next to it.
- Portals still render through portals, and the usual Sodium / Iris / Voxy / Distant Horizons compatibility work from upstream is kept.

## Building

Needs Java 25.

```
./gradlew :fabric:runClient
```

That launches a dev client. For a jar:

```
./gradlew :fabric:build
```

The jar lands in `fabric/build/libs/`.

## API

The mod exposes an API for managing see-through portals, adding dimensions dynamically, syncing remote chunks to the client, and rendering the world into a GUI. See the in-game wiki (Mod Menu → Immersive Portals → Wiki) or the [wiki pages in this repo](src/main/resources/assets/immersive_portals/wiki/en_us/index.md).

## Links

- [Issues](https://github.com/Zhen-ran/immersive-portals/issues)
- [Original mod on Modrinth](https://modrinth.com/mod/immersive-portals-updated)
- [qouteall's site](https://qouteall.fun/immptl/)
- [Discord](https://discord.gg/BZxgURK)

## Credits

Original mod by [qouteall](https://github.com/qouteall). This fork is based on the 6.4.2 / MC 26.4.1 release of [Immersive Portals: Updated](https://github.com/DigitalWolf1313/ImmersivePortalsMod-Updated) by DigitalWolf1313 and contributors.

- [Acuadragon100](https://github.com/Acuadragon100) for the Valkyrien Skies crash fix and checking code.
- [Mikulasz12](https://github.com/Mikulasz12) for the Sodium 8.12 version of MixinSodiumViewport.
- [r2smith141](https://github.com/r2smith141) for Sable compatibility code and the cross-dim sub-level tracking mixin.

Licensed under Apache-2.0. See [LICENSE](LICENSE).
