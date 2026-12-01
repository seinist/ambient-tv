// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <limits>

namespace ambient::melonds {

// The pinned melonDS state format stores native-endian u32 lengths. Its
// public constructor accepts u32, not size_t. All supported candidate ABIs
// share this format; no state bytes or versions are changed by this gate.
inline bool validSavestateBufferSize(std::size_t bytes) noexcept {
    return bytes>=16&&bytes<=std::numeric_limits<std::uint32_t>::max();
}

// Validate the global and per-section envelopes before the engine's
// section scanner can follow any length. This is not a semantic check of
// the emulated memory/register payload or of ROM/renderer compatibility.
inline bool validSavestateEnvelope(const void* data,std::size_t bytes) noexcept {
    if(!data||!validSavestateBufferSize(bytes)||bytes==16)return false;
    const auto* p=static_cast<const unsigned char*>(data);
    if(std::memcmp(p,"MELN",4)!=0)return false;
    std::uint32_t total=0;
    std::memcpy(&total,p+8,sizeof(total));
    if(total!=bytes)return false;
    std::size_t offset=16;
    while(offset<bytes){
        const auto remaining=bytes-offset;
        if(remaining<16)return false;
        std::uint32_t length=0;
        std::memcpy(&length,p+offset+4,sizeof(length));
        if(length<16||length>remaining)return false;
        offset+=length;
    }
    return offset==bytes;
}

} // namespace ambient::melonds
