package com.ambient.tv.ui.common.shadertoy

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadertoyFormatTest {
    private fun asset(path: String) =
        listOf(File("src/main/assets/visualizer/shadertoy", path), File("app/src/main/assets/visualizer/shadertoy", path)).first { it.isFile }

    @Test
    fun `shipped collection reads with audio and texture channels`() {
        val presets = ShadertoyFormat.builtIns(asset("presets.json").readText())
        assertEquals(29, presets.size)
        val prepared = presets.filter { ShadertoyFormat.builtInSpec(it, asset(it.shader).readText()).prepareAudio }
        assertEquals(
            setOf(
                "kodi:audioreaktive", "kodi:circlewave", "kodi:cubescape", "kodi:electricpulse",
                "kodi:simplicitygalaxy", "kodi:soundsinuswave", "kodi:wavesremix",
            ),
            prepared.map { it.preset.key }.toSet(),
        )
        val downloaded = ShadertoyFormat.apiShader(
            """{"info":{"id":"Xy1234"},"renderpass":[{"type":"image","code":"// #ifdef AMBIENT_VERTEX"}]}""",
        )
        assertFalse(downloaded.spec.prepareAudio)
        presets.forEach { entry ->
            assertTrue(entry.preset.key.startsWith(ShadertoyPreset.BUILT_IN_PREFIX))
            assertTrue(entry.preset.load in 1..4)
            assertTrue(asset(entry.shader).isFile)
            val spec = ShadertoyFormat.builtInSpec(entry, "void mainImage(out vec4 c, in vec2 p) { c = vec4(1.0); }")
            assertEquals(1, spec.passes.size)
            spec.passes.single().inputs.filterIsInstance<ShadertoyInput.Image>().forEach { image ->
                assertTrue(asset(image.source.removePrefix("asset:")).isFile)
                assertTrue(image.sampler.repeat)
                assertFalse(image.sampler.vflip)
            }
        }
        assertTrue(presets.count { entry -> entry.channels.contains("audio") } >= 25)
    }

    @Test
    fun `api shader with buffers, common code and music input`() {
        val shader = ShadertoyFormat.apiShader(
            """
            {"Shader":{"ver":"0.1","info":{"id":"AbCd12","name":"Pulse","username":"someone","description":"x"},
             "renderpass":[
              {"inputs":[{"id":"4dXGR8","filepath":"/media/previz/buffer00.png","type":"buffer","channel":1,"sampler":{"filter":"linear","wrap":"clamp","vflip":"true"}},
                         {"id":17,"filepath":"/media/a/0123456789abcdef0123456789abcdef.png","type":"texture","channel":2,"sampler":{"filter":"mipmap","wrap":"repeat","vflip":"true"}},
                         {"id":"m1","filepath":"/media/ap/x.mp3","type":"musicstream","channel":0}],
               "outputs":[{"id":"4dfGRr","channel":0}],"code":"void mainImage(out vec4 c, in vec2 p){c=vec4(0);}","name":"Image","type":"image"},
              {"inputs":[{"id":"4dXGR8","type":"buffer","channel":0}],"outputs":[{"id":"4dXGR8","channel":0}],"code":"void mainImage(out vec4 c, in vec2 p){c=vec4(1);}","name":"Buffer A","type":"buffer"},
              {"inputs":[],"outputs":[],"code":"float f(){return 1.0;}","name":"Common","type":"common"},
              {"inputs":[],"outputs":[],"code":"vec2 mainSound(int s, float t){return vec2(0);}","name":"Sound","type":"sound"}
             ]}}
            """.trimIndent(),
        )
        assertEquals("st:AbCd12", shader.preset.key)
        assertEquals("Pulse", shader.preset.name)
        assertEquals("someone", shader.preset.author)
        assertEquals(ShadertoyFormat.DEFAULT_LICENSE, shader.preset.license)
        assertEquals("float f(){return 1.0;}", shader.spec.common)
        assertEquals(listOf(0, ShadertoyPass.IMAGE), shader.spec.passes.map { it.buffer })
        val image = shader.spec.passes.last().inputs
        assertEquals(ShadertoyInput.Audio, image[0])
        assertEquals(0, (image[1] as ShadertoyInput.Buffer).index)
        val texture = image[2] as ShadertoyInput.Image
        assertEquals(ShadertoySampler.Filter.MIPMAP, texture.sampler.filter)
        assertTrue(texture.sampler.vflip)
        assertNull(image[3])
        assertEquals(listOf("/media/a/0123456789abcdef0123456789abcdef.png"), shader.media)
        assertEquals("0123456789abcdef0123456789abcdef.png", ShadertoyFormat.mediaFileName(shader.media.single()))
        assertTrue(shader.spec.usesAudio)
    }

    @Test
    fun `older answers with ctype and src are read too`() {
        val shader = ShadertoyFormat.apiShader(
            """{"Shader":{"info":{"id":"Zz9Zz9","name":"Old"},"renderpass":[{"inputs":[{"id":1,"src":"/media/a/abcdefabcdefabcdef.jpg","ctype":"texture","channel":0},{"id":2,"src":"","ctype":"mic","channel":1}],"outputs":[],"code":"x","type":"image"}]}}""",
        )
        assertTrue(shader.spec.passes.single().inputs[0] is ShadertoyInput.Image)
        assertEquals(ShadertoyInput.Audio, shader.spec.passes.single().inputs[1])
    }

    @Test
    fun `cube maps, cameras and foreign media are refused with a reason`() {
        fun read(input: String) = runCatching {
            ShadertoyFormat.apiShader("""{"Shader":{"info":{"id":"Aa11Bb"},"renderpass":[{"inputs":[$input],"outputs":[],"code":"x","type":"image"}]}}""")
        }.exceptionOrNull() as? ShadertoyUnsupportedException
        assertEquals(ShadertoyUnsupportedException.Reason.CUBEMAP, read("""{"id":1,"filepath":"/media/a/aaaaaaaaaaaaaaaa.png","type":"cubemap","channel":0}""")?.reason)
        assertEquals(ShadertoyUnsupportedException.Reason.CAMERA_OR_VIDEO, read("""{"id":1,"type":"webcam","channel":0}""")?.reason)
        assertEquals(ShadertoyUnsupportedException.Reason.FORMAT, read("""{"id":1,"filepath":"https://evil.example/x.png","type":"texture","channel":0}""")?.reason)
        assertEquals(ShadertoyUnsupportedException.Reason.FORMAT, read("""{"id":1,"filepath":"/media/a/../../x.png","type":"texture","channel":0}""")?.reason)
        assertNull(ShadertoyFormat.mediaFileName("/media/a/../secret.png"))
    }

    @Test
    fun `numeric buffer ids of newer exports`() {
        val shader = ShadertoyFormat.apiShader(
            """{"Shader":{"info":{"id":"Nn12Mm","name":"N"},"renderpass":[
              {"inputs":[{"id":258,"type":"buffer","channel":0}],"outputs":[{"id":37,"channel":0}],"code":"i","type":"image"},
              {"inputs":[],"outputs":[{"id":258,"channel":0}],"code":"b","name":"Buffer B","type":"buffer"}]}}""",
        )
        assertEquals(listOf(1, ShadertoyPass.IMAGE), shader.spec.passes.map { it.buffer })
        assertEquals(1, (shader.spec.passes.last().inputs[0] as ShadertoyInput.Buffer).index)
        assertEquals(3, shader.preset.load)
    }

    @Test
    fun `query answers and errors`() {
        assertEquals(2 to listOf("Ab12Cd", "Ef34Gh"), ShadertoyFormat.queryResults("""{"Shaders":2,"Results":["Ab12Cd","Ef34Gh","../x"]}"""))
        assertTrue(runCatching { ShadertoyFormat.queryResults("""{"Error":"Invalid key"}""") }.exceptionOrNull() is IllegalStateException)
    }

    @Test
    fun `license follows the code's own statement`() {
        assertEquals("MIT", ShadertoyFormat.licenseIn("// The MIT License\n"))
        assertEquals("CC0", ShadertoyFormat.licenseIn("// CC0 1.0"))
        assertEquals(ShadertoyFormat.DEFAULT_LICENSE, ShadertoyFormat.licenseIn("// Creative Commons Attribution-NonCommercial-ShareAlike 3.0"))
    }

    @Test
    fun `unnamed buffers follow buffer order even when image and common are first`() {
        val spec = ShadertoyFormat.apiShader(
            """{"info":{"id":"Xy1234"},"renderpass":[
                {"type":"common","code":"c"},
                {"type":"image","code":"i","inputs":[{"type":"buffer","id":"custom","channel":2}]},
                {"type":"buffer","code":"a","outputs":[{"id":"custom"}]}]}""",
        ).spec
        assertEquals(0, spec.passes.first().buffer)
        assertEquals(0, (spec.passes.last().inputs[2] as ShadertoyInput.Buffer).index)
    }

    @Test
    fun `missing buffer and conflicting input definitions are unsupported`() {
        listOf(
            """{"type":"buffer","id":257,"channel":0}""",
            """{"type":"music","channel":0},{"type":"mic","channel":0}""",
            """{"type":"music","channel":4}""",
        ).forEach { inputs ->
            val error = runCatching {
                ShadertoyFormat.apiShader("""{"info":{"id":"Xy1234"},"renderpass":[{"type":"image","code":"i","inputs":[$inputs]}]}""")
            }.exceptionOrNull()
            assertTrue(error is ShadertoyUnsupportedException)
        }
    }

    @Test
    fun `query accepts alternate result counts but refuses malformed payloads`() {
        assertEquals(40 to listOf("Ab12Cd"), ShadertoyFormat.queryResults("""{"ShadersCount":40,"Results":["Ab12Cd"]}"""))
        listOf("{}", "[]", "not json", """{"Results":true}""").forEach {
            assertTrue(runCatching { ShadertoyFormat.queryResults(it) }.isFailure)
        }
    }
}
