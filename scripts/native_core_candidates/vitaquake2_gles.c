/* OpenGL ES backend for vitaQuake II's fixed-function OpenGL renderer (ref_gl).
 *
 * ref_gl issues one small draw per polygon. Consecutive draws with the same state are
 * collected as indexed triangles, so the driver sees a few large draws instead. Order and
 * vertices are preserved; state is compared and applied only when a batch is submitted.
 *
 * As on the renderer's original vitaGL target, a disabled texture coordinate array means
 * an untextured draw (shadows, shells, beams and the full-screen colour blend rely on it).
 *
 * This file is free software; you can redistribute it and/or modify it under the terms of
 * the GNU General Public License, version 2 or later, like the core it is built into. */
#include <math.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

typedef struct { unsigned width, height; } viddef_t;  /* As every ref_gl file: before the header. */
#include "gl_local.h"

/* Texture names are fixed by ref_gl: 1024.. lightmaps, 1153.. images, 0 for cinematics. */
#define TEXTURES (TEXNUM_IMAGES + MAX_GLTEXTURES)
#define LIGHTMAPS_END TEXNUM_IMAGES
#define MAX_VERTICES 65532
#define MAX_BATCH_INDICES (MAX_VERTICES * 3)
#define STACK_DEPTH 32

typedef struct { float position[3], texcoord[2]; uint8_t color[4]; } vertex_t;
enum { FORMAT_RGBA, FORMAT_RGB, FORMAT_INTENSITY, FORMAT_LUMINANCE };
typedef struct {
   GLuint name;
   int format, width, height, min_filter, mag_filter, wrap_s, wrap_t;
   uint32_t *copy;            /* Lightmaps only: ref_gl cannot rebuild them for a new context. */
} texture_t;
/* Everything a draw depends on. Only 32-bit members: compared with memcmp. */
typedef struct {
   int32_t texture, textured, alpha_test;
   int32_t blend, cull, depth_test, scissor_test, stencil_test, depth_mask;
   int32_t blend_source, blend_target, cull_face, depth_function;
   int32_t stencil_function, stencil_reference, stencil_mask, stencil_fail, stencil_depth_fail, stencil_pass;
   int32_t viewport[4], scissor[4];
   int32_t transform;         /* Serial of the matrices in use. */
   float alpha_reference, depth_near, depth_far;
} state_t;
typedef struct { GLuint name; GLint transform, reference; int32_t serial; float alpha; } program_t;

static retro_log_printf_t log_line;
static bool ready;
static GLuint target, opaque_target;
static texture_t textures[TEXTURES];
static program_t shader_programs[4];
static state_t wanted, batched, applied;
static bool applied_known;
static int bound_program, bound_texture;

static float projection[STACK_DEPTH][16], modelview[STACK_DEPTH][16];
static int projection_top, modelview_top, transform_serial;
static GLenum matrix_mode = GL_MODELVIEW;
static float batch_transform[16];

static struct { const float *data; int enabled; } positions, colors, texcoords;
static float current_color[4] = { 1, 1, 1, 1 };
static int texture_enabled = 1, alpha_test_enabled, replace_mode = 1;

static vertex_t *vertices;
static uint16_t *batch_indices;
static int vertex_count, index_count;
static uint32_t *scratch;
static size_t scratch_size;

static void flush(void);

/* --- matrices ------------------------------------------------------------------------- */

static void identity(float *m)
{
   memset(m, 0, 16 * sizeof(*m));
   m[0] = m[5] = m[10] = m[15] = 1;
}

static void multiply(float *out, const float *a, const float *b)
{
   float result[16];
   int column, row;
   for (column = 0; column < 4; column++)
      for (row = 0; row < 4; row++)
         result[column * 4 + row] = a[row] * b[column * 4] + a[4 + row] * b[column * 4 + 1]
            + a[8 + row] * b[column * 4 + 2] + a[12 + row] * b[column * 4 + 3];
   memcpy(out, result, sizeof(result));
}

static float *matrix(void)
{
   return matrix_mode == GL_PROJECTION ? projection[projection_top] : modelview[modelview_top];
}

static void matrix_changed(void) { wanted.transform = ++transform_serial; }

static void apply_matrix(const float *m) { multiply(matrix(), matrix(), m); matrix_changed(); }

static void es_MatrixMode(GLenum mode) { matrix_mode = mode; }
static void es_LoadIdentity(void) { identity(matrix()); matrix_changed(); }
static void es_LoadMatrixf(const GLfloat *m) { memcpy(matrix(), m, 16 * sizeof(*m)); matrix_changed(); }

