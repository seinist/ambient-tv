// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#ifdef AMBIENT_CORE_APP_AUDIT
#include "core_benchmark_input.h"
#include <atomic>
#include <cstdio>
#include <fstream>
#include <map>
#include <string>
#include <stdexcept>
#include <vector>

namespace libretrodroid::core_app_audit {
inline std::string directory;
inline std::vector<BenchmarkInput> frames;
inline std::map<unsigned,unsigned> controllers;
inline std::atomic<const BenchmarkInput*> current{nullptr};
inline std::atomic<bool> enabled{false};
inline std::atomic<uint64_t> queries{0}, audio_frames{0}, nonzero_audio_frames{0};
inline retro_keyboard_event_t keyboard = nullptr;
inline BenchmarkInput neutral;
inline size_t position = 0;
inline unsigned ports = 1;
inline unsigned tail = 0;
inline bool configured = false;

inline void start() {
    enabled.store(false,std::memory_order_release);
    current.store(nullptr,std::memory_order_release);
    directory.clear(); frames.clear(); controllers.clear();
    position=0; ports=1; tail=0; configured=false; keyboard=nullptr;
    queries=0; audio_frames=0; nonzero_audio_frames=0;
    const char* path=std::getenv("AMBIENT_CORE_APP_AUDIT_DIR");
    if(!path || !*path) return;
    directory=path;
    std::ifstream input(directory+"/input.txt");
    std::string line;
    if(!input) throw std::runtime_error("Missing audit input");
    while(std::getline(input,line)) {
        if(frames.size()>=1000000) throw std::runtime_error("Excessive audit frames");
        frames.push_back(BenchmarkInput::parse(line));
        ports=std::max(ports,frames.back().ports);
    }
    if(frames.size()<60) throw std::runtime_error("Insufficient audit input");
    std::ifstream options(directory+"/options.txt");
    if(!options) throw std::runtime_error("Missing audit options");
    while(std::getline(options,line)) {
        if(line.rfind("@controller.",0)!=0)continue;
        auto eq=line.find('=');
        if(eq==std::string::npos)throw std::runtime_error("Invalid controller option");
        const auto port_text=line.substr(12,eq-12), device_text=line.substr(eq+1);
        size_t used=0;
        auto port=std::stoul(port_text,&used);
        if(used!=port_text.size() || port>=8)throw std::runtime_error("Invalid controller port");
        auto device=std::stoul(device_text,&used);
        if(used!=device_text.size() || device>65535 || !controllers.emplace(port,device).second)
            throw std::runtime_error("Invalid controller device");
        ports=std::max(ports,static_cast<unsigned>(port+1));
    }
    enabled.store(true,std::memory_order_release);
}

template<class Configure>
inline void begin_frame(Configure configure) {
    if(!enabled.load(std::memory_order_acquire))return;
    if(!configured) {
        for(unsigned port=0;port<ports;++port) {
            const auto found=controllers.find(port);
            configure(port,found==controllers.end()?RETRO_DEVICE_JOYPAD:found->second);
        }
        configured=true;
    }
    if(position>=frames.size())return;
    current.store(&frames[position],std::memory_order_release);
    if(keyboard)frames[position].keyboard_events(position?frames[position-1]:neutral,keyboard);
}

inline bool input(unsigned port,unsigned device,unsigned index,unsigned id,int16_t& result) {
    const auto* frame=current.load(std::memory_order_acquire);
    if(!frame)return false;
    queries.fetch_add(1,std::memory_order_relaxed);
    result=frame->state(port,device,index,id);
    return true;
}

inline bool set_keyboard(unsigned cmd,void* data) {
    if(!enabled.load(std::memory_order_acquire) || cmd!=RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK || !data)return false;
    keyboard=static_cast<retro_keyboard_callback*>(data)->callback;
    return true;
}

inline void audio_output(const int16_t* samples,int32_t count) {
    if(!enabled.load(std::memory_order_relaxed) || !samples || count<=0)return;
    uint64_t nonzero=0;
    for(int32_t i=0;i<count;++i)if(samples[i*2] || samples[i*2+1])++nonzero;
    audio_frames.fetch_add(static_cast<uint64_t>(count),std::memory_order_relaxed);
    nonzero_audio_frames.fetch_add(nonzero,std::memory_order_relaxed);
}

inline void flush() {
    const auto temp=directory+"/replay.tmp", target=directory+"/replay.json";
    std::ofstream out(temp,std::ios::trunc);
    out<<"{\"input_frames\":"<<position<<",\"input_queries\":"<<queries.load()
       <<",\"audio_frames\":"<<audio_frames.load()<<",\"nonzero_audio_frames\":"<<nonzero_audio_frames.load()<<"}\n";
    out.close();
    if(!out || std::rename(temp.c_str(),target.c_str())!=0)throw std::runtime_error("Cannot write audit evidence");
}
inline void end_frame() {
    if(!enabled.load(std::memory_order_acquire))return;
    if(position<frames.size()) {
        current.store(nullptr,std::memory_order_release);
        ++position;
        if(position==frames.size()) {
            if(keyboard)neutral.keyboard_events(frames.back(),keyboard);
            flush();
        }
    } else if((++tail & 63)==0)flush();
}
inline void stop() {
    current.store(nullptr,std::memory_order_release);
    enabled.store(false,std::memory_order_release);
    // Keep storage until the next session starts, after all callbacks stopped.
}
}
#endif
