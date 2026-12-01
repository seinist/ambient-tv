//! Bounded, generation-local idle image storage. Only retired images enter it.
struct Entry<K, V> {
    key: K,
    bytes: u64,
    value: V,
}

pub(crate) struct IdlePool<K, V> {
    entries: Vec<Entry<K, V>>,
    bytes: u64,
    max_entries: usize,
    max_bytes: u64,
}

impl<K: PartialEq, V> IdlePool<K, V> {
    pub(crate) fn new(max_entries: usize, max_bytes: u64) -> Self {
        Self { entries: Vec::with_capacity(max_entries), bytes: 0, max_entries, max_bytes }
    }

    pub(crate) fn take(&mut self, key: &K) -> Option<V> {
        let i = self.entries.iter().position(|entry| &entry.key == key)?;
        let entry = self.entries.remove(i);
        self.bytes -= entry.bytes;
        Some(entry.value)
    }

    pub(crate) fn insert(&mut self, key: K, bytes: u64, value: V, unique: bool) {
        if self.max_entries == 0 || bytes == 0 || bytes > self.max_bytes {
            return;
        }
        // Never keep duplicate idle imports of one allocation/key.
        if unique { drop(self.take(&key)); }
        while self.entries.len() >= self.max_entries || bytes > self.max_bytes - self.bytes {
            let oldest = self.entries.remove(0);
            self.bytes -= oldest.bytes;
            drop(oldest);
        }
        self.bytes += bytes;
        self.entries.push(Entry { key, bytes, value });
    }

    #[cfg(all(test,target_os="android"))]
    pub(crate) fn capacity_bytes(&self) -> u64 { self.max_bytes }

    #[cfg(test)]
    pub(crate) fn contains_key(&self, key: &K) -> bool {
        self.entries.iter().any(|entry| &entry.key == key)
    }

    /// Remove incompatible retired views of the same physical allocation.
    /// No active resource is stored here.
    pub(crate) fn remove_matching(&mut self, mut matches: impl FnMut(&K) -> bool) {
        let mut i = 0;
        while i < self.entries.len() {
            if matches(&self.entries[i].key) {
                let entry = self.entries.remove(i);
                self.bytes -= entry.bytes;
                drop(entry);
            } else {
                i += 1;
            }
        }
    }

    /// Keep the idle cache within the residual combined active/idle budget.
    pub(crate) fn trim_bytes(&mut self, max_bytes: u64) {
        while self.bytes > max_bytes {
            let oldest = self.entries.remove(0);
            self.bytes -= oldest.bytes;
            drop(oldest);
        }
    }

    /// Returns whether any retired memory was released for an OOM retry.
    pub(crate) fn clear(&mut self) -> bool {
        let had_entries = !self.entries.is_empty();
        self.entries.clear();
        self.bytes = 0;
        had_entries
    }
}

/// Checked owner-local byte ledger. No device handle or GPU ownership.
pub(crate) struct ByteBudget {
    bytes: u64,
    limit: u64,
}
impl ByteBudget {
    pub(crate) fn new(limit: u64) -> Self { Self { bytes: 0, limit } }
    pub(crate) fn reserve(&mut self, bytes: u64) -> bool {
        if bytes == 0 || bytes > self.remaining() { return false; }
        self.bytes += bytes;
        true
    }
    pub(crate) fn release(&mut self, bytes: u64) {
        self.bytes = self.bytes.checked_sub(bytes).expect("image budget released twice");
    }
    pub(crate) fn remaining(&self) -> u64 { self.limit - self.bytes }
    #[cfg(any(test,target_os = "android"))]
    pub(crate) fn used(&self) -> u64 { self.bytes }
}

/// Per-importer active accounting. Reserve before allocating Vulkan memory;
/// release only after destruction or transfer into the retired cache.
/// The caller holds the same mutex for this ledger and the idle cache.
pub(crate) struct ActiveBudget<K> {
    sources: Vec<K>,
    max_sources: usize,
    budget: ByteBudget,
}
impl<K: PartialEq> ActiveBudget<K> {
    pub(crate) fn new(max_sources: usize, limit: u64) -> Self {
        Self { sources: Vec::with_capacity(max_sources), max_sources, budget: ByteBudget::new(limit) }
    }

    pub(crate) fn claim(&mut self, key: K, exclusive: bool) -> bool {
        if (exclusive && !self.sources.is_empty()) || self.sources.len() >= self.max_sources || self.sources.contains(&key) {
            return false;
        }
        self.sources.push(key);
        true
    }

    pub(crate) fn unclaim(&mut self, key: &K) {
        if let Some(i) = self.sources.iter().position(|k| k == key) {
            self.sources.swap_remove(i);
        } else {
            debug_assert!(false, "source claim released twice");
        }
    }

