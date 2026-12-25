## Summary

<!-- What changes and why. -->

## Scope

- Loaders / Minecraft versions affected:
- Files / directories touched (keep parallel MRs on non-overlapping file scopes):

## Verification

- [ ] Gradle `clean selfTest build` passes for every affected loader target
- [ ] `python3 scripts/validate_shader_manifest_dispatch.py`
- [ ] `python3 scripts/validate_shaderpack_bindings.py`
- [ ] `python3 scripts/validate_shaders.py`
- [ ] `python3 -m unittest discover -s scripts -p 'test_*.py'`
- [ ] `python3 scripts/check_markdown_links.py` reports 0 broken links
- [ ] Headless Minecraft runtime verification for affected targets (exit 0, hooks active, 7-SSBO upload, no mixin / shader / GL errors)
- [ ] Packkit shaders synced across loader modules when pack shaders changed

## Documentation

- [ ] `CHANGELOG.md` updated
- [ ] `README.md` / `ROADMAP.md` / `docs/` updated for user-visible changes
- [ ] Untested areas stated explicitly (for example physical GPU visual or performance checks)

## Related issues
