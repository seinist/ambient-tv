// SPDX-License-Identifier: GPL-3.0-or-later
#include <array>
#include <cassert>
#include <cstdint>
#include <cstring>
#include <cstdio>
using GLenum=unsigned;
using GLint=int;
using GLuint=unsigned;
using GLsizei=int;
enum : GLenum {
    GL_UNPACK_ALIGNMENT=1, GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS, GL_UNPACK_SKIP_PIXELS,
    GL_PACK_ALIGNMENT, GL_PACK_ROW_LENGTH, GL_PACK_SKIP_ROWS, GL_PACK_SKIP_PIXELS,
    GL_UNPACK_IMAGE_HEIGHT, GL_UNPACK_SKIP_IMAGES,
    GL_PIXEL_UNPACK_BUFFER_BINDING, GL_PIXEL_PACK_BUFFER_BINDING,
    GL_PIXEL_UNPACK_BUFFER, GL_PIXEL_PACK_BUFFER, GL_RGBA, GL_UNSIGNED_SHORT_5_5_5_1,
    GL_UNSIGNED_BYTE, GL_TEXTURE_2D, GL_TEXTURE_2D_ARRAY,
    GL_NO_ERROR=0, GL_INVALID_OPERATION=1282
};
static std::array<GLint, 20> state{};
static GLenum error=GL_NO_ERROR;
static bool failRead=false;
static unsigned uploads=0, reads=0;
static std::array<uint16_t,4> uploaded{};
static void glGetIntegerv(GLenum key, GLint* value) { *value=state.at(key); }
static void glPixelStorei(GLenum key, GLint value) { state.at(key)=value; }
static void glBindBuffer(GLenum key, GLuint value) {
    state.at(key==GL_PIXEL_UNPACK_BUFFER ? GL_PIXEL_UNPACK_BUFFER_BINDING : GL_PIXEL_PACK_BUFFER_BINDING)=value;
}
static void checkUpload(GLsizei w,GLsizei h,GLenum format,GLenum type,const void* p) {
    assert(w==2 && h==2 && format==GL_RGBA && type==GL_UNSIGNED_SHORT_5_5_5_1);
    assert(state[GL_UNPACK_ALIGNMENT]==1 && state[GL_UNPACK_ROW_LENGTH]==0);
    assert(state[GL_UNPACK_SKIP_ROWS]==0 && state[GL_UNPACK_SKIP_PIXELS]==0);
    assert(state[GL_UNPACK_IMAGE_HEIGHT]==0 && state[GL_UNPACK_SKIP_IMAGES]==0);
    assert(state[GL_PIXEL_UNPACK_BUFFER_BINDING]==0);
    std::memcpy(uploaded.data(),p,8); ++uploads;
}
static void glTexSubImage2D(GLenum t,GLint,GLint,GLint,GLsizei w,GLsizei h,GLenum f,GLenum type,const void* p) {
    assert(t==GL_TEXTURE_2D); checkUpload(w,h,f,type,p);
}
static void glTexSubImage3D(GLenum t,GLint,GLint,GLint,GLint z,GLsizei w,GLsizei h,GLsizei depth,GLenum f,GLenum type,const void* p) {
    assert(t==GL_TEXTURE_2D_ARRAY && z==1 && depth==1); checkUpload(w,h,f,type,p);
}
static GLenum glGetError() { const auto e=error;error=GL_NO_ERROR;return e; }
static void glReadPixels(GLint,GLint,GLsizei w,GLsizei h,GLenum f,GLenum type,void* p) {
    assert(w==2 && h==2 && f==GL_RGBA && type==GL_UNSIGNED_BYTE);
    assert(state[GL_PACK_ALIGNMENT]==1 && state[GL_PACK_ROW_LENGTH]==0);
    assert(state[GL_PACK_SKIP_ROWS]==0 && state[GL_PACK_SKIP_PIXELS]==0);
    assert(state[GL_PIXEL_PACK_BUFFER_BINDING]==0);
    ++reads;
    if(failRead){ error=GL_INVALID_OPERATION; return; }
    const uint8_t rgba[]={255,0,0,255,0,255,0,0,0,0,255,255,255,255,255,255};
    std::memcpy(p,rgba,sizeof(rgba));
}
#include "ambient_gles_pixels.h"
int main() {
    using namespace ambient::melonds;
    for(unsigned i=1;i<state.size();++i) state[i]=int(i+7);
    state[GL_PACK_ALIGNMENT]=state[GL_UNPACK_ALIGNMENT]=8;
    const auto saved=state;
    const std::array<uint16_t,4> input={0x801f,0x03e0,0xfc00,0xffff};
    const std::array<uint16_t,4> expected={0xf801,0x07c0,0x003f,0xffff};
    // Unaligned DS memory must not require a uint16_t-aligned source.
    std::array<uint8_t,10> bytes{};
    std::memcpy(bytes.data()+1,input.data(),8);
    upload5551_2D(GL_TEXTURE_2D,0,0,0,2,2,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,bytes.data()+1);
    assert(uploads==1 && uploaded==expected && state==saved);
    upload5551_3D(GL_TEXTURE_2D_ARRAY,0,0,0,1,2,2,1,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,bytes.data()+1);
    assert(uploads==2 && uploaded==expected && state==saved);
    upload5551_3D(GL_TEXTURE_2D_ARRAY,0,0,0,1,2,2,2,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,bytes.data()+1);
    upload5551_2D(GL_TEXTURE_2D,0,0,0,257,2,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,bytes.data()+1);
    assert(uploads==2 && state==saved);
    bytes.fill(0x5a);
    read5551(0,0,2,2,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,bytes.data()+1);
    assert(reads==1 && state==saved && bytes.front()==0x5a && bytes.back()==0x5a);
    std::array<uint16_t,4> capture{};
    std::memcpy(capture.data(),bytes.data()+1,8);
    assert(capture==input);
    const auto captured=bytes;
    failRead=true;
    read5551(0,0,2,2,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,bytes.data()+1);
    assert(reads==2 && state==saved && bytes==captured);
    failRead=false;error=GL_INVALID_OPERATION;
    read5551(0,0,2,2,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,bytes.data()+1);
    assert(reads==2 && state==saved && bytes==captured);
    read5551(0,0,0,2,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,bytes.data()+1);
    assert(reads==2 && state==saved && bytes==captured);
    std::puts("PASS GLES DS packed uploads and capture: exact colors, state restoration and failed-read retention");
}
