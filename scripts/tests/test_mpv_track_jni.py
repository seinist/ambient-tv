#!/usr/bin/env python3
"""Exercise production MPV track JNI with a real host JVM and mocked libmpv."""
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientmpv/ambientmpv.c"
START = "/* Track metadata stays live. Fixed native field names"
END = "JNIEXPORT jint JNICALL\nJava_com_ambient_tv_ui_player_backend_MpvNativeBridge_nativeCommand("

C_HARNESS = r'''
#define _POSIX_C_SOURCE 200809L
#include <jni.h>
#include <assert.h>
#include <stdint.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#define MPV_FORMAT_DOUBLE 5
typedef struct {int unused;} mpv_handle;
typedef struct {mpv_handle *mpv;} ambient_mpv_context;
static mpv_handle h; static ambient_mpv_context ctx={&h};
static ambient_mpv_context *ctx_from(jlong handle){return (ambient_mpv_context *)(intptr_t)handle;}
static jstring new_utf(JNIEnv *env,const char *s){return (*env)->NewStringUTF(env,s);}
static int stage, mode, allocs, frees, index_expected;
static double id_expected, channels_expected;
static const char *selection[]={"vid","aid","sid","secondary-sid","current-tracks/video/id","current-tracks/audio/id","current-tracks/sub/id"};
static const char *entry[]={"type","id","title","demux-channel-count","codec","lang","selected","forced"};
static void check_name(const char *n){if(mode==0){assert(stage<7);assert(!strcmp(n,selection[stage]));}else{char p[96];assert(stage<8);snprintf(p,sizeof p,"track-list/%d/%s",index_expected,entry[stage]);assert(!strcmp(n,p));}}
static char *mpv_get_property_string(mpv_handle *p,const char *n){assert(p==&h);check_name(n);int s=stage++; if(mode==2&&s==0)return NULL; if(mode==0&&s%2==1)return NULL; if(mode!=0&&s==5)return NULL; allocs++;return strdup(s==2?"Forced 日本語":s==6?"yes":s==7?"no":"");}
static void mpv_free(void *p){frees++;free(p);}
static int mpv_get_property(mpv_handle *p,const char*n,int format,double *out){assert(p==&h&&format==MPV_FORMAT_DOUBLE);check_name(n);int s=stage++;assert(s==1||s==3);*out=s==1?id_expected:channels_expected;if(mode==3&&s==1){*out=123;return -1;}if(mode==4&&s==3){*out=123;return -1;}return 0;}
#include "track.c"
JNIEXPORT jlong JNICALL Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_context(JNIEnv*e,jclass c){(void)e;(void)c;return (jlong)(intptr_t)&ctx;}
JNIEXPORT void JNICALL Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_setup(JNIEnv*e,jclass c,jint m,jint index,jdouble id,jdouble channels){(void)e;(void)c;mode=m;index_expected=index;id_expected=id;channels_expected=channels;stage=0;}
JNIEXPORT jint JNICALL Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_stage(JNIEnv*e,jclass c){(void)e;(void)c;assert(allocs==frees);return stage;}
'''

JAVA_HARNESS = r'''
package com.ambient.tv.ui.player.backend;
import java.util.Arrays;
public class MpvNativeBridge {
 static {System.load(System.getProperty("user.dir")+"/libtrack.so");}
 static native boolean nativeReadTrackSelection(long h,String[] out);
 static native boolean nativeReadTrackEntry(long h,int i,String[] out,double[] num);
 static native long context(); static native int stage(); static native void setup(int m,int i,double id,double channels);
 static int checks=0;static void check(boolean b){checks++;if(!b)throw new AssertionError("check "+checks);}
 public static void main(String[] args){long h=context();String[] select=new String[7],text=new String[6];double[] numbers=new double[2];double[] v={Double.NaN,Double.NEGATIVE_INFINITY,-2,-1,-0.5,-0.0,0,1.5,Double.POSITIVE_INFINITY};
 for(int cycle=0;cycle<30;cycle++){
 setup(0,0,0,0);Arrays.fill(select,"stale");check(nativeReadTrackSelection(h,select));check(stage()==7);for(int i=0;i<7;i++)check(i%2==1?select[i]==null:select[i]!=null);
 for(int mode=1;mode<=4;mode++)for(double id:v)for(double channels:v)for(int idx:new int[]{0,17,Integer.MAX_VALUE}){
 setup(mode,idx,id,channels);Arrays.fill(text,"stale");Arrays.fill(numbers,999);check(nativeReadTrackEntry(h,idx,text,numbers));double expectedId=(mode==2||mode==3)?-1:id;boolean valid=mode!=2&&(int)expectedId>=0;check(stage()==(mode==2?1:valid?8:2));check(Double.doubleToLongBits(expectedId)==Double.doubleToLongBits(numbers[0]));check(Double.doubleToLongBits(valid&&mode!=4?channels:0)==Double.doubleToLongBits(numbers[1]));check(mode==2?text[0]==null:text[0].equals(""));if(valid){check(text[1].equals("Forced 日本語"));check(text[2].equals(""));check(text[3]==null);check(text[4].equals("yes"));check(text[5].equals("no"));}else for(int i=1;i<6;i++)check(text[i]==null);
 }}
 setup(0,0,0,0);check(!nativeReadTrackSelection(h,null));check(!nativeReadTrackSelection(h,new String[6]));check(nativeReadTrackSelection(0,select));check(stage()==0);for(String s:select)check(s==null);
 check(!nativeReadTrackEntry(h,-1,text,numbers));check(!nativeReadTrackEntry(h,0,null,numbers));check(!nativeReadTrackEntry(h,0,text,new double[1]));check(nativeReadTrackEntry(0,0,text,numbers));check(stage()==0);check(numbers[0]==-1&&numbers[1]==0);for(String s:text)check(s==null);
 System.out.println("PASS native checks="+checks);
 }
}
'''

class MpvTrackJniTest(unittest.TestCase):
    @unittest.skipUnless(sys.platform.startswith("linux"), "Linux host fixture")
    def test_native_track_reads(self):
        javac, java, cc = (shutil.which(tool) for tool in ("javac", "java", "cc"))
        if not (javac and java and cc):
            self.skipTest("JDK and C compiler required")
        jdk = pathlib.Path(os.environ.get("JAVA_HOME") or pathlib.Path(javac).resolve().parents[1])
        if not (jdk / "include/jni.h").is_file():
            self.skipTest("JNI headers required")
        source = SOURCE.read_text()
        start = source.index(START)
        native = source[start:source.index(END, start)]
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory)
            (path / "track.c").write_text(native)
            (path / "harness.c").write_text(C_HARNESS)
            java_file = path / "com/ambient/tv/ui/player/backend/MpvNativeBridge.java"
            java_file.parent.mkdir(parents=True)
            java_file.write_text(JAVA_HARNESS, encoding="utf-8")
            subprocess.run([cc, "-std=c11", "-Wall", "-Wextra", "-Werror", "-shared", "-fPIC",
                            "-I" + str(jdk / "include"), "-I" + str(jdk / "include/linux"),
                            str(path / "harness.c"), "-o", str(path / "libtrack.so")], check=True, timeout=30)
            subprocess.run([javac, "-encoding", "UTF-8", str(java_file)], check=True, timeout=30)
            subprocess.run([java, "-Xcheck:jni", "-cp", str(path),
                            "com.ambient.tv.ui.player.backend.MpvNativeBridge"], cwd=path, check=True, timeout=30)


if __name__ == "__main__":
    unittest.main()
