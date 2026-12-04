# PQVault

Read `PQVault_Android_PQC_Bootstrap.md`, README and docs/THREAT_MODEL.md before
changing security behavior. This is an unaudited prototype; synthetic data only.
Do not log passwords/keys or introduce unknown/experimental crypto fallback.
Preserve pinned dependency versions, bounded parsers and authenticated metadata.
Run `bash scripts/check.sh` and relevant Android build checks for changed code.

This Linux is Arch Linux ARM under proot in Oma Launcher. Before phone/launcher
work or environment troubleshooting read `~/.config/omalauncher/AGENTS.md`.
No systemd/Docker/kernel/binfmt setup is assumed. Build instructions are in
docs/DEVELOPMENT.md; do not replace ARM system libraries with x86 binaries.

## CodeGraph

When `.codegraph/` exists, use CodeGraph before grep/find or file reads to
understand or locate code. Use MCP `codegraph_explore` with projectPath, or
`codegraph explore "symbol names or question"`. For current line-numbered source
name the symbol or file. After edits run `codegraph sync`; verify with
`codegraph status`. Do not index a clone without the user's authorization.