    pub(crate) fn reserve(&mut self, bytes: u64) -> bool { self.budget.reserve(bytes) }
    pub(crate) fn release(&mut self, bytes: u64) { self.budget.release(bytes); }
    #[cfg(test)]
    pub(crate) fn remaining(&self) -> u64 { self.budget.remaining() }
    // A soft owner-local pressure target applies only to optional idle
    // allocations; active jobs still follow their separate admission gates.
    pub(crate) fn cache_headroom(&self, target: u64) -> u64 {
        target.saturating_sub(self.budget.used())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{cell::Cell, rc::Rc};

    #[test]
    fn byte_budget_checked_boundaries_and_usage() {
        let mut budget=ByteBudget::new(u64::MAX);
        assert!(budget.reserve(u64::MAX-1));
        assert_eq!(budget.used(),u64::MAX-1);
        assert!(!budget.reserve(2));
        assert!(!budget.reserve(0));
        assert!(budget.reserve(1));
        assert_eq!(budget.remaining(),0);
        budget.release(u64::MAX);
        assert_eq!(budget.used(),0);
        assert_eq!(budget.remaining(),u64::MAX);
    }

    #[test]
    fn byte_and_slot_limits_evict_oldest_and_reuse_exact_keys() {
        let mut p = IdlePool::new(2, 10);
        p.insert(1, 4, "old", true);
        p.insert(2, 4, "keep", true);
        p.insert(3, 5, "new", true);
        assert_eq!(p.take(&1), None);
        assert_eq!(p.take(&2), Some("keep"));
        assert_eq!(p.take(&3), Some("new"));
        assert_eq!(p.bytes, 0);
        p.insert(1, 1, "first", true);
        p.insert(2, 1, "second", true);
        p.insert(3, 1, "third", true);
        assert_eq!(p.take(&1), None);
        assert_eq!(p.take(&2), Some("second"));
    }

    #[test]
    fn active_claims_and_combined_budget_preserve_retirement_boundaries() {
        let mut active = ActiveBudget::new(2, 20);
        let mut idle = IdlePool::new(4, 20);
        assert!(active.claim(42u64, true));
        assert!(!active.claim(43, true));
        active.unclaim(&42);
        assert!(active.claim(42, false));
        assert!(!active.claim(42, false));
        assert!(active.claim(43, false));
        assert!(!active.claim(44, false));
        assert!(active.reserve(8));
        assert!(!active.reserve(u64::MAX));
        assert!(!active.reserve(0));
        idle.insert(1, 6, "old", true);
        idle.insert(2, 6, "new", true);
        assert!(active.reserve(5));
        idle.trim_bytes(active.remaining());
        assert_eq!(idle.take(&1), None);
        assert_eq!(idle.take(&2), Some("new"));
        assert!(!active.reserve(8));
        active.release(8);
        active.unclaim(&42);
        assert!(active.claim(42, false));
        assert_eq!(active.remaining(), 15);
        active.release(5);
        assert_eq!(active.remaining(), 20);
        idle.insert(1, 4, "incompatible", false);
        idle.insert(2, 4, "other", false);
        idle.insert(3, 4, "incompatible", false);
        idle.remove_matching(|key| *key != 2);
        assert_eq!(idle.bytes, 4);
        assert_eq!(idle.take(&2), Some("other"));
    }

    #[test]
    fn small_heap_pressure_does_not_reject_required_uhd_history() {
        const MIB: u64 = 1024 * 1024;
        // Representative 512 MiB device-local heap, 1/8 pressure target.
        // Sizes are illustrative; production uses exact Vulkan sizes.
        let target = 64 * MIB;
        let mut active = ActiveBudget::new(8, u64::MAX);
        let mut idle = IdlePool::new(4, 64 * MIB);
        idle.insert(0, 8 * MIB, "retired", true);
        for id in 1..=4 {
            assert!(active.claim(id, false));
            assert!(active.reserve(64 * MIB));
            idle.trim_bytes(active.cache_headroom(target));
            assert_eq!(idle.bytes, 0);
        }
        assert!(!active.claim(1, false));
        assert_eq!(active.cache_headroom(target), 0);
        assert!(!active.reserve(u64::MAX));
        for id in 1..=4 {
            active.release(64 * MIB);
            active.unclaim(&id);
        }
        assert_eq!(active.cache_headroom(target), target);
        assert!(active.claim(5, true));
        assert!(!active.claim(6, true));
        active.unclaim(&5);
        assert!(active.reserve(16 * MIB));
        let remaining = active.cache_headroom(target);
        idle.insert(0, 48 * MIB, "fits", true);
        idle.trim_bytes(remaining);
        assert_eq!(idle.bytes, 48 * MIB);
        assert!(active.reserve(16 * MIB));
        idle.trim_bytes(active.cache_headroom(target));
        assert_eq!(idle.bytes, 0);
        active.release(32 * MIB);
        assert_eq!(active.cache_headroom(target), target);
        assert_eq!(active.remaining(), u64::MAX);
    }

    #[test]
    fn compatible_owned_images_can_have_multiple_idle_slots() {
        let mut p = IdlePool::new(3, 10);
        p.insert(1, 3, "first", false);
        p.insert(1, 3, "second", false);
        assert_eq!(p.take(&1), Some("first"));
        assert_eq!(p.take(&1), Some("second"));
        assert_eq!(p.take(&1), None);
        assert_eq!(p.bytes, 0);
    }

    #[test]
    fn rejected_replaced_evicted_and_cleared_values_drop_once() {
        struct Value(Rc<Cell<usize>>);
        impl Drop for Value {
            fn drop(&mut self) { self.0.set(self.0.get() + 1); }
        }
        let drops = Rc::new(Cell::new(0));
        let mut p = IdlePool::new(2, 10);
        p.insert(1, 11, Value(drops.clone()), true);
        p.insert(1, 0, Value(drops.clone()), true);
        assert_eq!(drops.get(), 2);
        p.insert(1, 3, Value(drops.clone()), true);
        p.insert(1, 4, Value(drops.clone()), true);
        assert_eq!(drops.get(), 3);
        p.insert(2, 8, Value(drops.clone()), true);
        assert_eq!(drops.get(), 4);
        assert!(p.clear());
        assert!(!p.clear());
        assert_eq!(drops.get(), 5);
        assert_eq!(p.bytes, 0);
        let mut disabled = IdlePool::new(0, 0);
        disabled.insert(1, 1, Value(drops.clone()), true);
        assert_eq!(drops.get(), 6);
    }
}
