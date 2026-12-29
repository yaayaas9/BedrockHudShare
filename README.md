# Bedrock HUD Share

A small library for Geyser HUD mods on Fabric. Bedrock resource packs only remember the newest message a server sends, so several HUDs would blank each other. This puts all of them, and Geyser's cooldown bar, into one shared message.

You don't need to install it. It comes inside Bedrock Minimap, Bedrock Armor HUD, Bedrock FPS HUD, Bedrock Cords HUD and AppleSkin for Geyser.

## Commands

- `/turnall` turns all of these HUDs on or off together

## Build

Needs Java 25. Put a Geyser-Fabric jar into `libs`, then run `./gradlew build`. The mod ends up in `build/libs`.

## License

[GPL 3.0](LICENSE). See [NOTICE](NOTICE) for what it doesn't cover.
