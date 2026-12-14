//! Ordinary Vulkan allocations on an immutable physical device.
//! Match native/vulkan/ordinary_image_memory.h: reject protected and lazy
//! types, preserve first-compatible ordering and the caller's locality policy.
//! Cache the type masks, never the individual resource's compatibility bits.
use ash::vk;

// Owner-local policy, not live VK_EXT_memory_budget telemetry. Use the
// largest local heap, never sum potentially different memory domains.
#[cfg(any(test,target_os="android"))]
pub(crate) fn local_image_budget(memory:&vk::PhysicalDeviceMemoryProperties,divisor:u64,cap:u64)->u64{
    if divisor==0{return 0;}
    memory.memory_heaps.iter().take(memory.memory_heap_count as usize)
        .filter(|heap|heap.flags.contains(vk::MemoryHeapFlags::DEVICE_LOCAL))
        .map(|heap|heap.size/divisor).max().unwrap_or(0).min(cap)
}

pub(crate) struct OrdinaryMemoryTypes {
    ordinary: u32,
    by_flag: [u32; 32],
}

impl OrdinaryMemoryTypes {
    pub(crate) fn new(properties: &vk::PhysicalDeviceMemoryProperties) -> Self {
        let mut result = Self { ordinary: 0, by_flag: [0; 32] };
        for (i, ty) in properties.memory_types.iter()
            .take(properties.memory_type_count as usize).enumerate() {
            let flags = ty.property_flags;
            if flags.intersects(vk::MemoryPropertyFlags::PROTECTED |
                vk::MemoryPropertyFlags::LAZILY_ALLOCATED) {
                continue;
            }
            let bit = 1u32 << i;
            result.ordinary |= bit;
            let mut raw = flags.as_raw();
            while raw != 0 {
                result.by_flag[raw.trailing_zeros() as usize] |= bit;
                raw &= raw - 1;
            }
        }
        result
    }

    fn first(mask: u32) -> Option<u32> {
        (mask != 0).then(|| mask.trailing_zeros())
    }

    pub(crate) fn required(&self, bits: u32, flags: vk::MemoryPropertyFlags) -> Option<u32> {
        let mut candidates = bits & self.ordinary;
        let mut required = flags.as_raw();
        while required != 0 && candidates != 0 {
            candidates &= self.by_flag[required.trailing_zeros() as usize];
            required &= required - 1;
        }
        Self::first(candidates)
    }

    #[cfg(any(target_os = "android", test))]
    pub(crate) fn prefer_device_local(&self, bits: u32) -> Option<u32> {
        let candidates = bits & self.ordinary;
        let local = candidates & self.by_flag[
            vk::MemoryPropertyFlags::DEVICE_LOCAL.as_raw().trailing_zeros() as usize];
        Self::first(if local != 0 { local } else { candidates })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn next(state: &mut u32) -> u32 {
        *state ^= *state << 13;
        *state ^= *state >> 17;
        *state ^= *state << 5;
        *state
    }
    fn reference(p: &vk::PhysicalDeviceMemoryProperties, bits: u32,
        required: vk::MemoryPropertyFlags) -> Option<u32> {
        p.memory_types.iter().take(p.memory_type_count as usize).enumerate()
            .find(|(i, ty)| bits & (1u32 << *i) != 0 &&
                ty.property_flags.contains(required) &&
                !ty.property_flags.intersects(vk::MemoryPropertyFlags::PROTECTED |
                    vk::MemoryPropertyFlags::LAZILY_ALLOCATED))
            .map(|(i, _)| i as u32)
    }

    #[test]
    fn cached_masks_match_reference_and_keep_resource_bits_distinct() {
        let mut state = 613u32;
        for _ in 0..100_000 {
            let mut p = vk::PhysicalDeviceMemoryProperties::default();
            p.memory_type_count = next(&mut state) % 40;
            for ty in &mut p.memory_types {
                ty.property_flags = vk::MemoryPropertyFlags::from_raw(next(&mut state));
            }
            let types = OrdinaryMemoryTypes::new(&p);
            for _ in 0..3 {
                let bits = next(&mut state);
                let required = vk::MemoryPropertyFlags::from_raw(next(&mut state) & 0x7f);
                let local = vk::MemoryPropertyFlags::DEVICE_LOCAL;
                assert_eq!(types.required(bits, required), reference(&p, bits, required));
                assert_eq!(types.required(bits, local), reference(&p, bits, local));
                assert_eq!(types.prefer_device_local(bits), reference(&p, bits, local)
                    .or_else(|| reference(&p, bits, vk::MemoryPropertyFlags::empty())));
            }
        }
    }

    #[test]
    fn local_heap_policy_does_not_sum_or_use_nonlocal_heaps() {
        let mut p=vk::PhysicalDeviceMemoryProperties::default();
        p.memory_heap_count=3;
        p.memory_heaps[0].size=u64::MAX;
        p.memory_heaps[1].size=1024;
        p.memory_heaps[1].flags=vk::MemoryHeapFlags::DEVICE_LOCAL;
        p.memory_heaps[2].size=512;
        p.memory_heaps[2].flags=vk::MemoryHeapFlags::DEVICE_LOCAL;
        assert_eq!(local_image_budget(&p,8,512),128);
        assert_eq!(local_image_budget(&p,64,512),16);
        assert_eq!(local_image_budget(&p,8,64),64);
        assert_eq!(local_image_budget(&p,0,512),0);
        p.memory_heap_count=1;
        assert_eq!(local_image_budget(&p,8,512),0);
    }

    #[test]
    fn bit_31_and_incompatible_memory_never_fall_back_to_protected_or_lazy() {
        let mut p = vk::PhysicalDeviceMemoryProperties::default();
        p.memory_type_count = 32;
        let local = vk::MemoryPropertyFlags::DEVICE_LOCAL;
        let host = vk::MemoryPropertyFlags::HOST_VISIBLE;
        p.memory_types[0].property_flags = host;
        p.memory_types[29].property_flags = local | vk::MemoryPropertyFlags::LAZILY_ALLOCATED;
        p.memory_types[30].property_flags = local | vk::MemoryPropertyFlags::PROTECTED;
        p.memory_types[31].property_flags = local | host;
        let types = OrdinaryMemoryTypes::new(&p);
        assert_eq!(types.required(0xe0000001, host), Some(0));
        assert_eq!(types.prefer_device_local(0xe0000001), Some(31));
        assert_eq!(types.prefer_device_local(0x60000001), Some(0));
        assert_eq!(types.required(0x60000001, local), None);
        assert_eq!(types.required(0x60000000, vk::MemoryPropertyFlags::empty()), None);
        assert_eq!(types.required(0, host), None);
    }
}
