"""Add audit-only replay at exact production core-call and PCM output boundaries."""
from pathlib import Path
import re
import sys

def once(source, old, new):
    if source.count(old)!=1:
        raise ValueError("Unexpected audit hook: "+old[:100])
    return source.replace(old,new)

def guarded(code):
    return "\n#ifdef AMBIENT_CORE_APP_AUDIT\n"+code+"\n#endif\n"

def prepare(root):
    cpp=root/"libretrodroid.cpp"
    source=cpp.read_text()
    if '#include "core_app_replay.h"' in source:
        raise ValueError("Core app audit hooks already installed")
    source=once(source,'#include "ambientgametrace.h"','#include "ambientgametrace.h"\n#include "core_app_replay.h"')
    source=once(source,'    LOGD("Performing libretrodroid create");',
                '    LOGD("Performing libretrodroid create");'+guarded('    libretrodroid::core_app_audit::start();'))
    source=once(source,'    LOGD("Performing libretrodroid destroy");',
                '    LOGD("Performing libretrodroid destroy");'+guarded('    libretrodroid::core_app_audit::stop();'))
    key='    return LibretroDroid::getInstance().handleSetInputState(port, device, index, id);'
    source=once(source,key,guarded('    int16_t replayValue;\n    if(libretrodroid::core_app_audit::input(port,device,index,id,replayValue))return replayValue;')+key)
    pattern=r'(?m)^([ \t]*)traceGameCall\("AmbientGame core run", \[&\] \{ (core->retro_run|runCoreFrame)\(\); \}\);$'
    hits=list(re.finditer(pattern,source))
    if len(hits)!=1:
        raise ValueError("Unexpected forward core-call boundary")
    hit=hits[0]; indent=hit[1]
    before=guarded(indent+'libretrodroid::core_app_audit::begin_frame([&](unsigned port,unsigned device){core->retro_set_controller_port_device(port,device);});')
    after=guarded(indent+'libretrodroid::core_app_audit::end_frame();')
    source=source[:hit.start()]+before+hit[0]+after+source[hit.end():]
    cpp.write_text(source)
    env=root/"environment.cpp"
    source=env.read_text()
    source=once(source,'bool Environment::callback_environment(unsigned cmd, void *data) {',
                'bool Environment::callback_environment(unsigned cmd, void *data) {'+
                guarded('    if(libretrodroid::core_app_audit::set_keyboard(cmd,data))return true;'))
    source='#include "core_app_replay.h"\n'+source
    env.write_text(source)
    audio=root/"audio.cpp"
    source=audio.read_text()
    owned='oboe::DataCallbackResult Audio::StreamCallback::onAudioReady('
    if owned in source:
        # The stream callback dispatches to the current owner; its final Continue also
        # follows the silence path for a retired stream. Attest only a processed block.
        start=source.index(owned)
        match=re.search(r'\n\}',source[start:])
        if not match:
            raise ValueError("Missing PCM output callback boundary")
        end=start+match.end()
        call='audio.processAudioBlock(audioData, numFrames);'
        section=once(source[start:end],call,call+guarded(
            '    libretrodroid::core_app_audit::audio_output(static_cast<const int16_t*>(audioData),numFrames);'))
        audio.write_text('#include "core_app_replay.h"\n'+source[:start]+section+source[end:])
        return
    start=source.index('oboe::DataCallbackResult Audio::onAudioReady(')
    match=re.search(r'\n\}',source[start:])
    if not match:
        raise ValueError("Missing PCM output callback boundary")
    end=start+match.end()
    section=source[start:end]
    # The final successful return sees the completed PCM array. Early returns
    # (silence or shutdown) deliberately do not attest audio output.
    marker='return oboe::DataCallbackResult::Continue;'
    at=section.rfind(marker)
    if at<0:
        raise ValueError("Missing successful PCM callback return")
    section=section[:at]+guarded('    libretrodroid::core_app_audit::audio_output(static_cast<const int16_t*>(audioData),numFrames);')+section[at:]
    source='#include "core_app_replay.h"\n'+source[:start]+section+source[end:]
    audio.write_text(source)

if __name__=="__main__":
    prepare(Path(sys.argv[1]))