static void es_PushMatrix(void)
{
   float (*stack)[16] = matrix_mode == GL_PROJECTION ? projection : modelview;
   int *top = matrix_mode == GL_PROJECTION ? &projection_top : &modelview_top;
   if (*top + 1 >= STACK_DEPTH)
      return;
   memcpy(stack[*top + 1], stack[*top], sizeof(stack[0]));
   ++*top;
}

static void es_PopMatrix(void)
{
   int *top = matrix_mode == GL_PROJECTION ? &projection_top : &modelview_top;
   if (!*top)
      return;
   --*top;
   matrix_changed();
}

static void es_Translatef(GLfloat x, GLfloat y, GLfloat z)
{
   float m[16];
   identity(m);
   m[12] = x; m[13] = y; m[14] = z;
   apply_matrix(m);
}

static void es_Scalef(GLfloat x, GLfloat y, GLfloat z)
{
   float m[16];
   identity(m);
   m[0] = x; m[5] = y; m[10] = z;
   apply_matrix(m);
}

static void es_Rotatef(GLfloat angle, GLfloat x, GLfloat y, GLfloat z)
{
   float m[16], length = sqrtf(x * x + y * y + z * z);
   float radians = angle * (float)(M_PI / 180.0), s = sinf(radians), c = cosf(radians), t = 1 - c;
   if (length == 0)
      return;
   x /= length; y /= length; z /= length;
   identity(m);
   m[0] = x * x * t + c;     m[4] = x * y * t - z * s; m[8] = x * z * t + y * s;
   m[1] = y * x * t + z * s; m[5] = y * y * t + c;     m[9] = y * z * t - x * s;
   m[2] = z * x * t - y * s; m[6] = z * y * t + x * s; m[10] = z * z * t + c;
   apply_matrix(m);
}

static void es_Ortho(GLdouble left, GLdouble right, GLdouble bottom, GLdouble top, GLdouble near_z, GLdouble far_z)
{
   float m[16];
   identity(m);
   m[0] = 2 / (right - left); m[5] = 2 / (top - bottom); m[10] = -2 / (far_z - near_z);
   m[12] = -(right + left) / (right - left);
   m[13] = -(top + bottom) / (top - bottom);
   m[14] = -(far_z + near_z) / (far_z - near_z);
   apply_matrix(m);
}

static void es_Frustum(GLdouble left, GLdouble right, GLdouble bottom, GLdouble top, GLdouble near_z, GLdouble far_z)
{
   float m[16] = { 0 };
   m[0] = 2 * near_z / (right - left); m[5] = 2 * near_z / (top - bottom);
   m[8] = (right + left) / (right - left); m[9] = (top + bottom) / (top - bottom);
   m[10] = -(far_z + near_z) / (far_z - near_z); m[11] = -1;
   m[14] = -2 * far_z * near_z / (far_z - near_z);
   apply_matrix(m);
}

static void es_GetFloatv(GLenum name, GLfloat *values)
{
   if (name == GL_MODELVIEW_MATRIX)
      memcpy(values, modelview[modelview_top], sizeof(modelview[0]));
}

/* --- textures ------------------------------------------------------------------------- */

static void bind_texture(int index)
{
   texture_t *texture = &textures[index];
   if (!texture->name)
   {
      glGenTextures(1, &texture->name);
      /* The defaults of a new texture object. */
      texture->min_filter = GL_NEAREST_MIPMAP_LINEAR;
      texture->mag_filter = GL_LINEAR;
      texture->wrap_s = texture->wrap_t = GL_REPEAT;
      bound_texture = -1;
   }
   if (bound_texture == index)
      return;
   glBindTexture(GL_TEXTURE_2D, texture->name);
   bound_texture = index;
}

static int format_of(GLint internal)
{
   switch (internal)
   {
      case 3: case GL_RGB: return FORMAT_RGB;
      case GL_INTENSITY: return FORMAT_INTENSITY;
      case 1: case GL_LUMINANCE: return FORMAT_LUMINANCE;
      default: return FORMAT_RGBA;
   }
}

