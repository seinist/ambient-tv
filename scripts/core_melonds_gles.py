"""Apply the first GLES engine port to a pinned, separately checked-out melonDS.

This is a candidate preparation step, not a production renderer capability.
The desktop build stays unchanged; GLES context admission and driver tests
must succeed before a distributed core can select this path.
"""
from pathlib import Path
import argparse
import re
import subprocess

ENGINE_REVISION = "16f127dbb587a73371827ce79689c5d237c4b59b"
HEADER = Path(__file__).resolve().parent / "native_melonds/ambient_gles_contract.h"
PIXELS = HEADER.with_name("ambient_gles_pixels.h")


def replace(source, old, new, label):
    if source.count(old) != 1:
        raise ValueError(f"{label}: pinned melonDS anchor changed")
    return source.replace(old, new)


def prepare_shader_compiler(source):
    source = replace(source, '#include "OpenGLSupport.h"\n',
        '#include "OpenGLSupport.h"\n#ifdef HAVE_OPENGLES\n'
        '#include "ambient_gles_contract.h"\n#endif\n', "GLES shader contract header")
    # Build the translated shaders before creating GL objects; reject unknown
    # layouts before allocation. Shader compile failure stays on the normal
    # melonDS failure path. Keep desktop binding calls untouched.
    anchor = "    GLuint shaders[2] =\n"
    source = replace(source, anchor, """#ifdef HAVE_OPENGLES
    std::string glesVs, glesFs;
    // The pinned shader compiler currently has at most two outputs.
    // Preserve the locations that desktop GL assigned at link time.
    using ambient::melonds::OutputLocation;
    bool translated = ambient::melonds::glesShader(vs, false, {}, glesVs);
    if (fragmentOutAttrs.size() == 1)
    {
        const auto& a = *fragmentOutAttrs.begin();
        translated = translated && ambient::melonds::glesShader(
            fs, true, {{a.Name, a.Location}}, glesFs);
    }
    else if (fragmentOutAttrs.size() == 2)
    {
        const auto* a = fragmentOutAttrs.begin();
        translated = translated && ambient::melonds::glesShader(
            fs, true, {{a[0].Name, a[0].Location}, {a[1].Name, a[1].Location}}, glesFs);
    }
    else
        translated = false;
    if (!translated)
    {
        Log(LogLevel::Error, "GLES: unsupported pinned shader layout: %s\\n", name.c_str());
        result = 0;
        return false;
    }
    const auto& vertexSource = glesVs;
    const auto& fragmentSource = glesFs;
#else
    const auto& vertexSource = vs;
    const auto& fragmentSource = fs;
#endif
""" + anchor, "GLES shader translation")
    source = replace(source, 'CompilerShader(shaders[0], vs, name, "vertex")',
        'CompilerShader(shaders[0], vertexSource, name, "vertex")', "GLES vertex compile")
    source = replace(source, 'CompilerShader(shaders[1], fs, name, "fragment")',
        'CompilerShader(shaders[1], fragmentSource, name, "fragment")', "GLES fragment compile")
    old = """    for (const AttributeTarget& target : fragmentOutAttrs)
    {
        glBindFragDataLocation(result, target.Location, target.Name);
    }"""
    source = replace(source, old, "#ifndef HAVE_OPENGLES\n" + old + "\n#endif",
        "GLES explicit fragment locations")
    # CompilerShader already deletes on failure; prevent double-delete and
    # avoid continuing after failed shader/program allocation.
    source = replace(source, "        glDeleteShader(id);\n\n        return false;",
        "        glDeleteShader(id);\n        id = 0;\n\n        return false;", "shader failure retirement")
    return source


def prepare_3d(source):
    source = replace(source, """    void* unibuf = glMapBuffer(GL_UNIFORM_BUFFER, GL_WRITE_ONLY);
    if (unibuf) memcpy(unibuf, &ShaderConfig, sizeof(ShaderConfig));
    glUnmapBuffer(GL_UNIFORM_BUFFER);""", """#ifdef HAVE_OPENGLES
    // Do not require OES_mapbuffer, or unmap an unsuccessful mapping.
    glBufferSubData(GL_UNIFORM_BUFFER, 0, sizeof(ShaderConfig), &ShaderConfig);
#else
    void* unibuf = glMapBuffer(GL_UNIFORM_BUFFER, GL_WRITE_ONLY);
    if (unibuf)
    {
        memcpy(unibuf, &ShaderConfig, sizeof(ShaderConfig));
        glUnmapBuffer(GL_UNIFORM_BUFFER);
    }
#endif""", "3D UBO update")
    return source


