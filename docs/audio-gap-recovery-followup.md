# Audio dropout recovery follow-up

This document tracks the corrective work following merged PR #46 (`d7e38dd`). The original `AudioGapFiller` is a playback-side, amplitude-triggered PCM loop; it cannot observe missing producer time, IQ stalls or samples discarded by the native live queue. Its loop can also repeat speech-like content and introduce artefacts.

## Scope

### Implemented in this follow-up
- Add a 2 ms consecutive-bad qualification before native carrier squelch closes. This rejects isolated discriminator impulses while retaining a short response to sustained carrier loss.
- Add a native regression test for an isolated IQ impulse while a valid carrier is present.
- Compact active settings-page text and vertical row padding when the page exceeds the available card height. The title/detail text bottoms out at 12 sp / 10 sp; controls retain their original dimensions and touch targets. Existing vertical scrolling handles any remaining overflow.

### Remaining audio work
1. Carry carrier state and discontinuity metadata alongside PCM. Distinguish carrier mute, producer underrun, queue overflow/stale trim, and explicit IQ gaps. Do not infer carrier state from PCM amplitude.
2. Handle empty-queue playback underruns explicitly; `count == 0` currently bypasses `AudioGapFiller.process()`.
3. Correct short-gap delay-line recovery without replaying stale PCM. Keep short stream holes distinct from retunes and long discontinuities.
4. Evaluate sticky subcarrier lock and controlled rescanning after sustained loss; do not disable legitimate 6.0/6.5 MHz reacquisition.
5. Replace the arbitrary 120 ms loop with bounded concealment only after reliable loss metadata exists. Use a monotonic episode deadline that noise cannot reset, contiguous history, a decaying concealment signal, and a smooth transition to comfort noise or silence. Keep synthetic concealment out of DVR recordings.
6. Measure audio-on/off impact on the demodulation thread and video delivery. Compare audio disabled, audio enabled with fill disabled, and audio enabled with fill enabled on the Galaxy Tab S8+.

## Native squelch behavior

The demodulator previously closed immediately when a burst, excessive envelope spread, or low estimated carrier level was detected. Reopening already required 20 ms of qualification. The new close qualification requires 500 consecutive mid-rate samples (2 ms at 250 kS/s). The existing 10 ms delayed output is intended to provide lookahead so a short transient can be rejected before the affected audio reaches playback.

This is not a calibrated RF CNR threshold change. The existing spread and level thresholds remain unchanged. Validate with synthetic impulse/noise cases and real VTX captures before tuning the duration.

## UI sizing behavior

When a settings page is taller than the visible card, the active page is measured at its available width. Setting title/detail text and row vertical padding are reduced proportionally, down to 12 sp / 10 sp. Controls and their touch targets are not scaled. If the content still does not fit at the minimum text size, the existing vertical ScrollView remains responsible for overflow. Switching tabs re-evaluates the active page.

## Validation still required

- Run native audio tests, Android unit tests, and the Android build.
- Verify isolated impulse rejection and sustained carrier-loss muting.
- Verify short/long gaps, queue overflow and empty-queue underruns after metadata transport is implemented.
- Verify the settings pages on the Galaxy Tab S8+ in portrait and landscape, including long Signal/Developer and DVR pages. Confirm text reaches its minimum before scrolling and controls remain usable.
- Compare video loss/frame delivery with audio Off, audio On/fill Off, and audio On/fill On.
