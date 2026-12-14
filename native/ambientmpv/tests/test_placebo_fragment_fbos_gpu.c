/* SPDX-License-Identifier: LGPL-2.1-or-later
 * The patched MPV libplacebo's opt-in fragment-only FBOs (ambient_fragment_fbos,
 * scripts/prepare_mpv_placebo_afbc.py) must render the same picture as the
 * default with every compute path in play: a polar (EWA) upscaler, which may
 * run as a compute shader, error diffusion and a compute user shader hook.
 * Run under the Vulkan validation layer in CI: a compute write into an image
 * without storage usage is a validation error.
 */
#include <libplacebo/vulkan.h>
#include <libplacebo/renderer.h>
#include <libplacebo/shaders/custom.h>
#include <libplacebo/options.h>
#include <assert.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

enum { SRC_W = 64, SRC_H = 36, DST_W = 160, DST_H = 90 };

static const char COMPUTE_HOOK[] =
    "//!HOOK MAIN\n"
    "//!BIND HOOKED\n"
    "//!COMPUTE 8 8\n"
    "//!DESC ambient compute hook\n"
    "void hook() {\n"
    "    ivec2 p = ivec2(gl_GlobalInvocationID.xy);\n"
    "    if (p.x >= int(HOOKED_size.x) || p.y >= int(HOOKED_size.y)) return;\n"
    "    vec4 c = texelFetch(HOOKED_raw, p, 0) * HOOKED_mul;\n"
    "    imageStore(out_image, p, vec4(c.rgb * 0.9, c.a));\n"
    "}\n";

static bool render(pl_gpu gpu, pl_renderer rr, pl_tex in, pl_tex out, const struct pl_hook *hook,
                   bool fragment_fbos, uint8_t *pixels)
{
    struct pl_frame image = {
        .num_planes = 1,
        .planes[0] = { .texture = in, .components = 4, .component_mapping = {0, 1, 2, 3} },
        .repr = pl_color_repr_rgb,
        .color = pl_color_space_srgb,
    };
    struct pl_frame target = image;
    target.planes[0].texture = out;
    struct pl_render_params params = pl_render_default_params;
    params.upscaler = &pl_filter_ewa_lanczos;
    params.deband_params = &pl_deband_default_params;
    params.error_diffusion = &pl_error_diffusion_sierra_lite;
    params.hooks = &hook;
    params.num_hooks = 1;
    params.ambient_fragment_fbos = fragment_fbos;
    if (!pl_render_image(rr, &image, &target, &params))
        return false;
    if (pl_renderer_get_errors(rr).errors) {
        fprintf(stderr, "renderer errors 0x%x (fragment_fbos=%d)\n",
                (unsigned) pl_renderer_get_errors(rr).errors, fragment_fbos);
        return false;
    }
    return pl_tex_download(gpu, pl_tex_transfer_params(.tex = out, .ptr = pixels));
}

int main(void)
{
    pl_log log = pl_log_create(PL_API_VER, &(struct pl_log_params) {
        .log_cb = pl_log_color, .log_level = PL_LOG_WARN });
    // Resolve the loader at run time: works whether or not libplacebo links it.
    void *loader = dlopen("libvulkan.so.1", RTLD_NOW | RTLD_LOCAL);
    assert(loader);
    PFN_vkGetInstanceProcAddr proc = (PFN_vkGetInstanceProcAddr) dlsym(loader, "vkGetInstanceProcAddr");
    assert(proc);
    pl_vulkan vk = pl_vulkan_create(log, &(struct pl_vulkan_params) {
        .allow_software = true, .queue_count = 1, .get_proc_addr = proc,
        .max_api_version = VK_API_VERSION_1_3,
        .instance_params = pl_vk_inst_params(.get_proc_addr = proc, .debug = true, .max_api_version = VK_API_VERSION_1_3,
            .extensions = (const char *const[]){"VK_EXT_debug_utils"}, .num_extensions = 1),
    });
    assert(vk);
    pl_gpu gpu = vk->gpu;
    pl_fmt fmt = pl_find_fmt(gpu, PL_FMT_UNORM, 4, 8, 8,
        PL_FMT_CAP_SAMPLEABLE | PL_FMT_CAP_RENDERABLE | PL_FMT_CAP_HOST_READABLE);
    assert(fmt);
    static uint8_t source[SRC_W * SRC_H * 4];
    for (int y = 0; y < SRC_H; y++) {
        for (int x = 0; x < SRC_W; x++) {
            uint8_t *p = &source[(y * SRC_W + x) * 4];
            p[0] = (uint8_t) (x * 255 / (SRC_W - 1));
            p[1] = (uint8_t) (y * 255 / (SRC_H - 1));
            p[2] = (uint8_t) (((x / 4 + y / 4) & 1) ? 230 : 25); // hard edges for the EWA kernel
            p[3] = 255;
        }
    }
    pl_tex in = pl_tex_create(gpu, pl_tex_params(.w = SRC_W, .h = SRC_H, .format = fmt,
        .sampleable = true, .initial_data = source));
    pl_tex out = pl_tex_create(gpu, pl_tex_params(.w = DST_W, .h = DST_H, .format = fmt,
        .renderable = true, .host_readable = true));
    assert(in && out);
    const struct pl_hook *hook = pl_mpv_user_shader_parse(gpu, COMPUTE_HOOK, strlen(COMPUTE_HOOK));
    assert(hook);
    static uint8_t reference[DST_W * DST_H * 4], fragment[DST_W * DST_H * 4];
    // Separate renderers: each keeps its own FBO pool, as two players would.
    pl_renderer base = pl_renderer_create(log, gpu), frag = pl_renderer_create(log, gpu);
    assert(base && frag);
    // Several frames: the second and later frames reuse the pooled FBOs.
    for (int frame = 0; frame < 3; frame++) {
        assert(render(gpu, base, in, out, hook, false, reference));
        assert(render(gpu, frag, in, out, hook, true, fragment));
    }
    // Same option name through the libplacebo option parser that mpv's --libplacebo-opts uses.
    pl_options opts = pl_options_alloc(log);
    assert(pl_options_set_str(opts, "ambient_fragment_fbos", "yes"));
    assert(opts->params.ambient_fragment_fbos);
    pl_options_free(&opts);
    long nonzero = 0;
    int worst = 0;
    for (size_t i = 0; i < sizeof(reference); i++) {
        nonzero += reference[i] != 0;
        int d = abs((int) reference[i] - (int) fragment[i]);
        if (d > worst) worst = d;
    }
    // Compute and fragment versions of the EWA kernel use different evaluation orders
    // (and error diffusion propagates any difference): equal within a few code values.
    printf("fragment-only FBOs: worst difference %d/255, %ld non-zero bytes\n", worst, nonzero);
    assert(nonzero > (long) sizeof(reference) / 2);
    assert(worst <= 4);
    pl_mpv_user_shader_destroy(&hook);
    pl_renderer_destroy(&base);
    pl_renderer_destroy(&frag);
    pl_tex_destroy(gpu, &in);
    pl_tex_destroy(gpu, &out);
    pl_vulkan_destroy(&vk);
    pl_log_destroy(&log);
    dlclose(loader);
    return 0;
}
