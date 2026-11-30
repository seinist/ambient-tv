#!/usr/bin/env python3
"""Regression tests for staging transitive shared renderer dependencies."""
from pathlib import Path
import os
import subprocess
import tempfile
import unittest

from core_melonds_gles import collect_shared_headers, prepare_texcache


class SharedHeaderTests(unittest.TestCase):
    def test_transitive_includes_and_cycle(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            (root / "ambient_root.h").write_text('#include "ambient_child.h"\n#include <array>\n')
            (root / "ambient_child.h").write_text('# include "ambient_root.h"\n#include "ambient_leaf.h"\n')
            (root / "ambient_leaf.h").write_text("#pragma once\n")
            (root / "ambient_unused.h").write_text('#include "ambient_missing.h"\n')
            headers = collect_shared_headers(('#include "ambient_root.h"\n',), root)
            self.assertEqual(list(headers), ["ambient_child.h", "ambient_leaf.h", "ambient_root.h"])
            for name, content in headers.items():
                self.assertEqual(content, (root / name).read_text())

    def test_missing_dependency_is_rejected(self):
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            (root / "ambient_root.h").write_text('#include "ambient_missing.h"\n')
            with self.assertRaisesRegex(ValueError, "ambient_missing.h"):
                collect_shared_headers(('#include "ambient_root.h"\n',), root)

    def test_real_shared_capture_dependencies(self):
        headers = collect_shared_headers(('#include "ambient_ds_layers.h"\n',
                                           '#include "ambient_ds_frame.h"\n'))
        self.assertIn("ambient_ds_capture_range.h", headers)
        self.assertIn("ambient_ds_geometry.h", headers)
        self.assertIn("ambient_ds_scene.h", headers)
        self.assertIn("ambient_ds_clear_bitmap.h", headers)
        self.assertNotIn("ambient_melonds_renderer.h", headers)

    def test_texture_loader_policy_and_pruning_hook(self):
        # Exercise the real source transform, including unique upstream
        # anchors. The optional loader method must not be required by GLES.
        source = """#include "GPU.h"
    bool CheckInvalid()
    {
        u32 startBit = 0;
        if (dirty[j & ((vramSize / VRAMDirtyGranularity)-1)]) return true;
        return false;
    }
    void Allocate()
    {
            texArrays.resize(texArrays.size()+1);
            TexHandleT& array = texArrays[texArrays.size()-1];

            u32 layers = std::min<u32>((8*1024*1024) / (width*height*4), 64);
            // allocate new array texture
            //printf("allocating new layer set for %d %d %d %d\\n", width, height, texArrays.size()-1, array.ImageDescriptor);
            array = TexLoader.GenerateTexture(width, height, layers);

            for (u32 i = 0; i < layers; i++)
            {
                freeTextures.push_back(TexArrayEntry{array, i});
            }
        freeTextures.pop_back();

        entry.Texture = storagePlace;

        TexLoader.UploadTexture(storagePlace.TextureID, width, height, storagePlace.Layer, DecodingBuffer);
        textureHandle = storagePlace.TextureID;
        layer = storagePlace.Layer;
        helper = &Cache.emplace(std::make_pair(key, entry)).first->second.LastVariant;
    }
    void Reset()
    {
    }
private:
    melonDS::GPU& GPU;
"""
        transformed = prepare_texcache(source)
        self.assertIn("pruneUnusedTextureArrays(Cache, TexArrays, FreeTextures,", transformed)
        self.assertIn("layers = PreferredArrayLayers(TexLoader, width, height,", transformed)
        headers = collect_shared_headers((transformed,))
        self.assertIn("ambient_ds_texture_prune.h", headers)
        self.assertIn("ambient_ds_texture_loader.h", headers)
        self.assertIn("ambient::melonds::allocateTextureArray", transformed)
        self.assertIn("ambient::melonds::uploadTextureChecked", transformed)
        start = transformed.index("    template<class Loader>")
        end = transformed.index("    melonDS::GPU& GPU;", start)
        policy = transformed[start:end]
        with tempfile.TemporaryDirectory() as work:
            root = Path(work)
            fixture = root / "policy.cpp"
            fixture.write_text("""#include <cassert>
#include <cstdint>
using u32=uint32_t;
struct Policy {
""" + policy + """
};
struct Legacy {};
struct Native {
    u32 layers;
    u32 PreferredArrayLayers(u32 w,u32 h,u32 ordinal,u32 upstream) const {
        assert(w==256&&h==256&&ordinal==2&&upstream==32);
        return layers;
    }
};
int main(){
    assert(Policy::PreferredArrayLayers(Legacy{},256,256,2,32,0)==32);
    for(u32 n=0;n<65;++n){
        const auto expected=n&&n<=32?n:32;
        assert(Policy::PreferredArrayLayers(Native{n},256,256,2,32,0)==expected);
    }
}
""")
            binary = root / "policy"
            subprocess.run([os.environ.get("CXX", "c++"), "-std=c++17",
                            "-Wall", "-Wextra", "-Werror", str(fixture), "-o", str(binary)],
                           check=True)
            subprocess.run([str(binary)], check=True)


if __name__ == "__main__":
    unittest.main()
