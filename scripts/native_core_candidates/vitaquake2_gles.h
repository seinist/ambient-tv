/* OpenGL ES backend for vitaQuake II's fixed-function OpenGL renderer (ref_gl).
 * Android has no desktop OpenGL; this file provides the qgl* entry points. */
#ifndef AMBIENT_GLES_H
#define AMBIENT_GLES_H

#include <GLES2/gl2.h>
#include <libretro.h>

typedef double GLdouble;
typedef double GLclampd;

/* Fixed-function names ref_gl uses which OpenGL ES 2 does not define. */
#define GL_MODELVIEW 0x1700
#define GL_PROJECTION 0x1701
#define GL_MODELVIEW_MATRIX 0x0BA6
#define GL_ALPHA_TEST 0x0BC0
#define GL_VERTEX_ARRAY 0x8074
#define GL_COLOR_ARRAY 0x8076
#define GL_TEXTURE_COORD_ARRAY 0x8078
#define GL_TEXTURE_ENV 0x2300
#define GL_TEXTURE_ENV_MODE 0x2200
#define GL_MODULATE 0x2100
#define GL_INTENSITY 0x8049
#define GL_FILL 0x1B02
#define GL_FLAT 0x1D00
#define GL_SMOOTH 0x1D01

#ifdef __cplusplus
extern "C" {
#endif

/* Fills in the hardware callback and points every qgl* function at this backend. */
void ambient_gles_configure(struct retro_hw_render_callback *hw, retro_log_printf_t log);
/* A new context: compiles the shaders and restores the lightmaps. False if it is unusable. */
bool ambient_gles_context_reset(void);
/* The context is going away; nothing is drawn until the next reset. */
void ambient_gles_context_destroy(void);
void ambient_gles_begin_frame(GLuint framebuffer);
void ambient_gles_end_frame(void);
/* Draws [count] consecutive vertices of the current client arrays. */
void ambient_gles_draw(GLenum mode, int count);
/* Forgets the session, including the lightmap copies kept for a lost context. */
void ambient_gles_release(void);

#ifdef __cplusplus
}
#endif
#endif
