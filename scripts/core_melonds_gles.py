"""Port melonDS's OpenGL renderer to OpenGL ES 3.2 in a pinned, separate checkout.

The regular melonDS DS recipe (core_vulkan_frame_contract.prepare_melonds) copies this file and
its headers into the core's sources; CMake then runs it on the engine it fetches. The Vulkan
candidate (build_melonds_gles_candidate.py) starts from the same port.
"""
from pathlib import Path
import argparse
import json
import re
import subprocess

CATALOG = Path(__file__).resolve().parents[1] / "cores/cores.json"
ENGINE_SOURCES = ("src/OpenGLSupport.cpp", "src/GPU3D_OpenGL.cpp", "src/GPU2D_OpenGL.cpp",
                  "src/GPU_OpenGL.cpp", "src/CMakeLists.txt", "src/GPU3D_Texcache.h",
                  "src/OpenGL_shaders/2DSpriteFS.glsl")
WRAPPER_SOURCES = ("CMakeLists.txt", "cmake/ConfigureFeatures.cmake",
                   "src/libretro/CMakeLists.txt", "src/libretro/PlatformOGLPrivate.h",
                   "src/libretro/render/opengl.cpp", "src/libretro/format.cpp", "cmake/FetchDependencies.cmake")


def catalog_entry():
    return next(c for c in json.loads(CATALOG.read_text())["cores"] if c["core"] == "melondsds")


def ported_headers(patcher, header_dir):
    """Every Ambient header the port can include, for copies and for release fingerprints."""
    pending = set(re.findall(r"ambient_[a-z0-9_]+\.h", Path(patcher).read_text()))
    headers = {}
    while pending:
        name = pending.pop()
        path = Path(header_dir) / name
        if name not in headers and path.is_file():
            headers[name] = path.read_text()
            pending.update(match.group("name") for match in _SHARED_INCLUDE.finditer(headers[name]))
    return dict(sorted(headers.items()))


def verify_checkout(root, revision):
    if not re.fullmatch(r"[0-9a-f]{40}", revision):
        raise ValueError("Expected a complete catalog revision")
    actual = subprocess.check_output(
        ["git", "-C", str(root), "rev-parse", "HEAD"], text=True).strip()
    if actual != revision:
        raise ValueError(f"melonDS checkout mismatch: expected {revision}, got {actual}")
SHARED_HEADER_DIR = Path(__file__).resolve().parent / "native_melonds"
_SHARED_INCLUDE = re.compile(r'^\s*#\s*include\s*"(?P<name>ambient_[A-Za-z0-9_]+\.h)"', re.MULTILINE)


def collect_shared_headers(sources, header_dir=SHARED_HEADER_DIR):
    """Resolve all Ambient headers referenced by transformed GLES sources.

    Resolve the transitive closure before modifying the engine checkout.
    A newly included shared helper must not require another hand-maintained
    copy list, and a missing helper must fail before any partial staging.
    """
    header_dir = Path(header_dir)
    pending = {match.group("name") for source in sources
               for match in _SHARED_INCLUDE.finditer(source)}
    headers = {}
    while pending:
        name = min(pending)
        pending.remove(name)
        if name in headers:
            continue
        path = header_dir / name
        if not path.is_file():
            raise ValueError(f"Missing shared GLES header: {name}")
        content = path.read_text()
        headers[name] = content
        pending.update(match.group("name") for match in _SHARED_INCLUDE.finditer(content)
                       if match.group("name") not in headers)
    return dict(sorted(headers.items()))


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
    # A failed compile must not leave the caller with a deleted program
    # name (which can subsequently be reused for another GL object).
    source = replace(source, """    if (!linkingSucess)
        glDeleteProgram(result);

    return linkingSucess;""", """    if (!linkingSucess)
    {
        if (result) glDeleteProgram(result);
        result = 0;
    }

    return linkingSucess;""", "raster program failure retirement")
    source = replace(source, """    bool linkingSucess = false;

    if (!CompilerShader(shaders[0], vertexSource""", """    bool linkingSucess = false;

    if (!result || !shaders[0] || !shaders[1])
        goto error;
    if (!CompilerShader(shaders[0], vertexSource""", "raster allocation failure")
    source = replace(source, """    GLuint shader;
    bool linkingSucess = false;""", """    GLuint shader = 0;
    bool linkingSucess = false;""", "compute shader initialization")
    source = replace(source, """    shader = glCreateShader(GL_COMPUTE_SHADER);

    if (!CompilerShader""", """    shader = glCreateShader(GL_COMPUTE_SHADER);
    if (!result || !shader) goto error;

    if (!CompilerShader""", "compute allocation failure")
    source = replace(source, """    if (!linkingSucess)
    {
        glDeleteProgram(result);
    }
    /*else""", """    if (!linkingSucess)
    {
        if (result) glDeleteProgram(result);
        result = 0;
    }
    /*else""", "compute program failure retirement")
    return source


