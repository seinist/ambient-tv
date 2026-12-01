//! Shared memory selection for ordinary, non-transient Vulkan allocations.
use ash::vk;

/// Select the first compatible ordinary memory type satisfying required flags.
/// If preferred flags are supplied, prefer the first eligible type satisfying
/// them; otherwise keep the driver's first eligible type. Neither a preference
/// nor a fallback can waive the allocation mask or the required flags.
///
/// Protected and lazily allocated memory are outside this policy, even when
/// the driver reports them in the mask: these buffers/images are not protected
/// or transient attachments.
pub(crate) fn select_ordinary_memory_type(
    memory: &vk::PhysicalDeviceMemoryProperties,
    bits: u32,
    required: vk::MemoryPropertyFlags,
    preferred: vk::MemoryPropertyFlags,
) -> Option<u32> {
    let excluded = vk::MemoryPropertyFlags::PROTECTED | vk::MemoryPropertyFlags::LAZILY_ALLOCATED;
    let mut fallback = None;
    for (i, ty) in memory.memory_types.iter().take(memory.memory_type_count as usize).enumerate() {
        let flags = ty.property_flags;
        if bits & (1u32 << i) == 0 || flags.intersects(excluded) || !flags.contains(required) {
            continue;
        }
        if flags.contains(preferred) {
            return Some(i as u32);
        }
        if fallback.is_none() {
            fallback = Some(i as u32);
        }
    }
    fallback
}

/// AHB imports prefer local memory but may use another compatible ordinary
/// type. Internally owned GPU-only images require local memory.
#[cfg(any(test, target_os = "android"))]
pub(crate) fn select_nontransient_memory_type(
    memory: &vk::PhysicalDeviceMemoryProperties,
    bits: u32,
    require_local: bool,
) -> Option<u32> {
    let local = vk::MemoryPropertyFlags::DEVICE_LOCAL;
    let required = if require_local { local } else { vk::MemoryPropertyFlags::empty() };
    select_ordinary_memory_type(memory, bits, required, local)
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
    fn explicit_requirements_and_preferences_do_not_weaken_eligibility() {
        let coherent = F::HOST_VISIBLE | F::HOST_COHERENT;
        let m = memory(&[
            F::HOST_VISIBLE,
            coherent | F::PROTECTED,
            coherent,
            coherent | F::DEVICE_LOCAL,
            F::DEVICE_LOCAL | F::LAZILY_ALLOCATED,
            F::DEVICE_LOCAL,
        ]);
        // Existing host readback keeps the first legal coherent allocation.
        assert_eq!(select_ordinary_memory_type(&m, 0b111111, coherent, F::empty()), Some(2));
        // A preference is not a requirement, and never overrides the mask.
        assert_eq!(select_ordinary_memory_type(&m, 0b111111, coherent, F::DEVICE_LOCAL), Some(3));
        assert_eq!(select_ordinary_memory_type(&m, 0b111011, coherent, F::DEVICE_LOCAL), Some(3));
        assert_eq!(select_ordinary_memory_type(&m, 0b110111, coherent, F::DEVICE_LOCAL), Some(2));
        assert_eq!(select_ordinary_memory_type(&m, 0b100011, coherent, F::DEVICE_LOCAL), None);
        // Motion-field buffers require ordinary device-local memory.
        assert_eq!(select_ordinary_memory_type(&m, 0b110000, F::DEVICE_LOCAL, F::empty()), Some(5));
        assert_eq!(select_ordinary_memory_type(&m, 0b010000, F::DEVICE_LOCAL, F::empty()), None);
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
