// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdio>
#include <initializer_list>

enum VkResult {VK_SUCCESS=0,VK_ERROR_OUT_OF_HOST_MEMORY=-1,
               VK_ERROR_INITIALIZATION_FAILED=-3,VK_ERROR_DEVICE_LOST=-4};
constexpr VkResult results[]{VK_SUCCESS,VK_ERROR_OUT_OF_HOST_MEMORY,
                             VK_ERROR_INITIALIZATION_FAILED,VK_ERROR_DEVICE_LOST};
struct Frame {bool valid=true;bool command() const{return valid;}};
struct Resource {
    unsigned resets=0,invalidations=0;
    void reset(){++resets;}
    void invalidateRecording(){++invalidations;}
};
struct ChildBase {
    virtual ~ChildBase()=default;
    virtual void Reset()=0;
    virtual void VBlank(){}
    virtual void VBlankEnd(){}
};
struct Child2D : ChildBase {
    VkResult status_=VK_SUCCESS,spriteResult=VK_SUCCESS,screenResult=VK_SUCCESS;
    Frame* frame_=nullptr;
    Resource targets_,inputs_;
    bool initialized_=true,used_=false;
    int lastLine_=8,lastSpriteLine_=8;
    unsigned unbinds=0,clears=0,inits=0,sprites=0,screens=0;
    void unbindFrame(){frame_=nullptr;++unbinds;}
    void clearRegisters(){++clears;}
    bool Init(){++inits;initialized_=true;return true;}
    VkResult flushSprites(int end){assert(frame_&&frame_->valid);++sprites;if(spriteResult==VK_SUCCESS)lastSpriteLine_=end;return spriteResult;}
    VkResult flushScreen(int end){assert(frame_&&frame_->valid);++screens;if(screenResult==VK_SUCCESS)lastLine_=end;return screenResult;}
#include "child_2d_reset.inc"
#include "child_2d_flush.inc"
};
struct Child3D : ChildBase {
    VkResult status_=VK_SUCCESS;
    bool used_=false,force_=false;
    unsigned bitmapDirty_=0,unbinds=0;
    void unbindFrame(){++unbinds;}
#include "child_3d_reset.inc"
};
struct Child {VkResult result=VK_SUCCESS;VkResult status() const{return result;}};
struct Parent {
    VkResult status_=VK_SUCCESS,recoveryStatus=VK_SUCCESS;
    Child* Rend2D_A=nullptr;Child* Rend2D_B=nullptr;Child* Rend3D=nullptr;
    Resource captures_,display_;
    unsigned unbinds=0,recoveries=0;
    Child& main(){return *Rend2D_A;}
    Child& sub(){return *Rend2D_B;}
    Child& scene(){return *Rend3D;}
    void fail(VkResult r){if(status_==VK_SUCCESS||r==VK_ERROR_DEVICE_LOST)status_=r==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:r;}
    void unbindFrame(){++unbinds;}
    void recoverSubmittedCaptures(){assert(unbinds==1);++recoveries;recoveryStatus=status_;}
#include "child_check_children.inc"
#include "child_abort.inc"
};
int main(){
    unsigned count=0;
    for(auto status:results)for(bool used:{false,true}){
        Child2D a;a.status_=status;a.used_=used;Frame frame;a.frame_=&frame;
        Child3D b;b.status_=status;b.used_=used;
        a.Reset();b.Reset();
        const auto expected=status!=VK_SUCCESS?status:used?VK_ERROR_INITIALIZATION_FAILED:VK_SUCCESS;
        assert(a.status_==expected&&b.status_==expected);
        assert(a.unbinds==1&&b.unbinds==1&&!a.frame_);
        assert(a.clears==unsigned(expected==VK_SUCCESS));
        assert(b.force_==(expected==VK_SUCCESS)&&b.bitmapDirty_==(expected==VK_SUCCESS?3u:0u));
        if(status==VK_ERROR_DEVICE_LOST){
            assert(!a.resetAfterRetirement()&&!a.inits&&!a.targets_.resets&&!a.inputs_.resets);
            assert(a.status_==status&&a.unbinds==1);
        }else{
            assert(a.resetAfterRetirement()&&a.status_==VK_SUCCESS&&a.inits==1);
            assert(a.targets_.resets==1&&a.inputs_.resets==1&&a.unbinds==2&&!a.used_);
        }
        ++count;
    }
    for(auto status:results)for(auto sprite:results)for(auto screen:results)
      for(unsigned frameMode=0;frameMode<3;++frameMode)for(int end:{-1,0,8,9,192,193}){
        Frame frame{frameMode==2};Child2D child;
        child.status_=status;child.spriteResult=sprite;child.screenResult=screen;
        child.frame_=frameMode?&frame:nullptr;
        const auto expected=status!=VK_SUCCESS?status:
            frameMode!=2||end<0||end>192?VK_ERROR_INITIALIZATION_FAILED:
            end<=8?VK_SUCCESS:sprite!=VK_SUCCESS?sprite:screen;
        assert(child.flushThrough(end)==expected&&child.status_==expected);
        assert(child.sprites==unsigned(status==VK_SUCCESS&&frameMode==2&&end>8&&end<=192));
        assert(child.screens==unsigned(child.sprites&&sprite==VK_SUCCESS));
        const auto sprites=child.sprites,screens=child.screens;
        if(expected!=VK_SUCCESS){child.VBlank();assert(child.flushThrough(192)==expected);assert(child.sprites==sprites&&child.screens==screens);}
        ++count;
      }
    for(auto status:results)for(auto sprite:results)for(auto screen:results)for(unsigned mode=0;mode<3;++mode){
        Frame frame{mode==2};Child2D child;child.status_=status;
        child.spriteResult=sprite;child.screenResult=screen;child.frame_=mode?&frame:nullptr;
        child.VBlank();
        const auto expected=status!=VK_SUCCESS?status:mode!=2?VK_ERROR_INITIALIZATION_FAILED:sprite!=VK_SUCCESS?sprite:screen;
        assert(child.status_==expected);
        assert(child.sprites==unsigned(status==VK_SUCCESS&&mode==2));
        assert(child.screens==unsigned(child.sprites&&sprite==VK_SUCCESS));
        if(expected==VK_SUCCESS)assert(child.lastLine_==0&&child.lastSpriteLine_==0);
        ++count;
    }
    for(auto initial:results)for(auto cause:results)for(auto a:results)for(auto b:results)for(auto c:results)
      for(unsigned mask=0;mask<8;++mask){
        Child children[]{Child{a},Child{b},Child{c}};Parent p;p.status_=initial;
        p.Rend2D_A=mask&1?&children[0]:nullptr;p.Rend2D_B=mask&2?&children[1]:nullptr;p.Rend3D=mask&4?&children[2]:nullptr;
        auto expected=initial;
        auto accept=[&](VkResult r){if(expected==VK_SUCCESS||r==VK_ERROR_DEVICE_LOST)expected=r==VK_SUCCESS?VK_ERROR_INITIALIZATION_FAILED:r;};
        accept(cause);
        for(unsigned i=0;i<3;++i)if((mask&(1u<<i))&&children[i].result!=VK_SUCCESS)accept(children[i].result);
        p.abortFrame(cause);
        assert(p.status_==expected&&p.recoveryStatus==expected&&p.unbinds==1&&p.recoveries==1);
        assert(p.captures_.invalidations==1&&p.display_.invalidations==1);
        assert(p.checkChildren()==(expected==VK_SUCCESS));
        ++count;
      }
    std::printf("PASS %u native child lifecycle and abort cases\n",count);
}
