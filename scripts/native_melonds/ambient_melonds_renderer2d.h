// SPDX-License-Identifier: GPL-3.0-or-later
// Scanline ordering and dirty-register rules adapted from GPU2D_OpenGL.cpp,
// Copyright 2016-2026 melonDS team.
#pragma once
#include "GPU2D.h"
#include "GPU.h"
#include "ambient_melonds_renderer3d.h"
#include "ambient_vulkan_2d_targets.h"
#include "ambient_vulkan_capture_targets.h"
#include <cstring>

namespace ambient::melonds::vk {

// Native implementation of melonDS Renderer2D. Keep the emulator's
// original ordering: finish old chunks before updating latched registers,
// VRAM or palettes. DrawSprites prepares the next scanline's OBJ inputs.
class EmulatorRenderer2D final : public ::melonDS::Renderer2D {
public:
    EmulatorRenderer2D(::melonDS::GPU2D& gpu,VkPhysicalDevice physical,VkDevice device,
                       VkPipelineCache cache,unsigned scale,std::shared_ptr<VulkanQueueHealth> health={})
        :Renderer2D(gpu),physical_(physical),device_(device),cache_(cache),scale_(scale),health_(std::move(health)) {}
    bool Init() override {
        if(status_==VK_ERROR_DEVICE_LOST)return false;
        if(initialized_||!physical_||!device_||!scale_||scale_>16){
            if(status_==VK_SUCCESS)status_=VK_ERROR_INITIALIZATION_FAILED;
            return false;
        }
        status_=inputs_.initialize(physical_,device_,GPU2D.Num,health_.get());
        if(status_==VK_SUCCESS)status_=targets_.initialize(physical_,device_,cache_,scale_,
            generated::bg_layer,generated::sprite_pre,generated::sprite,generated::compositor,128ull*1024*1024,health_.get());
        if(status_!=VK_SUCCESS){targets_.reset();inputs_.reset();return false;}
        initialized_=true;clearRegisters();return true;
    }
    void Reset() override {
        unbindFrame();
        // A reset cannot turn a lost device (or another recorded failure)
        // into a generic error or a healthy renderer.
        if(status_!=VK_SUCCESS)return;
        if(used_)status_=VK_ERROR_INITIALIZATION_FAILED;
        else clearRegisters();
    }
    // The top-level renderer calls this after retiring all previous
    // submissions and recreating capture/3D targets at reset or rescale.
    bool resetAfterRetirement() {
        if(status_==VK_ERROR_DEVICE_LOST)return false;
        unbindFrame();targets_.reset();inputs_.reset();initialized_=used_=false;
        status_=VK_SUCCESS;return Init();
    }
    bool bindFrame(NativeFrameSlot& frame,CaptureTargets& captures,EmulatorRenderer3D& scene) noexcept {
        if(!initialized_||status_!=VK_SUCCESS||frame_||!frame.command())return false;
        frame_=&frame;captures_=&captures;scene_=&scene;return true;
    }
    void unbindFrame() noexcept {frame_=nullptr;captures_=nullptr;scene_=nullptr;}
    void setPartialRender(bool enabled) noexcept{partial_=enabled;}
    void captureChanged() noexcept{layerDirty_=spriteConfigDirty_=spriteDirty_=true;}
    VkResult status() const noexcept{return health_&&health_->lost()?VK_ERROR_DEVICE_LOST:status_;}
    VkDescriptorImageInfo sampledOutput() const noexcept {
        return status()==VK_SUCCESS?targets_.sampledOutput():VkDescriptorImageInfo{};
    }
    void DrawScanline(uint32_t line) override {
        if(!admit(line))return;
        status_=updateAndRender(int(line));
    }
    void DrawSprites(uint32_t line) override {
        if(!admit(line))return;
        status_=updateSpriteInputs(line);
    }
    void VBlank() override {
        if(status_!=VK_SUCCESS)return;
        status_=recordingStatus();
        if(status_!=VK_SUCCESS)return;
        status_=flushSprites(192);
        if(status_==VK_SUCCESS)status_=flushScreen(192);
        if(status_==VK_SUCCESS){lastLine_=lastSpriteLine_=0;}
    }
    void VBlankEnd() override {}
    VkResult flushThrough(int end) {
        if(status_!=VK_SUCCESS)return status_;
        status_=recordingStatus();
        if(status_!=VK_SUCCESS)return status_;
        if(end<0||end>192){
            status_=VK_ERROR_INITIALIZATION_FAILED;return status_;
        }
        if(end>lastSpriteLine_)status_=flushSprites(end);
        if(status_==VK_SUCCESS&&end>lastLine_)status_=flushScreen(end);
        return status_;
    }
private:
    VkResult recordingStatus() const noexcept {
        return frame_?frame_->recordingStatus():VK_ERROR_INITIALIZATION_FAILED;
    }
    bool admit(uint32_t line) noexcept {
        if(status_!=VK_SUCCESS)return false;
        status_=recordingStatus();
        if(status_!=VK_SUCCESS)return false;
        if(!captures_||!scene_||line>=192){
            status_=VK_ERROR_INITIALIZATION_FAILED;return false;
        }
        used_=true;return true;
    }
    void clearRegisters() noexcept {
        layers_={};sprites_={};scanlines_={};mosaicLines_={};
        layers_.uVRAMMask=inputs_.bgMask();sprites_.uVRAMMask=inputs_.objMask();
        std::memset(ranges_,0xff,sizeof(ranges_));
        selected_.fill(-1);bgCnt_.fill(0);oam_.fill(0);
        display_=blend_=spriteDisplay_=0;layerEnable_=eva_=evb_=evy_=0;
        enabled_=blank_=screenNeeded_=false;
        lastLine_=lastSpriteLine_=count_=0;mosaic_=false;
        layerDirty_=spriteConfigDirty_=spriteDirty_=true;
        partial_=false;bgUploaded_=objUploaded_=false;
        bgPaletteUploaded_=objPaletteUploaded_=false;
    }
    bool isScreenOn() const noexcept {
        if(!GPU.ScreensEnabled||!GPU2D.Enabled||GPU2D.ForcedBlank)return false;
        const uint16_t brightness=GPU2D.Num?GPU.MasterBrightnessB:GPU.MasterBrightnessA;
        const unsigned mode=brightness>>14;
        if((mode==1||mode==2)&&(brightness&31u)>=16&&!GPU.CaptureEnable)return false;
        // Full BLDCNT brightness alone is not sufficient to skip the
        // compositor: translucent OBJ and 3D blending can take priority.
        // Only final master brightness guarantees a constant visible result.
        const auto display=(GPU2D.DispCnt>>16)&3u;
        return display==1||(!GPU2D.Num&&GPU.CaptureEnable);
    }
    VkResult appendRect(VkDeviceSize& offset) {
        constexpr float rectangle[]{0,1,1,0,1,1,0,1,0,0,1,0};
        return frame_->uploads().append(rectangle,sizeof(rectangle),offset);
    }
    VkResult flushSprites(int end) {
        if(end<=lastSpriteLine_)return end==lastSpriteLine_?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
        // DrawSprites may already have observed the next scanline's
        // DISPCNT. The atlas and pending compositor chunk still belong
        // to display_, which is advanced only after flushing old rows.
        const auto r=targets_.recordSprites(frame_->command(),sprites_,count_,mosaicLines_,
            mosaic_,(display_&(1u<<15))!=0,lastSpriteLine_,end,
            captures_->sampled128(),captures_->sampled256(),frame_->uploads(),frame_->descriptors());
        if(r==VK_SUCCESS)lastSpriteLine_=end;
        return r;
    }
    VkResult flushScreen(int end) {
        if(end<=lastLine_)return end==lastLine_?VK_SUCCESS:VK_ERROR_INITIALIZATION_FAILED;
        DsCompositorConfig config{};
        extractCompositor(config,display_,layerEnable_,bgCnt_,blend_,eva_,evb_,evy_);
        // Unavailable backgrounds in display modes 6/7 must not select
        // stale pre-render targets left over from an earlier mode.
        for(unsigned i=0;i<4;++i)
            if(selected_[i]<0&&layers_.uBGConfig[i].Type!=6)config.uBGPrio[i]=0xffffffffu;
        VkDeviceSize rectangle{};
        // When display data is not needed, the later master-brightness/
        // display-mode stage discards this output. Avoid invalid sampling
        // before the first active scanline has populated VRAM textures.
        const bool available=enabled_&&(blank_||(screenNeeded_&&inputs_.mosaic()&&bgUploaded_&&bgPaletteUploaded_));
        // A clear-only compositor never consumes geometry or descriptors.
        auto r=available&&!blank_?appendRect(rectangle):VK_SUCCESS;
        if(r!=VK_SUCCESS)return r;
        r=targets_.recordCompositor(frame_->command(),layers_,scanlines_,config,GPU2D.Num,
            available,blank_,lastLine_,end,scene_->view(),inputs_.mosaic(),
            captures_->sampled128(),captures_->sampled256(),frame_->uploads(),frame_->descriptors(),rectangle);
        if(r==VK_SUCCESS)lastLine_=end;
        return r;
    }
    VkResult updateSpriteInputs(unsigned line) {
        mosaicLines_[line]=GPU2D.OBJMosaicLine;
        const auto diff=GPU2D.DispCnt^spriteDisplay_;
        spriteDisplay_=GPU2D.DispCnt;
        bool dirty=(diff&0x80f000f0u)!=0||spriteConfigDirty_;
        ::melonDS::NonStupidBitField<512> bits;
        if(isScreenOn()){
            if(!GPU2D.Num){
                bits=GPU.VRAMDirty_AOBJ.DeriveState(GPU.VRAMMap_AOBJ,GPU);
                GPU.MakeVRAMFlat_AOBJCoherent(bits);
                if(const auto admission=recordingStatus();admission!=VK_SUCCESS)return admission;
            }else{
                auto smaller=GPU.VRAMDirty_BOBJ.DeriveState(GPU.VRAMMap_BOBJ,GPU);
                GPU.MakeVRAMFlat_BOBJCoherent(smaller);
                if(const auto admission=recordingStatus();admission!=VK_SUCCESS)return admission;
                std::memcpy(bits.Data,smaller.Data,256>>3);
            }
            uint8_t* vram=nullptr;uint32_t mask=0;
            GPU2D.GetOBJVRAM(vram,mask);
            const size_t bytes=size_t(inputs_.objMask()+1)*1024;
            if(size_t(mask)+1!=bytes)return VK_ERROR_INITIALIZATION_FAILED;
            const auto r=inputs_.updateVram(frame_->command(),frame_->uploads(),true,vram,bytes,bits.Data);
            if(r!=VK_SUCCESS)return r;
            dirty=dirty||!objUploaded_||dirtyLinear(bits.Data,GPU2D.Num?256u:512u,0,GPU2D.Num?256u:512u);
            objUploaded_=true;
        }
        const unsigned mask=1u<<GPU2D.Num;
        if((GPU.OAMDirty&mask)||spriteConfigDirty_){
            std::memcpy(oam_.data(),&GPU.OAM[GPU2D.Num?0x400:0],0x400);
            GPU.OAMDirty&=~mask;spriteConfigDirty_=false;dirty=true;
        }
        spriteDirty_|=dirty;
        return VK_SUCCESS;
    }
    VkResult updateAndRender(int line) {
        const unsigned paletteMask=1u<<(GPU2D.Num*2);
        const unsigned objPaletteMask=paletteMask<<1;
        const auto displayDiff=GPU2D.DispCnt^display_;
        const auto layerDiff=GPU2D.LayerEnable^layerEnable_;
        unsigned dirtyLayers=layerDirty_?15u:0u;
        bool compositeDirty=partial_||bool(displayDiff&0xe008u)||bool(layerDiff&31u)||
            enabled_!=GPU2D.Enabled||blank_!=bool(GPU2D.ForcedBlank)||
            blend_!=GPU2D.BlendCnt||eva_!=GPU2D.EVA||evb_!=GPU2D.EVB||evy_!=GPU2D.EVY;
        if(displayDiff&8u)dirtyLayers|=1;
        if(displayDiff&7u)dirtyLayers|=12;
        if(displayDiff&0x7f000000u)dirtyLayers|=15;
        for(unsigned layer=0;layer<4;++layer){
            const auto diff=GPU2D.BGCnt[layer]^bgCnt_[layer];
            const unsigned mask=0xdfbcu|(layer<2?(1u<<13):0u);
            if(diff&mask)dirtyLayers|=1u<<layer;
            if(diff&~mask)compositeDirty=true;
        }
        const bool screenon=isScreenOn();
        compositeDirty|=screenon!=screenNeeded_;
        if(screenon&&!screenNeeded_){dirtyLayers|=15u;spriteDirty_=true;}
        ::melonDS::NonStupidBitField<1024> bgBits;
        ::melonDS::NonStupidBitField<64> bgPalBits;
        ::melonDS::NonStupidBitField<16> objPalBits;
        PaletteUploadPlan<16> objPaletteRows;
        PaletteUploadPlan<64> bgPaletteRows;
        if(screenon){
            if(!GPU2D.Num){
                bgBits=GPU.VRAMDirty_ABG.DeriveState(GPU.VRAMMap_ABG,GPU);
                GPU.MakeVRAMFlat_ABGCoherent(bgBits);
                if(const auto admission=recordingStatus();admission!=VK_SUCCESS)return admission;
                bgPalBits=GPU.VRAMDirty_ABGExtPal.DeriveState(GPU.VRAMMap_ABGExtPal,GPU);
                GPU.MakeVRAMFlat_ABGExtPalCoherent(bgPalBits);
                if(const auto admission=recordingStatus();admission!=VK_SUCCESS)return admission;
                objPalBits=GPU.VRAMDirty_AOBJExtPal.DeriveState(&GPU.VRAMMap_AOBJExtPal,GPU);
                GPU.MakeVRAMFlat_AOBJExtPalCoherent(objPalBits);
                if(const auto admission=recordingStatus();admission!=VK_SUCCESS)return admission;
            }else{
                auto small=GPU.VRAMDirty_BBG.DeriveState(GPU.VRAMMap_BBG,GPU);
                GPU.MakeVRAMFlat_BBGCoherent(small);
                if(const auto admission=recordingStatus();admission!=VK_SUCCESS)return admission;
                for(unsigned i=0;i<1024;i+=256)std::memcpy(&bgBits.Data[i>>6],small.Data,256>>3);
                bgPalBits=GPU.VRAMDirty_BBGExtPal.DeriveState(GPU.VRAMMap_BBGExtPal,GPU);
                GPU.MakeVRAMFlat_BBGExtPalCoherent(bgPalBits);
                if(const auto admission=recordingStatus();admission!=VK_SUCCESS)return admission;
                objPalBits=GPU.VRAMDirty_BOBJExtPal.DeriveState(&GPU.VRAMMap_BOBJExtPal,GPU);
                GPU.MakeVRAMFlat_BOBJExtPalCoherent(objPalBits);
                if(const auto admission=recordingStatus();admission!=VK_SUCCESS)return admission;
            }
            bgPaletteRows=PaletteUploadPlan<64>(bgPaletteUploaded_,screenNeeded_,
                bool(GPU.PaletteDirty&paletteMask),uint64_t(bgPalBits.Data[0]));
            if(!bgUploaded_||!bgPaletteUploaded_)dirtyLayers|=15;
            for(unsigned layer=0;layer<4;++layer){
                for(unsigned range=0;range<4;range+=2)
                    if(ranges_[layer][range]!=0xffffffffu&&dirtyCircular(bgBits.Data,1024,
                        (ranges_[layer][range]>>9)&1023u,ranges_[layer][range+1]>>9))
                        dirtyLayers|=1u<<layer;
                const auto& cfg=layers_.uBGConfig[layer];
                if((cfg.Type==1||cfg.Type==3)&&cfg.PalOffset>0){
                    if(dirtyLinear(bgPalBits.Data,64,cfg.PalOffset-1,16))dirtyLayers|=1u<<layer;
                }else if(cfg.Type<=4&&(GPU.PaletteDirty&paletteMask))dirtyLayers|=1u<<layer;
            }
            objPaletteRows=PaletteUploadPlan<16>(objPaletteUploaded_,screenNeeded_,
                bool(GPU.PaletteDirty&objPaletteMask),uint64_t(objPalBits.Data[0]));
            if(objPaletteRows.any())spriteDirty_=true;
        }
        if(screenon&&dirtyLayers)compositeDirty=true;
        // Flush the old screen and OBJ atlas before overwriting either.
        auto r=VK_SUCCESS;
        if((compositeDirty||(screenon&&spriteDirty_))&&line>lastSpriteLine_)r=flushSprites(line);
        if(r==VK_SUCCESS&&compositeDirty&&line>lastLine_)r=flushScreen(line);
        if(r!=VK_SUCCESS)return r;
        enabled_=GPU2D.Enabled;blank_=GPU2D.ForcedBlank;screenNeeded_=screenon;
        display_=GPU2D.DispCnt;layerEnable_=GPU2D.LayerEnable;
        for(unsigned i=0;i<4;++i)bgCnt_[i]=GPU2D.BGCnt[i];
        blend_=GPU2D.BlendCnt;eva_=GPU2D.EVA;evb_=GPU2D.EVB;evy_=GPU2D.EVY;
        if(screenon&&(dirtyLayers||layerDirty_)){
            selected_.fill(-1);std::memset(ranges_,0xff,sizeof(ranges_));
            for(auto& cfg:layers_.uBGConfig)cfg={};
            extractLayers(layers_,GPU2D,display_,ranges_,[&](int layer,int index){selected_[layer]=index;});
        }
        const auto* palette=&GPU.Palette[GPU2D.Num?0x400:0];
        const uint16_t backdrop=uint16_t(palette[0])|(uint16_t(palette[1])<<8);
        extractScanline(scanlines_.uScanline[line],GPU2D,display_,line,GPU.GPU3D.GetRenderXPos(),backdrop);
        if(!screenon){
            // Preserve dirty notifications until a screen consumes them.
            layerDirty_|=dirtyLayers!=0;
            return VK_SUCCESS;
        }
        r=inputs_.prepareMosaic(frame_->command(),frame_->uploads());
        if(r!=VK_SUCCESS)return r;
        uint8_t* vram=nullptr;uint32_t mask=0;
        GPU2D.GetBGVRAM(vram,mask);
        const size_t bytes=size_t(inputs_.bgMask()+1)*1024;
        if(size_t(mask)+1!=bytes)return VK_ERROR_INITIALIZATION_FAILED;
        r=inputs_.updateVram(frame_->command(),frame_->uploads(),false,vram,bytes,bgBits.Data);
        if(r!=VK_SUCCESS)return r;
        bgUploaded_=true;
        if(bgPaletteRows.any()){
            const bool ok=bgPaletteRows.visit([&](unsigned first,unsigned last){
                for(unsigned row=first;row<last;++row){
                    const void* src=row?static_cast<const void*>(GPU2D.GetBGExtPal((row-1)/16,(row-1)%16)):
                                        static_cast<const void*>(palette);
                    std::memcpy(palette_.data()+row*256,src,512);
                }
                return true;
            });
            if(!ok)return VK_ERROR_INITIALIZATION_FAILED;
            r=inputs_.updatePalettePlan(frame_->command(),frame_->uploads(),bgPaletteRows,palette_.data());
            if(r!=VK_SUCCESS)return r;
            bgPaletteUploaded_=true;
        }
        GPU.PaletteDirty&=~paletteMask;
        unsigned backgroundMask=0,backgroundDraws=0;
        for(unsigned i=0;i<4;++i){
            if(!(dirtyLayers&(1u<<i))||selected_[i]<0)continue;
            backgroundMask|=1u<<i;
            if(layers_.uBGConfig[i].Type<6)backgroundDraws|=1u<<i;
        }
        if(backgroundMask){
            VkDeviceSize rectangle{};
            if(backgroundDraws){
                r=appendRect(rectangle);
                if(r!=VK_SUCCESS)return r;
            }
            r=targets_.recordBackgrounds(frame_->command(),layers_,backgroundMask,selected_,
                inputs_.bgVram(),inputs_.bgPalette(),frame_->uploads(),frame_->descriptors(),rectangle);
            if(r!=VK_SUCCESS)return r;
        }
        if(spriteDirty_){
            // DrawSprites normally made OBJ VRAM coherent before this
            // callback. Ensure initial frames have a valid raw input too.
            if(!objUploaded_){
                r=updateSpriteInputs(unsigned(line));
                if(r!=VK_SUCCESS)return r;
            }
            if(!objUploaded_)return VK_ERROR_INITIALIZATION_FAILED;
            count_=0;mosaic_=false;
            if(!extractOam(sprites_,GPU2D,oam_.data(),0,192,count_,mosaic_))
                return VK_ERROR_INITIALIZATION_FAILED;
            if(objPaletteRows.any()){
                const bool ok=objPaletteRows.visit([&](unsigned first,unsigned last){
                    unsigned row=first;
                    if(!row){
                        std::memcpy(palette_.data(),&GPU.Palette[GPU2D.Num?0x600:0x200],512);
                        ++row;
                    }
                    if(row<last)std::memcpy(palette_.data()+row*256,
                        GPU2D.GetOBJExtPal()+(row-1)*256,size_t(last-row)*512);
                    return true;
                });
                if(!ok)return VK_ERROR_INITIALIZATION_FAILED;
                r=inputs_.updatePalettePlan(frame_->command(),frame_->uploads(),objPaletteRows,palette_.data());
                if(r!=VK_SUCCESS)return r;
                objPaletteUploaded_=true;GPU.PaletteDirty&=~objPaletteMask;
            }
            r=targets_.recordSpritePre(frame_->command(),sprites_,count_,
                inputs_.objVram(),inputs_.objPalette(),frame_->uploads(),frame_->descriptors());
            if(r!=VK_SUCCESS)return r;
            lastSpriteLine_=line;
        }
        layerDirty_=spriteDirty_=false;
        return VK_SUCCESS;
    }

