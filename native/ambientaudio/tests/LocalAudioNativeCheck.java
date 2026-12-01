import com.ambient.tv.ui.player.audio.LocalAudioBridge;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Paths;

/** Runs via app_process on Android; input is 10 EAC3 5.1 frames at 640 kbit/s. */
public final class LocalAudioNativeCheck {
    // Compare independent drainage with an in-stream rate switch. Both paths must
    // preserve every PCM sample, including the 44.1 -> 48 kHz resampler delay.
    private static long pcmBytes(String[] files, String[] packetSizes, int[] rates) throws Exception {
        long handle=LocalAudioBridge.create("eac3",new byte[0],2,false);
        if(handle==0) throw new AssertionError("PCM create failed");
        long bytes=0, time=5000000L;
        try {
            for(int stream=0;stream<files.length;stream++) {
                byte[] input=Files.readAllBytes(Paths.get(files[stream]));
                int[] sizes=Files.readAllLines(Paths.get(packetSizes[stream])).stream()
                    .filter(line -> !line.isEmpty()).mapToInt(Integer::parseInt).toArray();
                int offset=0;
                long base=time;
                for(int i=0;i<sizes.length;i++) {
                    ByteBuffer packet=ByteBuffer.allocateDirect(sizes[i]);
                    packet.put(input,offset,sizes[i]).flip(); offset+=sizes[i];
                    int result=LocalAudioBridge.send(handle,packet,sizes[i],base+i*1536L*1000000/rates[stream]);
                    if(result<0) throw new AssertionError("PCM packet failed: "+result);
                    byte[] output;
                    while((output=LocalAudioBridge.receive(handle))!=null) bytes+=output.length;
                }
                if(offset!=input.length) throw new AssertionError("Fixture packet sizes do not match");
                time=base+sizes.length*1536L*1000000/rates[stream];
            }
            int result=LocalAudioBridge.send(handle,null,0,time);
            if(result<0) throw new AssertionError("PCM drain failed: "+result);
            byte[] output;
            while((output=LocalAudioBridge.receive(handle))!=null) bytes+=output.length;
            return bytes;
        } finally { LocalAudioBridge.destroy(handle); }
    }

    private static void rateSwitch(String[] args) throws Exception {
        String[] files={args[1],args[3]}, sizes={args[2],args[4]};
        long first=pcmBytes(new String[]{files[0]},new String[]{sizes[0]},new int[]{44100});
        long second=pcmBytes(new String[]{files[1]},new String[]{sizes[1]},new int[]{48000});
        long mixed=pcmBytes(files,sizes,new int[]{44100,48000});
        if(first<=0 || second<=0 || mixed!=first+second)
            throw new AssertionError("Lost resampler samples at format switch: "+mixed+" != "+first+" + "+second);
        System.out.println("PASS resampler rate switch bytes="+mixed);
    }

    // Real discontinuities must remain visible in packet timestamps, including
    // the backwards jump and missing PTS. The content is still ten full frames.
    private static void discontinuities(byte[] input) {
        long[] pts={5000000,5032000,5064000,5296000,5328000,5360000,5392000,5192000,5224000,5256000};
        for(boolean ac3:new boolean[]{false,true}) {
            long h=LocalAudioBridge.create("eac3",new byte[0],ac3?6:2,ac3);
            if(h==0) throw new AssertionError("Discontinuity create failed");
            int received=0;
            try {
                for(int i=0;i<=pts.length;i++) {
                    ByteBuffer packet=null;
                    if(i<pts.length) {
                        packet=ByteBuffer.allocateDirect(2560);
                        packet.put(input,i*2560,2560).flip();
                    }
                    long time=i==5?Long.MIN_VALUE+1:i==pts.length?pts[i-1]+32000:pts[i];
                    int status=LocalAudioBridge.send(h,packet,packet==null?0:2560,time);
                    if(status<0) throw new AssertionError("Discontinuity decode failed: "+status);
                    byte[] output;
                    while((output=LocalAudioBridge.receive(h))!=null) {
                        if(received>=pts.length || LocalAudioBridge.timestamp(h)!=pts[received])
                            throw new AssertionError("Unexpected segment PTS at "+received+": "+LocalAudioBridge.timestamp(h));
                        if(output.length!=(ac3?2560:1536*2*2))
                            throw new AssertionError("Unexpected segment access unit size");
                        received++;
                    }
                }
                if(received!=pts.length) throw new AssertionError("Lost discontinuity frames: "+received);
                System.out.println("PASS "+(ac3?"AC3":"PCM")+" forward/backward PTS and missing timestamps");
            } finally { LocalAudioBridge.destroy(h); }
        }
    }

    public static void main(String[] args) throws Exception {
        if(args.length==5 && args[0].equals("--rate-switch")) { rateSwitch(args); return; }
        if (!LocalAudioBridge.AVAILABLE || !LocalAudioBridge.canDecode("eac3") || !LocalAudioBridge.canEncodeAc3())
            throw new AssertionError("Bundled decoder/encoder unavailable");
        if(LocalAudioBridge.canDecode("ambient-invalid-codec") || LocalAudioBridge.canDecode(null) ||
            LocalAudioBridge.create("eac3",new byte[0],8,true)!=0 ||
            LocalAudioBridge.create("eac3",new byte[0],3,false)!=0)
            throw new AssertionError("Invalid native capabilities accepted");
        byte[] input=Files.readAllBytes(Paths.get(args[0]));
        String codec=args.length>1?"truehd":"eac3";
        if(codec.equals("eac3")) discontinuities(input);
        int[] sizes=args.length>1?Files.readAllLines(Paths.get(args[1])).stream().filter(line -> !line.isEmpty()).mapToInt(Integer::parseInt).toArray():new int[]{2560,2560,2560,2560,2560,2560,2560,2560,2560,2560};
        for (boolean ac3 : new boolean[]{true,false,true}) {
            long h=LocalAudioBridge.create(codec,new byte[0],ac3?6:2,ac3);
            if(h==0) throw new AssertionError("Create failed");
            int frames=0, bytes=0; long previous=Long.MIN_VALUE;
            try {
                int offset=0;
                for(int i=0;i<=sizes.length;i++) {
                    ByteBuffer buffer=null;
                    if(i<sizes.length) { buffer=ByteBuffer.allocateDirect(sizes[i]); buffer.put(input,offset,sizes[i]).flip(); offset+=sizes[i]; }
                    int status=LocalAudioBridge.send(h,buffer,i<sizes.length?sizes[i]:0,5000000L+i*(codec.equals("truehd")?40L:1536L)*1000000/48000);
                    if(status<0) throw new AssertionError("Decode failed: "+status);
                    byte[] output;
                    while((output=LocalAudioBridge.receive(h))!=null) {
                        long pts=LocalAudioBridge.timestamp(h);
                        if(pts<5000000 || pts<=previous) throw new AssertionError("Bad timestamp: "+pts);
                        previous=pts;
                        if(ac3 && (output.length!=2560 || output[0]!=11 || output[1]!=119)) throw new AssertionError("Invalid AC3 access unit");
                        frames++; bytes+=output.length;
                    }
                }
                if(ac3 && frames!=10) throw new AssertionError("Lost AC3 frames: "+frames);
                if(!ac3 && bytes!=10*1536*2*2) throw new AssertionError("Lost PCM samples: "+bytes);
                System.out.println("PASS "+codec+" -> "+(ac3?"AC3 5.1":"PCM stereo")+" frames="+frames+" bytes="+bytes);
            } finally { LocalAudioBridge.destroy(h); }
        }
    }
}
