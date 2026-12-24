# Third-party notices

## Sparkle repair detector

This reimplementation follows the Sparkle repair algorithm and processing-stage contract from
[fpvDROID PR #11, merge commit `6c971da63047c50ed4453dcff68fe4f4da2b541b`](https://github.com/Piroman1200/fpvDROID/commit/6c971da63047c50ed4453dcff68fe4f4da2b541b),
which credits the [PlayRX](https://github.com/scerstt/PlayRX) Sparkle repair implementation under GPL-2.0.
The detector uses a carrier-envelope dip and signed discriminator phase-area test; the current implementation
reworks sample alignment, decoder-ring transport, line-separator integration and regression coverage for the
current fpvDROID architecture. The repository's GPL-2.0 `LICENSE` applies to this adapted work.

fpvDROID is GPL-2.0 (wifi-sdr is GPL-2.0-only). It includes the following files from other projects, under their own
licenses.

## HDZero OSD font

`android/app/src/main/assets/osd/BTFL_000.bmp`, the Betaflight OSD font of the HDZero goggles, from
[hdzero-goggle](https://github.com/hd-zero/hdzero-goggle) (`mkapp/app/resource/OSD/FC/BTFL_000.bmp`), unmodified, by
way of [kepyur](https://github.com/gilankpam/kepyur).

```
MIT License

Copyright (c) 2022 The HDZero Goggle Project

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
