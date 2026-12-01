#!/usr/bin/env python3
"""Exercise the actual shared libplacebo owner cache with mocked driver lookups."""
import pathlib
import subprocess
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientsvp/adapters/svp_placebo_quality.h"

STUB = r'''
#include <assert.h>
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <string.h>
typedef const void *pl_gpu;
typedef const void *pl_fmt;
typedef void *VkDevice;
typedef void *VkQueue;
typedef void *VkInstance;
typedef void (*PFN_vkVoidFunction)(void);
typedef PFN_vkVoidFunction (*PFN_vkGetDeviceProcAddr)(VkDevice,const char *);
typedef void (*PFN_vkGetDeviceQueue)(VkDevice,uint32_t,uint32_t,VkQueue *);
typedef struct mock_vk {VkDevice device; VkInstance instance; PFN_vkVoidFunction (*get_proc_addr)(VkInstance,const char *); struct {uint32_t index;} queue_compute;} *pl_vulkan;
#define VK_NULL_HANDLE NULL
#define PL_FMT_FLOAT 1
#define PL_FMT_CAP_SAMPLEABLE 1
#define PL_FMT_CAP_RENDERABLE 2
#define PL_FMT_CAP_STORABLE 4
static int gpu_a,gpu_b,dev_a,dev_b,fmt_a,fmt_b,queue_a;
static unsigned format_calls,instance_calls,device_calls,queue_calls;
static unsigned failure;
static pl_fmt pl_find_fmt(pl_gpu gpu,int type,int components,int depth,int bits,int caps){
    assert(gpu && type==1 && components==4 && depth==16 && bits==0 && (caps==3||caps==7));
    format_calls++;return failure==1?NULL:caps==7?&fmt_b:&fmt_a;
}
static void get_queue(VkDevice device,uint32_t family,uint32_t index,VkQueue *out){
    assert(device==&dev_a && family==7 && index==0);queue_calls++;*out=failure==4?NULL:&queue_a;
}
static PFN_vkVoidFunction device_proc(VkDevice device,const char *name){
    assert(device==&dev_a&&!strcmp(name,"vkGetDeviceQueue"));device_calls++;return failure==3?NULL:(PFN_vkVoidFunction)get_queue;
}
static PFN_vkVoidFunction instance_proc(VkInstance instance,const char *name){
    (void)instance;assert(!strcmp(name,"vkGetDeviceProcAddr"));instance_calls++;return failure==2?NULL:(PFN_vkVoidFunction)device_proc;
}
'''
MAIN = r'''
int main(void){
    struct svp_placebo_owner_cache c={0};
    struct mock_vk vk={&dev_a,NULL,instance_proc,{7}};
    pl_vulkan v=&vk;
    assert(!svp_placebo_owner_format(&c,NULL,false));
    failure=1;assert(!svp_placebo_owner_format(&c,&gpu_a,false));failure=0;
    for(int i=0;i<10000;i++){assert(svp_placebo_owner_format(&c,&gpu_a,false)==&fmt_a);assert(svp_placebo_owner_format(&c,&gpu_a,true)==&fmt_b);}
    assert(format_calls==3);assert(!svp_placebo_owner_format(&c,&gpu_b,false));assert(format_calls==3);
    for(failure=2;failure<=4;failure++){assert(!svp_placebo_owner_queue(&c,&gpu_a,v));assert(!c.queue);}
    failure=0;for(int i=0;i<10000;i++)assert(svp_placebo_owner_queue(&c,&gpu_a,v)==&queue_a);
    assert(instance_calls==4 && device_calls==3 && queue_calls==2);
    assert(!svp_placebo_owner_queue(&c,&gpu_b,v));
    vk.device=&dev_b;assert(!svp_placebo_owner_queue(&c,&gpu_a,v));vk.device=&dev_a;
    vk.queue_compute.index=8;assert(!svp_placebo_owner_queue(&c,&gpu_a,v));vk.queue_compute.index=7;
    assert(instance_calls==4 && device_calls==3 && queue_calls==2);
    c=(struct svp_placebo_owner_cache){0};
    assert(svp_placebo_owner_format(&c,&gpu_b,true)==&fmt_b);assert(svp_placebo_owner_queue(&c,&gpu_b,v)==&queue_a);
    assert(format_calls==4 && queue_calls==3);
}
'''

class PlaceboOwnerCacheTest(unittest.TestCase):
    def test_owner_cache(self):
        src = SOURCE.read_text()
        helpers = src[src.index("struct svp_placebo_owner_cache {"):src.index("struct svp_placebo_quality {")]
        with tempfile.TemporaryDirectory() as directory:
            p = pathlib.Path(directory)
            (p / "test.c").write_text(STUB + helpers + MAIN)
            subprocess.run(["cc", "-std=c11", "-Wall", "-Wextra", "-Werror", "-fsanitize=undefined",
                            str(p / "test.c"), "-o", str(p / "test")], check=True)
            subprocess.run([str(p / "test")], check=True, timeout=5)

if __name__ == "__main__":
    unittest.main()