def prepare_3d_ubo(source):
    return replace(source, """    void* unibuf = glMapBuffer(GL_UNIFORM_BUFFER, GL_WRITE_ONLY);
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


def prepare_3d(source):
    source = prepare_3d_ubo(source)
    # Reuse the exact backend-independent packed polygon geometry for
    # GLES and Vulkan. Desktop OpenGL remains unchanged.
    source = replace(source, '#include "GPU_OpenGL.h"\n',
        '#include "GPU_OpenGL.h"\n#ifdef HAVE_OPENGLES\n#include "ambient_ds_geometry.h"\n#include "ambient_ds_frame.h"\n#endif\n',
        "shared DS geometry header")
    start = "    rp->RenderKey = (polygon->Attr >> 14)"
    end = "\n}\n\nu32* GLRenderer3D::SetupVertex"
    if source.count(start) != 1 or source.count(end) != 1:
        raise ValueError("DS render key contract changed")
    i,j = source.index(start),source.index(end)
    source = source[:i] + "#ifdef HAVE_OPENGLES\n    rp->RenderKey = ambient::melonds::polygonRenderKey(*polygon, TexEnable);\n#else\n" + source[i:j] + "\n#endif" + source[j:]
    start = "        // assemble vertices\n"
    end = "\n    }\n\n    NumVertices = vidx;"
    if source.count(start) != 1 or source.count(end) != 1:
        raise ValueError("DS polygon assembly contract changed")
    i,j = source.index(start),source.index(end)
    shared = """#ifdef HAVE_OPENGLES
        ambient::melonds::PackedPolygon packed;
        rp->IndicesOffset = iidx;
        rp->EdgeIndicesOffset = eidx;
        rp->NumIndices = rp->NumEdgeIndices = 0;
        rp->PrimType = poly->Type == 1 ? GL_LINES : GL_TRIANGLES;
        if (ambient::melonds::packPolygon(*poly, ScaleFactor, BetterPolygons, curtexlayer, packed) &&
            vidx <= 10240 && iidx <= EdgeIndicesOffset && eidx <= sizeof(IndexBuffer)/sizeof(IndexBuffer[0]) &&
            ambient::melonds::appendPolygon(packed, vptr, 10240-vidx, IndexBuffer+iidx,
                EdgeIndicesOffset-iidx, IndexBuffer+eidx, sizeof(IndexBuffer)/sizeof(IndexBuffer[0])-eidx, vidx))
        {
            rp->NumIndices = packed.indexCount;
            rp->NumEdgeIndices = packed.edgeCount;
            vidx += packed.vertexCount;
            vptr += packed.vertexCount * ambient::melonds::dsVertexWords;
            iidx += packed.indexCount;
            eidx += packed.edgeCount;
        }
#else
"""
    source = source[:i] + shared + source[i:j] + "\n#endif" + source[j:]
    # The original loop locals are only needed by the desktop assembler.
    source = replace(source, "        u32 vidx_first = vidx;\n", "#ifndef HAVE_OPENGLES\n        u32 vidx_first = vidx;\n#endif\n", "desktop geometry base")
    source = replace(source, "        u32 polyattr = poly->Attr;\n", "#ifndef HAVE_OPENGLES\n        u32 polyattr = poly->Attr;\n#endif\n", "desktop polygon attrs")
    old = """        u32 alpha = (polyattr >> 16) & 0x1F;

        u32 vtxattr = polyattr & 0x1F00C8F0;
        if (poly->FacingView) vtxattr |= (1<<8);
        if (poly->WBuffer)    vtxattr |= (1<<9);"""
    source = replace(source, old, "#ifndef HAVE_OPENGLES\n" + old + "\n#endif", "desktop vertex flags")
    # Reuse the native texture resolver for actual emulated capture/VRAM
    # selection; retain the desktop resolver for noncandidate builds.
    start = "    u32 curtexparam = 0;"
    end = "    for (int i = 0; i < npolys; i++)"
    if source.count(start) != 1 or source.count(end) != 1:
        raise ValueError("DS texture batch locals changed")
    i,j = source.index(start),source.index(end)
    source = source[:i] + "#ifdef HAVE_OPENGLES\n    ambient::melonds::DsTextureResolver resolver;\n    u32 curtexlayer = (u32)-1;\n#else\n" + source[i:j] + "#endif\n\n" + source[j:]
    start = "        if ((texparam != curtexparam) || (texpal != curtexpal))"
    end = "        rp->TexRepeat = (poly->TexParam >> 16) & 0xF;"
    if source.count(start) != 1 or source.count(end) != 1:
        raise ValueError("DS texture resolution contract changed")
    i,j = source.index(start),source.index(end)
    shared = """#ifdef HAVE_OPENGLES
        ambient::melonds::DsTextureSelection texture;
        if (!resolver.resolve(texparam, texpal, TexEnable, captureinfo, Texcache, texture, false))
        {
            rp->NumIndices = rp->NumEdgeIndices = 0;
            rp->IndicesOffset = iidx; rp->EdgeIndicesOffset = eidx;
            rp->PrimType = poly->Type == 1 ? GL_LINES : GL_TRIANGLES;
            rp->TexID = 0; rp->TexRepeat = 0;
            continue;
        }
        rp->TexID = texture.handle;
        curtexlayer = texture.layer;
#else
"""
    source = source[:i] + shared + source[i:j] + "#endif\n" + source[j:]
    # Fill the real GLES shader UBO with the same std140 config as Vulkan.
    start = "    ShaderConfig.uScreenSize[0] = ScreenW;"
    end = "    glBindBuffer(GL_UNIFORM_BUFFER, ShaderConfigUBO);"
    if source.count(start) != 1:
        raise ValueError("DS shader config contract changed")
    i = source.index(start)
    # The UBO is also bound during initialization; only the binding
    # after this frame's configuration belongs to the replacement.
    j = source.find(end, i)
    if j < 0 or source.count(end, i) != 1:
        raise ValueError("DS shader config upload contract changed")
    shared = """#ifdef HAVE_OPENGLES
    const auto config = ambient::melonds::shaderConfig(GPU3D, ScreenW, ScreenH);
    static_assert(sizeof(config)==sizeof(ShaderConfig), "DS 3D std140 ABI");
    memcpy(&ShaderConfig, &config, sizeof(config));
#else
"""
    source = source[:i] + shared + source[i:j] + "#endif\n\n" + source[j:]
    # Execute the same ordered DS pass packets in the actual GLES core.
    # Keep the original desktop implementation for noncandidate builds.
    start = "    GLboolean fogenable = (GPU3D.RenderDispCnt & (1<<7)) ? GL_TRUE : GL_FALSE;"
    end = "    if (GPU3D.RenderDispCnt & 0x00A0) // fog/edge enabled"
    if source.count(start) != 1 or source.count(end) != 1:
        raise ValueError("DS scene pass contract changed")
    i,j = source.index(start),source.index(end)
    shared = """#ifdef HAVE_OPENGLES
    using ambient::melonds::DsPass;
    using ambient::melonds::DsDrawPacket;
    using ambient::melonds::DsPolygonDraw;
    if (NumFinalPolys < 0 || NumFinalPolys > 2048) return;
    std::array<DsPolygonDraw,2048> draws{};
    for (int k=0;k<NumFinalPolys;++k)
    {
        const auto& rp=PolygonList[k];
        auto& d=draws[k];
        d.firstIndex=rp.IndicesOffset; d.indexCount=rp.NumIndices;
        d.attr=rp.PolyData->Attr; d.renderKey=rp.RenderKey;
        d.texture=rp.TexID; d.repeat=rp.TexRepeat;
        d.line=rp.PrimType==GL_LINES; d.translucent=rp.PolyData->Translucent;
        d.shadow=rp.PolyData->IsShadow; d.shadowMask=rp.PolyData->IsShadowMask;
    }
    glLineWidth(1.0f);
    glBindVertexArray(VertexArrayID);
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D_ARRAY,Parent.CaptureOutput128Tex);
    glActiveTexture(GL_TEXTURE2);
    glBindTexture(GL_TEXTURE_2D_ARRAY,Parent.CaptureOutput256Tex);
    glActiveTexture(GL_TEXTURE0);
    glBlendEquationSeparate(GL_FUNC_ADD,GL_MAX);
    const bool alphaBlend=(GPU3D.RenderDispCnt&(1u<<3))!=0;
    glBlendFuncSeparate(alphaBlend?GL_SRC_ALPHA:GL_ONE,
                        alphaBlend?GL_ONE_MINUS_SRC_ALPHA:GL_ZERO,GL_ONE,GL_ONE);
    const bool complete=ambient::melonds::planDsScene(draws.data(),NumFinalPolys,NumIndices,
        GPU3D.RenderDispCnt,GPU3D.RenderClearAttr1,[&](const DsDrawPacket& d) {
        if (d.pass==DsPass::ResetShadow)
        {
            glStencilMask(d.stencilWrite);
            glClearStencil(0);
            glClear(GL_STENCIL_BUFFER_BIT);
            return true;
        }
        GLenum compare=GL_ALWAYS, fail=GL_KEEP, depthFail=GL_KEEP, pass=GL_REPLACE;
        bool masked=false,blend=false;
        switch(d.pass)
        {
        case DsPass::Opaque:break;
        case DsPass::BackgroundMask:
            compare=GL_EQUAL;depthFail=GL_INVERT;pass=GL_KEEP;masked=true;break;
        case DsPass::BackgroundShadow:
        case DsPass::BackgroundTranslucent:
            compare=GL_EQUAL;pass=GL_INVERT;blend=d.pass==DsPass::BackgroundShadow;break;
        case DsPass::Mask:
            depthFail=GL_REPLACE;pass=GL_KEEP;masked=true;break;
        case DsPass::RejectShadowSameId:
            compare=GL_EQUAL;pass=GL_ZERO;masked=true;break;
        case DsPass::Shadow:compare=GL_EQUAL;blend=true;break;
        case DsPass::Translucent:compare=GL_NOTEQUAL;blend=true;break;
        case DsPass::ResetShadow:return false;
        }
        if(blend)glEnable(GL_BLEND);else glDisable(GL_BLEND);
        glUniform1i(RenderModeULoc,d.shaderMode());
        glDepthFunc(d.depthEqual?GL_LEQUAL:GL_LESS);
        glDepthMask(d.depthWrite?GL_TRUE:GL_FALSE);
        const GLboolean color=masked?GL_FALSE:GL_TRUE;
        const GLboolean attr=(!masked&&d.pass==DsPass::Opaque)?GL_TRUE:GL_FALSE;
        glColorMaski(0,color,color,color,color);
        glColorMaski(1,attr,attr,(!masked&&d.fog)?GL_TRUE:GL_FALSE,GL_FALSE);
        glStencilFunc(compare,d.stencilReference,d.stencilCompare);
        glStencilOp(fail,depthFail,pass);
        glStencilMask(d.stencilWrite);
        RendererPolygon texture{};
        texture.TexID=d.texture;texture.TexRepeat=d.repeat;
        SetupPolygonTexture(&texture);
        glDrawElements(d.line?GL_LINES:GL_TRIANGLES,d.indexCount,GL_UNSIGNED_SHORT,
            (void*)(uintptr_t(d.firstIndex)*sizeof(u16)));
        return true;
    });
    if(!complete)return;
