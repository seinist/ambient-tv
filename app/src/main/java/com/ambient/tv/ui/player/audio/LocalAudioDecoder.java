package com.ambient.tv.ui.player.audio;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.decoder.Decoder;
import androidx.media3.decoder.DecoderException;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import java.util.ArrayDeque;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Bounded worker queues; one encoded access unit per output for AudioSink accounting. */
@UnstableApi
public final class LocalAudioDecoder implements Decoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, DecoderException> {
    // Each native context is packet-only and has no AudioTrack ownership. A
    // blocked JNI call must not hang renderer teardown or permit an unbounded
    // number of replacement workers. Four slots allow normal overlap and
    // bounded recovery; a stuck worker keeps its slot until it really exits.
    private static final Semaphore WORKER_SLOTS = new Semaphore(4);
    private static final long RELEASE_WAIT_MS = 2000;
    private static final int PCM_RATE = 48000;
    private static final int READY_OUTPUT_LIMIT = 16;
    // Keep room for the renderer-held output and one further handoff.
    private static final int OUTPUT_POOL_SIZE = READY_OUTPUT_LIMIT + 2;
    private static final int MAX_RETAINED_OUTPUT_BYTES = 256 * 1024;

    private final ArrayDeque<DecoderInputBuffer> free = new ArrayDeque<>();
    private final ArrayDeque<DecoderInputBuffer> pending = new ArrayDeque<>();
    private final ArrayDeque<SimpleDecoderOutputBuffer> ready = new ArrayDeque<>(READY_OUTPUT_LIMIT);
    private final ArrayDeque<SimpleDecoderOutputBuffer> freeOutput = new ArrayDeque<>(OUTPUT_POOL_SIZE);
    private final Thread worker;
    private final String codec;
    private final byte[] extra;
    public final Format outputFormat;
    public final Format inputFormat;
    public volatile Runnable onReleased = () -> {};
    private final int channels;
    private final boolean ac3;
    private boolean released;
    private long generation, startTimeUs = Long.MIN_VALUE;
    private DecoderInputBuffer dequeued;
    private DecoderException failure;