    VkPhysicalDevice physical_;
    VkDevice device_;
    VkPipelineCache cache_;
    unsigned scale_;
    std::shared_ptr<VulkanQueueHealth> health_;
    VkResult status_=VK_SUCCESS;
    bool initialized_=false,used_=false;
    NativeFrameSlot* frame_=nullptr;
    CaptureTargets* captures_=nullptr;
    EmulatorRenderer3D* scene_=nullptr;
    Ds2DInputs inputs_;
    Scene2DTargets targets_;
    DsLayerConfig layers_{};
    DsSpriteConfig sprites_{};
    DsScanlineConfig scanlines_{};
    std::array<int32_t,192> mosaicLines_{};
    std::array<int,4> selected_{};
    uint32_t ranges_[4][4]{};
    std::array<uint16_t,4> bgCnt_{};
    std::array<uint16_t,512> oam_{};
    std::array<uint16_t,65*256> palette_{};
    uint32_t display_=0,blend_=0,spriteDisplay_=0,layerEnable_=0,eva_=0,evb_=0,evy_=0;
    int lastLine_=0,lastSpriteLine_=0,count_=0;
    bool enabled_=false,blank_=false,screenNeeded_=false,mosaic_=false,partial_=false;
    bool layerDirty_=true,spriteConfigDirty_=true,spriteDirty_=true;
    bool bgUploaded_=false,objUploaded_=false,bgPaletteUploaded_=false,objPaletteUploaded_=false;
};
} // namespace ambient::melonds::vk
