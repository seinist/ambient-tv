// SPDX-License-Identifier: GPL-3.0-or-later
// Real EGL/GLES validation, separate from the mock state-contract tests.
#include <EGL/egl.h>
#include <GLES3/gl32.h>
#include <algorithm>
#include <cstdio>
#include <cstdlib>
#include <vector>
#include "ambient_gles_pixels.h"

static void require(bool condition,const char* message) {
    if (!condition) {
        std::fprintf(stderr,"%s: EGL=0x%x GL=0x%x\n",message,eglGetError(),glGetError());
        std::exit(1);
    }
}
int main() {
    using namespace ambient::melonds;
    EGLDisplay display=eglGetDisplay(EGL_DEFAULT_DISPLAY);
    require(display!=EGL_NO_DISPLAY && eglInitialize(display,nullptr,nullptr),"EGL initialization");
    require(eglBindAPI(EGL_OPENGL_ES_API),"EGL ES API");
    const EGLint configAttrs[]={EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,EGL_RENDERABLE_TYPE,EGL_OPENGL_ES3_BIT,
        EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_NONE};
    EGLConfig config{}; EGLint count=0;
    require(eglChooseConfig(display,configAttrs,&config,1,&count) && count==1,"ES3 config");
    const EGLint surfaceAttrs[]={EGL_WIDTH,256,EGL_HEIGHT,256,EGL_NONE};
    EGLSurface surface=eglCreatePbufferSurface(display,config,surfaceAttrs);
    const EGLint contextAttrs[]={EGL_CONTEXT_MAJOR_VERSION,3,EGL_CONTEXT_MINOR_VERSION,2,EGL_NONE};
    EGLContext context=eglCreateContext(display,config,EGL_NO_CONTEXT,contextAttrs);
    require(surface!=EGL_NO_SURFACE && context!=EGL_NO_CONTEXT &&
        eglMakeCurrent(display,surface,surface,context),"ES 3.2 context");
    GLint major=0,minor=0;
    glGetIntegerv(GL_MAJOR_VERSION,&major); glGetIntegerv(GL_MINOR_VERSION,&minor);
    require(major>3 || (major==3 && minor>=2),"ES 3.2 actual driver");
    std::printf("GLES: %s / %s\n",glGetString(GL_VERSION),glGetString(GL_RENDERER));
    GLuint texture[2]{},fb{};
    glGenTextures(2,texture);
    glBindTexture(GL_TEXTURE_2D,texture[0]);
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
    glTexImage2D(GL_TEXTURE_2D,0,GL_RGB5_A1,256,256,0,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,nullptr);
    glBindTexture(GL_TEXTURE_2D_ARRAY,texture[1]);
    glTexParameteri(GL_TEXTURE_2D_ARRAY,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D_ARRAY,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
    glTexImage3D(GL_TEXTURE_2D_ARRAY,0,GL_RGB5_A1,256,256,2,0,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,nullptr);
    glGenFramebuffers(1,&fb);
    glBindFramebuffer(GL_FRAMEBUFFER,fb);
    GLenum attachment=GL_COLOR_ATTACHMENT0;
    glDrawBuffers(1,&attachment);
    glReadBuffer(attachment);
    require(glGetError()==GL_NO_ERROR,"packed texture allocation");
    std::vector<uint16_t> input(65536),output(65536);
    for (unsigned i=0;i<input.size();++i) input[i]=uint16_t(i);
    glDisable(GL_DITHER);
    // Verify every possible packed DS word through real driver storage,
    // conversion to RGBA8 on readback and reconstruction.
    for (unsigned pass=0;pass<2;++pass) {
        if (pass==0) {
            glBindTexture(GL_TEXTURE_2D,texture[0]);
            upload5551_2D(GL_TEXTURE_2D,0,0,0,256,256,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,input.data());
            glFramebufferTexture2D(GL_FRAMEBUFFER,attachment,GL_TEXTURE_2D,texture[0],0);
        } else {
            glBindTexture(GL_TEXTURE_2D_ARRAY,texture[1]);
            upload5551_3D(GL_TEXTURE_2D_ARRAY,0,0,0,1,256,256,1,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,input.data());
            glFramebufferTextureLayer(GL_FRAMEBUFFER,attachment,texture[1],0,1);
        }
        require(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE,"packed framebuffer completeness");
        require(glGetError()==GL_NO_ERROR,"packed upload");
        std::fill(output.begin(),output.end(),0);
        read5551(0,0,256,256,GL_RGBA,GL_UNSIGNED_SHORT_5_5_5_1,output.data());
        require(glGetError()==GL_NO_ERROR,"packed readback");
        require(input==output,"all packed DS colors match after driver roundtrip");
    }
    glDeleteFramebuffers(1,&fb);
    glDeleteTextures(2,texture);
    require(glGetError()==GL_NO_ERROR,"resource retirement");
    eglMakeCurrent(display,EGL_NO_SURFACE,EGL_NO_SURFACE,EGL_NO_CONTEXT);
    eglDestroyContext(display,context);eglDestroySurface(display,surface);eglTerminate(display);
    std::puts("PASS 65536 DS words on actual GLES texture and array-layer readback");
}
