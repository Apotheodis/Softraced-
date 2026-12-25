# Security Policy

## Supported versions

| Version | Supported |
| --- | --- |
| 0.10.4 (current `main`) | Yes |
| Older snapshots | No — please reproduce on current `main` |

## Reporting a vulnerability

Please do **not** open a public issue for security problems.

1. Open a **confidential issue** on the GitLab project: <https://gitlab.com/leonardo.devrkart/softraced/-/issues/new> and tick *This issue is confidential*.
2. If you cannot open a confidential issue, contact the maintainer, Leonardo González Torres, through the GitLab profile <https://gitlab.com/leonardo.devrkart>.

Include the affected loader and Minecraft version, the Softraced version or commit, reproduction steps, and the impact. You should receive an acknowledgement after the report is reviewed. Please allow time for a fix before any public disclosure.

## Scope

In scope:

- The Softraced mod code for every loader target
- The bundled shader pack under `pack/`
- Repository tooling under `scripts/`, including shaderpack archive handling (for example path traversal or unsafe extraction from untrusted archives)
- CI configuration

Out of scope:

- Vulnerabilities in Minecraft, loaders, Iris, Oculus, Sodium, Embeddium, Vitrail, Euphoria Patches, or third-party shader packs; report those to their maintainers
- Crashes caused only by unsupported configurations, unless they lead to a security impact

## Handling shaderpack archives

Only adapt shaderpack archives from sources you trust, and review adapted output before sharing it.