def prepare_pixel_calls(source, label, expected):
    # All glFramebufferTexture calls in these pinned raster sources are
    # non-layered 2D attachments; array-layer calls use their existing API.
    # Replace desktop-only calls without affecting the desktop build.
    include = '#include "GPU_OpenGL.h"\n'
    source = replace(source, include, include +
        '#ifdef HAVE_OPENGLES\n#include "ambient_gles_pixels.h"\n#endif\n',
        label + " pixel contract")
    pattern = re.compile(r"glFramebufferTexture\((GL_FRAMEBUFFER),\s*(GL_[A-Z0-9_]+),\s*([^,\n]+),\s*0\);")
    def attach(m):
        original = m.group(0)
        return ("ambientAttach2D(" + ", ".join(m.groups()) + ", 0);")
    source, count = pattern.subn(attach, source)
    if count != expected["attachments"] or "glFramebufferTexture(" in source:
        raise ValueError(f"{label}: unreviewed framebuffer attachment")
    # Keep one shared wrapper macro per operation; only the known packed
    # calls use it. Texture creation uses the native non-reversed type and
    # has nullptr input, so it requires no conversion.
    for func, wrapper, key in (
        ("glTexSubImage2D", "ambientUpload5551_2D", "upload2d"),
        ("glTexSubImage3D", "ambientUpload5551_3D", "upload3d"),
        ("glReadPixels", "ambientRead5551", "read"),
        ("glTexImage2D", "ambientAllocate5551_2D", "alloc2d"),
        ("glTexImage3D", "ambientAllocate5551_3D", "alloc3d"),
    ):
        pattern = re.compile(r"\b" + func + r"\((?:(?!;).)*?GL_UNSIGNED_SHORT_1_5_5_5_REV(?:(?!;).)*?\);", re.S)
        def change(m):
            call = m.group(0)
            if key.startswith("alloc") and not re.search(r",\s*nullptr\s*\);$", call):
                raise ValueError(f"{label}: packed allocation has data")
            return wrapper + call[len(func):]
        source, count = pattern.subn(change, source)
        if count != expected.get(key, 0):
            raise ValueError(f"{label}: packed {key} anchor changed: {count}")
    # GLES implementations don't use the legacy reversed-type argument.
    # Keep the original desktop token for desktop builds only.
    source = source.replace("GL_UNSIGNED_SHORT_1_5_5_5_REV", "AMBIENT_DS_5551")
    definitions = """
#ifdef HAVE_OPENGLES
#define AMBIENT_DS_5551 GL_UNSIGNED_SHORT_5_5_5_1
#define ambientAttach2D(t,a,tex,l) glFramebufferTexture2D(t,a,GL_TEXTURE_2D,tex,l)
#define ambientUpload5551_2D ambient::melonds::upload5551_2D
#define ambientUpload5551_3D ambient::melonds::upload5551_3D
#define ambientRead5551 ambient::melonds::read5551
#define ambientAllocate5551_2D glTexImage2D
#define ambientAllocate5551_3D glTexImage3D
#else
#define AMBIENT_DS_5551 GL_UNSIGNED_SHORT_1_5_5_5_REV
#define ambientAttach2D glFramebufferTexture
#define ambientUpload5551_2D glTexSubImage2D
#define ambientUpload5551_3D glTexSubImage3D
#define ambientRead5551 glReadPixels
#define ambientAllocate5551_2D glTexImage2D
#define ambientAllocate5551_3D glTexImage3D
#endif
"""
    # Definitions need to follow the GL declarations.
    marker = '#include "ambient_gles_pixels.h"\n#endif\n'
    return replace(source, marker, marker + definitions, label + " wrappers")


def prepare_engine(root):
    root = Path(root).resolve()
    revision = subprocess.check_output(
        ["git", "-C", str(root), "rev-parse", "HEAD"], text=True).strip()
    if revision != ENGINE_REVISION:
        raise ValueError(f"Unreviewed melonDS engine revision: {revision}")
    shader = root / "src/OpenGLSupport.cpp"
    renderer = root / "src/GPU3D_OpenGL.cpp"
    two_d = root / "src/GPU2D_OpenGL.cpp"
    composition = root / "src/GPU_OpenGL.cpp"
    destination = root / "src/ambient_gles_contract.h"
    pixel_destination = root / "src/ambient_gles_pixels.h"
    if destination.exists() or pixel_destination.exists():
        raise ValueError("GLES candidate has already been prepared")
    # Validate both source transformations before writing either.
    compiler_text = prepare_shader_compiler(shader.read_text())
    renderer_text = prepare_pixel_calls(prepare_3d(renderer.read_text()), "3D raster",
        {"attachments": 3})
    two_d_text = prepare_pixel_calls(two_d.read_text(), "2D raster",
        {"attachments": 4, "alloc2d": 2, "upload2d": 2})
    composition_text = prepare_pixel_calls(composition.read_text(), "display capture",
        {"attachments": 1, "alloc2d": 1, "alloc3d": 1, "upload3d": 2, "read": 2})
    header, pixels = HEADER.read_text(), PIXELS.read_text()
    destination.write_text(header)
    pixel_destination.write_text(pixels)
    shader.write_text(compiler_text)
    renderer.write_text(renderer_text)
    two_d.write_text(two_d_text)
    composition.write_text(composition_text)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("engine", type=Path)
    prepare_engine(parser.parse_args().engine)
