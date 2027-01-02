import android.media.MediaCodec;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.TreeSet;

/**
 * The box/emulator benchmark (scripts/tv-emulator/README.md). Runs from adb shell with app_process,
 * so nothing shows on the TV and no app is installed:
 *   app_process -cp /data/local/tmp/bench.dex / Bench cpu|codecs|dolbyvision|decode|audio <file> [frames]
 * Prints "key value" lines; the scripts compare a box's lines with the emulator's.
 */
public class Bench {
    public static void main(String[] args) throws Exception {
        switch (args.length == 0 ? "cpu" : args[0]) {
            case "cpu" -> cpu();
            case "codecs" -> codecs();
            case "dolbyvision" -> dolbyVision();
            case "decode" -> decode(args[1], args.length > 2 ? Integer.parseInt(args[2]) : 300, "video/", "decode");
            // The sound track (antenna channels: AC-3, which the emulators can't decode at all).
            case "audio" -> decode(args[1], args.length > 2 ? Integer.parseInt(args[2]) : 100_000, "audio/", "audio");
            default -> System.out.println("usage: Bench cpu|codecs|dolbyvision|decode|audio <file> [frames]");
        }
    }

    // ---- processor and memory: each test's best of 5 runs, in ms (the first warms the JIT) ----

    static void cpu() throws Exception {
        report("hash", Bench::hash);
        report("alloc", Bench::alloc);
        report("strings", Bench::strings);
        report("float", Bench::matrix);
        report("memcopy", Bench::memcopy);
        // All four cores at once: what a box does while it decodes, draws and loads a guide together.
        report("hash4", () -> {
            Thread[] t = new Thread[4];
            for (int i = 0; i < 4; i++) { t[i] = new Thread(Bench::hash); t[i].start(); }
            for (Thread x : t) x.join();
        });
    }

    interface Work { void run() throws Exception; }

    static volatile long sink;

    static void report(String name, Work w) throws Exception {
        long best = Long.MAX_VALUE;
        for (int i = 0; i < 5; i++) {
            long t0 = System.nanoTime();
            w.run();
            best = Math.min(best, System.nanoTime() - t0);
        }
        System.out.println("cpu_" + name + "_ms " + best / 1_000_000);
    }

    static void hash() {
        long h = 1469598103934665603L;
        for (int i = 0; i < 20_000_000; i++) { h ^= i; h *= 1099511628211L; h ^= h >>> 29; }
        sink += h;
    }

    static void alloc() {
        List<int[]> keep = new ArrayList<>();
        for (int i = 0; i < 1_000_000; i++) {
            keep.add(new int[8]);
            if (keep.size() > 10_000) keep.clear();
        }
        sink += keep.size();
    }

    static void strings() {
        HashMap<String, Integer> m = new HashMap<>();
        for (int i = 0; i < 100_000; i++) {
            String line = "{\"ch\":\"" + i % 97 + "." + i % 7 + "\",\"start\":" + (i * 1800) + ",\"title\":\"Show " + i + "\"}";
            String[] parts = line.substring(1, line.length() - 1).split(",");
            for (String p : parts) {
                int c = p.indexOf(':');
                m.merge(p.substring(1, c - 1), p.length(), Integer::sum);
            }
        }
        sink += m.size();
    }

    static void matrix() {
        int n = 240;
        double[] a = new double[n * n], b = new double[n * n], c = new double[n * n];
        for (int i = 0; i < n * n; i++) { a[i] = i % 13; b[i] = i % 7; }
        for (int i = 0; i < n; i++)
            for (int k = 0; k < n; k++) {
                double x = a[i * n + k];
                for (int j = 0; j < n; j++) c[i * n + j] += x * b[k * n + j];
            }
        sink += (long) c[n + 1];
    }

    static void memcopy() {
        byte[] src = new byte[8 << 20], dst = new byte[8 << 20];
        for (int i = 0; i < 100; i++) System.arraycopy(src, 0, dst, 0, src.length);
        sink += dst[5];
    }

    // ---- video decoders: what the device has, hardware or software, and how fast it says it is ----

