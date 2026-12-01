# User-facing wording (German and English)

Settings, playback panels, dialogs and OSD labels describe what users can choose and what happens, not how the code was implemented. Apply the same rules on phone and TV.

- Use short, natural labels: `Aus` / `Off`, `Automatisch` / `Automatic`, `Standard` / `Default`. Never refer to the behavior of previous app versions in a choice label.
- Use consistent terms: Player, Bildschirm / screen, Bildverarbeitung / image processing, Fortschrittsleiste / progress bar. Use the same labels for the same feature in settings and panels. Avoid repeating a section title in each label.
- Avoid internal terminology such as backend, runtime, pipeline, swapchain, build or implementation details in ordinary UI. Keep necessary feature names (HDR, Dolby Vision, Vulkan, OpenGL, codecs, shaders, Core, Zero-Copy), technical options, and accurate diagnostics. Detailed diagnostics may use precise technical terms.
- Describe actual effects, limitations, restarts and scope. Do not hide uncertainty, compatibility limitations, security warnings, licensing or destructive actions. A profile applying to a video width is not necessarily a resolution match.
- Keep German, default English and explicit English resources in sync; preserve string keys, format placeholders, XML escaping and Android escaping. Do not hard-code new visible text in Kotlin.
- Review new and changed UI text during PR review. Run `python3 -m unittest discover -s scripts/tests -p 'test_ui_wording.py'` for the targeted regression guard. It is intentionally narrow, not a substitute for language or device review.
