// kp_audio_tests: a VTX's sound (dsp/audio.h) from IQ made here: a picture-like composite with or without a sound
// subcarrier in it, at 20 MS/s. Synthetic only: no real VTX's subcarrier level, deviation or pre-emphasis is in it.
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <vector>

#include "audio.h"
#include "video.h"
#include "cases.h"

using namespace kp;
using cf = std::complex<float>;

static int g_failed = 0;
#define CHECK(c)                                                                                              \
  do {                                                                                                        \
    if (!(c)) g_failed++, std::fprintf(stderr, "%s:%d: CHECK failed: %s\n", __FILE__, __LINE__, #c);          \
  } while (0)

constexpr double kFs = 20e6, kTone = 1000;

struct Signal {
  double sub_hz = 6.5e6;
  double noise = 0;
  double seconds = 0.6;
  double fs = kFs;
};

static std::vector<cf> make(const Signal &s) {
  const double fs = s.fs;
  std::vector<cf> x(static_cast<size_t>(s.seconds * fs));
  double ph = 0, sub = 0;
  uint64_t seed = 12345;
  const auto uniform = [&seed] {
    seed ^= seed << 13, seed ^= seed >> 7, seed ^= seed << 17;
    return static_cast<double>(seed >> 11) * (1.0 / 9007199254740992.0);
  };
  for (size_t i = 0; i < x.size(); i++) {
    const double t = i / fs;
    double mhz = 1.0 + 2 * std::sin(2 * M_PI * 15625 * t) + 0.8 * std::sin(2 * M_PI * 1.3e6 * t) +
                 0.3 * std::sin(2 * M_PI * 4.43e6 * t);
    if (s.sub_hz > 0) {
      sub = std::remainder(sub + 2 * M_PI * (s.sub_hz + 25e3 * std::sin(2 * M_PI * kTone * t)) / fs, 2 * M_PI);
      mhz += 0.4 * std::cos(sub);
    }
    ph = std::remainder(ph + 2 * M_PI * mhz * 1e6 / fs, 2 * M_PI);
    x[i] = cf(static_cast<float>(1000 * std::cos(ph)), static_cast<float>(1000 * std::sin(ph)));
    if (s.noise > 0) {
      const double r = 1000 * s.noise * std::sqrt(-2 * std::log(uniform() + 1e-12)), a = 2 * M_PI * uniform();
      x[i] += cf(static_cast<float>(r * std::cos(a)), static_cast<float>(r * std::sin(a)));
    }
  }
  return x;
}

static std::vector<float> hear(AudioDemod &d, const std::vector<cf> &x, size_t block = 65536) {
  std::vector<float> pcm;
  for (size_t at = 0; at < x.size(); at += block) d.feed(x.data() + at, std::min(block, x.size() - at), pcm);
  return pcm;
}

static void measure(const std::vector<float> &p, size_t n, double &tone, double &rest) {
  double s = 0, c = 0, all = 0;
  for (size_t i = p.size() - n; i < p.size(); i++) {
    const double a = 2 * M_PI * kTone * i / AudioDemod::kOutRate;
    s += p[i] * std::sin(a), c += p[i] * std::cos(a), all += p[i] * p[i];
  }
  tone = 2 * std::hypot(s, c) / n;
  rest = std::sqrt(std::max(0.0, all / n - tone * tone / 2));
}

static float loudest(const std::vector<float> &p, size_t from = 0) {
  float m = 0;
  for (size_t i = from; i < p.size(); i++) m = std::max(m, std::fabs(p[i]));
  return m;
}

static AudioOpts flat() {
  AudioOpts o;
  o.deemphasis_s = 0;
  return o;
}

static void tone_comes_back() {
  for (double sub : {6.0e6, 6.5e6}) {
    AudioOpts o = flat();
    o.subcarrier_hz = sub, o.scan = false;
    AudioDemod d(kFs, o);
    const auto p = hear(d, make({.sub_hz = sub}));
    double tone, rest;
    measure(p, 9600, tone, rest);
    CHECK(d.carrier());
    CHECK(std::fabs(tone - 0.5) < 0.02);
    CHECK(rest < 0.01);
  }
}

static void scan_finds_the_other() {
  AudioDemod d(kFs, flat());
  const auto p = hear(d, make({.sub_hz = 6.0e6, .seconds = 1.0}));
  double tone, rest;
  measure(p, 9600, tone, rest);
  CHECK(d.carrier());
  CHECK(d.subcarrier_hz() == 6.0e6);
  CHECK(std::fabs(tone - 0.5) < 0.02);
}

static void no_subcarrier_is_silence() {
  AudioDemod d(kFs);
  const auto p = hear(d, make({.sub_hz = 0, .seconds = 1.0}));
  CHECK(!d.carrier());
  CHECK(loudest(p) == 0);
}

static void noise_alone_is_silence() {
  AudioDemod d(kFs);
  const auto p = hear(d, make({.sub_hz = 0, .noise = 30, .seconds = 1.0}));
  CHECK(!d.carrier());
  CHECK(loudest(p) == 0);
}

static void rf_lost_is_muted_without_a_bang() {
  AudioDemod d(kFs, flat());
  auto x = make({});
  const auto gone = make({.sub_hz = 0, .noise = 30, .seconds = 0.2});
  x.insert(x.end(), gone.begin(), gone.end());
  const auto p = hear(d, x);
  CHECK(!d.carrier());
  CHECK(loudest(p, 9600) < 0.6f);
  CHECK(loudest(p, p.size() - 4800) == 0);
}

static void any_block_length() {
  const auto x = make({.seconds = 0.1});
  AudioDemod a(kFs), b(kFs);
  const auto p = hear(a, x), q = hear(b, x, 777);
  CHECK(p.size() == q.size());
  float apart = 0;
  for (size_t i = 0; i < std::min(p.size(), q.size()); i++) apart = std::max(apart, std::fabs(p[i] - q[i]));
  CHECK(apart < 1e-3f);
}

static void front_end_delivers_pcm_from_the_unfiltered_composite() {
  for (double fs : {20e6, 40e6}) {
    Signal signal;
    signal.seconds = 0.1;
    signal.fs = fs;
    const auto x = make(signal);
    FrontEnd fe(fs, 0, [](const Frame &) {});
    size_t samples = 0;
    double energy = 0;
    fe.set_audio_sink([&](const float *pcm, size_t n) {
      samples += n;
      for (size_t i = 0; i < n; i++) energy += static_cast<double>(pcm[i]) * pcm[i];
    });
    Demodulated block;
    fe.demod(x.data(), x.size(), block);
    CHECK(samples > 4500);
    CHECK(samples <= 4800);
    CHECK(energy > 0.01);
  }
}

static void disabled_audio_is_bypassed_and_can_be_enabled_live() {
  const auto x = make({.seconds = 0.12});
  FrontEnd fe(kFs, 0, [](const Frame &) {});
  std::atomic<bool> enabled{false};
  std::atomic<double> rate{0};
  size_t samples = 0;
  fe.set_audio_sink([&](const float *, size_t n) { samples += n; }, {}, &enabled, &rate);
  Demodulated block;
  fe.demod(x.data(), x.size(), block);
  CHECK(samples == 0);
  enabled.store(true, std::memory_order_relaxed);
  fe.demod(x.data(), x.size(), block);
  CHECK(samples > 5000);
  const size_t heard = samples;
  enabled.store(false, std::memory_order_relaxed);
  fe.demod(x.data(), x.size(), block);
  CHECK(samples == heard);
}

static void isolated_discriminator_impulse_does_not_close_carrier() {
  AudioDemod d(kFs, flat());
  auto x = make({.seconds = 0.35});
  std::vector<float> pcm;
  const size_t at = x.size() / 2;
  d.feed(x.data(), at, pcm);
  CHECK(d.carrier());
  // A single large IQ impulse creates a short discriminator transient, not a sustained carrier loss.
  x[at] *= 100.f;
  d.feed(x.data() + at, 1, pcm);
  d.feed(x.data() + at + 1, x.size() - at - 1, pcm);
  CHECK(d.carrier());
  CHECK(!pcm.empty());
}

static void short_gap_fades_without_losing_carrier_state() {
  AudioDemod d(kFs, flat());
  const auto before = hear(d, make({.seconds = 0.35}));
  CHECK(d.carrier());
  std::vector<float> fade;
  d.gap(fade, 200000);  // 10 ms missing at 20 MS/s, plus the 2 ms filter re-prime
  CHECK(d.carrier());
  CHECK(fade.size() == 576);
  CHECK(fade.back() == 0.f);
  CHECK(!before.empty());
}

static void rate_is_trimmed() {
  const auto x = make({});
  AudioDemod a(kFs), b(kFs);
  b.set_rate_ppm(500);
  const double na = static_cast<double>(hear(a, x).size()), nb = static_cast<double>(hear(b, x).size());
  CHECK(std::fabs(nb / na - 1.0005) < 0.0001);
}

int main(int argc, char **argv) {
  const TestCase cases[] = {KP_CASE(tone_comes_back), KP_CASE(scan_finds_the_other), KP_CASE(no_subcarrier_is_silence),
                            KP_CASE(noise_alone_is_silence), KP_CASE(rf_lost_is_muted_without_a_bang),
                            KP_CASE(any_block_length), KP_CASE(disabled_audio_is_bypassed_and_can_be_enabled_live),
                            KP_CASE(short_gap_fades_without_losing_carrier_state), KP_CASE(isolated_discriminator_impulse_does_not_close_carrier), KP_CASE(rate_is_trimmed),
                            KP_CASE(front_end_delivers_pcm_from_the_unfiltered_composite)};
  run_cases(cases, argc, argv);
  return g_failed ? 1 : 0;
}
