// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include "ambient_gles_contract.h"
#include <vector>
#include <cstring>

namespace ambient::melonds {

// Only the reviewed, tightly packed 16-bit palette/VRAM inputs use this
// helper. Preserve the caller's pixel-store and buffer bindings explicitly;
// the pointers are CPU memory, not offsets into unpack/pack buffers.
class PixelStoreGuard {
public:
    explicit PixelStoreGuard(bool upload) : upload_(upload) {
        const GLenum parameters[] = {
            static_cast<GLenum>(upload ? GL_UNPACK_ALIGNMENT : GL_PACK_ALIGNMENT),
            static_cast<GLenum>(upload ? GL_UNPACK_ROW_LENGTH : GL_PACK_ROW_LENGTH),
            static_cast<GLenum>(upload ? GL_UNPACK_SKIP_ROWS : GL_PACK_SKIP_ROWS),
            static_cast<GLenum>(upload ? GL_UNPACK_SKIP_PIXELS : GL_PACK_SKIP_PIXELS),
        };
        for (unsigned i=0;i<4;++i) {
            keys_[i]=parameters[i]; glGetIntegerv(keys_[i], &values_[i]);
            glPixelStorei(keys_[i], i==0 ? 1 : 0);
        }
        if (upload_) {
            glGetIntegerv(GL_UNPACK_IMAGE_HEIGHT,&imageHeight_);
            glGetIntegerv(GL_UNPACK_SKIP_IMAGES,&skipImages_);
            glPixelStorei(GL_UNPACK_IMAGE_HEIGHT,0);
            glPixelStorei(GL_UNPACK_SKIP_IMAGES,0);
        }
        glGetIntegerv(upload_ ? GL_PIXEL_UNPACK_BUFFER_BINDING : GL_PIXEL_PACK_BUFFER_BINDING,&buffer_);
        glBindBuffer(upload_ ? GL_PIXEL_UNPACK_BUFFER : GL_PIXEL_PACK_BUFFER,0);
    }
    ~PixelStoreGuard() {
        glBindBuffer(upload_ ? GL_PIXEL_UNPACK_BUFFER : GL_PIXEL_PACK_BUFFER,GLuint(buffer_));
        if (upload_) {
            glPixelStorei(GL_UNPACK_IMAGE_HEIGHT,imageHeight_);
            glPixelStorei(GL_UNPACK_SKIP_IMAGES,skipImages_);
        }
        for (unsigned i=0;i<4;++i) glPixelStorei(keys_[i],values_[i]);
    }
    PixelStoreGuard(const PixelStoreGuard&) = delete;
    PixelStoreGuard& operator=(const PixelStoreGuard&) = delete;
private:
    bool upload_;
    GLenum keys_[4]{};
    GLint values_[4]{}, imageHeight_=0, skipImages_=0, buffer_=0;
};

inline size_t pixelCount(GLsizei width, GLsizei height, GLsizei depth=1) {
    // All pinned palette and capture calls fit inside one 256x256 DS
    // VRAM image. Fail closed if a later upstream introduces other sizes.
    if (width <= 0 || height <= 0 || depth != 1 || width>256 || height>256)
        return 0;
    return size_t(width)*size_t(height);
}
inline const uint16_t* convertUpload(const void* data,size_t count) {
    static thread_local std::vector<uint16_t> scratch;
    scratch.resize(count);
    const auto* src=static_cast<const unsigned char*>(data);
    for (size_t i=0;i<count;++i) {
        uint16_t word;
        std::memcpy(&word,src+2*i,2);
        scratch[i]=dsToGles5551(word);
    }
    return scratch.data();
}
inline void upload5551_2D(GLenum target,GLint level,GLint x,GLint y,
                          GLsizei width,GLsizei height,GLenum format,
                          GLenum, const void* data) {
    const auto count=pixelCount(width,height);
    if (!data || !count || format!=GL_RGBA) return;
    PixelStoreGuard guard(true);
    glTexSubImage2D(target,level,x,y,width,height,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,
                    convertUpload(data,count));
}
inline void upload5551_3D(GLenum target,GLint level,GLint x,GLint y,GLint z,
                          GLsizei width,GLsizei height,GLsizei depth,GLenum format,
                          GLenum, const void* data) {
    const auto count=pixelCount(width,height,depth);
    if (!data || !count || format!=GL_RGBA) return;
    PixelStoreGuard guard(true);
    glTexSubImage3D(target,level,x,y,z,width,height,depth,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,
                    convertUpload(data,count));
}
inline void read5551(GLint x,GLint y,GLsizei width,GLsizei height,GLenum format,
                     GLenum, void* data) {
    const auto count=pixelCount(width,height);
    if (!data || !count || format!=GL_RGBA) return;
    static thread_local std::vector<uint8_t> scratch;
    scratch.resize(count*4);
    PixelStoreGuard guard(false);
    // GLES guarantees normalized fixed-point color readback as RGBA/ubyte.
    // Avoid relying on EXT_read_format_bgra or a driver-selected packed type.
    // Read errors must not overwrite VRAM with stale scratch pixels.
    if (glGetError()!=GL_NO_ERROR) return;
    glReadPixels(x,y,width,height,GL_RGBA,GL_UNSIGNED_BYTE,scratch.data());
    if (glGetError()!=GL_NO_ERROR) return;
    auto* out=static_cast<unsigned char*>(data);
    for (size_t i=0;i<count;++i) {
        const auto* p=scratch.data()+4*i;
        const auto word=rgba8ToDs5551(p[0],p[1],p[2],p[3]);
        std::memcpy(out+2*i,&word,2);
    }
}
} // namespace ambient::melonds