/* OpenGL ES does not convert: apply the internal format's channels here. */
static const uint32_t *convert(const uint32_t *pixels, int count, int format)
{
   uint8_t *out;
   int i;
   if (format == FORMAT_RGBA || !pixels)
      return pixels;
   if (scratch_size < (size_t)count)
   {
      uint32_t *grown = (uint32_t*)realloc(scratch, (size_t)count * sizeof(*scratch));
      if (!grown)
         return pixels;
      scratch = grown;
      scratch_size = (size_t)count;
   }
   memcpy(scratch, pixels, (size_t)count * sizeof(*scratch));
   out = (uint8_t*)scratch;
   for (i = 0; i < count; i++, out += 4)
   {
      if (format != FORMAT_RGB)
         out[1] = out[2] = out[0];
      out[3] = format == FORMAT_INTENSITY ? out[0] : 255;
   }
   return scratch;
}

static void es_BindTexture(GLenum kind, GLuint name) { if (name < TEXTURES) wanted.texture = (int32_t)name; }

static void es_TexImage2D(GLenum kind, GLint level, GLint internal, GLsizei width, GLsizei height, GLint border,
      GLenum format, GLenum type, const GLvoid *pixels)
{
   texture_t *texture = &textures[wanted.texture];
   if (level || width <= 0 || height <= 0)
      return;
   flush();
   texture->format = format_of(internal);
   texture->width = width;
   texture->height = height;
   pixels = convert((const uint32_t*)pixels, width * height, texture->format);
   if (wanted.texture >= TEXNUM_LIGHTMAPS && wanted.texture < LIGHTMAPS_END)
   {
      free(texture->copy);
      texture->copy = (uint32_t*)calloc((size_t)width * height, sizeof(uint32_t));
      if (texture->copy && pixels)
         memcpy(texture->copy, pixels, (size_t)width * height * sizeof(uint32_t));
   }
   if (!ready)
      return;
   bind_texture(wanted.texture);
   glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
}

