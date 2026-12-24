# Bug report: Sparkle Repair toggle appears ineffective

**Status:** Reported symptom; root cause not yet established.

## Summary

The Sparkle Repair control appears to have no observable effect. Switching it ON or OFF while receiving live video does not visibly change the picture.

This report records the observed behavior. It does not assert that the UI/native connection is broken; that must be verified at runtime.

## Expected behavior

- ON enables sparkle/click detection and repair in the active native video-processing path.
- OFF disables that processing path.
- Changing the setting during an active watch takes effect without restarting the app. If a retune or stream restart is required, the UI should communicate that requirement.
- With repeatable footage containing repairable sparkle events, enabled and disabled output should differ in the pixels that are actually repaired.

## Actual behavior

- The user reports no visible change when switching the Sparkle Repair control.
- No runtime trace currently establishes whether the active decoder receives the new setting, whether candidates are detected, or whether the repair stage modifies pixels.

## Relevant implementation path to verify

The intended control path runs from the Picture UI and persisted setting through `MainActivity.applyPicture()`, the engine/JNI option transfer, and the native front end/demodulator/decoder. Static presence of this path is not proof that the active decoder receives and applies a live update.

Related changes:
- [PR #29 — Sparkle Repair implementation](https://github.com/Piroman1200/fpvDROID/pull/29)
- [PR #30 — Sparkle Repair detection/false-positive tightening](https://github.com/Piroman1200/fpvDROID/pull/30)

## Reproduction

1. Start receiving an analog video signal with visible sparkle artifacts.
2. Open the Picture settings.
3. Toggle Sparkle Repair OFF, then ON (or vice versa) while reception remains active.
4. Observe whether the picture changes. For a reliable comparison, use the same recorded IQ/video input for both states.

**Environment not yet recorded:** device, Android version, app commit/build, video standard, RF conditions, and a sample capture.

## Investigation plan

Add bounded, low-overhead diagnostic counters or trace points for:

- the ON/OFF value received by the active native decoder;
- envelope/sparkle candidates detected;
- candidates accepted and rejected by phase validation;
- rows receiving repair masks;
- pixels actually modified.

Replay the same input with the feature enabled and disabled. Verify the setting at the active processing stage and determine whether a live toggle is supported or a retune is needed.

## Acceptance criteria

- [ ] Verify the effective setting at the active native processing stage for both ON and OFF.
- [ ] Confirm a live toggle takes effect, or document and expose any required retune/restart.
- [ ] Add a repeatable test showing synthetic repairable events are modified when enabled and left untouched when disabled.
- [ ] Diagnostics distinguish no candidates, rejected candidates, generated masks, and actual pixel modifications.
- [ ] Instrumentation is bounded and adds no material overhead during normal reception.
- [ ] Validate the fix on a real Android device with recorded before/after evidence; keep hardware validation separate from host-side tests.