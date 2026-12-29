# TextBorder

A world border for Paper servers, drawn entirely with text displays. A red wall that gets lighter towards the top, with squares that grow, shrink and move around on it. Players need no mods or resource pack.

- Solid: players stop at the wall without rubber-banding, and the server checks every move
- Sends out an electric ripple where someone hits it or walks into it
- Grows with an animation and a title
- Fills up to show progress towards a goal, with text floating on the wall
- Only the parts near players exist, and the border is remembered after a restart

## Install

You need Paper 26.3 and Java 25.

1. Download [TextBorder-1.0.0.jar](../../raw/main/download/TextBorder-1.0.0.jar).
2. Put it in your server's `plugins` folder and restart.
3. Stand where you want the middle and run `/smp border center`.

## Commands

| Command | What it does |
|---|---|
| `/smp border center` | Centres the border where you stand and turns it on |
| `/smp border set <size>` | Sets the width straight away |
| `/smp border grow <blocks>` | Makes the border wider, with the animation |
| `/smp border fill <percent> [goal]` | Fills the wall and shows the goal text |
| `/smp border on`, `off`, `info` | Turns it on or off, or shows its details |

## Permissions

| Permission | Default | What it does |
|---|---|---|
| `textborder.admin` | op | Use the commands |
| `textborder.bypass` | nobody | Walk through the border |

## Config

Colours, opacity, tile size, animation speed and draw distance are in `plugins/TextBorder/config.yml`. Restart the server after editing.

## Good to know

- There is one border per server, in one world.
- The code also holds back mobs, vehicles and ender pearls, and blocks building outside. Those parts have had little testing, so please open an issue if something gets through.
- A thin line can show for a moment near the corners while the wall grows.

## Build

With JDK 25 and Gradle 9: `gradle build`. The jar ends up in `build/libs`.

## License

[MIT](LICENSE)
