// SPDX-License-Identifier: GPL-3.0-or-later
#include "gameaudiotelemetry.h"
#include <cassert>
#include <cstdio>
#include <thread>
using libretrodroid::GameAudioTelemetry;
int main() {
    GameAudioTelemetry m;
    assert(m.snapshot()[1] == 0);
    m.publish(44100,48000,2,192,1,7,4410,441,480,-1);
    m.recordRead(192,180,192);
    m.recordRead(32,-1,48);
    m.recordWrite(20,12);
    auto s=m.snapshot();
    assert(s[1]==1 && s[2]==44100 && s[3]==48000 && s[9]==441 && s[11]==-1);
    assert(s[12]==44 && s[13]==8 && s[14]==48);
    std::thread consumer([&] { for(int i=0;i<10000;++i) m.recordRead(10,9,10); });
    for(int i=0;i<10000;++i) m.recordWrite(10,9);
    consumer.join();
    s=m.snapshot();
    assert(s[12]==10044 && s[13]==10008);
    m.recordResampleRatio(441,480);
    assert(m.snapshot()[16]==-1); // disabled path does not collect timing
    m.setTimingEnabled(true);
    m.recordResampleRatio(441,480);
    m.recordDuration(125000); m.recordDuration(125001);
    m.recordDuration(128000000); m.recordDuration(128000001);
    s=m.snapshot();
    assert(s[16]==918750 && s[17]==1 && s[18]==1 && s[27]==1 && s[28]==1);
    m.inactive(); assert(m.snapshot()[1]==0);
    m.retire(); s=m.snapshot();
    assert(s[0]==1 && s[1]==0 && s[12]==0 && s[13]==0 && s[14]==0);
    assert(s[16]==-1 && s[17]==0 && s[28]==0);
    m.publish(48000,48000,2,240,2,0,4800,240,480,0,2500);
    s=m.snapshot();
    assert(s[0]==1 && s[1]==1 && s[6]==2 && s[9]==240 && s[15]==2500);
    std::puts("PASS: game audio telemetry counts, snapshot and retirement");
}
