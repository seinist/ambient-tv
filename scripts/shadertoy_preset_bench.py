#!/usr/bin/env python3
"""Developer tool: render the Shadertoy presets offline and measure their cost.

Uses Mesa's software GLES 3.2 (llvmpipe, EGL surfaceless) with the renderer's own header
(ShadertoyProgram.kt) and a fixed synthetic audio texture, so shader edits can be checked
for equivalence and speed without a device:

  python3 scripts/shadertoy_preset_bench.py record  --out /tmp/ref     # before an edit
  python3 scripts/shadertoy_preset_bench.py compare --ref /tmp/ref [id ...]

"compare" prints the cost per frame at 320x180, the change against the reference and the
pixel difference, plus the load class (1-4) presets.json should carry. CPU timings are a
relative proxy for GPU cost per pixel, not a device measurement; repeat runs vary by ~20 %.
Needs numpy, Pillow and Mesa's libEGL/libGLESv2 (no headers).
"""
import argparse, ctypes, os, re, json, time, math, sys
import numpy as np
from PIL import Image
REPO = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ROOT = f"{REPO}/app/src/main/assets/visualizer/shadertoy"
from check_shadertoy_presets import stage_sources
c = ctypes
egl = c.CDLL("libEGL.so.1"); gl = c.CDLL("libGLESv2.so.2")
egl.eglGetProcAddress.restype = c.c_void_p
getpd = c.CFUNCTYPE(c.c_void_p, c.c_uint, c.c_void_p, c.c_void_p)(egl.eglGetProcAddress(b"eglGetPlatformDisplayEXT"))
dpy = getpd(0x31DD, None, None)
egl.eglInitialize.argtypes = [c.c_void_p] * 3
egl.eglInitialize(dpy, None, None)
egl.eglBindAPI(0x30A0)
cfg = c.c_void_p(); n = c.c_int()
egl.eglChooseConfig.argtypes = [c.c_void_p, c.c_void_p, c.c_void_p, c.c_int, c.c_void_p]
egl.eglChooseConfig(dpy, (c.c_int * 7)(0x3040, 0x40, 0x3033, 0, 0x3038, 0, 0), c.byref(cfg), 1, c.byref(n))
egl.eglCreateContext.restype = c.c_void_p
egl.eglCreateContext.argtypes = [c.c_void_p] * 4
ctx = egl.eglCreateContext(dpy, cfg, None, (c.c_int * 3)(0x3098, 3, 0x3038))
egl.eglMakeCurrent.argtypes = [c.c_void_p] * 4
if not ctx or not egl.eglMakeCurrent(dpy, None, None, ctx):
    raise RuntimeError("Cannot create the offscreen GLES 3 context")
GL_FRAGMENT_SHADER, GL_VERTEX_SHADER = 0x8B30, 0x8B31
gl.glCreateShader.restype = c.c_uint; gl.glCreateProgram.restype = c.c_uint
gl.glGetUniformLocation.restype = c.c_int
gl.glGetUniformLocation.argtypes = [c.c_uint, c.c_char_p]
gl.glUniform1f.argtypes = [c.c_int, c.c_float]
gl.glUniform3f.argtypes = [c.c_int, c.c_float, c.c_float, c.c_float]
gl.glUniform4f.argtypes = [c.c_int] + [c.c_float] * 4

def compile_shader(kind, src):
    s = gl.glCreateShader(kind)
    b = src.encode(); p = c.c_char_p(b); ln = c.c_int(len(b))
    gl.glShaderSource(s, 1, c.byref(p), c.byref(ln)); gl.glCompileShader(s)
    ok = c.c_int(); gl.glGetShaderiv(s, 0x8B81, c.byref(ok))
    if not ok.value:
        buf = c.create_string_buffer(4096); gl.glGetShaderInfoLog(s, 4096, None, buf)
        raise RuntimeError(buf.value.decode()[:500])
    return s

