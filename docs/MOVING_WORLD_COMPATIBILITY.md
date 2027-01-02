# Moving-world compatibility (Sable / Valkyrien Skies)

This document tracks the loader-independent foundation and future optional support for moving sub-levels and ships such as **Sable** sub-levels and **Valkyrien Skies** ships. No Sable or Valkyrien Skies runtime adapter currently detects ships or captures their geometry, so this is not yet an in-game compatibility feature.

## Current status

Implemented and offline-verified across Fabric, Forge, NeoForge, and Vitrail (pure Java core, no third-party mod dependencies, no SSBO ABI change):

- `dev.softraced.core.MovingWorldFrame` — immutable rigid-body transform (unit quaternion rotation + translation + revision + dimension ID). Provides `localToWorld`, `worldToLocal`, `localDirectionToWorld`, `worldDirectionToLocal`, double-cover-safe `rotationCosine`, and validation that rejects blank IDs, non-finite values, and zero-norm quaternions.
- `dev.softraced.core.MovingWorldTracker` — tracks active sub-levels/ships for the current dimension, suppresses sub-epsilon jitter (`1e-3` blocks, `cos >= 0.99985` / ~1°), emits deterministic `geometryDirty` / `historyInvalidated` signals on registration, translation, rotation, dimension change, unload, and clear, and transforms local `SceneState.LightRec` emitters into world space with deterministic namespace-scoped keys that avoid the four reserved handheld/glint slots (`-1`..`-4`).
- `dev.softraced.core.MovingWorldReference` — executed inside every loader's `FeatureSelfTest` to verify transform round-trips, antipodal quaternion stability, invalid-input rejection, invalidation reasons, light key stability, and dimension/unload cleanup.
- **Engine light-pool hookup (`SrEngine`):** `updateMovingWorld`, `removeMovingWorld`, `onMovingWorldDimensionChange`, `clearMovingWorlds`, `movingWorldCount`, and `movingWorldLightSnapshot` register transformed moving-world emitters into the normal light selection pool each reselect, preserving stable reservation slots across frames. Registration, movement, local-emitter shifts, removal, dimension changes, clears, and `onWorldChanged` advance `SceneState.lightEpoch` via `invalidateLightEpoch()` so direct-light ReSTIR reservoirs drop stale history; identical repeated transforms keep the epoch stable.

These APIs only run when called by a future adapter. Accepted movement currently invalidates global direct-light and ReSTIR GI history; wiring a continuously moving ship without motion-compensated or region-local history handling can cause visible temporal noise.

## Remaining adapter work (not yet implemented or in-game tested)

1. **Guarded optional mod detection & client-thread adapters:** inspect Sable and Valkyrien Skies bytecode/APIs without hard dependencies or `Class.forName` probes in Mixin plugins. Never pass live sub-level, ship, chunk, or block-state objects to worker threads.
2. **Rotated block geometry capture:** `MovingWorldFrame.worldSpaceAABB()` and `MovingWorldGeometryCapture.worldBricksCovered()` are tested geometry-bound/brick-overlap helpers only; they do not capture block states or mutate `VoxelGrid`. A guarded client-thread adapter must read ship geometry, transform it, and update the grid when a sub-level/ship revision changes.
3. **Adapter hookup and temporal handling:** no runtime adapter currently calls the engine APIs. Once adapters exist, connect light and geometry updates on the client thread and replace global history resets on continuous movement with motion-compensated or region-local invalidation to avoid temporal noise.
4. **Compatibility & in-game validation matrix:** record exact tested loader, Minecraft, Sable, and Valkyrien Skies versions and verify static emitters, moving emitters, ship rotation, dimension travel, and ship unload in-game.
