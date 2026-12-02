package com.ambient.tv.ui.player.audio;

import androidx.annotation.Keep;
import java.nio.ByteBuffer;

/** Packet-only FFmpeg bridge. Never opens a URL or touches the video stream. */
@Keep
public final class LocalAudioBridge {
    public static final boolean AVAILABLE;
    static {
        boolean loaded;
        try {
            // A build without FFmpeg in the APK loads it from the verified package first.
            com.ambient.tv.modules.SystemModuleHost.INSTANCE.loadFfmpegForApkLibrary();
            System.loadLibrary("ambientaudio");
            loaded = true;
        }
        catch (LinkageError | RuntimeException error) { loaded = false; }
        catch (Exception error) { loaded = false; }
        AVAILABLE = loaded;
    }
    public static native boolean supports(String codec);
    private static native boolean supportsAc3Encoder();
    private static final java.util.concurrent.ConcurrentHashMap<String, Boolean> DECODERS =
        new java.util.concurrent.ConcurrentHashMap<>();
    private static final class EncoderCapability {
        static final boolean AVAILABLE = query();
        private static boolean query() {
            if (!LocalAudioBridge.AVAILABLE) return false;
            try { return supportsAc3Encoder(); }
            catch (LinkageError unavailable) { return false; }
        }
    }
    public static boolean canEncodeAc3() { return EncoderCapability.AVAILABLE; }
    public static boolean canDecode(String codec) {
        if (!AVAILABLE || codec == null) return false;
        return DECODERS.computeIfAbsent(codec, name -> {
            try { return supports(name); }
            catch (LinkageError unavailable) { return false; }
        });
    }
    public static native long create(String codec, byte[] extra, int channels, boolean ac3);
    public static native int send(long handle, ByteBuffer data, int size, long timeUs);
    public static native byte[] receive(long handle);
    /** Size of next access unit, zero if empty, negative on failure. Worker-owned context only. */
    public static native int pendingOutputSize(long handle);
    /** Write at the direct buffer base (pass a slice for a nonzero offset). Does not change position. */
    public static native int receiveInto(long handle, ByteBuffer destination, int size);
    public static native long timestamp(long handle);
    public static native void destroy(long handle);
    private LocalAudioBridge() {}
}
