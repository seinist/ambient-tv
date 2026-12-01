#!/usr/bin/env python3
"""Host-JVM regression of the production MPV shader-list JNI entry point.

MPV's property API is mocked: this is not a GPU or real libmpv integration test.
"""
import os
import pathlib
import shutil
import subprocess
import sys
import tempfile
import unittest

SOURCE = pathlib.Path(__file__).resolve().parents[2] / "native/ambientmpv/ambientmpv.c"
SIGNATURE = "/* The pinned MPV path-list option accepts a node array of strings."

C_HARNESS = r'''
#include <jni.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <assert.h>
#include <stdbool.h>
typedef enum { MPV_FORMAT_STRING=1, MPV_FORMAT_NODE=6, MPV_FORMAT_NODE_ARRAY=7 } mpv_format;
typedef struct mpv_node mpv_node;
typedef struct mpv_node_list { int num; mpv_node *values; char **keys; } mpv_node_list;
struct mpv_node { union { char *string; mpv_node_list *list; } u; mpv_format format; };
typedef struct { int unused; } mpv_handle;
typedef struct { mpv_handle *mpv; } ambient_mpv_context;
#define MPV_ERROR_INVALID_PARAMETER -4
#define MPV_ERROR_NOMEM -2
static ambient_mpv_context *ctx_from(jlong handle) { return (ambient_mpv_context *)(intptr_t)handle; }
static mpv_handle handle;
static ambient_mpv_context ctx={&handle};
static int calls, next_rc, expected_count, mode, gets, frees;
static char expected[32][512];
static int mpv_set_property(mpv_handle *h, const char *name, mpv_format format, void *data) {
    assert(h==&handle); assert(strcmp(name,"glsl-shaders")==0); assert(format==MPV_FORMAT_NODE);
    mpv_node *n=data; assert(n->format==MPV_FORMAT_NODE_ARRAY); assert(n->u.list->keys==NULL);
    assert(n->u.list->num==expected_count);
    for(int i=0;i<expected_count;i++) { assert(n->u.list->values[i].format==MPV_FORMAT_STRING); assert(strcmp(n->u.list->values[i].u.string,expected[i])==0); }
    calls++; return next_rc;
}
static mpv_node actual_values[32];
static mpv_node_list actual_list;
static int mpv_get_property(mpv_handle *h,const char *name,mpv_format format,void *data) {
    assert(h==&handle&&strcmp(name,"glsl-shaders")==0&&format==MPV_FORMAT_NODE);
    gets++;
    if (mode==2) return -7;
    mpv_node *node=data;
    if (mode==3) {node->format=MPV_FORMAT_STRING;node->u.string="unknown";return 0;}
    actual_list.num=(mode==1||mode==4||mode==5)?expected_count:(expected_count==0?1:0);
    actual_list.values=actual_values; actual_list.keys=NULL;
    for (int i=0;i<actual_list.num;i++){actual_values[i].format=MPV_FORMAT_STRING;actual_values[i].u.string=(mode==1||mode==4||mode==5)?expected[i]:"old";}
    if (mode==4 && expected_count>0) actual_values[expected_count-1].u.string="different path";
    if (mode==5 && expected_count>1) {actual_values[0].u.string=expected[1];actual_values[1].u.string=expected[0];}
    node->format=MPV_FORMAT_NODE_ARRAY;node->u.list=&actual_list;
    return 0;
}
static void mpv_free_node_contents(mpv_node *node) { assert(node->format==MPV_FORMAT_NODE_ARRAY||node->format==MPV_FORMAT_STRING);frees++; }
#include "native_shader_list.c"
JNIEXPORT void JNICALL Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_mode(JNIEnv *env,jclass cls,jint m) {(void)env;(void)cls;mode=m;}
JNIEXPORT jint JNICALL Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_gets(JNIEnv *env,jclass cls) {(void)env;(void)cls;return gets;}
JNIEXPORT jint JNICALL Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_frees(JNIEnv *env,jclass cls) {(void)env;(void)cls;return frees;}
JNIEXPORT jlong JNICALL Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_context(JNIEnv *env,jclass cls) {(void)env;(void)cls;return (jlong)(intptr_t)&ctx;}
JNIEXPORT jint JNICALL Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_calls(JNIEnv *env,jclass cls) {(void)env;(void)cls;return calls;}
JNIEXPORT void JNICALL Java_com_ambient_tv_ui_player_backend_MpvNativeBridge_expect(JNIEnv *env,jclass cls,jobjectArray paths,jint rc) {
    (void)cls; expected_count=(*env)->GetArrayLength(env,paths); assert(expected_count<=32); next_rc=rc;
    for (int i=0;i<expected_count;i++) { jstring s=(jstring)(*env)->GetObjectArrayElement(env,paths,i); const char *p=(*env)->GetStringUTFChars(env,s,NULL); assert(p&&strlen(p)<512); strcpy(expected[i],p); (*env)->ReleaseStringUTFChars(env,s,p);(*env)->DeleteLocalRef(env,s); }
}
'''

