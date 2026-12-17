# Shadertoy visualizer presets

Audio-reactive Shadertoy programs, as curated by Kodi's Shadertoy visualization
([xbmc/visualization.shadertoy](https://github.com/xbmc/visualization.shadertoy) at
`6e90918e`). Each shader keeps its author's license; the textures come with the same
collection. Unless a shader states another license, Shadertoy's default applies:
[CC BY-NC-SA 3.0](https://creativecommons.org/licenses/by-nc-sa/3.0/). These files are
not part of Ambient TV's own CC0 dedication. Kodi's copies may carry small adaptations for its
renderer.

Ambient TV adapted these shaders for mobile (ARM) GPUs; each change is marked
"Ambient TV" in the code and is shared under the shader's own license:
Audio Eclipse, Circle Wave, Fractal Land, Kaleidoscope Visualizer and Demo - Volumetric
Lines compute per-pixel-invariant work once and stop loops early, with the same picture;
Circuits and Cubescape take fewer supersamples when HW_PERFORMANCE is 0 (Shadertoy's mobile
setting), and Demo - Volumetric Lines loops its song choreography instead of staying black
after 228 seconds.

Ambient TV moves shared audio calculations in Electric pulse, Circle Wave, Waves Remix,
Sound sinus wave, Audio Reaktive, Cubescape and Simplicity Galaxy to the vertex stage on
compatible hosts. The original fragment calculation remains available as a fallback.
Audio Reaktive and AudioVisual reuse loop-invariant wave calculations. Circle Wave uses phase rotation. Audio Eclipse skips the
opaque centre, Kaleidoscope Visualizer skips distant particles before sampling audio, and
Demo - Volumetric Lines uses squared distances and a Gaussian cutoff.

| Shader | Author | Shadertoy | License |
|---|---|---|---|
| 2D LED Spectrum | un1versal | [Mlj3WV](https://www.shadertoy.com/view/Mlj3WV) | CC BY-NC-SA 3.0 |
| Audio Eclipse | airtight | [MdsXWM](https://www.shadertoy.com/view/MdsXWM) | CC BY-NC-SA 3.0 |
| Audio Reaktive | choard1895 | [XssGRj](https://www.shadertoy.com/view/XssGRj) | CC BY-SA 3.0 |
| AudioVisual | Passion | [MsBSzw](https://www.shadertoy.com/view/MsBSzw) | CC BY-NC-SA 3.0 |
| Beating Circles | Phoenix72 | [4d23Ww](https://www.shadertoy.com/view/4d23Ww) | CC BY-NC-SA 3.0 |
| BPM | iq | [ldB3D1](https://www.shadertoy.com/view/ldB3D1) | CC BY-NC-SA 3.0 |
| Circle Wave | TekF | [Xsf3WB](https://www.shadertoy.com/view/Xsf3WB) | CC BY-NC-SA 3.0 |
| Circuits | Kali | [XlX3Rj](https://www.shadertoy.com/view/XlX3Rj) | MIT |
| Colored Bars | novalis | [XsBXW1](https://www.shadertoy.com/view/XsBXW1) | CC BY-NC-SA 3.0 |
| Cubescape | iq | [Msl3Rr](https://www.shadertoy.com/view/Msl3Rr) | CC BY-NC-SA 3.0 |
| Dancing Metalights | Danguafare | [XdfGRH](https://www.shadertoy.com/view/XdfGRH) | CC BY-NC-SA 3.0 |
| The Disco Tunnel | poljere | [lsBSRR](https://www.shadertoy.com/view/lsBSRR) | CC BY-NC-SA 3.0 |
| Electric pulse | un1versal | [llj3WV](https://www.shadertoy.com/view/llj3WV) | CC BY-NC-SA 3.0 |
| Fractal Land | Kali | [XsBXWt](https://www.shadertoy.com/view/XsBXWt) | CC BY-NC-SA 3.0 |
| Gameboy | iq | [XdlGzr](https://www.shadertoy.com/view/XdlGzr) | CC BY-NC-SA 3.0 |
| Input Sound | iq | [Xds3Rr](https://www.shadertoy.com/view/Xds3Rr) | CC BY-NC-SA 3.0 |
| I/O | movAX13h | [XsfGDS](https://www.shadertoy.com/view/XsfGDS) | CC BY-NC-SA 3.0 |
| Kaleidoscope Visualizer | Qqwy | [ldsXWn](https://www.shadertoy.com/view/ldsXWn) | CC BY-NC-SA 3.0 |
| LED spectrum | simesgreen | [Msl3zr](https://www.shadertoy.com/view/Msl3zr) | CC BY-NC-SA 3.0 |
| Polar Beats | sauj123 | [4dBXRz](https://www.shadertoy.com/view/4dBXRz) | CC BY-NC-SA 3.0 |
| Simplicity Galaxy | CBS | [MslGWN](https://www.shadertoy.com/view/MslGWN) | CC BY-NC-SA 3.0 |
| Sound Flower | iq | [Msf3Dn](https://www.shadertoy.com/view/Msf3Dn) | CC BY-NC-SA 3.0 |
| Sound sinus wave | Eitraz | [XsX3zS](https://www.shadertoy.com/view/XsX3zS) | CC BY-NC-SA 3.0 |
| Spectrometer | jaba | – | CC BY-NC-SA 3.0 |
| symmetrical sound visualiser | thelinked | [MdlSzB](https://www.shadertoy.com/view/MdlSzB) | CC BY-NC-SA 3.0 |
| Twisted Rings | poljere | [Xtj3DW](https://www.shadertoy.com/view/Xtj3DW) | CC BY-NC-SA 3.0 |
| Undulant Spectre | mafik | [XsjGz3](https://www.shadertoy.com/view/XsjGz3) | CC BY-NC-SA 3.0 |
| Demo - Volumetric Lines | iq | [4slGz4](https://www.shadertoy.com/view/4slGz4) | CC BY-NC-SA 3.0 |
| Waves Remix | ADOB | [4ljGD1](https://www.shadertoy.com/view/4ljGD1) | CC BY-NC-SA 3.0 |
