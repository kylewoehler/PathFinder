# SpeedRunner

SpeedRunner is a client-side Fabric mod for Minecraft Java Edition 1.16.1. Give it a destination and it takes over player movement, sprinting, jumping, and swimming as needed to get there.

It uses A* pathfinding and simulates Minecraft movement using your position, velocity, and terrain. That lets it plan fast routes and time jumps and other inputs precisely.

## Installation

1. Set up Minecraft 1.16.1 with Fabric Loader 0.16.7 or newer.
2. Build the mod with `./gradlew build` on macOS or Linux, or `.\gradlew.bat build` in Windows PowerShell. Use JDK 17 or 21 for the build.
3. Copy the SpeedRunner JAR from `build/libs/` into your Minecraft `mods` folder and launch the Fabric profile.

## Usage

Enter `/speedrun goto <x> <y> <z>` in chat. Use whole-number block coordinates for where you want your feet to end up, such as `/speedrun goto 100 64 -50`.

- `/speedrun status` shows whether the mod is planning, running, or idle.
- `/speedrun stop` cancels navigation. Moving manually also cancels it.

## Project goal

The long-term goal is a fully autonomous Minecraft speedrunning bot that can beat the game from a fresh world.