static void es_TexSubImage2D(GLenum kind, GLint level, GLint x, GLint y, GLsizei width, GLsizei height,
      GLenum format, GLenum type, const GLvoid *pixels)
{
   texture_t *texture = &textures[wanted.texture];
   if (level || !pixels || x < 0 || y < 0 || width <= 0 || height <= 0
         || x + width > texture->width || y + height > texture->height)
      return;
   flush();
   pixels = convert((const uint32_t*)pixels, width * height, texture->format);
   if (texture->copy)
   {
      int row;
      for (row = 0; row < height; row++)
         memcpy(texture->copy + (size_t)(y + row) * texture->width + x, (const uint32_t*)pixels + (size_t)row * width,
               (size_t)width * sizeof(uint32_t));
   }
   if (!ready)
      return;
   bind_texture(wanted.texture);
   glTexSubImage2D(GL_TEXTURE_2D, 0, x, y, width, height, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
}

static void es_TexParameteri(GLenum kind, GLenum name, GLint value)
{
   texture_t *texture = &textures[wanted.texture];
   int *current;
   if (!ready)
      return;
   switch (name)
   {
      case GL_TEXTURE_MIN_FILTER: current = &texture->min_filter; break;
      case GL_TEXTURE_MAG_FILTER: current = &texture->mag_filter; break;
      case GL_TEXTURE_WRAP_S: current = &texture->wrap_s; break;
      case GL_TEXTURE_WRAP_T: current = &texture->wrap_t; break;
      default: return;
   }
   if (texture->name && *current == value)
      return;
   flush();
   bind_texture(wanted.texture);
   *current = value;
   glTexParameteri(GL_TEXTURE_2D, name, value);
}

static void es_GenerateMipmap(GLenum kind)
{
   if (!ready || !textures[wanted.texture].width)
      return;
   flush();
   bind_texture(wanted.texture);
   glGenerateMipmap(GL_TEXTURE_2D);
}

static void es_DeleteTextures(GLsizei count, const GLuint *names)
{
   GLsizei i;
   flush();
   for (i = 0; i < count; i++)
   {
      texture_t *texture;
      if (names[i] >= TEXTURES)
         continue;
      texture = &textures[names[i]];
      if (ready && texture->name)
         glDeleteTextures(1, &texture->name);
      free(texture->copy);
      memset(texture, 0, sizeof(*texture));
      if (bound_texture == (int)names[i])
         bound_texture = -1;
   }
}

static void es_TexEnvi(GLenum kind, GLenum name, GLint value)
{
   if (name == GL_TEXTURE_ENV_MODE)
      replace_mode = value == GL_REPLACE;
}

/* --- state ---------------------------------------------------------------------------- */

static void toggle(GLenum capability, int on)
{
   switch (capability)
   {
      case GL_TEXTURE_2D: texture_enabled = on; break;
      case GL_ALPHA_TEST: alpha_test_enabled = on; break;
      case GL_BLEND: wanted.blend = on; break;
      case GL_CULL_FACE: wanted.cull = on; break;
      case GL_DEPTH_TEST: wanted.depth_test = on; break;
      case GL_SCISSOR_TEST: wanted.scissor_test = on; break;
      case GL_STENCIL_TEST: wanted.stencil_test = on; break;
      default: break;
   }
}

static void es_Enable(GLenum capability) { toggle(capability, 1); }
static void es_Disable(GLenum capability) { toggle(capability, 0); }
static void es_BlendFunc(GLenum source, GLenum destination) { wanted.blend_source = source; wanted.blend_target = destination; }
static void es_DepthMask(GLboolean flag) { wanted.depth_mask = flag != GL_FALSE; }
static void es_DepthFunc(GLenum function) { wanted.depth_function = function; }
static void es_DepthRange(GLclampd near_z, GLclampd far_z) { wanted.depth_near = near_z; wanted.depth_far = far_z; }
static void es_CullFace(GLenum face) { wanted.cull_face = face; }
static void es_AlphaFunc(GLenum function, GLclampf reference) { wanted.alpha_reference = reference; }
static void es_PolygonMode(GLenum face, GLenum mode) { }

static void es_StencilFunc(GLenum function, GLint reference, GLuint mask)
{
   wanted.stencil_function = function; wanted.stencil_reference = reference; wanted.stencil_mask = (int32_t)mask;
}

static void es_StencilOp(GLenum fail, GLenum depth_fail, GLenum pass)
{
   wanted.stencil_fail = fail; wanted.stencil_depth_fail = depth_fail; wanted.stencil_pass = pass;
}

static void es_Viewport(GLint x, GLint y, GLsizei width, GLsizei height)
{
   wanted.viewport[0] = x; wanted.viewport[1] = y; wanted.viewport[2] = width; wanted.viewport[3] = height;
}

static void es_Scissor(GLint x, GLint y, GLsizei width, GLsizei height)
{
   wanted.scissor[0] = x; wanted.scissor[1] = y; wanted.scissor[2] = width; wanted.scissor[3] = height;
}

static void switch_capability(GLenum capability, int on, int before)
{
   if (applied_known && on == before)
      return;
   if (on)
      glEnable(capability);
   else
      glDisable(capability);
}

#define CHANGED(member) (!applied_known || memcmp(&applied.member, &state->member, sizeof(state->member)))

static void apply_state(const state_t *state)
{
   switch_capability(GL_BLEND, state->blend, applied.blend);
   switch_capability(GL_CULL_FACE, state->cull, applied.cull);
   switch_capability(GL_DEPTH_TEST, state->depth_test, applied.depth_test);
   switch_capability(GL_SCISSOR_TEST, state->scissor_test, applied.scissor_test);
   switch_capability(GL_STENCIL_TEST, state->stencil_test, applied.stencil_test);
   if (CHANGED(depth_mask))
      glDepthMask(state->depth_mask ? GL_TRUE : GL_FALSE);
   if (CHANGED(blend_source) || CHANGED(blend_target))
      glBlendFunc(state->blend_source, state->blend_target);
   if (CHANGED(cull_face))
      glCullFace(state->cull_face);
   if (CHANGED(depth_function))
      glDepthFunc(state->depth_function);
   if (CHANGED(stencil_function) || CHANGED(stencil_reference) || CHANGED(stencil_mask))
      glStencilFunc(state->stencil_function, state->stencil_reference, (GLuint)state->stencil_mask);
   if (CHANGED(stencil_fail) || CHANGED(stencil_depth_fail) || CHANGED(stencil_pass))
      glStencilOp(state->stencil_fail, state->stencil_depth_fail, state->stencil_pass);
   if (CHANGED(viewport))
      glViewport(state->viewport[0], state->viewport[1], state->viewport[2], state->viewport[3]);
   if (CHANGED(scissor))
      glScissor(state->scissor[0], state->scissor[1], state->scissor[2], state->scissor[3]);
   if (CHANGED(depth_near) || CHANGED(depth_far))
      glDepthRangef(state->depth_near, state->depth_far);
   applied = *state;
   applied_known = true;
}

static void es_ClearColor(GLclampf r, GLclampf g, GLclampf b, GLclampf a) { flush(); if (ready) glClearColor(r, g, b, 1); }
static void es_ClearStencil(GLint value) { flush(); if (ready) glClearStencil(value); }

static void es_Clear(GLbitfield mask)
{
   flush();
   if (!ready)
      return;
   apply_state(&wanted);
   glClear(mask);
}

static void es_BindFramebuffer(GLenum kind, GLuint framebuffer)
{
   flush();
   target = framebuffer;
   if (ready)
      glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
}

/* Only the screenshot command: tightly packed RGB, which OpenGL ES need not support. */
static void es_ReadPixels(GLint x, GLint y, GLsizei width, GLsizei height, GLenum format, GLenum type, GLvoid *pixels)
{
   uint8_t *row, *out = (uint8_t*)pixels;
   int line, i;
   flush();
   if (!ready || format != GL_RGB || width <= 0 || !(row = (uint8_t*)malloc((size_t)width * 4)))
      return;
   for (line = 0; line < height; line++)
   {
      glReadPixels(x, y + line, width, 1, GL_RGBA, GL_UNSIGNED_BYTE, row);
      for (i = 0; i < width; i++, out += 3)
         memcpy(out, row + i * 4, 3);
   }
   free(row);
}

/* --- drawing -------------------------------------------------------------------------- */

static void es_VertexPointer(GLint size, GLenum type, GLsizei stride, const GLvoid *data) { positions.data = (const float*)data; }
static void es_ColorPointer(GLint size, GLenum type, GLsizei stride, const GLvoid *data) { colors.data = (const float*)data; }
static void es_TexCoordPointer(GLint size, GLenum type, GLsizei stride, const GLvoid *data) { texcoords.data = (const float*)data; }

static void client_state(GLenum array, int on)
{
   switch (array)
   {
      case GL_VERTEX_ARRAY: positions.enabled = on; break;
      case GL_COLOR_ARRAY: colors.enabled = on; break;
      case GL_TEXTURE_COORD_ARRAY: texcoords.enabled = on; break;
      default: break;
   }
}

static void es_EnableClientState(GLenum array) { client_state(array, 1); }
static void es_DisableClientState(GLenum array) { client_state(array, 0); }

static void es_Color4f(GLfloat r, GLfloat g, GLfloat b, GLfloat a)
{
   current_color[0] = r; current_color[1] = g; current_color[2] = b; current_color[3] = a;
}

static uint8_t channel(float value)
{
   return !(value > 0) ? 0 : value >= 1 ? 255 : (uint8_t)(value * 255.0f + 0.5f);
}

static void flush(void)
{
   program_t *program;
   int index, primitive;
   if (!vertex_count)
      return;
   if (ready)
   {
      apply_state(&batched);
      index = (batched.textured ? 1 : 0) | (batched.alpha_test ? 2 : 0);
      program = &shader_programs[index];
      if (bound_program != index)
      {
         glUseProgram(program->name);
         bound_program = index;
      }
      if (program->serial != batched.transform)
      {
         glUniformMatrix4fv(program->transform, 1, GL_FALSE, batch_transform);
         program->serial = batched.transform;
      }
      if (batched.alpha_test && program->alpha != batched.alpha_reference)
      {
         glUniform1f(program->reference, batched.alpha_reference);
         program->alpha = batched.alpha_reference;
      }
      if (batched.textured)
         bind_texture(batched.texture);
      primitive = index_count ? GL_TRIANGLES : GL_LINE_STRIP;
      if (index_count)
         glDrawElements(primitive, index_count, GL_UNSIGNED_SHORT, batch_indices);
      else
         glDrawArrays(primitive, 0, vertex_count);
   }
   vertex_count = index_count = 0;
}

void ambient_gles_draw(GLenum mode, int count)
{
   vertex_t *vertex;
   uint16_t *index;
   uint8_t flat[4];
   int i, first, textured, white, opaque;
   if (count <= 0 || !positions.data || !vertices || !batch_indices)
      return;
   if (count > MAX_VERTICES)
      count = MAX_VERTICES;
   textured = texture_enabled && texcoords.enabled && texcoords.data;
   wanted.textured = textured;
   wanted.alpha_test = alpha_test_enabled;
   if (vertex_count && (mode == GL_LINE_STRIP || vertex_count + count > MAX_VERTICES
         || memcmp(&wanted, &batched, sizeof(wanted))))
      flush();
   if (!vertex_count)
   {
      if (batched.transform != wanted.transform)
         multiply(batch_transform, projection[projection_top], modelview[modelview_top]);
      batched = wanted;
   }

   /* GL_REPLACE ignores the vertex colour, but keeps its alpha for textures without one. */
   white = textured && replace_mode;
   opaque = white && textures[wanted.texture].format != FORMAT_RGB && textures[wanted.texture].format != FORMAT_LUMINANCE;
   for (i = 0; i < 4; i++)
      flat[i] = (i < 3 ? white : opaque) ? 255 : channel(current_color[i]);
   first = vertex_count;
   vertex = vertices + first;
   for (i = 0; i < count; i++, vertex++)
   {
      memcpy(vertex->position, positions.data + i * 3, sizeof(vertex->position));
      if (textured)
         memcpy(vertex->texcoord, texcoords.data + i * 2, sizeof(vertex->texcoord));
      if (colors.enabled && colors.data && !opaque)
      {
         const float *color = colors.data + i * 4;
         vertex->color[0] = white ? 255 : channel(color[0]);
         vertex->color[1] = white ? 255 : channel(color[1]);
         vertex->color[2] = white ? 255 : channel(color[2]);
         vertex->color[3] = channel(color[3]);
      }
      else
         memcpy(vertex->color, flat, sizeof(flat));
   }
   vertex_count += count;

   index = batch_indices + index_count;
   switch (mode)
   {
      case GL_TRIANGLE_FAN:
         for (i = 2; i < count; i++)
         {
            *index++ = first; *index++ = first + i - 1; *index++ = first + i;
         }
         break;
      case GL_TRIANGLE_STRIP:
         for (i = 2; i < count; i++)
         {
            *index++ = first + i - 2 + (i & 1); *index++ = first + i - 1 - (i & 1); *index++ = first + i;
         }
         break;
      case GL_TRIANGLES:
         for (i = 0; i + 2 < count; i += 3)
         {
            *index++ = first + i; *index++ = first + i + 1; *index++ = first + i + 2;
         }
         break;
      case GL_LINE_STRIP:
         flush();
         return;
      default: break;
   }
   index_count = (int)(index - batch_indices);
   /* Nothing to draw: without indices the batch would be taken for a line strip. */
   if (!index_count)
      vertex_count = 0;
}

static void es_DrawElements(GLenum mode, GLsizei count, GLenum type, const GLvoid *indices) { ambient_gles_draw(mode, count); }

/* --- context -------------------------------------------------------------------------- */

static GLuint compile(GLenum kind, const char *defines, const char *source)
{
   const char *parts[2] = { defines, source };
   GLint ok = 0;
   GLuint shader = glCreateShader(kind);
   glShaderSource(shader, 2, parts, NULL);
   glCompileShader(shader);
   glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
   if (!ok)
   {
      char text[512] = "";
      glGetShaderInfoLog(shader, sizeof(text), NULL, text);
      if (log_line)
         log_line(RETRO_LOG_ERROR, "vitaQuakeII: shader failed: %s\n", text);
      glDeleteShader(shader);
      return 0;
   }
   return shader;
}

/* invariant: the lightmap pass must hit exactly the depth of the texture pass. */
static const char vertex_source[] =
   "invariant gl_Position;\n"
   "attribute highp vec3 position;\nattribute highp vec2 texcoord;\nattribute lowp vec4 color;\n"
   "uniform highp mat4 transform;\nvarying highp vec2 uv;\nvarying lowp vec4 tint;\n"
   "void main() {\n   uv = texcoord;\n   tint = color;\n   gl_Position = transform * vec4(position, 1.0);\n}\n";
static const char fragment_source[] =
   "#ifdef GL_FRAGMENT_PRECISION_HIGH\nvarying highp vec2 uv;\n#else\nvarying mediump vec2 uv;\n#endif\n"
   "varying lowp vec4 tint;\nuniform sampler2D image;\nuniform mediump float reference;\n"
   "void main() {\n   lowp vec4 result = tint;\n"
   "#ifdef TEXTURED\n   result *= texture2D(image, uv);\n#endif\n"
   "#ifdef ALPHA_TEST\n   if (result.a <= reference) discard;\n#endif\n"
   "   gl_FragColor = result;\n}\n";

static bool build_program(program_t *program, int index)
{
   static const char *defines[4] = { "", "#define TEXTURED\n", "#define ALPHA_TEST\n",
      "#define TEXTURED\n#define ALPHA_TEST\n" };
   GLuint vertex = compile(GL_VERTEX_SHADER, "", vertex_source);
   GLuint fragment = compile(GL_FRAGMENT_SHADER, defines[index], fragment_source);
   GLint ok = 0;
   memset(program, 0, sizeof(*program));
   if (vertex && fragment)
   {
      program->name = glCreateProgram();
      glAttachShader(program->name, vertex);
      glAttachShader(program->name, fragment);
      glBindAttribLocation(program->name, 0, "position");
      glBindAttribLocation(program->name, 1, "texcoord");
      glBindAttribLocation(program->name, 2, "color");
      glLinkProgram(program->name);
      glGetProgramiv(program->name, GL_LINK_STATUS, &ok);
   }
   if (vertex)
      glDeleteShader(vertex);
   if (fragment)
      glDeleteShader(fragment);
   if (!ok)
   {
      if (log_line)
         log_line(RETRO_LOG_ERROR, "vitaQuakeII: shader program %d failed.\n", index);
      return false;
   }
   program->transform = glGetUniformLocation(program->name, "transform");
   program->reference = glGetUniformLocation(program->name, "reference");
   program->serial = -1;
   program->alpha = -1;
   glUseProgram(program->name);
   glUniform1i(glGetUniformLocation(program->name, "image"), 0);
   return true;
}

bool ambient_gles_context_reset(void)
{
   int i;
   ready = false;
   vertex_count = index_count = 0;
   applied_known = false;
   bound_program = bound_texture = -1;
   opaque_target = (GLuint)-1;
   for (i = 0; i < 4; i++)
      if (!build_program(&shader_programs[i], i))
         return false;
   ready = true;
   glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
   glActiveTexture(GL_TEXTURE0);
   /* Names of the previous context mean nothing here. Images are loaded again by ref_gl. */
   for (i = 0; i < TEXTURES; i++)
      textures[i].name = 0;
   for (i = TEXNUM_LIGHTMAPS; i < LIGHTMAPS_END; i++)
      if (textures[i].copy)
      {
         bind_texture(i);
         glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
         textures[i].min_filter = GL_LINEAR;
         glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, textures[i].width, textures[i].height, 0, GL_RGBA,
               GL_UNSIGNED_BYTE, textures[i].copy);
      }
   if (log_line)
      log_line(RETRO_LOG_INFO, "vitaQuakeII: OpenGL ES renderer on %s (%s).\n",
            (const char*)glGetString(GL_RENDERER), (const char*)glGetString(GL_VERSION));
   return true;
}

