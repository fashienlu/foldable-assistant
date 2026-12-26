# 2.4.47 — adaptive phone controls and per-tab scrolling

2026-12-27 (UTC+08:00)

- Keep all three primary tabs at the bottom. Stack each icon above its label when width or font scale requires it. Restore the scroll position independently on each tab.
- Use compact refresh and close icons with accessible names and 48 dp targets. Keep screen control actions explicit.
- TypeScript and nine Jest checks passed. A same-signature upgrade from 130 preserved the install timestamp, permission records and native screen library. Verified the app entry, three tabs, light and dark modes, system appearance and scroll restoration on an independent Android display in portrait and landscape.
- The device remained open. Physical folding, outer-screen input, privileged session behavior and FPS were not tested. No public APK is included.

# 2.4.46 — fixed bottom navigation and selection palette

Date: 2026-12-26 (UTC+08:00).

- Primary navigation remains at the bottom across screen sizes; the three tabs are 主页, 屏幕, 触控. Wider layouts may use two content columns while retaining the same navigation identity.
- Windows blue `#0078D4` is reserved for selection; selected labels and icons are white, with grayscale ordinary surfaces and separate semantic status colors. See [current design specification](FRONTEND-DESIGN.md) and [palette](COLORS.md).
- Same-signature in-place installation and frontend verification on a private test device completed; existing application data, permissions and core implementation were retained. This does not establish physical folding, external touch relay, physical service activation, or measured frame rate. No public APK release.

# 2.4.42 — native frontend redesign and acceptance

Date: 2026-12-25 (UTC+08:00).

- Native React Native presentation: AMOLED black and visible surface hierarchy, warm neutral accents, outlined controls, a three-mode appearance preference (system/light/dark), adaptive layout, anchored navigation and native picker. Animation respects the system reduce-motion setting.
- Remains the standalone physical folding-screen assistant. No new permissions, backend, WebView, JavaScript dependency or Rust-engine change. The native package registers only an appearance preference module; the physical screen module and existing action contracts are retained.
- Clean Linux CI: type check and two Jest suites / five synthetic tests passed. The exact NDK 28.2.13676358, Android SDK and Rust/JNI build passed, followed by a successful unsigned Android Gradle build, package/version/ABI/payload and signature-absence verification. CI run 51727839176. A dedicated delivery run 51728671457 built and verified the unsigned package again; the private temporary delivery artifact was subsequently removed. No signed APK or signing material was stored here.
- Same-signature in-place upgrade to 2.4.42 (version code 126) was completed at 14:55. Package version, binary correspondence, existing app data and permissions were verified after the upgrade. The pre-upgrade screen service was disconnected with existing Shizuku authorization; this state was preserved.
- Real on-device independent display checks passed: the actual frontend opened, light and AMOLED dark appearance switched visibly, system appearance was restored, scrolling and quick navigation to screen and diagnostic sections worked, and refresh retained the expected status. The independent display was released.
- Not measured or exercised: physical folding and unfolding, actual outer-screen touch relay, connection or activation of the physical screen service, actual fold-session operations and frame rate. Independent display checks and unit tests are not proof of physical hardware functionality.
- Prior installation was 2.4.39 (code 123); 2.4.40/41 were later candidates. No public release made. CI is now manual-only, with explicit free-compute confirmation; optional unsigned artifact retention is opt-in and limited to one day.