def program(code, optimized=True):
    vertex, fragment = stage_sources(code, optimized)
    p = gl.glCreateProgram()
    gl.glAttachShader(p, compile_shader(GL_VERTEX_SHADER, vertex))
    gl.glAttachShader(p, compile_shader(GL_FRAGMENT_SHADER, fragment))
    gl.glLinkProgram(p); ok = c.c_int(); gl.glGetProgramiv(p, 0x8B82, c.byref(ok))
    if not ok.value: raise RuntimeError("link")
    return p

def texture(w, h, data, fmt, internal, linear=True, repeat=False):
    t = c.c_uint(); gl.glGenTextures(1, c.byref(t)); gl.glBindTexture(0x0DE1, t)
    gl.glPixelStorei(0x0CF5, 1)
    gl.glTexImage2D(0x0DE1, 0, internal, w, h, 0, fmt, 0x1401, data.ctypes.data_as(c.c_void_p) if data is not None else None)
    f = 0x2601 if linear else 0x2600; wr = 0x2901 if repeat else 0x812F
    for p_, v in ((0x2801, f), (0x2800, f), (0x2802, wr), (0x2803, wr)): gl.glTexParameteri(0x0DE1, p_, v)
    return t.value

def audio_bytes(t):
    i = np.arange(512)
    spec = 210 * np.exp(-i / 140.0) * (0.6 + 0.4 * np.sin(t * 3.1 + i * 0.05)) + 25 * (np.sin(t * 7 + i) > 0.9)
    wave = 128 + 70 * np.sin(i * 0.07 + t * 5.0) * np.cos(i * 0.013 + t)
    return np.clip(np.concatenate([spec, wave]), 0, 255).astype(np.uint8)

_fbo = {}
def target(w, h):
    if (w, h) in _fbo: return _fbo[(w, h)]
    tex = texture(w, h, None, 0x1908, 0x8058)
    f = c.c_uint(); gl.glGenFramebuffers(1, c.byref(f)); gl.glBindFramebuffer(0x8D40, f)
    gl.glFramebufferTexture2D(0x8D40, 0x8CE0, 0x0DE1, tex, 0)
    _fbo[(w, h)] = f.value
    return f.value

_tex_cache = {}
def image(path):
    if path not in _tex_cache:
        im = np.ascontiguousarray(np.array(Image.open(path).convert("RGBA")))
        _tex_cache[path] = (texture(im.shape[1], im.shape[0], im, 0x1908, 0x8058, True, True), im.shape[1], im.shape[0])
    return _tex_cache[path]

class Preset:
    def __init__(self, entry, code=None, optimized=True):
        self.entry = entry
        self.code = code if code is not None else open(f"{ROOT}/{entry['shader']}").read()
        self.prog = program(self.code, optimized)
        self.audio = texture(512, 2, audio_bytes(0), 0x1903, 0x8229)
    def draw(self, t, w, h, frame=0):
        gl.glBindFramebuffer(0x8D40, target(w, h)); gl.glViewport(0, 0, w, h)
        gl.glUseProgram(self.prog)
        loc = lambda n: gl.glGetUniformLocation(self.prog, n.encode())
        gl.glBindTexture(0x0DE1, self.audio)
        a = audio_bytes(t); gl.glTexSubImage2D(0x0DE1, 0, 0, 0, 512, 2, 0x1903, 0x1401, a.ctypes.data_as(c.c_void_p))
        res = (c.c_float * 12)()
        for ch, chan in enumerate(self.entry["channels"]):
            gl.glActiveTexture(0x84C0 + ch)
            if chan == "audio": gl.glBindTexture(0x0DE1, self.audio); res[ch*3:ch*3+3] = [512, 2, 1]
            elif chan: tid, iw, ih = image(f"{ROOT}/{chan}"); gl.glBindTexture(0x0DE1, tid); res[ch*3:ch*3+3] = [iw, ih, 1]
            else: gl.glBindTexture(0x0DE1, 0)
            l = loc(f"iChannel{ch}")
            if l >= 0: gl.glUniform1i(l, ch)
        gl.glActiveTexture(0x84C0)
        for n_, v in (("iTime", t), ("iTimeDelta", 1/60), ("iFrameRate", 60.0), ("iSampleRate", 48000.0)):
            if loc(n_) >= 0: gl.glUniform1f(loc(n_), v)
        if loc("iFrame") >= 0: gl.glUniform1i(loc("iFrame"), frame)
        if loc("iResolution") >= 0: gl.glUniform3f(loc("iResolution"), w, h, 1)
        if loc("iMouse") >= 0: gl.glUniform4f(loc("iMouse"), 0, 0, 0, 0)
        if loc("iDate") >= 0: gl.glUniform4f(loc("iDate"), 2026, 11, 16, 3600 * 21 + t)
        if loc("iChannelResolution") >= 0: gl.glUniform3fv(loc("iChannelResolution"), 4, res)
        ct = (c.c_float * 4)(t, t, t, t)
        if loc("iChannelTime") >= 0: gl.glUniform1fv(loc("iChannelTime"), 4, ct)
        gl.glDrawArrays(4, 0, 3)
    def pixels(self, t, w=320, h=180):
        self.draw(t, w, h)
        buf = np.empty((h, w, 4), np.uint8)
        gl.glReadPixels(0, 0, w, h, 0x1908, 0x1401, buf.ctypes.data_as(c.c_void_p))
        error = gl.glGetError()
        if error:
            raise RuntimeError(f"{self.entry['id']}: GLES error 0x{error:04x}")
        return buf[::-1, :, :3].copy()
    def cost(self, w=320, h=180, frames=6):
        self.draw(0.5, w, h); gl.glFinish()
        times = []
        for k in range(3):
            s = time.perf_counter()
            for f in range(frames): self.draw(1.0 + f * 0.37 + k, w, h, f)
            gl.glFinish(); times.append((time.perf_counter() - s) / frames * 1000)
        return min(times)