    public LocalAudioDecoder(String codec, Format input, int channels, boolean ac3) throws DecoderException {
        this.inputFormat=input;
        this.codec=codec; this.channels=channels; this.ac3=ac3;
        extra=input.initializationData.isEmpty()?new byte[0]:input.initializationData.get(0).clone();
        outputFormat=new Format.Builder().setSampleMimeType(ac3?"audio/ac3":"audio/raw")
            .setSampleRate(PCM_RATE).setChannelCount(channels).setPcmEncoding(C.ENCODING_PCM_16BIT).build();
        // TrueHD packets can contain only 40 samples. Keep more than one renderer tick
        // queued even for those packets; eight buffers cover less than 7 ms at 48 kHz.
        for (int i=0;i<32;i++) free.add(new DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT));
        // Media3 init() reuses its native-order direct buffer whenever capacity
        // is sufficient. A fixed pool bounds both ready and renderer-held output.
        for (int i=0;i<OUTPUT_POOL_SIZE;i++) freeOutput.add(new SimpleDecoderOutputBuffer(this::recycleOutput));
        if (!WORKER_SLOTS.tryAcquire()) throw new DecoderException("Local audio worker capacity exhausted");
        try {
            worker=new Thread(this::run,"LocalAudioCodec");
            worker.start();
        } catch (RuntimeException | Error failure) {
            WORKER_SLOTS.release();
            throw failure;
        }
    }
    @Override public String getName() { return ac3?"Local FFmpeg AC3":"Local FFmpeg PCM"; }
    @Override public synchronized void setOutputStartTimeUs(long time) { startTimeUs=time; }
    private void check() throws DecoderException {
        if(released) throw new DecoderException("Local audio decoder released");
        if(failure!=null) throw failure;
    }
    @Override public synchronized DecoderInputBuffer dequeueInputBuffer() throws DecoderException {
        check(); if (dequeued!=null) throw new IllegalStateException("Input already dequeued");
        dequeued=free.poll(); return dequeued;
    }
    @Override public synchronized void queueInputBuffer(DecoderInputBuffer input) throws DecoderException {
        check(); if(input==null || input!=dequeued) throw new IllegalStateException("Foreign input");
        dequeued=null; pending.add(input); notifyAll();
    }
    @Override public synchronized SimpleDecoderOutputBuffer dequeueOutputBuffer() throws DecoderException {
        check();
        SimpleDecoderOutputBuffer output=ready.poll();
        // Empty renderer polls change no worker wait predicate. Wake only when
        // a ready-queue slot was freed; recycling separately signals pool space.
        if(output!=null) notifyAll();
        return output;
    }
    @Override public synchronized void flush() {
        if(released) return;
        generation++; startTimeUs=Long.MIN_VALUE;
        if(dequeued!=null) { dequeued.clear(); free.add(dequeued); dequeued=null; }
        while(!pending.isEmpty()) { DecoderInputBuffer input=pending.remove(); input.clear(); free.add(input); }
        while(!ready.isEmpty()) recycleOutput(ready.remove());
        notifyAll();
    }
    @Override public void release() {
        final Runnable callback;
        synchronized(this) {
            if(released) return;
            released=true; generation++;
            dequeued=null; pending.clear(); ready.clear(); free.clear(); freeOutput.clear();
            callback=onReleased;
            onReleased=() -> {};
            notifyAll();
        }
        // Wake a queue wait. Interrupt cannot cancel a JNI call, so native
        // destruction remains exclusively with the worker even after timeout.
        worker.interrupt();
        boolean interrupted=false;
        long deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(RELEASE_WAIT_MS);
        while(worker.isAlive()) {
            long remaining=deadline-System.nanoTime();
            if(remaining<=0) break;
            try { TimeUnit.NANOSECONDS.timedJoin(worker,remaining); }
            catch(InterruptedException e) { interrupted=true; }
        }
        if(interrupted) Thread.currentThread().interrupt();
        callback.run();
    }
    /** Only the renderer may recycle a dequeued buffer; flush only recycles
     * queued buffers. A late release remains local to this decoder instance. */
    private synchronized void recycleOutput(SimpleDecoderOutputBuffer output) {
        output.clear();
        // Keep ordinary audio packets warm, not exceptional multi-megabyte buffers.
        if(output.data!=null && output.data.capacity()>MAX_RETAINED_OUTPUT_BYTES) output.data=null;
        if(!released) freeOutput.add(output);
        notifyAll();
    }

    private synchronized SimpleDecoderOutputBuffer reserveOutput(long epoch) throws InterruptedException {
        while(!released && generation==epoch &&
              (ready.size()>=READY_OUTPUT_LIMIT || freeOutput.isEmpty())) wait();
        return released || generation!=epoch ? null : freeOutput.remove();
    }

    private synchronized boolean publishOutput(SimpleDecoderOutputBuffer output, long epoch, boolean eos) {
        if(released || generation!=epoch) return false;
        if(!eos && output.timeUs<startTimeUs) {
            // AC3 is an indivisible encoded access unit. PCM may retain the
            // suffix at/after the seek target, using the direct buffer position.
            if(ac3) return false;
            int frameBytes=channels*2;
            if(output.data.remaining()%frameBytes!=0) throw new IllegalStateException("Unaligned local PCM output");
            long delta;
            try { delta=Math.subtractExact(startTimeUs,output.timeUs); }
            catch(ArithmeticException overflow) { return false; }
            long frames=output.data.remaining()/frameBytes;
            if(delta>(frames*1000000L)/PCM_RATE) return false;
            long skip=(delta*PCM_RATE+999999L)/1000000L;
            if(skip>=frames) return false;
            output.data.position(output.data.position()+(int)(skip*frameBytes));
            output.timeUs+=(skip*1000000L+PCM_RATE/2)/PCM_RATE;
        }
        ready.add(output);
        return true;
    }

    /** The worker owns a reserved buffer until publish; native copying never
     * holds the decoder monitor, so release/seek can retire the generation. */
    private boolean emitNative(long handle, int size, long epoch) throws InterruptedException, DecoderException {
        SimpleDecoderOutputBuffer output=reserveOutput(epoch);
        if(output==null) return false;
        boolean published=false;
        try {
            java.nio.ByteBuffer data=output.init(0,size);
            int written=LocalAudioBridge.receiveInto(handle,data,size);
            if(written!=size) throw new DecoderException("Local audio output size changed: "+written+" != "+size);
            output.timeUs=LocalAudioBridge.timestamp(handle);
            published=publishOutput(output,epoch,false);
            // A filtered preroll packet is consumed even when not published.
            synchronized(this) { return !released && generation==epoch; }
        } finally {
            if(!published) recycleOutput(output);
        }
    }

    private void emitEos(long epoch) throws InterruptedException {
        SimpleDecoderOutputBuffer output=reserveOutput(epoch);
        if(output==null) return;
        boolean published=false;
        try {
            output.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
            if(output.data!=null) output.data.limit(0);
            published=publishOutput(output,epoch,true);
        } finally {
            if(!published) recycleOutput(output);
        }
    }
    private void run() {
        long nativeHandle=0, nativeGeneration=-1;
        boolean retirementUncertain=false;
        try {
            for (;;) {
                DecoderInputBuffer input; long epoch;
                synchronized(this) {
                    while(!released && pending.isEmpty()) wait();
                    if(released) return;
                    input=pending.remove(); epoch=generation;
                }
                try {
                    if(nativeGeneration!=epoch) {
                        // Clear ownership before destruction; failed recreation must not double-free.
                        long retired=nativeHandle;
                        nativeHandle=0;
                        nativeGeneration=-1;
                        if(retired!=0) {
                            // If native retirement unexpectedly throws, keep the slot
                            // quarantined. Never recreate over uncertain ownership.
                            retirementUncertain=true;
                            LocalAudioBridge.destroy(retired);
                            retirementUncertain=false;
                        }
                        nativeHandle=LocalAudioBridge.create(codec,extra,channels,ac3);
                        if(nativeHandle==0) throw new DecoderException("Local audio codec initialization failed");
                        nativeGeneration=epoch;
                    }
                    boolean eos=input.isEndOfStream();
                    // JNI sees the base address, not ByteBuffer.position().
                    // Slice only when necessary; no packet copy is introduced.
                    java.nio.ByteBuffer data=eos?null:input.data;
                    // Only an explicit EOS flag may drain the native decoder.
                    if(!eos && (data==null || !data.hasRemaining())) continue;
                    if(data!=null && data.position()!=0) data=data.slice();
                    int status=LocalAudioBridge.send(nativeHandle,data,
                        data==null?0:data.remaining(),input.timeUs);
                    if(status<0) throw new DecoderException("Local audio conversion failed: "+status);
                    int size;
                    boolean current=true;
                    while((size=LocalAudioBridge.pendingOutputSize(nativeHandle))>0) {
                        if(!(current=emitNative(nativeHandle,size,epoch))) break;
                    }
                    if(size<0) throw new DecoderException("Local audio output query failed: "+size);
                    if(eos && current) emitEos(epoch);
                } catch(Exception | LinkageError | OutOfMemoryError e) {
                    synchronized(this) {
                        if(released) return;
                        if(generation==epoch || retirementUncertain) {
                            failure=e instanceof DecoderException?(DecoderException)e:new DecoderException("Local audio worker failed",e);
                            return;
                        }
                        // A seek retired the failing packet. Recreate the codec on the
                        // next packet instead of terminating the new playback generation.
                        nativeGeneration=-1;
                    }
                } finally {
                    synchronized(this) { if(!released) { input.clear(); free.add(input); } }
                }
            }
        } catch(Exception | LinkageError | OutOfMemoryError e) {
            synchronized(this) {
                if(!released) failure=e instanceof DecoderException?(DecoderException)e:new DecoderException("Local audio worker failed",e);
            }
        } finally {
            // Permit is returned only after native retirement really finishes.
            try {
                if(nativeHandle!=0) {
                    retirementUncertain=true;
                    LocalAudioBridge.destroy(nativeHandle);
                    retirementUncertain=false;
                }
            } catch(RuntimeException | LinkageError e) {
                synchronized(this) {
                    if(!released) failure=new DecoderException("Local audio retirement failed",e);
                }
            } finally {
                if(!retirementUncertain) WORKER_SLOTS.release();
            }
        }
    }
}
