# Water transport

This document describes the water-like fluid transport path currently implemented in Softraced.

## Geometry and capture

- Loader adapters query native fluid-state height when available. The generic `WorldView` fallback derives height from `height`, `amount`, or `level` state properties and stacked same-fluid cells.
- Fluid heights are captured into immutable column snapshots on the world thread; worker-side tracing does not query live Minecraft world state.
- The per-voxel surface height is quantized to 4 bits (1/15-block increments) in the upper nibble of the existing 16-bit voxel ID. The low 12 bits remain the palette ID, so the palette/SSBO ABI is unchanged.
- Each fluid voxel reconstructs four bilinear top-surface corners from the quantized heights of adjacent same-fluid voxels. A same-fluid voxel above forces the shared corner to full height; high-level cells also preserve a full corner. This produces continuous approximate flow slopes without adding a buffer or changing the SSBO ABI.
- Waterlogged fluid height is captured in immutable snapshots, but is not currently injected into the voxel grid or traced. The old path reused the block's shared palette entry for fluid absorption, corrupting the material colour of dry states of the same block type; the unsafe injection was removed. Shape-compatible fluid metadata and tracer integration remain open.

## Optical transport

- The palette alpha channel uses a negative sentinel for fluid voxels. The RGB channels store wavelength-dependent Beer-Lambert absorption coefficients derived from the fluid's linear map colour.
- Transmission integrates the actual distance traveled below the local fluid surface: `T = exp(-sigma * distance)`. A ray above a partial-height fluid surface receives no fluid absorption.
- Air/fluid interfaces use unpolarized dielectric Fresnel reflectance with the shaderpack's `WATER_REFRACT_IOR` setting. It defaults to 1.33 in the bundled pack; integrations without that option fall back to 1.333. Entry and exit losses are applied independently.
- Snell refraction is used for the transmitted GI branch. Total internal reflection is handled explicitly.
- GI water transport is bounded to four fluid interfaces. Reflected branches are single-bounce; this is not a caustics or multi-bounce fluid solver.
- ReSTIR GI stores initialized source-side outgoing radiance and keeps receiver visibility/transmittance out of reusable reservoir payloads. Fresh GI samples may start a water path: the combined water/opaque tracer finds the first interface, the path radiance reuses that interface instead of tracing it twice, and the resulting sample is tagged with a reserved non-reusable metadata marker. Non-reusable water samples are excluded from temporal, spatial, and disocclusion reuse and from new reservoir payloads; a selected fresh water sample also skips destination visibility because its bounded path radiance already includes interface and absorption attenuation. Reusable reservoir paths remain straight-line; water-specific reusable endpoints require a receiver-independent estimator and correct Jacobian/weighting, so they remain future work.

## Current limitations

- Fluid source heights remain quantized to 1/15 block; bilinear corner averaging therefore approximates native fluid geometry rather than reproducing arbitrary custom meshes exactly. Animated waves, per-vertex flow vectors, and sub-voxel fluid meshes are not represented.
- Non-lava modded fluid states use the same `WATER_REFRACT_IOR`; waterlogged embedded fluid is not currently traced. Per-fluid IOR and absorption overrides are not yet configurable.
- Waterlogged blocks preserve solid collision geometry, but their embedded fluid is not separately stored or traced.
- Runtime validation in Minecraft, including MobileGL and MobileGlues, remains separate from CI and has not been certified by this code change.

## Regression coverage

The offline loader-profile tests cover state-derived and native fluid heights, snapshot preservation, per-voxel height packing, wavelength-dependent absorption, partial-height paths, normal and oblique Fresnel losses, total internal reflection, Snell refraction, sloped-corner reconstruction, bilinear ray/surface intersections, exact-surface entry/exit, packed-buffer parity, transparency modes, waterlogged slab geometry, combined water/opaque traversal ordering, and non-reusable GI water metadata/reuse rejection.
