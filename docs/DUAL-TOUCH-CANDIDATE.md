# Dual-panel touch candidate, January 1

## User acceptance
- As viewed from the inner screen: moving a finger physically right/up moves the cursor right/up. Native rear horizontal coordinates reverse in that viewpoint. Default 0 degrees, internal X flip, Y unchanged. Actual physical direction still needs calibration on the device.
- Inner and rear contacts coexist, regardless of order; releasing one leaves the other active. Do not claim that all apps interpret multi-touch identically. App/system gesture policy can still intercept gestures.
- Independent markers, no input-blocking overlay, responsive sliding. Preserve existing fold session permissions and lifecycle. No system-wide input grab is enabled in this candidate.
- Match Watching Dot glass design: light, conventional dark, OLED; retain animation and existing device controls.

## Evidence
- On the user's MIX Flip 2: inner Synaptics (port147, 1224x2912), rear Goodix (port148, 1208x1392); separate 10-slot evdev devices. Current installed 2.4.50 session stopped; overlay permission denied.
- Shizuku shell can open both evdev nodes and /dev/uinput; a native probe read EVIOCGVERSION and slot count; uinput version 5, UI_DEV_SETUP succeeded. Probe did not acquire/grab devices, register a virtual device or inject any events; temporary executable removed by trap.
- The current relay injects rear MotionEvents on the default display using the rear InputReader device ID. Android can arbitrate front and rear as separate streams. This is not true unified multi-touch.
- DualTouchStream models a unified stream and preserves tracking-ID namespace, gesture downTime, independent contact releases and up to 32 pointers. Java standalone test exercises front-first, rear-first, four contacts, movement and cancellation. It is intentionally not wired to the old relay because duplicate native input must first be safely eliminated.
- TouchIndicatorController reconnects drawing to explicit relay/session lifecycle; separate, coalesced Binder reader; no polling when inactive; overlay hidden on lock, suspension, cleanup, or permission loss. No raw input recording.
- UI/TypeScript checks passed; initially local Android build failed on Metro junction, corrected using actual shared dependency path; JS bundling passed. Offline native build then blocked by missing React Android and Hermes release AARs. Do not claim installed or released.

## Remaining engineering and validation
1. Build release with missing dependencies when resources allow. Use same signing identity as installed app; never force reinstall/uninstall to bypass signature mismatch. Preserve source and user data.
2. Prototype a unified evdev/uinput transport in a separate explicit diagnostic session. First test virtual device registration without injection or grabbing. Validate mapping to inner display. The user must have a reliable independent recovery/stop path before any real exclusive acquisition; use finite watchdog, release on close/fold/lock/timeout/service death, allow no input capture prior to explicit session start. Do not enable global input grabbing on the currently used phone without a bounded interactive test. Store no actual touch histories.
3. Integrate real dual stream only after validated transport; test physical front drag + rear down/move/release, then reverse order and four contacts on a neutral test screen, then a normal scrollable UI; measure latency and drops. Switch to old safe mode on unsupported hardware or disable with explicit error. Release session before reporting.
