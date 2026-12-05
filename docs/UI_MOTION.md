# UI motion

The 0.6.3 UI uses the existing pinned Compose animation APIs; no new
library, dependency upgrade or animation preference is added.

- Unlocked screen/filter changes: a 220 ms eased fade-in with 12 dp of upward
  movement. Only the current screen layer is animated; there is no outgoing
  screen snapshot or overlapping editor/password composition.
- Lists: stable, separate entry/group keys, smooth item placement and 160 ms
  insertion fades. Removed rows do not fade out.
- Toolbar: the back action expands/shrinks as navigation changes.
- Row/icon actions: subtle 120 ms press feedback inside unchanged clickable
  bounds. Existing Material buttons, menus, radios and switches retain their
  native interaction feedback and accessibility behavior.
- Icon changes: 160 ms crossfades of icon IDs only, never whole vault state.
- Dialogs: the same short entrance; dismissal removes content immediately.
- Changing labels and generator content resize over 160 ms; only dimensions
  animate, not previous text/password values.
- Theme changes: all 36 pinned Material color roles interpolate together over
  220 ms, without replacing the screen or resetting editor state.

Layer animation values are read in `graphicsLayer`, so motion does not recompose
the vault list on every frame. Android's duration scale is honored, including
zero-duration/reduced-motion settings. No staggered delays, looping decoration
or animation-controlled business logic is introduced.

Locking, background composition disposal, password masking and generated-buffer
cleanup remain immediate. Secret strings/bytes are not animation targets.
JVM tests cover eased progress, no overshoot, disabled motion and theme endpoints;
instrumentation regression tests freeze time and check lock/hide before an
entrance animation can finish, preserved editor drafts and unchanged touch
targets/immediate callbacks. Device execution and frame-time profiling must
still validate perceived smoothness on real hardware.

## Verification — 2026-12-06

- `bash scripts/check.sh`: fmt, Clippy, 67 Rust tests and actual host JNI smoke passed.
- 51 debug + 51 release JVM tests passed, including the three new motion tests.
- Four new UI regressions compiled with debug instrumentation; they were not
  executed because no Android device was connected.
- Debug/release lint passed without errors. Existing pinned-version notices and
  the two accepted brand-vector warnings remain.
- All five optimized APKs passed the 13 JNI/10 wipe-path contracts, ABI/ELF checks,
  damaged-DEX self-tests, signature verification and 16 KiB ZIP alignment.
- Initial motion-worktree Sonar: zero open findings; its gate failed solely on
  missing imported new-code coverage. The final 0.6.3 gate passes against that
  already-analyzed worktree (two new version-metadata lines). Coverage remains
  unimported, and no gate requirements were changed.
- Logs and local APK hashes: `.artifacts/motion/`.

Animations are included in the 0.6.3 APKs. The original 0.6.2 release assets remain unchanged.
Release hashes and checks: [APK_0.6.3_VERIFICATION.md](APK_0.6.3_VERIFICATION.md).
