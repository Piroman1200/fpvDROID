# Bug report: Sparkle Repair toggle appears ineffective

**Status:** Investigating — synthetic host testing points to an overly strict sparkle-candidate duration threshold. The proposed threshold change is not yet validated against real footage or on Android.

## Summary

The Sparkle Repair control appears to have no observable effect. Switching it ON or OFF while receiving live video does not visibly change the picture.

The current investigation indicates that the control path is live and the detector is the more likely failure point: the detector's minimum carrier-power dip duration is currently three samples, which rejects almost all short noise-induced dips in the tested synthetic signals.

## Expected behavior

- ON enables sparkle/click detection and repair in the active native video-processing path.
- OFF disables that processing path.
- Changing the setting during an active watch takes effect without restarting the app. The current API contract specifies live updates; no retune should be required.
- With repeatable footage containing repairable sparkle events, enabled and disabled output should differ in the pixels that are actually repaired.
- Detection should improve visible sparkle without repairing legitimate fine detail or masking genuine RF fades.

## Actual behavior

- The user reports no visible change when switching the Sparkle Repair control.
- The setting is forwarded through the UI/engine/JNI/radio path and is intended to be read live by the active watch.
- Synthetic host testing found that the current detector threshold, `kMinDip = 3`, makes candidate acceptance extremely rare at the tested carrier-to-noise ratios.

## Relevant implementation path

The setting travels from the Picture UI and `MainActivity.applyPicture()`, through the engine/JNI option transfer, to `Radio::set_picture`. The radio stores `PictureOpts` atomically, and `AnalogWatch` retains a reference so picture settings can change while the watch is active.

The remaining runtime check is downstream: verify that `analog_watch.cpp` (`decode_loop`) and the native sparkle detector/repair stage read `sparkle_repair` live and gate the repair per row, rather than capturing the value only during construction.

The detector threshold under investigation is `kMinDip` in `native/dsp/demodulator.cpp`.

Related changes:
- [PR #29 — Sparkle Repair implementation](https://github.com/Piroman1200/fpvDROID/pull/29)
- [PR #30 — Reduce Sparkle Repair false positives](https://github.com/Piroman1200/fpvDROID/pull/30)

## Synthetic host investigation

The following results were reported from synthetic signals on a PC. They are not measurements from an Android device or real RF footage.

With the current `kMinDip = 3`, the detector requires a carrier-power dip lasting at least three samples (150 ns) before checking for a phase slip. In the tested signals, noise-induced dips were almost always shorter:

| Carrier-to-noise | Dips found | Lasting ≥3 samples | Marked for repair |
| --- | ---: | ---: | ---: |
| 11 dB | 7,313 | 1 | 0 |
| 9 dB | 63,631 | 1 | 0 |
| 7 dB | 256,990 | 46 | 2 |
| 5 dB | 224,418 | 685 | 48 |

A synthetic flat-grey/noise pixel comparison at 5 dB reported the following bright/dark speckle pixel fractions:

| Configuration | Notch | Comb |
| --- | ---: | ---: |
| Repair off | 0.0129% | 0.0141% |
| `kMinDip = 3` (current) | 0.0123% | 0.0135% |
| `kMinDip = 2` | 0.0071% | 0.0086% |
| `kMinDip = 1` | 0.0020% | 0.0037% |

These results suggest that reducing `kMinDip` to 1 may make the detector effective while retaining the existing phase-slip check. They do not establish that the change preserves fine image detail: the test image was flat grey with white noise and did not model textured scenes or real RF fades.

## Reproduction

1. Start receiving an analog video signal with visible sparkle artifacts.
2. Open the Picture settings.
3. Toggle Sparkle Repair OFF, then ON (or vice versa) while reception remains active.
4. Observe whether the picture changes. For a reliable comparison, use the same recorded IQ/video input for both states.
5. For host-side detector testing, replay noisy IQ through the complete demodulator and pixel-output path; do not inject repair marks by hand.

**Environment for the original device report remains incomplete:** device, Android version, app commit/build, video standard, RF conditions, and a sample capture have not been recorded.

## Investigation and follow-up plan

- Verify that the effective `sparkle_repair` value is observed at the row-processing stage and is not captured stale.
- Change `kMinDip` from 3 to 1 in a separate implementation PR, retaining the phase-slip validation.
- Add an end-to-end regression that feeds realistic noisy IQ through detection, phase validation, repair-mask generation and final pixel output. It must demonstrate that enabled repair modifies eligible events and disabled repair leaves the same input untouched.
- Include textured test patterns and legitimate fine detail, not only flat grey noise. Check false repairs and ensure genuine RF fades are not interpreted as sparkle.
- Keep counters bounded and distinguish the effective ON/OFF value, candidate dips, phase-check accept/reject counts, generated masks and pixels actually modified.
- Compare identical real footage/IQ with repair OFF and ON, specifically checking for lost fine detail and false repairs.
- Validate on a real Android device after the host-side regression passes.

## Acceptance criteria

- [x] Verify that the UI setting is forwarded through the live engine/JNI/radio control path.
- [ ] Verify the effective setting at the active row-processing stage for both ON and OFF.
- [ ] Confirm the detector responds to realistic noisy IQ through the complete pixel-output path.
- [ ] Evaluate `kMinDip = 1` while retaining phase-slip validation.
- [ ] Add regression coverage for enabled/disabled output, textured detail, false repairs and genuine fades.
- [ ] Diagnostics distinguish no candidates, rejected candidates, generated masks and actual pixel modifications.
- [ ] Compare real footage for sparkle reduction versus loss of fine detail.
- [ ] Validate the fix on a real Android device with recorded before/after evidence; keep hardware validation separate from host-side tests.

## Scope and validation boundary

This PR remains a bug report and investigation record only. It does not change decoder behavior. The synthetic measurements above are preliminary host-side evidence; the existing test suite has not yet been run against a `kMinDip = 1` implementation, and no real-footage or Android-device validation is claimed. Implement the threshold change and end-to-end tests in a separate focused fix PR.
