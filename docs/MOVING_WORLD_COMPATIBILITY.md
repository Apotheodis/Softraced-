# Moving-world compatibility (Sable / Valkyrien Skies)

This document tracks Softraced's optional, guarded support for moving sub-levels and ships such as **Sable** sub-levels and **Valkyrien Skies** ships.

## Current status

Implemented and offline-verified across Fabric, Forge, NeoForge, and Vitrail (pure Java core, no third-party mod dependencies, no SSBO ABI change):

- `dev.softraced.core.MovingWorldFrame` — immutable rigid-body transform (unit quaternion rotation + translation + revision + dimension ID). Provides `localToWorld`, `worldToLocal`, `localDirectionToWorld`, `worldDirectionToLocal`, double-cover-safe `rotationCosine`, and validation that rejects blank IDs, non-finite values, and zero-norm quaternions.
- `dev.softraced.core.MovingWorldTracker` — tracks active sub-levels/ships for the current dimension, suppresses sub-epsilon jitter (`1e-3` blocks, `cos >= 0.99985` / ~1°), emits deterministic `geometryDirty` / `historyInvalidated` signals on registration, translation, rotation, dimension change, unload, and clear, and transforms local `SceneState.LightRec` emitters into world space with deterministic namespace-scoped keys that avoid the four reserved handheld/glint slots (`-1`..`-4`).
- `dev.softraced.core.MovingWorldReference` — executed inside every loader's `FeatureSelfTest` to verify transform round-trips, antipodal quaternion stability, invalid-input rejection, invalidation reasons, light key stability, and dimension/unload cleanup.
- **Engine light-pool hookup (`SrEngine`):** `updateMovingWorld`, `removeMovingWorld`, `onMovingWorldDimensionChange`, `clearMovingWorlds`, `movingWorldCount`, and `movingWorldLightSnapshot` register transformed moving-world emitters into the normal light selection pool each reselect, preserving stable reservation slots across frames. Registration, movement, local-emitter shifts, removal, dimension changes, clears, and `onWorldChanged` advance `SceneState.lightEpoch` via `invalidateLightEpoch()` so direct-light ReSTIR reservoirs drop stale history; identical repeated transforms keep the epoch stable.

## Remaining adapter work (not yet implemented or in-game tested)

1. **Guarded optional mod detection & client-thread adapters:** inspect Sable and Valkyrien Skies bytecode/APIs without hard dependencies or `Class.forName` probes in Mixin plugins. Never pass live sub-level, ship, chunk, or block-state objects to worker threads.
2. **Rotated block geometry capture:** `MovingWorldFrame.worldSpaceAABB()` and `MovingWorldGeometryCapture.worldBricksCovered()` provide conservative world-space bounding boxes and brick-coordinate lists for rotated local block boxes, executed in all four loaders' `MovingWorldReference` tests. Adapters call these on the client thread when a sub-level/ship revision changes, then inject the resulting cells into `VoxelGrid` via `setKind`/`setWaterlogged`. Guarded mod adapters and in-game validation remain open.
3. **Engine light & ReSTIR GI history hookup:** `SrEngine` merges moving-world lights into the normal selection pool and `SceneState.invalidateGiHistory()` pulses `srOrigin.w` so `Softraced_restir_gi.comp` skips stale temporal/spatial GI history on registration, movement, dimension change, unload, clear, and world change. Rotated block geometry capture remains open.
4. **Compatibility & in-game validation matrix:** record exact tested loader, Minecraft, Sable, and Valkyrien Skies versions and verify static emitters, moving emitters, ship rotation, dimension travel, and ship unload in-game.