JAVA_HARNESS = r'''
package com.ambient.tv.ui.player.backend;
public class MpvNativeBridge {
    static { System.load(System.getProperty("user.dir")+"/libshaderlist.so"); }
    static native int nativeSetShaderList(long ctx,String[] paths);
    static native long context();
    static native int calls();
    static native void mode(int m);
    static native int gets();
    static native int frees();
    static native void expect(String[] paths,int rc);
    public static void main(String[] args) {
        long h=context(); int tests=0;
        for (int cycle=0;cycle<100;cycle++) for (int n=0;n<=32;n++) {
            String[] p=new String[n]; for(int i=0;i<n;i++)p[i]="/tmp/日本語:a,b 😀/"+(i%3)+".glsl";
            int rc=cycle%2==0?0:-7; expect(p,rc); int before=calls();
            if(nativeSetShaderList(h,p)!=rc||calls()!=before+1)throw new AssertionError("batch"); tests++;
            for(int m=1;m<=3;m++){mode(m);before=calls();int g=gets(),f=frees();int r=nativeSetShaderList(h,p);if(r!=(m==2?-7:-4)||calls()!=before||gets()!=g+1||frees()!=f+(m==2?0:1))throw new AssertionError("equal/unknown fallback");tests++;}
            if(n>0){mode(4);before=calls();if(nativeSetShaderList(h,p)!=rc||calls()!=before+1)throw new AssertionError("changed last entry");tests++;}
            if(n>1){mode(5);before=calls();if(nativeSetShaderList(h,p)!=rc||calls()!=before+1)throw new AssertionError("reordered entries");tests++;}
            mode(0);
            for(int j=0;j<n;j++){String prior=p[j];p[j]=null;before=calls();if(nativeSetShaderList(h,p)!=-4||calls()!=before)throw new AssertionError("null element");p[j]=prior;tests++;}
        }
        if(nativeSetShaderList(0,new String[0])!=-4 || nativeSetShaderList(h,null)!=-4 || nativeSetShaderList(h,new String[33])!=-4)throw new AssertionError("invalid"); tests+=3;
        System.out.println("PASS: "+tests+" native JNI cases; valid list writes="+calls());
    }
}
'''


class MpvShaderListJniTest(unittest.TestCase):
    @unittest.skipUnless(sys.platform.startswith("linux"), "Linux host fixture")
    def test_shader_list_jni(self):
        javac, java, cc = (shutil.which(tool) for tool in ("javac", "java", "cc"))
        if not (javac and java and cc):
            self.skipTest("JDK and C compiler required")
        jdk = pathlib.Path(os.environ.get("JAVA_HOME") or pathlib.Path(javac).resolve().parents[1])
        if not (jdk / "include/jni.h").is_file():
            self.skipTest("JDK JNI headers required")
        source = SOURCE.read_text()
        start = source.index(SIGNATURE)
        native = source[start:source.index("\n}", start) + 2]
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory)
            (path / "native_shader_list.c").write_text(native + "\n")
            (path / "jni_harness.c").write_text(C_HARNESS)
            java_file = path / "com/ambient/tv/ui/player/backend/MpvNativeBridge.java"
            java_file.parent.mkdir(parents=True)
            java_file.write_text(JAVA_HARNESS, encoding="utf-8")
            subprocess.run([cc, "-std=c11", "-O2", "-Wall", "-Wextra", "-Werror", "-shared", "-fPIC",
                            "-I" + str(jdk / "include"), "-I" + str(jdk / "include/linux"),
                            str(path / "jni_harness.c"), "-o", str(path / "libshaderlist.so")], check=True, timeout=30)
            subprocess.run([javac, "-encoding", "UTF-8", str(java_file)], check=True, timeout=30)
            subprocess.run([java, "-Xcheck:jni", "-cp", str(path),
                            "com.ambient.tv.ui.player.backend.MpvNativeBridge"], cwd=path, check=True, timeout=30)


if __name__ == "__main__":
    unittest.main()
