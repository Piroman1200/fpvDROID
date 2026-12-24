# Analog audio reception pipeline

**Status: native DSP, bounded JNI transport, foreground AudioTrack playback and DVR audio capture are implemented.** Signal → Audio controls live playback independently of DVR routing. DVR audio is a stereo AAC track: Device microphone is left, mono VTX audio is right; Both preserves the two sources in separate channels. HDZero has no VTX audio input, so VTX is omitted from HDZero clips (Both records Device only). Real-VTX characterization and on-device profiling remain outstanding. `native/dsp/audio.h` and `audio.cpp` implement a composite FM discriminator, 6.0/6.5 MHz subcarrier selection, decimation, subcarrier demodulation, carrier qualification, de-emphasis and 48 kHz mono output. `FrontEnd::set_audio_sink()` enables the branch and delivers PCM on the demodulation thread. The tap is implemented for the 32-bit path and the ARM64 16-bit halfband path. Real-VTX validation, detailed queue/carrier diagnostics and on-device profiling remain outstanding.

## Live audio queue feedback

The live PCM queue is a one-second, drop-oldest FIFO. The player targets 2,880 queued samples (60 ms) and adjusts the native resampler by at most ±500 ppm. The correction sign is important: positive ppm makes the demodulator produce samples faster, so a queue above target must command a **negative** correction; a queue below target must command a positive correction. The Android player applies proportional and integral feedback from the native queue depth. This controls the producer clock against the AudioTrack consumer without allowing stale PCM to accumulate indefinitely.

The player writes 480-sample (10 ms) batches to a streaming mono AudioTrack. The AudioTrack's actual device-side latency is separate from the native FIFO depth and must be measured on hardware; queue occupancy alone is not a measurement of end-to-end audio latency.

## Signal path

The audio branch must **not** be taken from the composite FM-discriminator output downstream of the adaptive channel filter. That filter is video-oriented, dynamically changes bandwidth with reception/sync quality, and can severely attenuate the audio intercarrier when it narrows. A downstream tap would make audio level and intelligibility depend on video filter state.

The VTX sound is an FM subcarrier inside the composite signal, which in turn frequency-modulates the RF carrier. Mixing the raw RF IQ down by 6.0/6.5 MHz does not isolate it: video FM moves those sidebands too. The standalone decoder therefore takes IQ after the halfband and before the adaptive video channel filter, performs its own full-bandwidth composite discriminator, then mixes the recovered composite down to the selected audio subcarrier. The video path remains unchanged.

```mermaid
flowchart TD
  A[RTL8812BU IQ stream] --> B[RF tuning / channel selection]
  B --> C[Halfband stage]
  C --> D{IQ branch before adaptive video filter}
  D --> V[Existing adaptive channel filter]
  V --> W[Existing video discriminator / decoder]
  D --> E{Audio enabled?}
  E -->|No| X[Audio DSP stopped / bypassed]
  E -->|Yes| F[Audio NCO: select 6.0 or 6.5 MHz]
  F --> G[Complex mix to zero IF]
  G --> H[Fixed wide audio-channel LPF]
  H --> I[Rate reduction: 20/40 MS/s to few 100 kS/s]
  I --> J[Audio subcarrier discriminator]
  J --> K[Carrier / deviation / transient qualification]
  K --> L[De-emphasis and audio LPF]
  L --> M[Adaptive-rate resampler to 48 kHz PCM]
  M --> N[Bounded native PCM bounded PCM queue]
  N --> O[Batched JNI PCM handoff]
  O --> P[Android AudioTrack]
```

## Validation matrix

- Synthetic 6.0 MHz and 6.5 MHz modulated carriers; correct recovered tone/frequency and level.
- No-audio VTX / absent carrier: output remains muted rather than emitting noise.
- Carrier appearance, disappearance, frequency offset and reacquisition: no large clicks or stale audio.
- Weak signal while the adaptive video filter changes bandwidth: audio remains independent and intelligible or cleanly mutes.
- Both 20 MS/s and 40 MS/s input modes.
- Both 8-bit and 16-bit input paths, including `half_demod.cpp`.
- Sustained positive and negative SDR/playback clock mismatch: no unbounded buffer growth and no periodic underruns; adaptive ratio remains stable.
- Injected sample gaps, retunes, source switches, DSP overload, ring overflow/underflow and AudioTrack restart.
- Long-duration simultaneous video/audio operation: no video starvation, memory growth or thermal runaway.
- CPU/memory profiling with audio Off versus On on a representative mid-range Android device.
- DVR Device/VTX/Both routing and independent gain verification.
