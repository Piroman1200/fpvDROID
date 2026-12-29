#include "frame_gate.h"

namespace kp {

void FrameGate::frame(const Frame &f) {
  if (_left.load(std::memory_order_relaxed) > 0) {  // in a picture that is hidden: counted once it has finished
    if (f.finished()) {
      _left--;
      _hidden++;
    }
    _shown.store(false, std::memory_order_relaxed);
    return;
  }
  _shown.store(true, std::memory_order_relaxed);
  _out(f);
}

void FrameGate::gap(int64_t now_ms) {
  if (!_on || now_ms - _last_ms < kEveryMs) return;
  _left = kFrames;
  _last_ms = now_ms;
}

void FrameGate::new_stream() {
  _left = 0;
  _shown = false;
  _last_ms = std::numeric_limits<int64_t>::min() / 2;  // a hole in the new stream is marked at once
}

void FrameGate::reset() {
  new_stream();
  _hidden = 0;
}

}  // namespace kp
