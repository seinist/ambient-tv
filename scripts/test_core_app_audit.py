from pathlib import Path
import tempfile
import unittest
from prepare_core_app_audit import prepare

class AppAuditHookTests(unittest.TestCase):
    def test_hooks_only_forward_frame_and_final_pcm_return(self):
        with tempfile.TemporaryDirectory() as temp:
            path=Path(temp)
            cpp=path/"libretrodroid.cpp"
            cpp.write_text('''#include "ambientgametrace.h"
    LOGD("Performing libretrodroid create");
    LOGD("Performing libretrodroid destroy");
    return LibretroDroid::getInstance().handleSetInputState(port, device, index, id);
    traceGameCall("AmbientGame rewind core", [&] { runCoreFrame(); });
    traceGameCall("AmbientGame core run", [&] { runCoreFrame(); });
''')
            (path/"environment.cpp").write_text("bool Environment::callback_environment(unsigned cmd, void *data) {\n}\n")
            (path/"audio.cpp").write_text("oboe::DataCallbackResult Audio::onAudioReady() {\n if (bad) return oboe::DataCallbackResult::Continue;\n return oboe::DataCallbackResult::Continue;\n}\n")
            prepare(path)
            source=cpp.read_text()
            self.assertEqual(source.count("core_app_audit::begin_frame"),1)
            self.assertLess(source.index("AmbientGame rewind core"),source.index("core_app_audit::begin_frame"))
            self.assertLess(source.index("core_app_audit::begin_frame"),source.index("AmbientGame core run"))
            self.assertLess(source.index("AmbientGame core run"),source.index("core_app_audit::end_frame"))
            self.assertIn("#ifdef AMBIENT_CORE_APP_AUDIT",source)
            audio=(path/"audio.cpp").read_text()
            self.assertLess(audio.index("if (bad) return"),audio.index("core_app_audit::audio_output"))
            self.assertEqual(audio.count("core_app_audit::audio_output"),1)
            with self.assertRaises(ValueError):
                prepare(path)
