import com.ambient.tv.ui.player.audio.LocalAudioDecoder;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.decoder.SimpleDecoderOutputBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;

/** Exercises bounded queues, EOS drain, seek generation, and worker teardown. */
public final class LocalAudioWorkerCheck {
    private static void pcmSeekSuffix(byte[] input, Format format) throws Exception {
        LocalAudioDecoder decoder=new LocalAudioDecoder("eac3",format,2,false);
        final int[] releases={0};
        decoder.onReleased=() -> releases[0]++;
        try {
            long base=5000000L;
            decoder.setOutputStartTimeUs(base+10001);
            // Empty non-EOS access units are not a drain request.
            DecoderInputBuffer empty=decoder.dequeueInputBuffer();
            if(empty==null) throw new AssertionError("Missing initial input buffer");
            empty.timeUs=base;
            decoder.queueInputBuffer(empty);
            int sent=0, received=0;
            boolean ended=false;
            long deadline=System.nanoTime()+10000000000L;
            while(!ended && System.nanoTime()<deadline) {
                DecoderInputBuffer buffer=sent<=2?decoder.dequeueInputBuffer():null;
                if(buffer!=null) {
                    if(sent==2) buffer.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
                    else {
                        buffer.ensureSpaceForWrite(2560);
                        buffer.data.put(input,sent*2560,2560); buffer.flip();
                    }
                    buffer.timeUs=base+sent*32000L;
                    decoder.queueInputBuffer(buffer); sent++;
                }
                SimpleDecoderOutputBuffer out=decoder.dequeueOutputBuffer();
                if(out==null) { Thread.sleep(1); continue; }
                if(out.isEndOfStream()) ended=true;
                else {
                    // ceil(10001 * 48000 / 1e6) = 481 frames.
                    long expected=received==0?base+10021:base+32000;
                    int bytes=(received==0?1536-481:1536)*4;
                    if(received>=2 || out.timeUs!=expected || out.data.remaining()!=bytes)
                        throw new AssertionError("Wrong PCM seek suffix: "+out.timeUs+" bytes="+out.data.remaining());
                    received++;
                }
                out.release();
            }
            if(!ended || received!=2) throw new AssertionError("PCM seek suffix/EOS lost");
        } finally { decoder.release(); decoder.release(); }
        if(releases[0]!=1) throw new AssertionError("Release callback fired more than once");
        try {
            decoder.dequeueInputBuffer();
            throw new AssertionError("Released decoder accepted input");
        } catch(androidx.media3.decoder.DecoderException expected) {}
        System.out.println("PASS: sample-aligned PCM seek suffix and idempotent decoder release");
    }

    private static SimpleDecoderOutputBuffer awaitOutput(LocalAudioDecoder decoder) throws Exception {
        long deadline=System.nanoTime()+10000000000L;
        while(System.nanoTime()<deadline) {
            SimpleDecoderOutputBuffer output=decoder.dequeueOutputBuffer();
            if(output!=null) return output;
            Thread.sleep(1);
        }
        throw new AssertionError("Local audio output timed out");
    }

    private static void pooledOutputOwnership(byte[] input, Format format) throws Exception {
        LocalAudioDecoder decoder=new LocalAudioDecoder("eac3",format,2,false);
        SimpleDecoderOutputBuffer[] held=new SimpleDecoderOutputBuffer[18];
        try {
            // Hold the complete pool while the worker has more packets queued.
            long base=7000000L;
            for(int i=0;i<20;i++) {
                DecoderInputBuffer packet=decoder.dequeueInputBuffer();
                if(packet==null) throw new AssertionError("Unexpected input backpressure");
                packet.ensureSpaceForWrite(2560);
                packet.data.put(input,(i%10)*2560,2560); packet.flip();
                packet.timeUs=base+i*32000L;
                decoder.queueInputBuffer(packet);
            }
            for(int i=0;i<held.length;i++) {
                held[i]=awaitOutput(decoder);
                if(held[i].timeUs!=base+i*32000L || held[i].data.remaining()!=6144)
                    throw new AssertionError("Pooled output timestamp/size changed");
            }
            if(decoder.dequeueOutputBuffer()!=null) throw new AssertionError("Output pool exceeded");
            SimpleDecoderOutputBuffer recycled=held[0];
            java.nio.ByteBuffer storage=recycled.data;
            recycled.release(); held[0]=null;
            SimpleDecoderOutputBuffer next=awaitOutput(decoder);
            if(next!=recycled || next.data!=storage || next.timeUs!=base+18*32000L)
                throw new AssertionError("Output object/direct storage not reused");
            next.release();
            // A flush must not recycle a buffer still held by the consumer.
            SimpleDecoderOutputBuffer retained=held[1];
            long retainedTime=retained.timeUs;
            byte retainedByte=retained.data.get(0);
            decoder.flush();
            DecoderInputBuffer fresh=decoder.dequeueInputBuffer();
            if(fresh==null) throw new AssertionError("No input after flush");
            fresh.ensureSpaceForWrite(2560); fresh.data.put(input,0,2560); fresh.flip();
            fresh.timeUs=9000000L; decoder.queueInputBuffer(fresh);
            SimpleDecoderOutputBuffer after=awaitOutput(decoder);
            if(after==retained || after.timeUs!=9000000L || retained.timeUs!=retainedTime ||
               retained.data.get(0)!=retainedByte || after.isEndOfStream())
                throw new AssertionError("Held buffer overwritten across generation");
            after.release();
            // Release outstanding old buffers only after decoder teardown.
            decoder.release();
        } finally {
            decoder.release();
            for(SimpleDecoderOutputBuffer output:held) if(output!=null) output.release();
        }
        System.out.println("PASS: fixed direct output pool, backpressure, reuse and held-buffer ownership");
    }

