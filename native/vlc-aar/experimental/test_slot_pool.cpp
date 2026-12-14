#include "slot_pool.h"
#include <cassert>

using namespace ambient::vlc_ahb;
int main() {
    {
        SlotPool<3> pressure;
        using PressureState = SlotPool<3>::State;
        auto selected = pressure.acquire(pressure.epoch(), 0);
        auto active = pressure.acquire(pressure.epoch(), 1);
        assert(selected && active && pressure.submitted(active));
        unsigned visited = 0;
        auto trim = [&](size_t i) {
            assert(i != selected.index && pressure.state(i) == PressureState::Free);
            visited |= 1u << i;
            return true;
        };
        assert(!pressure.trim_other_retired(3, trim) && visited == 0);
        assert(!pressure.trim_other_retired(active.index, trim) && visited == 0);
        assert(pressure.trim_other_retired(selected.index, trim) && visited == 4);
        assert(pressure.state(active.index) == PressureState::Converting);
        assert(pressure.converted(active) && pressure.begin_render(active));
        assert(pressure.begin_reclaim(active));
        visited = 0;
        assert(pressure.trim_other_retired(selected.index, trim) && visited == 4);
        assert(pressure.reclaimed(active));
        visited = 0;
        assert(pressure.trim_other_retired(selected.index, trim) && visited == 6);
        visited = 0;
        assert(!pressure.trim_other_retired(selected.index, [&](size_t i) {
            visited |= 1u << i;
            return false;
        }) && visited == 6);
        assert(pressure.cancel(selected) && pressure.drained());
    }
    {
        RetiredCommandRecording recording;
        const float full[4] = {0, 0, 1, 1};
        const float cropped[4] = {0.1f, 0.1f, 0.8f, 0.8f};
        const float signed_zero[4] = {-0.0f, 0, 1, 1};
        assert(!recording.matches(full));
        recording.publish(false, full); // one-time recording
        assert(!recording.matches(full));
        recording.publish(true, full);  // repeat cache hit
        assert(recording.matches(full) && !recording.matches(cropped));
        assert(!recording.matches(signed_zero)); // exact push constant bits
        recording.invalidate(); // resource mutation or failed recording
        assert(!recording.matches(full));
        recording.publish(true, cropped);
        assert(recording.matches(cropped) && !recording.matches(full));
        recording.invalidate();
        assert(!recording.matches(cropped));
        recording.publish(false, cropped);
        assert(!recording.matches(cropped));
    }
    using Pool = SlotPool<2>;
    using State = Pool::State;
    {
        Pool cached;
        auto first = cached.acquire(cached.epoch(), 1);
        assert(first && first.index == 1);
        auto second = cached.acquire(cached.epoch(), 1);
        assert(second && second.index == 0);
        assert(!cached.acquire(cached.epoch(), 1));
        assert(cached.cancel(first));
        auto reused = cached.acquire(cached.epoch(), 1);
        assert(reused && reused.index == 1 && reused.generation != first.generation);
        assert(!cached.cancel(first));
        assert(cached.cancel(reused) && cached.cancel(second) && cached.drained());
    }
    {
        SlotPool<3> ranked;
        int ranks[] = {4, 2, 0};
        auto choose = [&] { return ranked.select_free([&](size_t i) { return ranks[i]; }); };
        assert(choose() == 2);
        auto a = ranked.acquire(ranked.epoch(), choose());
        assert(a && a.index == 2);
        assert(choose() == 1); // active exact hit is never eligible
        ranks[0] = -1; // incompatible held target during active GPU work
        auto b = ranked.acquire(ranked.epoch(), choose());
        assert(b && b.index == 1 && choose() == 3);
        assert(ranked.cancel(a) && ranked.cancel(b));
        ranks[0] = ranks[1] = ranks[2] = 2;
        assert(choose() == 2); // round-robin tie after last acquisition
        auto c = ranked.acquire(ranked.epoch(), choose());
        assert(c && c.index == 2 && choose() == 0);
        assert(ranked.cancel(c));
        ranks[0] = ranks[1] = ranks[2] = -1;
        assert(choose() == 3);
    }
    {
        Pool async;
        auto t = async.acquire(async.epoch());
        assert(async.submitted(t));
        assert(async.begin_render_waiting_conversion(t));
        assert(async.begin_reclaim(t));
        // A consumer handoff alone cannot free the slot or release a decoder.
        assert(!async.reclaimed(t));
        assert(async.advance_epoch());
        assert(async.converted(t));
        assert(!async.converted(t));
        assert(async.reclaimed(t) && async.drained());
        auto stale = async.acquire(async.epoch());
        assert(async.submitted(stale));
        assert(async.advance_epoch());
        assert(!async.begin_render_waiting_conversion(stale));
        assert(async.converted(stale) && async.drained());
    }
    Pool p;
    auto epoch = p.epoch();
    auto a = p.acquire(epoch);
    auto b = p.acquire(epoch);
    assert(a && b && a.index != b.index && !p.acquire(epoch));
    assert(p.submitted(a));
    assert(!p.cancel(a));
    assert(!p.begin_render(a));
    assert(p.converted(a));
    assert(p.begin_render(a));
    assert(!p.drop_ready(a));
    assert(!p.reclaimed(a));
    assert(p.begin_reclaim(a));
    assert(!p.acquire(epoch));
    assert(p.reclaimed(a));
    auto c = p.acquire(epoch);
    assert(c && c.index == a.index && c.generation != a.generation);
    assert(!p.cancel(a) && !p.converted(a));
    assert(p.submitted(c));
    assert(p.advance_epoch());
    assert(!p.acquire(epoch));
    assert(p.cancel(b));
    assert(p.converted(c));
    assert(p.state(c.index) == State::Free && !p.begin_render(c));
    assert(p.drained());

    auto d = p.acquire(p.epoch());
    assert(p.submitted(d) && p.converted(d));
    assert(p.advance_epoch());
    assert(p.state(d.index) == State::Free);
    assert(!p.begin_render(d));

    auto e = p.acquire(p.epoch());
    assert(p.submitted(e) && p.converted(e) && p.begin_render(e));
    assert(p.advance_epoch());
    assert(p.state(e.index) == State::Rendering);
    assert(p.begin_reclaim(e) && p.reclaimed(e));
    assert(p.drained());

    auto f = p.acquire(p.epoch());
    assert(p.submitted(f));
    assert(p.quarantine(f));
    assert(p.advance_epoch());
    assert(p.state(f.index) == State::Quarantined);
    assert(!p.converted(f) && !p.drained());
    auto g = p.acquire(p.epoch());
    assert(g && g.index != f.index && !p.acquire(p.epoch()));
    assert(p.cancel(g));
}