void ambient_gles_context_destroy(void)
{
   int i;
   if (!ready)
      return;
   /* The frontend shares its context: objects left behind would outlive this one. */
   for (i = 0; i < TEXTURES; i++)
      if (textures[i].name)
      {
         glDeleteTextures(1, &textures[i].name);
         textures[i].name = 0;
      }
   glUseProgram(0);
   for (i = 0; i < 4; i++)
      if (shader_programs[i].name)
         glDeleteProgram(shader_programs[i].name);
   memset(shader_programs, 0, sizeof(shader_programs));
   vertex_count = index_count = 0;
   ready = false;
}

void ambient_gles_begin_frame(GLuint framebuffer)
{
   if (!ready || !vertices || !batch_indices)
      return;
   /* The frontend may have used the context in between. */
   applied_known = false;
   bound_program = bound_texture = -1;
   glActiveTexture(GL_TEXTURE0);
   glBindBuffer(GL_ARRAY_BUFFER, 0);
   glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
   glVertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, sizeof(vertex_t), vertices->position);
   glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, sizeof(vertex_t), vertices->texcoord);
   glVertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, GL_TRUE, sizeof(vertex_t), vertices->color);
   glEnableVertexAttribArray(0);
   glEnableVertexAttribArray(1);
   glEnableVertexAttribArray(2);
   es_BindFramebuffer(GL_FRAMEBUFFER, framebuffer);
   if (opaque_target != framebuffer)
   {
      /* The picture's alpha stays 1: it is never written after this. */
      glDisable(GL_SCISSOR_TEST);
      glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
      glClearColor(0, 0, 0, 1);
      glClear(GL_COLOR_BUFFER_BIT);
      opaque_target = framebuffer;
   }
   glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_FALSE);
}

