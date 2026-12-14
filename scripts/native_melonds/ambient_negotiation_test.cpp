// SPDX-License-Identifier: GPL-3.0-or-later
#include <cassert>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <vector>

using VkInstance=unsigned;
using VkPhysicalDevice=unsigned;
using VkDevice=unsigned;
using VkQueue=unsigned;
using VkSurfaceKHR=unsigned;
using VkBool32=unsigned;
using VkQueueFlags=unsigned;
using VkResult=int;
constexpr unsigned VK_TRUE=1,VK_SUCCESS=0,VK_API_VERSION_1_1=11;
constexpr unsigned VK_QUEUE_GRAPHICS_BIT=1,VK_QUEUE_COMPUTE_BIT=2;
constexpr unsigned VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO=1,VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO=2;
struct VkPhysicalDeviceFeatures {unsigned independentBlend=0;};
struct VkPhysicalDeviceProperties {unsigned apiVersion=0;};
struct VkQueueFamilyProperties {unsigned queueCount=0,queueFlags=0;};
struct VkDeviceQueueCreateInfo {unsigned sType=0,queueFamilyIndex=0,queueCount=0;const float* pQueuePriorities=nullptr;};
struct VkDeviceCreateInfo {unsigned sType=0,queueCreateInfoCount=0;const VkDeviceQueueCreateInfo* pQueueCreateInfos=nullptr;const VkPhysicalDeviceFeatures* pEnabledFeatures=nullptr;};
struct retro_vulkan_context {unsigned gpu=0,device=0,queue=0,queue_family_index=0,presentation_queue=0,presentation_queue_family_index=0;};
using Proc=void(*)();
using PFN_vkGetInstanceProcAddr=Proc(*)(VkInstance,const char*);
using PFN_vkGetPhysicalDeviceFeatures=void(*)(VkPhysicalDevice,VkPhysicalDeviceFeatures*);
using PFN_vkGetPhysicalDeviceProperties=void(*)(VkPhysicalDevice,VkPhysicalDeviceProperties*);
using PFN_vkGetPhysicalDeviceQueueFamilyProperties=void(*)(VkPhysicalDevice,uint32_t*,VkQueueFamilyProperties*);
using PFN_vkGetPhysicalDeviceSurfaceSupportKHR=VkResult(*)(VkPhysicalDevice,uint32_t,VkSurfaceKHR,VkBool32*);
using PFN_vkGetDeviceQueue=void(*)(VkDevice,uint32_t,uint32_t,VkQueue*);
using retro_vulkan_create_device_wrapper_t=VkDevice(*)(VkPhysicalDevice,void*,const VkDeviceCreateInfo*);
struct Driver {
    unsigned feature=1,api=11,missing=0,count=3,returnedCount=3;
    unsigned eligible=7,present=7,surfaceError=0,creates=0,gets=0,family=99;
    bool reject=false,nullQueue=false;
} d;
void features(unsigned,VkPhysicalDeviceFeatures* f){f->independentBlend=d.feature;}
void properties(unsigned,VkPhysicalDeviceProperties* p){p->apiVersion=d.api;}
void families(unsigned,uint32_t* n,VkQueueFamilyProperties* p){
    if(!p){*n=d.count;return;}
    for(unsigned i=0;i<*n;++i)p[i]={1,(d.eligible&(1u<<(i%32)))?3u:1u};
    *n=d.returnedCount;
}
VkResult surface(unsigned,unsigned i,unsigned,VkBool32* p){*p=bool(d.present&(1u<<i));return (d.surfaceError&(1u<<i))?-1:0;}
void queue(unsigned device,unsigned family,unsigned index,unsigned* q){assert(device==4&&family==d.family&&!index);++d.gets;*q=d.nullQueue?0:5;}
Proc vkGetInstanceProcAddr(unsigned,const char* name){
    if(!std::strcmp(name,"vkGetPhysicalDeviceFeatures"))return d.missing==1?nullptr:reinterpret_cast<Proc>(features);
    if(!std::strcmp(name,"vkGetPhysicalDeviceProperties"))return d.missing==2?nullptr:reinterpret_cast<Proc>(properties);
    if(!std::strcmp(name,"vkGetPhysicalDeviceQueueFamilyProperties"))return d.missing==3?nullptr:reinterpret_cast<Proc>(families);
    if(!std::strcmp(name,"vkGetPhysicalDeviceSurfaceSupportKHR"))return d.missing==4?nullptr:reinterpret_cast<Proc>(surface);
    if(!std::strcmp(name,"vkGetDeviceQueue"))return d.missing==5?nullptr:reinterpret_cast<Proc>(queue);
    return nullptr;
}
Proc otherLoader(unsigned,const char*){return nullptr;}
unsigned create(unsigned gpu,void*,const VkDeviceCreateInfo* ci){
    assert(gpu==2&&ci->sType==VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO&&ci->queueCreateInfoCount==1&&ci->pEnabledFeatures->independentBlend);
    const auto& q=*ci->pQueueCreateInfos;
    assert(q.sType==VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO&&q.queueCount==1&&*q.pQueuePriorities==1.f);
    ++d.creates;d.family=q.queueFamilyIndex;return d.reject?0:4;
}
class Negotiation {
public:
#include "ambient_negotiation_hook.inc"
private:
#include "ambient_negotiation_identity.inc"
};
int main(){
    unsigned count=0;
    for(unsigned eligible=0;eligible<8;++eligible)for(unsigned present=0;present<8;++present)
      for(unsigned error=0;error<8;++error)for(bool hasSurface:{false,true})
      for(bool reject:{false,true})for(bool nullQueue:{false,true}){
        d={};d.eligible=eligible;d.present=present;d.surfaceError=error;d.reject=reject;d.nullQueue=nullQueue;
        const unsigned allowed=eligible&(hasSurface?(present&~error):7u);
        unsigned first=0;while(first<3&&!(allowed&(1u<<first)))++first;
        retro_vulkan_context out{9,9,9,9,9,9};
        const bool ok=first<3&&!reject&&!nullQueue;
        assert(Negotiation::create(&out,1,2,hasSurface?3:0,vkGetInstanceProcAddr,create,nullptr)==ok);
        assert(d.creates==unsigned(first<3)&&d.gets==unsigned(first<3&&!reject));
        if(ok){
            assert(out.gpu==2&&out.device==4&&out.queue==5&&out.queue_family_index==first);
            assert(out.presentation_queue==5&&out.presentation_queue_family_index==first);
        }else assert(out.gpu==9&&out.device==9&&out.queue==9&&out.queue_family_index==9);
        for(unsigned gpu:{0u,2u,9u})for(unsigned device:{0u,4u,9u})
          for(unsigned q:{0u,5u,9u})for(unsigned family=0;family<4;++family)
            assert(Negotiation::accepts(gpu,device,q,family)==(ok&&gpu==2&&device==4&&q==5&&family==first));
        Negotiation::destroy();assert(!Negotiation::accepts(2,4,5,first));
        ++count;
      }
    for(unsigned mode=0;mode<15;++mode){
        d={};retro_vulkan_context old{},out{9,9,9,9,9,9};
        assert(Negotiation::create(&old,1,2,0,vkGetInstanceProcAddr,create,nullptr));
        d={};auto loader=vkGetInstanceProcAddr;auto creator=create;
        unsigned instance=1,gpu=2,screen=3;auto* target=&out;
        if(mode<5)d.missing=mode+1;
        else if(mode==5)d.feature=0;
        else if(mode==6)d.api=10;
        else if(mode==7)d.count=0;
        else if(mode==8)d.count=257;
        else if(mode==9)d.returnedCount=4;
        else if(mode==10)loader=otherLoader;
        else if(mode==11)loader=nullptr;
        else if(mode==12)creator=nullptr;
        else if(mode==13)instance=0;
        else gpu=0;
        assert(!Negotiation::create(target,instance,gpu,screen,loader,creator,nullptr));
        assert(!d.creates&&!d.gets&&!Negotiation::accepts(2,4,5,0)&&out.device==9);
        ++count;
    }
    std::printf("PASS %u negotiation configurations and full identity checks\n",count);
}
