# Analog audio reception pipeline

**Status: design / implementation plan.** This is the first audio-reception slice; it does not claim that audio is already decoded or audible.

## Goals

- Recover analogue audio alongside analogue FPV video without changing video timing or output.
- Keep audio independent of PAL/NTSC line and frame assembly.
- Keep processing optional and cheap when disabled.
- Use one selected RF source initially; integrate A/B diversity after the single-source path is proven.

## Proposed pipeline

```mermaid
flowchart TD
  A[RTL8812BU IQ stream] --> B[RF channel selection / tuning]
  B --> C[Complex FM discriminator]
  C --> D{Composite baseband split}
  D --> V[Existing video low-pass and decoder]
  D --> P[Audio subcarrier band-pass]
  P --> Q[Subcarrier FM discriminator]
  Q --> R[De-emphasis and audio low-pass]
  R --> S[Resample to PCM rate]
  S --> T[Bounded PCM ring buffer]
  T --> U[Android AudioTrack]
  P -. optional .-> M[Limiter / impulse-noise suppression]
  M -.-> Q
  R -. optional .-> N[Notch / hiss reduction]
  N -.-> S
```

The audio branch must split **before video-only low-pass and picture processing**. The video path remains unchanged. This is a target architecture, not proof that the current front end exposes sufficient discriminator bandwidth.

## Pipeline stages

| Stage | Responsibility | Design notes |
|---|---|---|
| IQ input | Consume the same timestamped RF stream as video | No second USB reader; preserve stream gaps and ordering. |
| RF channel selection | Isolate tuned analogue channel | Reuse current tuning/filter where its passband is wide enough; verify bandwidth. |
| Wideband FM discriminator | Recover composite baseband | Prefer sharing the discriminator calculation with video; avoid duplicate IQ work. |
| Composite split | Separate video and audio | Video retains its current path; audio gets its own configurable band-pass. |
| Audio subcarrier recovery | Isolate and demodulate audio subcarrier | First candidate is 6.5 MHz intercarrier audio where present. Offset, bandwidth and modulation must be confirmed from target VTXs and IQ captures; this is not universal. |
| Audio conditioning | De-emphasis, low-pass and optional noise filtering | De-emphasis must be a transmitter/system profile, not a universal assumption. |
| Resampling | Convert to device-supported PCM | Stateful FIR/polyphase resampler; preserve state across blocks and reset on gaps. |
| Buffering | Decouple DSP from playback | Bounded SPSC ring; count underruns/overruns; no steady-state allocations. |
| Playback | Output mono PCM | Streaming AudioTrack; mute/flush on retune or loss of lock. |

## Filtering options

1. **Subcarrier band-pass — required:** reject video sync/luminance energy; configurable centre and bandwidth.
2. **Subcarrier limiter — optional:** only if measurements show amplitude noise degrades the second FM demodulator.
3. **De-emphasis — profile-dependent:** use the correct time constant for the transmitter.
4. **Audio low-pass — required:** constrain output bandwidth and suppress demodulated high-frequency noise.
5. **Hum/tone notch — optional:** enable only for a measured repeatable interferer.
6. **Impulse-noise suppression — optional:** operate on audio samples; do not blindly reuse video sparkle repair.
7. **Noise gate/expander — optional, default off:** attack/release and hysteresis required; avoid clipping quiet speech.

## Synchronisation and failure handling

- Audio is continuous; never wait for a complete video line or frame.
- Preserve sample ordering and stream-cut information.
- On a short gap, fade briefly to zero rather than replaying stale PCM.
- On retune, source change or long loss of lock: flush PCM, reset discriminator/resampler state, then fade in after stable carrier detection.
- Initial latency target: 20–60 ms end-to-end. Expose buffer depth and measured latency.
- Use a common monotonic timestamp origin for future A/V recording sync. Audio playback must never block video decode.

## A/B and diversity

Start with the currently selected source (A or B).
- **Best:** follow the video-selected antenna; crossfade briefly on selection changes.
- **Combine:** combine RF IQ before the shared discriminator only if the existing combiner supplies a coherent composite stream. Otherwise select the cleaner audio stream; do not blindly average demodulated audio.
- **Fusion:** initially follow the same source-selection decision as video. Avoid per-sample audio fusion because phase continuity and click-free transitions matter.

## Implementation sequence

1. Measure the actual RF channel-filter and discriminator bandwidth. Use real IQ captures to establish whether/where an audio subcarrier exists.
2. Add standalone stateful native DSP: subcarrier band-pass, FM subcarrier discriminator, de-emphasis and low-pass.
3. Integrate by branching the composite discriminator output before video-only filtering. Propagate stream gaps and keep the path disabled by default.
4. Add a bounded PCM queue and JNI boundary with explicit sample rate, channel count and sample format.
5. Add Android AudioTrack lifecycle, mute, volume and retune flush.
6. Add controls and diagnostics after raw audio is audible: lock, levels, buffer occupancy, underruns and latency.
7. Validate with synthetic FM-subcarrier signals and real IQ/VTX captures. Confirm PAL/NTSC video is unchanged and audio does not starve video.

## Open technical questions

- Which VTX/camera audio systems are in scope? Do they use a 6.5 MHz FM subcarrier or another arrangement?
- Does the current channel-filter configuration preserve the required composite-baseband bandwidth?
- Which de-emphasis standard(s) do the target transmitters use?
- Should audio follow the same A/B-selected stream as video, or should both receiver chains be independently decoded?

## First functional acceptance criteria

- Audio can be toggled without restarting video.
- A known synthetic tone is recovered at the expected frequency and level.
- Real captured audio is intelligible without sustained oscillation, clipping or severe pumping.
- Video output and lock remain stable with audio enabled.
- No unbounded queue growth or steady-state allocations in DSP/playback handoff.
- Diagnostics expose audio lock, output level, buffer occupancy and underruns.
