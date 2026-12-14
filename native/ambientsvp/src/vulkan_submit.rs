//! Fixed-size submit data and push constants for native Vulkan paths.
#[cfg(any(test, target_os = "android"))]
use ash::vk;

/// At most one binary producer wait and two timeline destinations; the
/// binary export signal is always first. Keep values and handles in lockstep.
#[cfg(any(test, target_os = "android"))]
pub(crate) struct AhbSubmitSync {
    waits: [vk::Semaphore; 3],
    wait_values: [u64; 3],
    signals: [vk::Semaphore; 3],
    signal_values: [u64; 3],
    wait_count: usize,
    signal_count: usize,
}

#[cfg(any(test, target_os = "android"))]
impl AhbSubmitSync {
    pub(crate) fn new(
        wait: vk::Semaphore,
        signal: vk::Semaphore,
        destination: Option<(vk::Semaphore, u64)>,
        chroma: Option<(vk::Semaphore, u64)>,
    ) -> Option<Self> {
        let mut data = Self {
            waits: [vk::Semaphore::null(); 3],
            wait_values: [0; 3],
            signals: [signal, vk::Semaphore::null(), vk::Semaphore::null()],
            signal_values: [0; 3],
            wait_count: 0,
            signal_count: 1,
        };
        if wait != vk::Semaphore::null() {
            data.waits[0] = wait;
            data.wait_count = 1;
        }
        for (semaphore, value) in [destination, chroma].into_iter().flatten() {
            data.waits[data.wait_count] = semaphore;
            data.wait_values[data.wait_count] = value;
            data.wait_count += 1;
            data.signals[data.signal_count] = semaphore;
            data.signal_values[data.signal_count] = value.checked_add(1)?;
            data.signal_count += 1;
        }
        Some(data)
    }

    pub(crate) fn waits(&self) -> &[vk::Semaphore] { &self.waits[..self.wait_count] }
    pub(crate) fn wait_values(&self) -> &[u64] { &self.wait_values[..self.wait_count] }
    pub(crate) fn signals(&self) -> &[vk::Semaphore] { &self.signals[..self.signal_count] }
    pub(crate) fn signal_values(&self) -> &[u64] { &self.signal_values[..self.signal_count] }
}

// Match Vulkan's host-native u32 layout without allocation or pointer casts.
fn push_constant_bytes<const WORDS: usize, const BYTES: usize>(words: [u32; WORDS]) -> [u8; BYTES] {
    assert_eq!(BYTES, WORDS * 4);
    let mut bytes = [0; BYTES];
    for (out, word) in bytes.chunks_exact_mut(4).zip(words) {
        out.copy_from_slice(&word.to_ne_bytes());
    }
    bytes
}

pub(crate) fn resident_push_constants(words: [u32; 4]) -> [u8; 16] {
    push_constant_bytes(words)
}

#[cfg(any(test, target_os = "android"))]
pub(crate) fn ahb_push_constants(words: [u32; 8]) -> [u8; 32] {
    push_constant_bytes(words)
}

#[cfg(test)]
mod tests {
    use super::*;
    use ash::vk::Handle;

    fn sem(id: u64) -> vk::Semaphore { vk::Semaphore::from_raw(id) }

    #[test]
    fn binary_and_timeline_counts_and_order() {
        for wait in [vk::Semaphore::null(), sem(1)] {
            for (dst, uv) in [(None, None), (Some((sem(3), 9)), None),
                              (Some((sem(3), 9)), Some((sem(4), 12)))] {
                let data = AhbSubmitSync::new(wait, sem(2), dst, uv).unwrap();
                let mut expected_waits = Vec::new();
                let mut expected_wait_values = Vec::new();
                let mut expected_signals = vec![sem(2)];
                let mut expected_signal_values = vec![0];
                if wait != vk::Semaphore::null() {
                    expected_waits.push(wait);
                    expected_wait_values.push(0);
                }
                for (s, v) in [dst, uv].into_iter().flatten() {
                    expected_waits.push(s);
                    expected_wait_values.push(v);
                    expected_signals.push(s);
                    expected_signal_values.push(v+1);
                }
                assert_eq!(data.waits(), expected_waits.as_slice());
                assert_eq!(data.wait_values(), expected_wait_values.as_slice());
                assert_eq!(data.signals(), expected_signals.as_slice());
                assert_eq!(data.signal_values(), expected_signal_values.as_slice());
            }
        }
        assert!(AhbSubmitSync::new(sem(1), sem(2), Some((sem(3), u64::MAX)), None).is_none());
    }

    #[test]
    fn push_constants_match_previous_native_endian_packing() {
        let words = [1, 0x12345678, 1920, 1080, 2048, 1088, 1, 0];
        let reference: Vec<_> = words.into_iter().flat_map(u32::to_ne_bytes).collect();
        assert_eq!(ahb_push_constants(words).as_slice(), reference.as_slice());
        let mut state = 613u32;
        for _ in 0..10_000 {
            let words: [u32; 4] = std::array::from_fn(|_| {
                state ^= state << 13; state ^= state >> 17; state ^= state << 5; state
            });
            let reference: Vec<_> = words.into_iter().flat_map(u32::to_ne_bytes).collect();
            assert_eq!(resident_push_constants(words).as_slice(), reference.as_slice());
        }
    }
}
