#!/usr/bin/env python3
"""Replay an SDR-FPV SDFP v2 diagnostic through kp_replay with added IQ noise.

The recorded receiver lane is decoded by the production demodulator and video
path. The only difference between each pair of runs is PictureOpts::sparkle_repair.
kp_replay's seeded noise generator makes injected noise identical for OFF and ON.
"""
from __future__ import annotations
import argparse
import pathlib
import re
import struct
import subprocess
import tempfile
import zipfile

HEADER = struct.Struct("<IHHIIQqdddfI")
MAGIC = 0x50464453

def signed12(value: int) -> int:
    value &= 0xFFF
    return value - 0x1000 if value & 0x800 else value

def extract_lane(raw: bytes, lane: str, destination: pathlib.Path):
    if lane not in ("A", "B"):
        raise ValueError(f"unsupported lane: {lane}")
    records = samples = 0
    generation = sequence = sample_rate = shift_hz = None
    gaps = 0
    offset = 0
    with destination.open("wb") as output:
        while offset < len(raw):
            if offset + HEADER.size > len(raw):
                raise ValueError(f"truncated SDFP header at byte {offset}")
            fields = HEADER.unpack_from(raw, offset)
            (magic, version, header_size, payload_size, record_generation,
             record_sequence, _sample_ns, rate, _centre, shift, _gain, _flags) = fields
            if magic != MAGIC or version != 2 or header_size != HEADER.size:
                raise ValueError(f"invalid SDFP v2 header at byte {offset}")
            if payload_size % 8:
                raise ValueError(f"unaligned SDFP payload size {payload_size}")
            end = offset + header_size + payload_size
            if end > len(raw):
                raise ValueError(f"truncated SDFP payload at byte {offset}")
            if sample_rate is None:
                sample_rate, shift_hz = rate, shift
            elif rate != sample_rate or shift != shift_hz:
                raise ValueError("capture changes sample rate or tuned shift")
            if generation is not None and (record_generation != generation or record_sequence != sequence + 1):
                gaps += 1
            generation, sequence = record_generation, record_sequence
            count = payload_size // 8
            block = bytearray(count * 4)
            for i in range(count):
                word = int.from_bytes(raw[offset + header_size + i * 8:
                                          offset + header_size + (i + 1) * 8], "little")
                if lane == "A":
                    i_sample, q_sample = signed12(word), signed12(word >> 12)
                else:
                    i_sample, q_sample = signed12(word >> 24), signed12(word >> 36)
                struct.pack_into("<hh", block, i * 4, i_sample * 16, q_sample * 16)
            output.write(block)
            records += 1
            samples += count
            offset = end
    if not records or not samples:
        raise ValueError("SDFP capture contains no samples")
    return records, samples, gaps, float(sample_rate), float(shift_hz)

def replay(executable: pathlib.Path, recording: pathlib.Path, rate: float,
           shift: float, cnr: float, sparkle: bool):
    command = [str(executable), str(recording), "--offset", str(shift),
               "--fs", str(rate), "--undc", "--frames"]
    if cnr > 0:
        command += ["--cnr", str(cnr)]
    if sparkle:
        command.append("--sparkle-repair")
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                            check=False, timeout=180)
    stderr = result.stderr.decode(errors="replace")
    if result.returncode:
        raise RuntimeError(f"kp_replay {'ON' if sparkle else 'OFF'} at {cnr:g} dB "
                           f"exited {result.returncode}:\n{stderr[-5000:]}")
    match = re.search(r"done: .*? frames (\d+) \((\d+)x(\d+)\)", stderr)
    if not match:
        raise RuntimeError(f"kp_replay did not report final frame statistics:\n{stderr[-3000:]}")
    frames, width, height = map(int, match.groups())
    expected = frames * width * height * 4
    if frames < 1 or len(result.stdout) != expected:
        raise RuntimeError(f"invalid frame output: frames={frames}, size={width}x{height}, "
                           f"bytes={len(result.stdout)}, expected={expected}")
    return result.stdout, frames, width, height

def changed_pixels(before: bytes, after: bytes) -> int:
    if len(before) != len(after):
        raise ValueError("OFF/ON frame buffers have different lengths")
    return sum(before[i:i + 4] != after[i:i + 4] for i in range(0, len(before), 4))

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--archive", required=True, type=pathlib.Path,
                        help="SDR-FPV diagnostic ZIP containing dongle-output.bin")
    parser.add_argument("--kp-replay", required=True, type=pathlib.Path,
                        help="built native kp_replay executable")
    parser.add_argument("--lane", choices=("A", "B", "both"), default="both")
    parser.add_argument("--cnr", default="11,9,7,5",
                        help="comma-separated injected IQ carrier/noise ratios in dB")
    parser.add_argument("--output-dir", type=pathlib.Path,
                        help="save OFF/ON RGBX frame streams for visual inspection")
    parser.add_argument("--require-change", action="store_true",
                        help="fail if repair changes no decoded pixels at any tested CNR")
    args = parser.parse_args()
    levels = [float(item) for item in args.cnr.split(",") if item.strip()]
    if not levels or any(level <= 0 for level in levels):
        parser.error("--cnr must contain positive dB values")
    if not args.archive.is_file() or not args.kp_replay.is_file():
        parser.error("archive and kp_replay must both exist")
    with zipfile.ZipFile(args.archive) as archive:
        try:
            raw = archive.read("dongle-output.bin")
        except KeyError as exc:
            raise SystemExit("diagnostic ZIP has no dongle-output.bin") from exc
    any_change = False
    if args.output_dir:
        args.output_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="sparkle-sdfp-") as temp:
        root = pathlib.Path(temp)
        lanes = ("A", "B") if args.lane == "both" else (args.lane,)
        for lane in lanes:
            recording = root / f"lane-{lane}.cs16"
            records, samples, gaps, rate, shift = extract_lane(raw, lane, recording)
            print(f"RX {lane}: {records} SDFP records, {samples:,} samples, {gaps} record gaps, "
                  f"{rate / 1e6:.3f} MS/s, shift {shift / 1e6:+.3f} MHz")
            for cnr in levels:
                off, off_frames, width, height = replay(args.kp_replay, recording, rate, shift, cnr, False)
                on, on_frames, on_width, on_height = replay(args.kp_replay, recording, rate, shift, cnr, True)
                if (off_frames, width, height) != (on_frames, on_width, on_height):
                    raise RuntimeError(f"RX {lane} at {cnr:g} dB: repair changed frame geometry")
                changed = changed_pixels(off, on)
                any_change |= changed > 0
                if args.output_dir:
                    stem = f"rx-{lane}-{cnr:g}dB"
                    (args.output_dir / f"{stem}-off.rgb0").write_bytes(off)
                    (args.output_dir / f"{stem}-on.rgb0").write_bytes(on)
                print(f"  {cnr:>4g} dB: {off_frames} frames {width}x{height}; "
                      f"{changed:,} pixels changed by repair")
                if changed == 0:
                    print("       no repaired pixels observed at this noise level")
    if args.require_change and not any_change:
        raise SystemExit("Sparkle Repair produced no pixel changes at any tested CNR")
    print("Replay completed. Pixel deltas measure repair activity, not detection precision.")

if __name__ == "__main__":
    main()
