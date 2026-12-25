# Contributing to Softraced

Thank you for helping improve Softraced. By participating you agree to follow the [Code of Conduct](CODE_OF_CONDUCT.md). Report security issues privately as described in [SECURITY.md](SECURITY.md).

## Before changing code

- Keep the loader-specific adapters separate from the shared core implementation.
- Mirror core behavior consistently across `fabric/src/main/java/dev/softraced/core`, `forge/src/main/java/dev/softraced/core`, `neoforge/src/main/java/dev/softraced/core`, and `vitrail/src/main/java/dev/softraced/core`.
- When pack shaders change, keep the canonical `pack/shaders/` and every loader `packkit/` directory in sync.
- Do not describe a shader or loader build as compatible until it has been tested in the target Minecraft version and GPU environment.
- Keep configuration, shader layouts, and documentation synchronized.
- Follow [.editorconfig](.editorconfig): UTF-8, LF line endings, 4-space indentation for Java, GLSL, and Python, 2-space for JSON, YAML, TOML, and Markdown.

## Development setup

Install the JDK required by the target you are building, and use the loader's pinned Gradle wrapper:

| Target | Command directory | JDK | Gradle wrapper |
| --- | --- | --- | --- |
| Forge 1.20.1 | `forge/` | 17 | 8.8 |
| NeoForge 1.21.1 | `neoforge/` | 21 | 9.9.0 |
| NeoForge 26.1.2 (`-Ptarget2612=true`) | `neoforge/` | 25 | 9.9.0 |
| Fabric 1.21.11 (`-Ptarget12111=true`) | `fabric/` | 25 runtime, bytecode 21 | 9.9.0 |
| Fabric 26.3 | `fabric/` | 25 | 9.9.0 |
| Fabric 26.4.1 (`-Ptarget2641=true`) | `fabric/` | 25 | 9.9.0 |
| Fabric 26.2 + Vitrail | `vitrail/` | 25 | 9.9.0 |
| Fabric 26.2 + Iris (`-Ptarget262=true`) | `fabric/` | 25 | 9.9.0 |

```sh
cd forge    && ./gradlew clean selfTest build
cd neoforge && ./gradlew clean selfTest build
cd neoforge && ./gradlew clean selfTest build -Ptarget2612=true
cd fabric   && ./gradlew clean selfTest build -Ptarget12111=true
cd fabric   && ./gradlew clean selfTest build
cd fabric   && ./gradlew clean selfTest build -Ptarget2641=true
cd vitrail  && ./gradlew clean selfTest build
cd fabric   && ./gradlew clean selfTest build -Ptarget262=true
```

The self-test suites validate voxel tracing, packed-buffer layouts, shape rasterization, configuration parsing, light selection, `.vox` handling, and ReSTIR math. They do not substitute for Minecraft, GPU, Iris, Oculus, Vitrail, or shader-driver testing.

Compile-only Iris and Mod Menu dependencies are read from `fabric/libs/` and `vitrail/libs/`; those local jars are not committed.

## Shader validation

From the repository root:

```sh
python3 scripts/validate_shader_manifest_dispatch.py
python3 scripts/validate_shaderpack_bindings.py
python3 scripts/validate_shaders.py
```

`validate_shaders.py` compiles the active Softraced compute shaders with `glslangValidator`. Passing validation catches syntax and declaration errors; it is not driver or in-game proof.

## Python test suite

```sh
python3 -m unittest discover -s scripts -p 'test_*.py'
```

Some Compatibility Engine tests use shaderpack fixtures stored in the repository or locally and skip when a fixture is absent.

## Documentation checks

```sh
python3 scripts/check_markdown_links.py
```

This checks every relative Markdown link, image, and anchor in tracked `.md` files and fails on broken links.

## Headless Minecraft verification gate

A loader, shader, or runtime change is not complete until the affected targets have been launched in a headless Minecraft client (Xvfb + Mesa llvmpipe is acceptable for runtime proof) and the log shows:

- client exit code `0`
- Softraced initialization and dirty-section hook activation
- `Softraced SSBO upload submitted (7 buffers, ...)` when a Softraced-enabled pack is active
- no mixin application errors, shader compile/link errors, or `GL_INVALID_OPERATION` errors

Headless runtime proof is not visual-quality or hardware-performance proof. State clearly what remains untested on physical desktop or mobile GPUs.

## Merge request workflow

- Branch from the latest `main` and keep each merge request focused.
- When several merge requests are developed in parallel, partition them by non-overlapping file scopes so they merge independently without conflicts.
- Use the default merge request template and complete its checklist.
- Include:
  - a concise description of the behavior changed
  - the loader and Minecraft version(s) affected
  - validation commands run and their results
  - known untested areas
  - documentation updates (`CHANGELOG.md`, `README.md`, `ROADMAP.md`, `docs/`) for user-visible settings or requirements

## Issue reports

Use the bug report, feature request, or shaderpack compatibility issue templates so reports include the loader, versions, renderer, shader pack, and `latest.log` needed to reproduce them.