    private static void idleOutputPolling(Format format) throws Exception {
        LocalAudioDecoder decoder=new LocalAudioDecoder("eac3",format,2,false);
        try {
            // No packet has been queued: repeated empty polls must not notify
            // the sleeping worker. ThreadInfo counts actual Object.wait entries.
            java.lang.management.ThreadMXBean threads=java.lang.management.ManagementFactory.getThreadMXBean();
            java.lang.reflect.Field field=LocalAudioDecoder.class.getDeclaredField("worker");
            field.setAccessible(true);
            Thread worker=(Thread)field.get(decoder);
            long deadline=System.nanoTime()+2000000000L;
            while(worker.getState()!=Thread.State.WAITING && System.nanoTime()<deadline) Thread.sleep(1);
            if(worker.getState()!=Thread.State.WAITING) throw new AssertionError("Worker never became idle");
            long before=threads.getThreadInfo(worker.getId()).getWaitedCount();
            for(int i=0;i<64;i++) {
                if(decoder.dequeueOutputBuffer()!=null) throw new AssertionError("Unexpected idle output");
                Thread.sleep(2);
            }
            long after=threads.getThreadInfo(worker.getId()).getWaitedCount();
            // Allow incidental JVM spurious wakeups, but not poll-driven churn.
            if(after-before>4) throw new AssertionError("Empty polls woke local decoder: "+(after-before));
        } finally { decoder.release(); }
        System.out.println("PASS: empty output polling leaves idle decoder asleep");
    }

    private static void workerCapacity(Format format) throws Exception {
        LocalAudioDecoder[] decoders=new LocalAudioDecoder[4];
        try {
            for(int i=0;i<decoders.length;i++)
                decoders[i]=new LocalAudioDecoder("eac3",format,2,false);
            LocalAudioDecoder excess=null;
            try {
                excess=new LocalAudioDecoder("eac3",format,2,false);
                throw new AssertionError("Unbounded worker allocation");
            } catch(androidx.media3.decoder.DecoderException expected) {
                if(!expected.getMessage().contains("capacity")) throw expected;
            } finally { if(excess!=null) excess.release(); }
            decoders[0].release();
            decoders[0]=new LocalAudioDecoder("eac3",format,2,false);
        } finally {
            for(LocalAudioDecoder decoder:decoders) if(decoder!=null) decoder.release();
        }
        System.out.println("PASS: bounded local decoder worker slots and successful reuse");
    }

    public static void main(String[] args) throws Exception {
        byte[] input=Files.readAllBytes(Paths.get(args[0]));
        Format format=new Format.Builder().setSampleMimeType("audio/eac3").setChannelCount(6).setSampleRate(48000).build();
        workerCapacity(format);
        idleOutputPolling(format);
        pcmSeekSuffix(input,format);
        pooledOutputOwnership(input,format);
        LocalAudioDecoder decoder=new LocalAudioDecoder("eac3",format,6,true);
        try {
            for(int round=0;round<3;round++) {
                // Start a new stream after EOS, then seek while its packets are in flight.
                decoder.flush();
                // Leave old packets in flight to test generation cancellation, not just EOS reset.
                for (int queued=0; queued<8; queued++) {
                    DecoderInputBuffer stale=decoder.dequeueInputBuffer();
                    if (stale==null) break;
                    stale.ensureSpaceForWrite(2560); stale.data.put(input,0,2560); stale.flip();
                    stale.timeUs=0; decoder.queueInputBuffer(stale);
                }
                decoder.flush();
                long start=5000000L+round*1000000;
                decoder.setOutputStartTimeUs(start);
                int sent=0, received=0; boolean ended=false;
                long deadline=System.nanoTime()+10000000000L;
                while(!ended && System.nanoTime()<deadline) {
                    DecoderInputBuffer buffer=sent<=10?decoder.dequeueInputBuffer():null;
                    if(buffer!=null) {
                        if(sent==10) buffer.addFlag(C.BUFFER_FLAG_END_OF_STREAM);
                        else { // The direct buffer base contains a prefix that is not part of the access unit.
                            // The decoder must pass the remaining slice, not the base address.
                            int prefix=sent%2==0?13:0;
                            buffer.ensureSpaceForWrite(2560+prefix);
                            for(int i=0;i<prefix;i++) buffer.data.put((byte)0x55);
                            buffer.data.put(input,sent*2560,2560);
                            buffer.flip();
                            buffer.data.position(prefix); }
                        buffer.timeUs=start+sent*32000; decoder.queueInputBuffer(buffer); sent++;
                    }
                    SimpleDecoderOutputBuffer output=decoder.dequeueOutputBuffer();
                    if(output!=null) {
                        if(output.isEndOfStream()) ended=true;
                        else {
                            if(output.timeUs!=start+received*32000 || output.data.remaining()!=2560)
                                throw new AssertionError("Stale timestamp or invalid access unit: "+output.timeUs);
                            received++;
                        }
                        output.release();
                    } else Thread.sleep(1);
                }
                if(!ended || received!=10) throw new AssertionError("Worker lost frames: "+received);
                System.out.println("PASS worker seek/EOS round="+round+" frames="+received);
            }
        } finally { decoder.release(); }
    }
}