    static void codecs() {
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()) {
            if (info.isEncoder()) continue;
            for (String type : info.getSupportedTypes()) {
                if (!type.startsWith("video/")) continue;
                MediaCodecInfo.CodecCapabilities caps = info.getCapabilitiesForType(type);
                MediaCodecInfo.VideoCapabilities v = caps.getVideoCapabilities();
                String fps1080 = "-";
                try {
                    if (v.isSizeSupported(1920, 1080)) fps1080 = String.valueOf(v.getAchievableFrameRatesFor(1920, 1080));
                } catch (Exception ignored) { }
                System.out.println("codec " + type + " " + info.getName()
                    + " hw=" + info.isHardwareAccelerated() + " sw=" + info.isSoftwareOnly()
                    + " max=" + v.getSupportedWidths().getUpper() + "x" + v.getSupportedHeights().getUpper()
                    + " instances=" + caps.getMaxSupportedInstances()
                    + " fps1080=" + fps1080.replace(" ", ""));
            }
        }
    }

    // ---- the Dolby Vision decoders and the profiles each lists (avcheck.sh: a disc's is profile 7) ----
    // A profile's constant is one bit, 1 << its number (CodecProfileLevel.DolbyVisionProfileDvheDtb = 0x80: 7).

    static void dolbyVision() {
        boolean any = false;
        for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.ALL_CODECS).getCodecInfos()) {
            if (info.isEncoder()) continue;
            for (String type : info.getSupportedTypes()) {
                if (!type.equalsIgnoreCase("video/dolby-vision")) continue;
                TreeSet<Integer> profiles = new TreeSet<>();
                for (MediaCodecInfo.CodecProfileLevel pl : info.getCapabilitiesForType(type).profileLevels) {
                    profiles.add(Integer.numberOfTrailingZeros(pl.profile));
                }
                System.out.println("dolby_vision_decoder " + info.getName() + " hw=" + info.isHardwareAccelerated()
                    + " profiles=" + profiles.toString().replaceAll("[\\[\\] ]", ""));
                any = true;
            }
        }
        if (!any) System.out.println("dolby_vision_decoder none");
    }

    // ---- decoding a real clip (an antenna recording) with the device's own first-choice decoder ----
    // Its video track ("decode_*" lines) or its sound track ("audio_*"); realtime_x is how many times
    // faster than playing speed it decodes (1 or more keeps up).

    static void decode(String path, int maxFrames, String kind, String p) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(path);
        int track = -1;
        MediaFormat format = null;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            MediaFormat f = ex.getTrackFormat(i);
            if (f.getString(MediaFormat.KEY_MIME).startsWith(kind)) { track = i; format = f; break; }
        }
        if (track < 0) { System.out.println(p + "_error no_track " + kind); return; }
        ex.selectTrack(track);
        String mime = format.getString(MediaFormat.KEY_MIME);
        String name = new MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(format);
        if (name == null) { System.out.println(p + "_error no_decoder " + mime); return; }
        System.out.println(p + "_codec " + mime + " " + name);
        long t0 = System.nanoTime();
        MediaCodec codec = MediaCodec.createByCodecName(name);
        codec.configure(format, null, null, 0); // no surface: decoded frames come back as buffers
        codec.start();
        long started = System.nanoTime();
        MediaCodec.BufferInfo bi = new MediaCodec.BufferInfo();
        boolean inputDone = false;
        int frames = 0;
        long first = -1, firstPts = -1, lastPts = -1;
        while (frames < maxFrames) {
            if (!inputDone) {
                int in = codec.dequeueInputBuffer(10_000);
                if (in >= 0) {
                    ByteBuffer buf = codec.getInputBuffer(in);
                    int n = ex.readSampleData(buf, 0);
                    if (n < 0) { codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true; }
                    else { codec.queueInputBuffer(in, 0, n, ex.getSampleTime(), 0); ex.advance(); }
                }
            }
            int out = codec.dequeueOutputBuffer(bi, 10_000);
            if (out >= 0) {
                if (bi.size > 0 || (bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) == 0) {
                    if (first < 0) first = System.nanoTime();
                    if (firstPts < 0) firstPts = bi.presentationTimeUs;
                    lastPts = bi.presentationTimeUs;
                    frames++;
                }
                codec.releaseOutputBuffer(out, false);
                if ((bi.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break;
            }
        }
        long end = System.nanoTime();
        codec.stop();
        codec.release();
        long wallUs = Math.max(1, (end - started) / 1000);
        System.out.println(p + "_open_ms " + (started - t0) / 1_000_000);
        System.out.println(p + "_first_frame_ms " + (first < 0 ? -1 : (first - started) / 1_000_000));
        System.out.println(p + "_frames " + frames);
        if (kind.equals("video/")) System.out.println(p + "_fps " + (frames * 1_000_000L / wallUs));
        System.out.println(p + "_realtime_x " + Math.max(0, lastPts - firstPts) / wallUs);
    }
}
