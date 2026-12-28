// The scan's analog snapshot path: a fresh decoder must produce a complete 240 x 180 image
// from the same short capture used by the analog scan, for both PAL and NTSC and across line phases.
#include "decoder_tests.h"
#include "spectrum.h"

#include <cstring>
#include <vector>

using namespace kp;

namespace {

void snapshots_survive_scan_capture(const Tv &tv, const char *standard) {
  constexpr double kCaptureSeconds = 0.11;
  constexpr int kStartPhases = 20;
  constexpr size_t kSnapshotBytes = 240u * 180u * 4u;
  const double line_samples = tv.line_us * kUs;

  for (int phase = 0; phase < kStartPhases; ++phase) {
    const double offset = phase * line_samples / kStartPhases;
    const Signal signal = video(kCaptureSeconds, [offset](int64_t) { return offset; }, nullptr, tv);
    const std::vector<cf> iq = on_a_carrier(signal, 45, 5.0);
    std::vector<uint8_t> snapshot;
    const VideoCheck checked = check_video(iq.data(), iq.size(), kFs, 5e6, {}, &snapshot);

    CHECK(checked.video);
    CHECK(std::strcmp(checked.std_name, standard) == 0);
    CHECK(snapshot.size() == kSnapshotBytes);
    bool opaque = snapshot.size() == kSnapshotBytes;
    for (size_t i = 3; opaque && i < snapshot.size(); i += 4) opaque = snapshot[i] == 255;
    CHECK(opaque);
  }
}

}  // namespace

int main() {
  snapshots_survive_scan_capture(kNtscTv, "NTSC");
  snapshots_survive_scan_capture(kPalTv, "PAL");
  if (g_failed) std::fprintf(stderr, "%d of %d scan snapshot checks failed\n", g_failed, g_checks);
  return g_failed ? 1 : 0;
}
