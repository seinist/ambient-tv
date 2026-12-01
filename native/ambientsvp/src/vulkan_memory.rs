//! Memory selection for ordinary, non-transient Vulkan video images.
use ash::vk;

/// Honor the allocation's compatible type mask, exclude protected and lazy
/// allocations, and prefer device-local memory. AHB imports can use another
/// compatible ordinary type, but internal GPU-only images can require locality.
pub(crate) fn select_nontransient_memory_type(
    memory: &vk::PhysicalDeviceMemoryProperties,
    bits: u32,
    require_local: bool,
) -> Option<u32> {
    let excluded = vk::MemoryPropertyFlags::PROTECTED | vk::MemoryPropertyFlags::LAZILY_ALLOCATED;
    let mut fallback = None;
    for (i, ty) in memory.memory_types.iter().take(memory.memory_type_count as usize).enumerate() {
        let flags = ty.property_flags;
        if bits & (1u32 << i) == 0 || flags.intersects(excluded) {
            continue;
        }
        if flags.contains(vk::MemoryPropertyFlags::DEVICE_LOCAL) {
            return Some(i as u32);
        }
        if !require_local && fallback.is_none() {
            fallback = Some(i as u32);
        }
    }
    fallback
}

#[cfg(test)]
mod tests {
    use super::*;
    use vk::MemoryPropertyFlags as F;

    fn memory(flags: &[F]) -> vk::PhysicalDeviceMemoryProperties {
        let mut properties = vk::PhysicalDeviceMemoryProperties::default();
        properties.memory_type_count = flags.len() as u32;
        for (ty, flags) in properties.memory_types.iter_mut().zip(flags) {
            ty.property_flags = *flags;
        }
        properties
    }

    #[test]
    fn rejects_lazy_and_protected_even_when_device_local() {
        let m = memory(&[
            F::DEVICE_LOCAL | F::LAZILY_ALLOCATED,
            F::DEVICE_LOCAL | F::PROTECTED,
            F::HOST_VISIBLE,
            F::DEVICE_LOCAL,
        ]);
        assert_eq!(select_nontransient_memory_type(&m, 0b1111, false), Some(3));
        assert_eq!(select_nontransient_memory_type(&m, 0b0111, false), Some(2));
        assert_eq!(select_nontransient_memory_type(&m, 0b0111, true), None);
        assert_eq!(select_nontransient_memory_type(&m, 0b0011, false), None);
    }

    #[test]
    fn respects_mask_count_and_first_compatible_choice() {
        let m = memory(&[F::HOST_VISIBLE, F::HOST_COHERENT, F::DEVICE_LOCAL, F::DEVICE_LOCAL]);
        assert_eq!(select_nontransient_memory_type(&m, 0b1111, true), Some(2));
        assert_eq!(select_nontransient_memory_type(&m, 0b1010, false), Some(3));
        assert_eq!(select_nontransient_memory_type(&m, 0b0011, false), Some(0));
        assert_eq!(select_nontransient_memory_type(&m, 0b0010, false), Some(1));
        assert_eq!(select_nontransient_memory_type(&m, 1 << 4, false), None);
        assert_eq!(select_nontransient_memory_type(&m, 0, false), None);
        let full = memory(&[F::DEVICE_LOCAL; 32]);
        assert_eq!(select_nontransient_memory_type(&full, 1u32 << 31, true), Some(31));
    }
}
