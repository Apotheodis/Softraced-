## Shader pack

| Item | Value |
| --- | --- |
| Pack name and version | |
| Download source | |
| Euphoria Patches / EuphoriaPatcher version (if used) | |
| Shader pipeline and version (Iris / Oculus / Vitrail) | |
| Loader, loader version, Minecraft version | |
| Renderer mod and version | |
| GPU / driver / launcher | |

## Adaptation

Commands you ran, for example:

```sh
python3 scripts/softraced_compat_engine.py analyze Pack.zip
python3 scripts/softraced_compat_engine.py adapt Pack.zip --output Pack-Softraced.zip
python3 scripts/softraced_compat_engine.py validate Pack-Softraced.zip --idempotency-check
```

## Adapter report

<!-- Paste the analyze/adapt/validate JSON output: detected family, SSBO collisions, relocations, warnings. -->

## Result

- [ ] Adapted pack loads
- [ ] No GLSL compile/link errors
- [ ] `Softraced shaderpack integration detected.` appears in `latest.log`
- [ ] `Softraced SSBO upload submitted (7 buffers, ...)` appears in `latest.log`
- [ ] Softraced lighting visibly active (physical GPU)

## Logs and screenshots

<!-- Attach latest.log and, if possible, screenshots. -->
