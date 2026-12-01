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

    #[cfg(test)]
    pub(crate) fn contains_key(&self, key: &K) -> bool {
        self.entries.iter().any(|entry| &entry.key == key)
    }

    /// Returns whether any retired memory was released for an OOM retry.
    pub(crate) fn clear(&mut self) -> bool {
        let had_entries = !self.entries.is_empty();
        self.entries.clear();
        self.bytes = 0;
        had_entries
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{cell::Cell, rc::Rc};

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
