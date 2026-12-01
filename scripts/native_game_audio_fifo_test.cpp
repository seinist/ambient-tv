// SPDX-License-Identifier: GPL-3.0-or-later
// Exercise the exact pinned Oboe FIFO with the same helpers used by Audio.
#include "audiocallbackcontrols.h"
#include <oboe/FifoBuffer.h>
#include <array>
#include <cassert>
#include <cstdio>
#include <limits>

using libretrodroid::writeStereoPcm;
using libretrodroid::readStereoPcm;

int main() {
    oboe::FifoBuffer fifo(2 * sizeof(int16_t), 4);
    const int16_t first[] = {11, -11, 22, -22, 33, -33};
    const int16_t single[] = {44, -44};
    const int16_t second[] = {55, -55, 66, -66, 77, -77, 88, -88};
    assert(fifo.getBytesPerFrame() == 4 && fifo.getBufferCapacityInFrames() == 4);
    assert(writeStereoPcm(fifo, first, 3) == 3);
    assert(writeStereoPcm(fifo, single, 1) == 1);
    assert(writeStereoPcm(fifo, single, 1) == 0);
    std::array<int16_t, 4> two{};
    assert(readStereoPcm(fifo, two.data(), 2) == 2);
    assert((two == std::array<int16_t, 4>{11, -11, 22, -22}));
    // Wrap, partial write, and exact order across the ring boundary.
    assert(writeStereoPcm(fifo, second, 4) == 2);
    std::array<int16_t, 10> out{};
    out.fill(12345);
    assert(readStereoPcm(fifo, out.data(), 5) == 4);
    assert((out == std::array<int16_t, 10>{33, -33, 44, -44, 55, -55, 66, -66, 0, 0}));
    // Oversized size_t must not overflow the signed native frame argument.
    assert(writeStereoPcm(fifo, second, std::numeric_limits<std::size_t>::max()) == 4);
    fifo.setReadCounter(fifo.getWriteCounter());
    out.fill(12345);
    assert(readStereoPcm(fifo, out.data(), 5) == 0);
    for (auto sample : out) assert(sample == 0);
    assert(writeStereoPcm(fifo, nullptr, 3) == 0);
    assert(writeStereoPcm(fifo, second, 0) == 0);
    assert(readStereoPcm(fifo, nullptr, 0) == 0);
    std::puts("PASS: real Oboe stereo FIFO ordering, wrap, partial writes, underrun and reset");
}