#else
"""
    source = source[:i] + shared + source[i:j] + "#endif\n\n" + source[j:]
    # Capture texture addresses can wrap past the 16 VRAM slots.
    source = replace(source, "int blk = captureinfo[b];", "int blk = captureinfo[b & 15u];", "bounded capture block index")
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


def prepare_raster_only(composition, cmake):
    composition = replace(composition, """    IsCompute = compute;
    if (IsCompute)
        Rend3D = std::make_unique<ComputeRenderer3D>(GPU.GPU3D, *this);
    else
        Rend3D = std::make_unique<GLRenderer3D>(GPU.GPU3D, *this);""", """#ifdef AMBIENT_GLES_RASTER_ONLY
    (void)compute;
    IsCompute = false;
    Rend3D = std::make_unique<GLRenderer3D>(GPU.GPU3D, *this);
#else
    IsCompute = compute;
    if (IsCompute)
        Rend3D = std::make_unique<ComputeRenderer3D>(GPU.GPU3D, *this);
    else
        Rend3D = std::make_unique<GLRenderer3D>(GPU.GPU3D, *this);
#endif""", "raster renderer construction")
    compute_branch = """    if (IsCompute)
    {
        auto rend3d = dynamic_cast<ComputeRenderer3D *>(Rend3D.get());
        rend3d->SetRenderSettings(settings.ScaleFactor, settings.HiresCoordinates);
    }
    else"""
    composition = replace(composition, compute_branch,
        "#ifndef AMBIENT_GLES_RASTER_ONLY\n" + compute_branch + "\n#endif",
        "raster renderer settings")
    cmake = replace(cmake, "        GPU3D_Compute.cpp\n", "", "compute source")
    cmake = replace(cmake, "    target_compile_definitions(core PUBLIC OGLRENDERER_ENABLED)",
        """    if (AMBIENT_GLES_RASTER_ONLY)
        target_compile_definitions(core PUBLIC AMBIENT_GLES_RASTER_ONLY=1)
    else()
        target_sources(core PRIVATE GPU3D_Compute.cpp)
    endif()
    target_compile_definitions(core PUBLIC OGLRENDERER_ENABLED)""", "raster build switch")
    return composition, cmake