def presets():
    return json.load(open(f"{ROOT}/presets.json"))["presets"]


TIMES = (0.4, 3.7, 11.3, 47.9)


def load_class(cost_ms):
    return 4 if cost_ms >= 20 else 3 if cost_ms >= 8 else 2 if cost_ms >= 3 else 1


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest="command", required=True)
    record = sub.add_parser("record")
    record.add_argument("--out", required=True)
    compare = sub.add_parser("compare")
    compare.add_argument("--ref", required=True)
    for command in (record, compare):
        command.add_argument("ids", nargs="*")
    args = parser.parse_args()
    folder = args.out if args.command == "record" else args.ref
    os.makedirs(folder, exist_ok=True)
    costs_file = os.path.join(folder, "cost.json")
    reference_costs = json.load(open(costs_file)) if os.path.isfile(costs_file) else {}
    costs = dict(reference_costs)
    for entry in presets():
        if args.ids and entry["id"] not in args.ids:
            continue
        preset = Preset(entry)
        frames = np.stack([preset.pixels(t) for t in TIMES])
        if "#ifdef AMBIENT_VERTEX" in preset.code:
            fallback = Preset(entry, optimized=False)
            baseline = np.stack([fallback.pixels(t) for t in TIMES])
            error = np.abs(frames.astype(np.int32) - baseline).max()
            print(f"{entry['id']}: vertex vs fragment max difference {error}/255")
            if error > 1:
                raise RuntimeError(f"{entry['id']}: vertex vs fragment deviation {error}/255")
        cost = preset.cost()
        if args.command == "record":
            np.save(os.path.join(folder, entry["id"] + ".npy"), frames)
            costs[entry["id"]] = cost
            print(f"{entry['id']:24s} {cost:7.2f} ms  load {load_class(cost)}", flush=True)
            continue
        reference = np.load(os.path.join(folder, entry["id"] + ".npy")).astype(np.int32)
        diff = np.abs(frames.astype(np.int32) - reference)
        mse = float((diff ** 2).mean())
        psnr = 99.0 if mse == 0 else 10 * math.log10(255 ** 2 / mse)
        before = reference_costs.get(entry["id"], float("nan"))
        print(f"{entry['id']:24s} {before:7.2f} -> {cost:7.2f} ms  max diff {diff.max():3d}  "
              f"psnr {psnr:5.1f}  load {load_class(cost)} (presets.json {entry.get('load')})", flush=True)
    if args.command == "record":
        json.dump(costs, open(costs_file, "w"), indent=1)


if __name__ == "__main__":
    main()
