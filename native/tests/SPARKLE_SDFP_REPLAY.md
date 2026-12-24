# Sparkle Repair: noisy recorded-IQ replay

This host diagnostic exercises the real IQ demodulator, sparkle detector, repair mask and final RGB frame output. It uses the two receiver lanes captured by [SDR-FPV](https://github.com/Piroman1200/Analog-SDR-FPV/tree/main/diagnostics), rather than synthesizing the video signal.

## Build

Build the native kp_replay target from the fpvDROID source tree:

```sh
cmake -S native -B build/native -DFPVDROID_RADIO=OFF -DCMAKE_BUILD_TYPE=Release
cmake --build build/native --target kp_replay -j
```

## Run

Download or copy an SDFP v2 diagnostic ZIP containing dongle-output.bin, then run:

```sh
python3 native/tools/sparkle_sdfp_replay.py \
  --archive diagnostics/SDR-FPV-diagnostic-24MiB-20261218-214616.zip \
  --kp-replay build/native/kp_replay \
  --lane both \
  --cnr 11,9,7,5 \
  --output-dir build/sparkle/frames
```

For each lane and CNR, the script runs the same recording twice through kp_replay: once with Sparkle Repair OFF and once ON. kp_replay injects seeded complex IQ noise at the requested carrier-to-noise ratio, so each OFF/ON pair sees identical noise. The ON run enables the production PictureOpts::sparkle_repair path.

The report includes decoder frame count and the number of RGB pixels changed by repair. With --output-dir, the raw RGBX frame streams for each OFF/ON pair are preserved for visual inspection. A nonzero pixel delta proves that detection reached the output path; it does not by itself prove that every changed pixel was correctly repaired. Use --require-change when a nonzero delta is an acceptance requirement.

## Interpretation

- No frames or different frame geometry between OFF and ON is a replay failure.
- Zero changed pixels means no sparkle marks reached the final image for that lane/CNR; it is not evidence that the detector works.
- A pixel delta is activity, not precision. Inspect the OFF/ON frames and compare against known sparkle events before changing detector thresholds.
- This is a host replay of recorded RF samples with added noise, not Android performance or real-time validation.