def prepare_core_wrapper(root, revision=None):
    root = Path(root).resolve()
    verify_checkout(root, revision or catalog_entry()["commit"])
    prepare_core_wrapper_sources(root)


def prepare_core_wrapper_sources(root):
    # Source-only compatibility checks can run on a disposable directory
    # without fetching/executing a complete upstream checkout.
    build = root / "CMakeLists.txt"
    features = root / "cmake/ConfigureFeatures.cmake"
    header = root / "src/libretro/PlatformOGLPrivate.h"
    renderer = root / "src/libretro/render/opengl.cpp"
    libretro_build = root / "src/libretro/CMakeLists.txt"
    formatter = root / "src/libretro/format.cpp"
    fmt = formatter.read_text()
    desktop_fbo = """        case GL_FRAMEBUFFER_INCOMPLETE_DRAW_BUFFER:
            name = "GL_FRAMEBUFFER_INCOMPLETE_DRAW_BUFFER";
            break;
        case GL_FRAMEBUFFER_INCOMPLETE_READ_BUFFER:
            name = "GL_FRAMEBUFFER_INCOMPLETE_READ_BUFFER";
            break;"""
    fmt = replace(fmt, desktop_fbo, "#ifndef AMBIENT_GLES_RASTER_ONLY\n" + desktop_fbo + "\n#endif",
                  "desktop framebuffer diagnostics")
    b, f, h, r, link = (p.read_text() for p in (build,features,header,renderer,libretro_build))
    dependencies = (root / "cmake/FetchDependencies.cmake").read_text()
    if not all(token in dependencies for token in ("string(TOUPPER", "GIT_REPOSITORY", "GIT_TAG", "fetch_dependency(melonDS", "FetchContent_MakeAvailable(melonDS")):
        raise ValueError("melonDS dependency override contract changed")
    b = replace(b, """if (ENABLE_OPENGL AND (NOT OPENGL_PROFILE STREQUAL "OpenGL"))
    message(FATAL_ERROR "melonDS does not support OpenGL ES yet")
endif()""", """option(AMBIENT_GLES_RASTER_ONLY "Unpublished GLES 3.2 raster candidate" OFF)
if (ENABLE_OPENGL AND (NOT OPENGL_PROFILE STREQUAL "OpenGL"))
    if (NOT AMBIENT_GLES_RASTER_ONLY OR NOT OPENGL_PROFILE STREQUAL "OpenGLES32")
        message(FATAL_ERROR "Only the explicit Ambient GLES 3.2 candidate is supported")
    endif()
endif()""", "GLES candidate opt-in")
    anchor = 'option(ENABLE_COMPUTE_RENDERER "Offer melonDS\'s compute-shader 3D renderer as a render mode. Needs OpenGL 4.3." ${DEFAULT_ENABLE_COMPUTE_RENDERER})'
    b = replace(b, anchor, anchor +
        '\nif (AMBIENT_GLES_RASTER_ONLY)\n    set(ENABLE_COMPUTE_RENDERER OFF CACHE BOOL "" FORCE)\nendif()',
        "candidate compute disable")
    f = replace(f, """    if (HAVE_OPENGLES32)
        target_compile_definitions(${TARGET} PUBLIC HAVE_OPENGLES32 HAVE_OPENGLES_32 HAVE_OPENGLES_3_2)
    endif ()""",
        """    if (HAVE_OPENGLES32)
        target_compile_definitions(${TARGET} PUBLIC HAVE_OPENGLES32 HAVE_OPENGLES_32 HAVE_OPENGLES_3_2)
        if (AMBIENT_GLES_RASTER_ONLY)
            target_compile_definitions(${TARGET} PUBLIC HAVE_OPENGLES3 HAVE_OPENGLES_3 AMBIENT_GLES_RASTER_ONLY=1)
        endif()
    endif ()""", "GLES3 symbol profile")
    # Upstream FindOpenGLES creates V32's imported target inside its V3
    # branch, so request both components explicitly for the GLES candidate.
    f = replace(f, "find_package(OpenGLES OPTIONAL_COMPONENTS V32)",
        "find_package(OpenGLES REQUIRED COMPONENTS V3 V32)", "GLES32 imported target")
    # GLES32 must not silently configure a software-only binary if its
    # headers/library are absent. The loader uses the GLES3 symbol profile.
    f = replace(f, "    if (HAVE_OPENGL OR HAVE_OPENGLES)\n        set(ENABLE_OGLRENDERER ON)",
        "    if (AMBIENT_GLES_RASTER_ONLY AND NOT HAVE_OPENGLES32)\n"
        "        message(FATAL_ERROR \"GLES 3.2 candidate requires GLES32 headers and library\")\n"
        "    endif()\n    if (HAVE_OPENGL OR HAVE_OPENGLES)\n        set(ENABLE_OGLRENDERER ON)",
        "GLES dependency admission")
    link = replace(link, "if (HAVE_OPENGL)\n    # OpenGL is deliberately not linked;",
        "if (AMBIENT_GLES_RASTER_ONLY)\n"
        "    target_link_libraries(melondsds_libretro PUBLIC OpenGLES::OpenGLESv32)\n"
        "elseif (HAVE_OPENGL)\n    # OpenGL is deliberately not linked;",
        "GLES32 linkage")
    h = replace(h, "#if defined(HAVE_OPENGL) || defined(HAVE_OPENGLES)\n#include <glsym/glsym.h>",
        "#if defined(AMBIENT_GLES_RASTER_ONLY)\n#include <GLES3/gl32.h>\n#endif\n"
        "#if defined(HAVE_OPENGL) || defined(HAVE_OPENGLES)\n#include <glsym/glsym.h>", "GLES 3.2 declarations")
    h = replace(h, "#define glColorMaski glColorMaskiEXT",
        "#ifndef AMBIENT_GLES_RASTER_ONLY\n#define glColorMaski glColorMaskiEXT\n#endif",
        "core indexed color masks")
    r = replace(r, """    _hw_render.context_type = RETRO_HW_CONTEXT_OPENGL_CORE;
    _hw_render.version_major = LEGACY_GL_VERSION.first;
    _hw_render.version_minor = LEGACY_GL_VERSION.second;""", """#ifdef AMBIENT_GLES_RASTER_ONLY
    _hw_render.context_type = RETRO_HW_CONTEXT_OPENGLES_VERSION;
    _hw_render.version_major = 3;
    _hw_render.version_minor = 2;
#else
    _hw_render.context_type = RETRO_HW_CONTEXT_OPENGL_CORE;
    _hw_render.version_major = LEGACY_GL_VERSION.first;
    _hw_render.version_minor = LEGACY_GL_VERSION.second;
#endif""", "GLES libretro context")
    start = "    rglgen_resolve_symbols_custom(\n"
    end = "    // Now resolve everything else that glsym knows about\n"
    if r.count(start) != 1 or r.count(end) != 1:
        raise ValueError("base GL resolver anchors changed")
    i,j = r.index(start),r.index(end)
    r = r[:i]+"#ifndef AMBIENT_GLES_RASTER_ONLY\n"+r[i:j]+"#endif\n\n"+r[j:]
    # Insert immediately after the version query, independently of the
    # ordering of the upstream debug/capability checks.
    version_query = "    glGetIntegerv(GL_MINOR_VERSION, &_contextVersion.second);\n"
    r = replace(r, version_query, version_query + """#ifdef AMBIENT_GLES_RASTER_ONLY
    const auto* glVersion = reinterpret_cast<const char*>(glGetString(GL_VERSION));
    GLint drawBuffers=0, attachments=0, uboBindings=0;
    glGetIntegerv(GL_MAX_DRAW_BUFFERS, &drawBuffers);
    glGetIntegerv(GL_MAX_COLOR_ATTACHMENTS, &attachments);
    glGetIntegerv(GL_MAX_UNIFORM_BUFFER_BINDINGS, &uboBindings);
    if (!glVersion || strncmp(glVersion, "OpenGL ES ", 10) != 0 ||
            _contextVersion < std::pair<int,int>{3,2} ||
            drawBuffers < 2 || attachments < 2 || uboBindings < 32)
        throw opengl_not_initialized_exception();
#endif
""", "GLES capability admission")
    # Older wrappers rely on an implicit single fragment output; newer
    # versions already declare oColor explicitly. Admit both exact forms.
    implicit_output = """            {"vTexcoord", 1},
        }
    );

    if (!shaderCompiled)"""
    explicit_output = """            {"vTexcoord", 1},
        },
        {
            {"oColor", 0},
        }
    );

    if (!shaderCompiled)"""
    if r.count(explicit_output) != 1:
        r = replace(r, implicit_output, explicit_output, "wrapper screen fragment output")
    for p,s in ((build,b),(features,f),(header,h),(renderer,r),(libretro_build,link),(formatter,fmt)):
        p.write_text(s)