void ambient_gles_end_frame(void)
{
   if (!ready)
   {
      vertex_count = index_count = 0;
      return;
   }
   flush();
   glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
   glDepthMask(GL_TRUE);
   glDisable(GL_BLEND);
   glDisable(GL_CULL_FACE);
   glDisable(GL_DEPTH_TEST);
   glDisable(GL_SCISSOR_TEST);
   glDisable(GL_STENCIL_TEST);
   glUseProgram(0);
   glBindTexture(GL_TEXTURE_2D, 0);
}

void ambient_gles_configure(struct retro_hw_render_callback *hw, retro_log_printf_t log)
{
   int32_t i;
   log_line = log;
   if (!vertices)
      vertices = (vertex_t*)malloc(MAX_VERTICES * sizeof(*vertices));
   if (!batch_indices)
      batch_indices = (uint16_t*)malloc(MAX_BATCH_INDICES * sizeof(*batch_indices));
   hw->context_type = RETRO_HW_CONTEXT_OPENGLES2;
   hw->depth = true;
   hw->stencil = true;
   hw->bottom_left_origin = true;

   /* ref_gl remembers the bound texture and the texture environment across sessions: so does
    * this file (wanted.texture, replace_mode). Everything else starts at OpenGL's defaults. */
   i = wanted.texture;
   memset(&wanted, 0, sizeof(wanted));
   wanted.texture = i;
   memset(&batched, 0, sizeof(batched));
   projection_top = modelview_top = 0;
   identity(projection[0]);
   identity(modelview[0]);
   transform_serial = 1;
   wanted.transform = 1;
   wanted.depth_mask = 1;
   wanted.depth_far = 1;
   wanted.depth_function = GL_LESS;
   wanted.cull_face = GL_BACK;
   wanted.blend_source = GL_ONE;
   wanted.blend_target = GL_ZERO;
   wanted.stencil_function = GL_ALWAYS;
   wanted.stencil_mask = -1;
   wanted.stencil_fail = wanted.stencil_depth_fail = wanted.stencil_pass = GL_KEEP;
   memset(&positions, 0, sizeof(positions));
   memset(&colors, 0, sizeof(colors));
   memset(&texcoords, 0, sizeof(texcoords));
   texture_enabled = 1;
   alpha_test_enabled = 0;
   matrix_mode = GL_MODELVIEW;

   qglAlphaFunc = es_AlphaFunc; qglBindFramebuffer = es_BindFramebuffer; qglBindTexture = es_BindTexture;
   qglBlendFunc = es_BlendFunc; qglClear = es_Clear; qglClearColor = es_ClearColor; qglClearStencil = es_ClearStencil;
   qglColor4f = es_Color4f; qglColorPointer = es_ColorPointer; qglCullFace = es_CullFace;
   qglDeleteTextures = es_DeleteTextures; qglDepthFunc = es_DepthFunc; qglDepthMask = es_DepthMask;
   qglDepthRange = es_DepthRange; qglDisable = es_Disable; qglDisableClientState = es_DisableClientState;
   qglDrawElements = es_DrawElements; qglEnable = es_Enable; qglEnableClientState = es_EnableClientState;
   qglFrustum = es_Frustum; qglGenerateMipmap = es_GenerateMipmap; qglGetFloatv = es_GetFloatv;
   qglLoadIdentity = es_LoadIdentity; qglLoadMatrixf = es_LoadMatrixf; qglMatrixMode = es_MatrixMode;
   qglOrtho = es_Ortho; qglPolygonMode = es_PolygonMode; qglPopMatrix = es_PopMatrix; qglPushMatrix = es_PushMatrix;
   qglReadPixels = es_ReadPixels; qglRotatef = es_Rotatef; qglScalef = es_Scalef; qglScissor = es_Scissor;
   qglStencilFunc = es_StencilFunc; qglStencilOp = es_StencilOp; qglTexCoordPointer = es_TexCoordPointer;
   qglTexEnvi = es_TexEnvi; qglTexImage2D = es_TexImage2D; qglTexParameteri = es_TexParameteri;
   qglTexSubImage2D = es_TexSubImage2D; qglTranslatef = es_Translatef; qglVertexPointer = es_VertexPointer;
   qglViewport = es_Viewport;
}

void ambient_gles_release(void)
{
   int i;
   for (i = 0; i < TEXTURES; i++)
      free(textures[i].copy);
   memset(textures, 0, sizeof(textures));
   free(vertices);
   free(batch_indices);
   free(scratch);
   vertices = NULL;
   batch_indices = NULL;
   scratch = NULL;
   scratch_size = 0;
   vertex_count = index_count = 0;
   ready = false;
}
