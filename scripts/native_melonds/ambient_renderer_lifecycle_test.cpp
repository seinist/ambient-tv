// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdio>
#include <initializer_list>

enum VkResult {
    VK_SUCCESS=0,VK_NOT_READY=1,VK_ERROR_INITIALIZATION_FAILED=-3,
    VK_ERROR_DEVICE_LOST=-4,VK_ERROR_OUT_OF_HOST_MEMORY=-1
};
namespace melonDS {
struct RendererSettings {int ScaleFactor;bool BetterPolygons;};
struct Renderer {
    virtual ~Renderer()=default;
    virtual void Reset()=0;
    virtual bool PrepareRendererRelease(bool)=0;
    virtual void SetRenderSettings(RendererSettings&)=0;
};
}
struct Evidence {
    unsigned waits=0,releases=0,inits=0,clears=0,failures=0;
    VkResult proof=VK_NOT_READY,idleResult=VK_SUCCESS;
} evidence;
struct Queue {
    bool available=true,sharedLost=false;
    bool valid() const{return available;}
    bool lost() const{return sharedLost;}
    VkResult idle() const{if(!valid())return VK_ERROR_INITIALIZATION_FAILED;if(lost())return VK_ERROR_DEVICE_LOST;++evidence.waits;return evidence.idleResult;}
};
struct EmulatorRenderer final : melonDS::Renderer {
    Queue queue_;
    unsigned scale_=1;bool better_=false;
    VkResult status_=VK_SUCCESS,releaseProof_=VK_NOT_READY;
    bool initialized_=true,used_=false;
    void* frame_=nullptr;
    void release(VkResult proof=VK_NOT_READY){
        ++evidence.releases;evidence.proof=proof;initialized_=used_=false;frame_=nullptr;
        releaseProof_=VK_NOT_READY;
    }
    bool Init(){++evidence.inits;initialized_=true;return true;}
    void clearRegisters(){++evidence.clears;}
    VkResult status() const noexcept{return queue_.lost()?VK_ERROR_DEVICE_LOST:status_;}
    void fail(VkResult r){++evidence.failures;if(status_==VK_SUCCESS||r==VK_ERROR_DEVICE_LOST)status_=r;}
#include "ambient_renderer_destructor_hook.inc"
#include "ambient_renderer_reset_hook.inc"
#include "ambient_renderer_prepare_release_hook.inc"
#include "ambient_renderer_settings_hook.inc"
};
struct Child {
    bool success=true;
    VkResult result=VK_SUCCESS;
    unsigned calls=0;
    bool* loseDevice=nullptr;
    bool Init(){++calls;if(loseDevice)*loseDevice=true;return success;}
    VkResult status() const{return result;}
};
struct ChildGroup {
    struct HealthQueue {
        bool lost=false;
        template<class Op> VkResult run(Op&& operation){
            if(lost)return VK_ERROR_DEVICE_LOST;
            const auto result=operation();
            if(result==VK_ERROR_DEVICE_LOST)lost=true;
            return lost?VK_ERROR_DEVICE_LOST:result;
        }
    } queue_;
    VkResult status_=VK_SUCCESS;
    Child children[3];
    Child& scene(){return children[0];}
    Child& main(){return children[1];}
    Child& sub(){return children[2];}
    void initialize(){
#include "ambient_renderer_child_init_hook.inc"
    }
};
int main(){
    unsigned count=0;
    for(bool initialized:{false,true})for(bool used:{false,true})
      for(bool recording:{false,true})for(bool valid:{false,true})
      for(auto idle:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY})
      for(int scale:{0,1,2,17})for(bool better:{false,true}){
        evidence={};evidence.idleResult=idle;
        {
            EmulatorRenderer r;
            r.initialized_=initialized;r.used_=used;r.queue_.available=valid;
            r.frame_=recording?&r:nullptr;r.status_=VK_ERROR_DEVICE_LOST;
            melonDS::RendererSettings settings{scale,better};
            for(unsigned i=0;i<8;++i){r.Reset();r.SetRenderSettings(settings);}
            assert(r.status_==VK_ERROR_DEVICE_LOST&&r.initialized_==initialized&&r.used_==used);
            assert(r.frame_==(recording?&r:nullptr)&&r.scale_==1&&!r.better_);
            assert(!evidence.waits&&!evidence.releases&&!evidence.inits&&!evidence.clears&&!evidence.failures);
        }
        assert(!evidence.waits&&evidence.releases==1&&evidence.proof==VK_ERROR_DEVICE_LOST);
        ++count;
      }
    for(bool used:{false,true})for(bool valid:{false,true})
      for(auto status:{VK_SUCCESS,VK_ERROR_INITIALIZATION_FAILED,VK_ERROR_OUT_OF_HOST_MEMORY})
      for(auto idle:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY}){
        evidence={};evidence.idleResult=idle;
        {EmulatorRenderer r;r.used_=used;r.queue_.available=valid;r.status_=status;}
        assert(evidence.waits==unsigned(used&&valid)&&evidence.releases==1);
        assert(evidence.proof==(used&&valid?idle:VK_NOT_READY));
        ++count;
      }
    // A checked load must not perform another fallible idle after CPU state
    // is overwritten. A cached proof is invalidated by release and new work.
    for(auto idle:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST}){
        evidence={};
        {
            EmulatorRenderer r;r.used_=true;
            assert(r.PrepareRendererRelease(false)&&evidence.waits==1);
            evidence.idleResult=idle;
            r.Reset();
            assert(evidence.waits==1&&evidence.releases==1&&evidence.inits==1);
            assert(r.status_==VK_SUCCESS&&r.releaseProof_==VK_NOT_READY);
        }
        assert(evidence.waits==1&&evidence.releases==2);
        ++count;
    }
    // Normal reset and settings paths must still work on a live device.
    evidence={};
    {
        EmulatorRenderer r;r.Reset();
        assert(evidence.clears==1&&!evidence.waits&&!evidence.releases);
        melonDS::RendererSettings settings{2,true};r.SetRenderSettings(settings);
        assert(r.scale_==2&&r.better_&&evidence.releases==1&&evidence.inits==1);
        r.used_=true;r.Reset();
        assert(evidence.waits==1&&evidence.releases==2&&evidence.inits==2);
        r.used_=true;evidence.idleResult=VK_ERROR_DEVICE_LOST;r.Reset();
        assert(r.status_==VK_ERROR_DEVICE_LOST&&evidence.waits==2&&evidence.releases==2);
        r.Reset();r.SetRenderSettings(settings);
        assert(evidence.waits==2&&evidence.releases==2&&evidence.inits==2);
    }
    assert(evidence.waits==2&&evidence.releases==3&&evidence.proof==VK_ERROR_DEVICE_LOST);
    ++count;
    for(auto initial:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY})
      for(unsigned failed=0;failed<4;++failed)
      for(auto result:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_INITIALIZATION_FAILED}){
        ChildGroup group;group.status_=initial;
        if(failed<3)group.children[failed]={false,result,0};
        group.initialize();
        const auto expected=initial!=VK_SUCCESS?initial:
            failed==3?VK_SUCCESS:result==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:result;
        assert(group.status_==expected);
        for(unsigned i=0;i<3;++i)
            assert(group.children[i].calls==unsigned(initial==VK_SUCCESS&&i<=failed));
        ++count;
      }
    // A successful child initialization can race terminal loss from
    // another owner. Stop immediately, including loss before child zero.
    for(unsigned loss=0;loss<5;++loss)
      for(unsigned failed=0;failed<4;++failed)
      for(auto result:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_INITIALIZATION_FAILED}){
        ChildGroup group;
        if(loss==0)group.queue_.lost=true;
        if(loss>=1&&loss<=3)group.children[loss-1].loseDevice=&group.queue_.lost;
        if(failed<3){group.children[failed].success=false;group.children[failed].result=result;}
        group.initialize();
        VkResult expected=loss==0?VK_ERROR_DEVICE_LOST:VK_SUCCESS;
        for(unsigned i=0;i<3;++i){
            const bool called=expected==VK_SUCCESS;
            assert(group.children[i].calls==unsigned(called));
            if(called){
                if(loss==i+1)expected=VK_ERROR_DEVICE_LOST;
                else if(failed==i)expected=result==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:result;
            }
        }
        assert(group.status_==expected);
        ++count;
      }
    // Normal replacement is transactional: no release on a failed queue
    // wait, terminal loss is accepted only for non-Vulkan replacement.
    for(bool allowLost:{false,true})for(bool used:{false,true})
      for(bool valid:{false,true})for(bool recording:{false,true})
      for(auto status:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY})
      for(auto idle:{VK_SUCCESS,VK_ERROR_DEVICE_LOST,VK_ERROR_OUT_OF_HOST_MEMORY}){
        evidence={};evidence.idleResult=idle;
        {
            EmulatorRenderer r;r.used_=used;r.queue_.available=valid;
            r.status_=status;r.frame_=recording?&r:nullptr;
            const auto outcome=valid?idle:VK_ERROR_INITIALIZATION_FAILED;
            const bool expected=!recording&&(status==VK_ERROR_DEVICE_LOST?allowLost:
                !used||outcome==VK_SUCCESS||(allowLost&&outcome==VK_ERROR_DEVICE_LOST));
            assert(r.PrepareRendererRelease(allowLost)==expected);
            const unsigned waits=unsigned(!recording&&status!=VK_ERROR_DEVICE_LOST&&used&&valid);
            assert(evidence.waits==waits&&!evidence.releases&&!evidence.inits);
            if(!recording&&status!=VK_ERROR_DEVICE_LOST&&used&&outcome==VK_SUCCESS)
                assert(r.releaseProof_==VK_SUCCESS);
            // Recover from a nonterminal failure at a later frame boundary;
            // the old renderer remains owned throughout.
            r.frame_=nullptr;r.queue_.available=true;evidence.idleResult=VK_SUCCESS;
            assert(r.PrepareRendererRelease(true));
            const auto preparedWaits=evidence.waits;
            for(unsigned retry=0;retry<8;++retry)assert(r.PrepareRendererRelease(true));
            assert(evidence.waits==preparedWaits&&!evidence.releases);
        }
        assert(evidence.releases==1);
        ++count;
      }
    // Loss reported by the frontend is terminal for the engine even if
    // this particular renderer has never directly observed a driver error.
    for(bool used:{false,true})for(bool initialized:{false,true})
      for(auto status:{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,VK_ERROR_DEVICE_LOST}){
        evidence={};
        {
            EmulatorRenderer r;r.used_=used;r.initialized_=initialized;
            r.status_=status;r.queue_.sharedLost=true;
            melonDS::RendererSettings settings{2,true};
            r.Reset();r.SetRenderSettings(settings);
            assert(r.scale_==1&&!r.better_&&r.initialized_==initialized&&r.used_==used);
            assert(!r.PrepareRendererRelease(false)&&r.PrepareRendererRelease(true));
            assert(!evidence.waits&&!evidence.releases&&!evidence.inits&&!evidence.clears);
        }
        assert(evidence.releases==1&&evidence.proof==VK_ERROR_DEVICE_LOST&&!evidence.waits);
        ++count;
      }
    std::printf("PASS %u renderer lifecycle cases\n",count);
}