def prepare_2d(source):
    source = replace(source, '#include "GPU2D_OpenGL.h"\n',
        '#include "GPU2D_OpenGL.h"\n#ifdef HAVE_OPENGLES\n#include "ambient_ds_scanline.h"\n#include "ambient_ds_layers.h"\n#include "ambient_ds_sprites.h"\n#include "ambient_ds_vram.h"\n#endif\n',
        "2D shared register include")
    start = source.index("void GLRenderer2D::UpdateAndRender(int line)")
    begin = source.index("            bool dirty = false;", start)
    end = source.index("            if (dirty)", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
            const bool dirty = ambient::melonds::dirtyCircular(bgDirty.Data, 1024,
                (rangeinfo[r] >> 9) & 0x3FF, rangeinfo[r+1] >> 9);
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    source = replace(source, "bgExtPalDirty.CheckRange(pal, pal + 16)",
        "bgExtPalDirty.CheckRange(pal, 16)", "extended BG palette range length")
    start = source.index("void GLRenderer2D::UpdateScanlineConfig(int line)")
    begin = source.index("    // update BG layer coordinates", start)
    end = source.index("\n};", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    const u16* pal = (const u16*)&GPU.Palette[GPU2D.Num ? 0x400 : 0];
    ambient::melonds::extractScanline(cfg, GPU2D, DispCnt, line, GPU.GPU3D.GetRenderXPos(), pal[0]);
#else
""" + source[begin:end] + "\n#endif" + source[end:]
    start = source.index("void GLRenderer2D::UpdateCompositorConfig()")
    begin = source.index("    // compositor info buffer", start)
    end = source.index("    glBindBuffer(GL_UNIFORM_BUFFER, CompositorConfigUBO);", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    ambient::melonds::extractCompositor(CompositorConfig, DispCnt, LayerEnable, BGCnt, BlendCnt, EVA, EVB, EVY);
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    start = source.index("void GLRenderer2D::UpdateLayerConfig()")
    begin = source.index("    // determine which parts", start)
    end = source.index("    glBindBuffer(GL_UNIFORM_BUFFER, LayerConfigUBO);", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    ambient::melonds::extractLayers(LayerConfig, GPU2D, DispCnt, BGVRAMRange,
        [&](int layer, int index) {
            BGLayerTex[layer] = AllBGLayerTex[index];
            BGLayerFB[layer] = AllBGLayerFB[index];
        }, false);
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    start = source.index("void GLRenderer2D::UpdateOAM(int ystart, int yend)")
    begin = source.index("    // determine which parts", start)
    end = source.index("    glBindBuffer(GL_UNIFORM_BUFFER, SpriteConfigUBO);", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    if (!ambient::melonds::extractOam(cfg, GPU2D, oam, ystart, yend, NumSprites, SpriteUseMosaic, false))
        Log(LogLevel::Error, "GPU2D GLES: invalid sprite register state");
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    start = source.index("void GLRenderer2D::PrerenderSprites()")
    begin = source.index("    u16* vtxbuf = SpritePreVtxData;", start)
    end = source.index("    if (vtxnum == 0) return;", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    unsigned vtxnum = 0;
    if (!ambient::melonds::packSpritePre(SpriteConfig, NumSprites, SpritePreVtxData,
            ambient::melonds::maxSpritePreVertices * 3, vtxnum))
        return;
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    start = source.index("void GLRenderer2D::RenderSprites(bool window, int ystart, int yend)")
    begin = source.index("    u16* vtxbuf = SpriteVtxData;", start)
    end = source.index("    if (vtxnum == 0) return;", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    unsigned vtxnum = 0;
    // Render pending rows with the same latched DISPCNT as the old
    // compositor, not the live register observed for the next chunk.
    if (!ambient::melonds::packSprites(SpriteConfig, NumSprites, window,
            (DispCnt & (1u<<15)) != 0, ystart, yend, SpriteVtxData,
            ambient::melonds::maxSpriteVertices * 5, vtxnum))
        return;
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    return source


def correct_sprite_capture(source):
    # The 128px path must sample its own 16-layer array, not the four-bank
    # 256px array (which can also make layers 4..15 out of bounds).
    return replace(source,
        "coord *= (1.0/128.0);\n        col = texture(Capture256Tex,",
        "coord *= (1.0/128.0);\n        col = texture(Capture128Tex,",
        "128-pixel sprite capture sampler")


def prepare_capture(source):
    source = replace(source, '#include "GPU_OpenGL.h"\n',
        '#include "GPU_OpenGL.h"\n#ifdef HAVE_OPENGLES\n#include "ambient_ds_capture.h"\n#include "ambient_ds_vram.h"\n#include "ambient_ds_display.h"\n#endif\n',
        "shared capture include")
    start = source.index("void GLRenderer::DrawScanline(u32 line)")
    begin = source.index("    u32 dispcnt_a_diff", start)
    end = source.index("    NeedPartialRender = need_render;", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    if (line >= 192) return;
    const ambient::melonds::DisplayRegisters previous{DispCntA, DispCntB, CaptureCnt, MasterBrightnessA, MasterBrightnessB};
    const ambient::melonds::DisplayRegisters next{GPU.GPU2D_A.DispCnt, GPU.GPU2D_B.DispCnt,
        GPU.CaptureCnt, GPU.MasterBrightnessA, GPU.MasterBrightnessB};
    const auto boundary = ambient::melonds::displayBoundary(previous, next, GPU.CaptureEnable);
    const bool need_render = boundary.render, need_capture = boundary.capture;
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    start = source.index("void GLRenderer::DrawScanline(u32 line)")
    begin = source.index("    u32 dispcnt = GPU.GPU2D_A.DispCnt;", start)
    end = source.index("\n}\n", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    const auto inputs = ambient::melonds::displayLineInputs(next, line, GPU.CaptureEnable, GPU.GPU3D.GetRenderXPos());
    if (inputs.captureA)
        CaptureConfig.uSrcAOffset[line] = inputs.captureX;
    if (inputs.vram)
    {
        AuxUsageMask |= 1;
        u16* dst = &AuxInputBuffer[0][inputs.wordOffset];
        if (GPU.VRAMMap_LCDC & (1u << inputs.bank))
            memcpy(dst, GPU.VRAM[inputs.bank] + inputs.wordOffset * 2, 256 * sizeof(u16));
        else
            memset(dst, 0, 256 * sizeof(u16));
    }
    if (inputs.fifo)
    {
        AuxUsageMask |= 2;
        memcpy(&AuxInputBuffer[1][line * 256], GPU.DispFIFOBuffer, 256 * sizeof(u16));
    }
#else
""" + source[begin:end] + "\n#endif" + source[end:]
    start = source.index("void GLRenderer::RenderScreen(int ystart, int yend)")
    begin = source.index("        FinalPassConfig.uScaleFactor =", start)
    end = source.index("        if (AuxUsageMask)", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
        ambient::melonds::configureDisplay(FinalPassConfig,
            {DispCntA, DispCntB, CaptureCnt, MasterBrightnessA, MasterBrightnessB}, ScaleFactor, vramcap);
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    start = source.index("void GLRenderer::DoCapture(int ystart, int yend)")
    begin = source.index("    u32 dispcnt = DispCntA;", start)
    end = source.index("    glUseProgram(CaptureShader);", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    ambient::melonds::DsCapturePlan plan;
    if (!ambient::melonds::planCapture(DispCntA, CaptureCnt, ystart, yend, Aux0VRAMCap != -1, plan))
        return;
    const auto srcA = plan.srcA, srcBblock = plan.srcBank;
    const auto dstblock = plan.dstBank, dstoffset = plan.dstOffset, capsize = plan.size;
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    begin = source.index("    bool useSrcB = ", start)
    end = source.index("    glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    GLuint inputB = AuxInputTex;
    if (plan.highresB)
    {
        if (plan.scratchB)
        {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, CaptureOutput256FB[srcBblock]);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, CaptureVRAMFB);
            for (unsigned i = 0; i < plan.scratch.count; ++i)
            {
                const auto span = plan.scratch.spans[i];
                glBlitFramebuffer(0, span.first*ScaleFactor, 256*ScaleFactor, span.last*ScaleFactor,
                                  0, span.first*ScaleFactor, 256*ScaleFactor, span.last*ScaleFactor,
                                  GL_COLOR_BUFFER_BIT, GL_NEAREST);
            }
            inputB = CaptureVRAMTex;
        }
        else inputB = CaptureOutput256Tex;
    }
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    begin = source.index("    CaptureConfig.uInvCaptureSize[0] =", start)
    end = source.index("    glBindBuffer(GL_UNIFORM_BUFFER, CaptureConfigUBO);", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    plan.configure(CaptureConfig);
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    begin = source.index("    u16 vtxbuf[12 * 4];", start)
    end = source.index("    glBindBuffer(GL_ARRAY_BUFFER, CaptureVtxBuffer);", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    const auto* vtxbuf = plan.vertices.data();
    const int numvtx = plan.vertexCount;
#else
""" + source[begin:end] + "#endif\n" + source[end:]
    start = source.index("void GLRenderer::SyncVRAMCapture(")
    begin = source.index("    if (len == 0)", start)
    end = source.index("\n}\n", begin)
    source = source[:begin] + """#ifdef HAVE_OPENGLES
    ambient::melonds::VramSyncPlan plan;
    if (!ambient::melonds::planVramSync(bank, start, len, plan))
        return;
    DownscaleCapture(plan.width, plan.width, plan.layer);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, CaptureSyncFB);
    for (unsigned i = 0; i < plan.count; ++i)
    {
        const auto span = plan.spans[i];
        glReadPixels(0, span.first, plan.width, span.last - span.first,
            GL_RGBA, GL_UNSIGNED_SHORT_1_5_5_5_REV, &vram[span.wordOffset * 2]);
        for (u32 j = span.dirtyFirst; j < span.dirtyFirst + span.dirtyCount; ++j)
            GPU.VRAMDirty[bank][j] = true;
    }
#else
""" + source[begin:end] + "\n#endif" + source[end:]
    return source


def prepare_engine(root, revision=None):
    root = Path(root).resolve()
    verify_checkout(root, revision or catalog_entry()["melonds_engine"]["commit"])
    prepare_engine_sources(root)


def prepare_texcache(source):
    source = replace(source, "    void Reset()\n    {",
        "    size_t PruneUnusedArrays(const uint64_t* keys = nullptr, size_t count = 0)\n    {\n"
        "        return ambient::melonds::pruneUnusedTextureArrays(Cache, TexArrays, FreeTextures,\n"
        "            [&](TexHandleT handle) { TexLoader.DeleteTexture(handle); }, keys, count);\n"
        "    }\n\n"
        "    size_t PruneUnneededArrays(const uint64_t* keys, size_t count)\n    {\n"
        "        return ambient::melonds::pruneUnneededTextureArrays(Cache, TexArrays, FreeTextures, keys, count,\n"
        "            [&](TexHandleT handle) { TexLoader.DeleteTexture(handle); }, true);\n"
        "    }\n\n"
        "    uint64_t RequiredTextureBytes(const uint64_t* keys, size_t count) const\n    {\n"
        "        return ambient::melonds::requiredTextureBytes(Cache, FreeTextures, keys, count);\n"
        "    }\n\n"
        "    ambient::melonds::TextureDemand RequiredTextureDemand(const uint64_t* keys, size_t count) const\n    {\n"
        "        return ambient::melonds::requiredTextureDemand(Cache, FreeTextures, keys, count);\n"
        "    }\n\n"
        "    size_t RecycleColdLayers(const uint64_t* keys, size_t count)\n    {\n"
        "        return ambient::melonds::recycleColdTextureLayers(Cache, FreeTextures, keys, count);\n"
        "    }\n\n    void Reset()\n    {",
        "texture cache unused array retirement")
    source = replace(source, "            texArrays.resize(texArrays.size()+1);\n            TexHandleT& array = texArrays[texArrays.size()-1];\n\n            u32 layers = std::min<u32>((8*1024*1024) / (width*height*4), 64);",
        "            u32 layers = std::min<u32>((8*1024*1024) / (width*height*4), 64);\n            layers = PreferredArrayLayers(TexLoader, width, height,\n                u32(texArrays.size()), layers, 0);",
        "texture array layer budget")
    source = replace(source, "            // allocate new array texture\n            //printf(\"allocating new layer set for %d %d %d %d\\n\", width, height, texArrays.size()-1, array.ImageDescriptor);\n            array = TexLoader.GenerateTexture(width, height, layers);\n\n            for (u32 i = 0; i < layers; i++)\n            {\n                freeTextures.push_back(TexArrayEntry{array, i});\n            }",
        "            if (!ambient::melonds::allocateTextureArray(TexLoader, width, height, layers, texArrays, freeTextures))\n            {\n                textureHandle = TexHandleT{};\n                layer = 0;\n                helper = nullptr;\n                return;\n            }",
        "checked texture array allocation")
    source = replace(source, "        freeTextures.pop_back();\n\n        entry.Texture = storagePlace;\n\n        TexLoader.UploadTexture(storagePlace.TextureID, width, height, storagePlace.Layer, DecodingBuffer);",
        "        entry.Texture = storagePlace;\n\n        if (!ambient::melonds::uploadTextureChecked(TexLoader, storagePlace.TextureID, width, height,\n                                                     storagePlace.Layer, DecodingBuffer, 0))\n        {\n            textureHandle = TexHandleT{};\n            layer = 0;\n            helper = nullptr;\n            return;\n        }",
        "checked texture layer upload")
    source = replace(source, "        textureHandle = storagePlace.TextureID;\n        layer = storagePlace.Layer;\n        helper = &Cache.emplace(std::make_pair(key, entry)).first->second.LastVariant;",
        "        auto& inserted = Cache.emplace(std::make_pair(key, entry)).first->second;\n        freeTextures.pop_back();\n        textureHandle = storagePlace.TextureID;\n        layer = storagePlace.Layer;\n        helper = &inserted.LastVariant;",
        "commit texture layer after cache insertion")
    source = replace(source, "private:\n    melonDS::GPU& GPU;",
        "private:\n    // The native Vulkan loader can request smaller initial slabs.\n    // Other loaders (GLES, desktop GL) keep the pinned upstream policy.\n    template<class Loader>\n    static auto PreferredArrayLayers(const Loader& loader, u32 width, u32 height,\n                                    u32 ordinal, u32 upstream, int)\n        -> decltype(loader.PreferredArrayLayers(width, height, ordinal, upstream))\n    {\n        const u32 chosen = loader.PreferredArrayLayers(width, height, ordinal, upstream);\n        return chosen && chosen <= upstream ? chosen : upstream;\n    }\n    template<class Loader>\n    static u32 PreferredArrayLayers(const Loader&, u32, u32, u32, u32 upstream, long)\n    {\n        return upstream;\n    }\n\n    melonDS::GPU& GPU;",
        "optional texture loader layer policy")
    source = replace(source, '#include "GPU.h"\n',
        '#include "GPU.h"\n#include "ambient_ds_texture_prune.h"\n#include "ambient_ds_texture_loader.h"\n#ifdef HAVE_OPENGLES\n#include "ambient_ds_vram.h"\n#endif\n',
        "texture cache dirty range header")
    start = source.index("    bool CheckInvalid(")
    begin = source.index("        u32 startBit =", start)
    end = source.index("\n    }\n", begin)
    original = source[begin:end]
    if "dirty[j & ((vramSize / VRAMDirtyGranularity)-1)]" not in original:
        raise ValueError("texture cache dirty range anchor changed")
    return source[:begin] + """#ifdef HAVE_OPENGLES
        if (!size || !vramSize || !dirty || !vram || vramSize % VRAMDirtyGranularity)
            return false;
        start %= vramSize;
        const u32 startBit = start / VRAMDirtyGranularity;
        const u32 bitsCount = u32((uint64_t(start % VRAMDirtyGranularity) +
            size + VRAMDirtyGranularity - 1) / VRAMDirtyGranularity);
        return ambient::melonds::dirtyCircular(dirty, vramSize / VRAMDirtyGranularity,
            startBit, bitsCount) && MaskedHash(vram, vramSize, start, size) != oldHash;
#else
""" + original + "\n#endif" + source[end:]


def prepare_engine_sources(root):
    shader = root / "src/OpenGLSupport.cpp"
    renderer = root / "src/GPU3D_OpenGL.cpp"
    two_d = root / "src/GPU2D_OpenGL.cpp"
    composition = root / "src/GPU_OpenGL.cpp"
    cmake = root / "src/CMakeLists.txt"
    sprite_shader = root / "src/OpenGL_shaders/2DSpriteFS.glsl"
    texcache = root / "src/GPU3D_Texcache.h"
    if (root / "src/ambient_gles_contract.h").exists():
        raise ValueError("GLES candidate has already been prepared")
    # Validate both source transformations before writing either.
    compiler_text = prepare_shader_compiler(shader.read_text())
    renderer_text = prepare_pixel_calls(prepare_3d(renderer.read_text()), "3D raster",
        {"attachments": 3})
    two_d_text = prepare_pixel_calls(prepare_2d(two_d.read_text()), "2D raster",
        {"attachments": 4, "alloc2d": 2, "upload2d": 2})
    composition_text = prepare_pixel_calls(prepare_capture(composition.read_text()), "display capture",
        {"attachments": 1, "alloc2d": 1, "alloc3d": 1, "upload3d": 2, "read": 3})
    composition_text, cmake_text = prepare_raster_only(composition_text, cmake.read_text())
    sprite_text = correct_sprite_capture(sprite_shader.read_text())
    texcache_text = prepare_texcache(texcache.read_text())
    headers = collect_shared_headers((compiler_text, renderer_text, two_d_text,
                                      composition_text, texcache_text))
    if not headers or "ambient_gles_contract.h" not in headers:
        raise ValueError("GLES shared headers missing from transformed sources")
    destinations = {root / "src" / name: content for name, content in headers.items()}
    if any(path.exists() for path in destinations):
        raise ValueError("GLES candidate has already been prepared or contains a conflicting header")
    for path, content in destinations.items():
        path.write_text(content)
    sprite_shader.write_text(sprite_text)
    texcache.write_text(texcache_text)
    shader.write_text(compiler_text)
    renderer.write_text(renderer_text)
    two_d.write_text(two_d_text)
    composition.write_text(composition_text)
    cmake.write_text(cmake_text)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("engine", type=Path)
    parser.add_argument("--revision", help="Pinned engine commit (default: the core catalog's)")
    parser.add_argument("--core", type=Path, help="Prepare the pinned libretro wrapper as well")
    args = parser.parse_args()
    prepare_engine(args.engine, args.revision)
    if args.core:
        prepare_core_wrapper(args.core)
