package com.retrocamera.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.media.MediaMuxer;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Encoded samples are kept on disk, divided at video keyframes. No video is published until save(). */
final class RollingSamples {
    static final int VIDEO = 0, AUDIO = 1;
    private static String lastBase;
    private static int sameSecondCount;
    private static final class Sample {
        int track, flags, size;
        long ptsUs, offset;
        Sample(int track, MediaCodec.BufferInfo info, long offset) {
            this.track = track; this.flags = info.flags; this.size = info.size;
            this.ptsUs = info.presentationTimeUs; this.offset = offset;
        }
    }
    private static final class Chunk {
        File file;
        RandomAccessFile writer;
        long firstVideoUs;
        List<Sample> samples = new ArrayList<>();
    }

    private final Context context;
    private final File directory;
    private final long lookbackUs;
    private final int orientationDegrees;
    private final List<Chunk> chunks = new ArrayList<>();
    private Chunk current;
    private MediaFormat videoFormat, audioFormat;
    private long latestVideoUs = -1, triggerUs = -1;
    private int serial;
    private long prunedSegments;
    private boolean closed;

    RollingSamples(Context context, int lookbackSeconds, int orientationDegrees) {
        this.context = context.getApplicationContext();
        this.lookbackUs = lookbackSeconds * 1_000_000L;
        this.orientationDegrees = orientationDegrees;
        // A process kill can leave unpublished segments behind. A new capture is only
        // started after the previous capture has finished, so old directories are stale.
        File[] stale = context.getCacheDir().listFiles((parent, name) -> name.startsWith("capture_") && new File(parent,name).isDirectory());
        if (stale != null) for (File old : stale) {
            File[] children = old.listFiles();
            if (children != null) for (File child : children) if (!child.delete()) RcLog.w("buffer", "stale file removal failed " + child);
            if (!old.delete()) RcLog.w("buffer", "stale directory removal failed " + old);
            else RcLog.i("buffer", "removed stale capture " + old.getName());
        }
        this.directory = new File(context.getCacheDir(), "capture_" + System.currentTimeMillis());
        if (!directory.mkdirs()) throw new IllegalStateException("Cannot create capture cache " + directory);
        RcLog.i("buffer", "created lookback=" + lookbackSeconds + "s dir=" + directory);
    }

    synchronized void format(int track, MediaFormat format) {
        if (track == VIDEO) videoFormat = format; else audioFormat = format;
        RcLog.i("encoder", "track=" + track + " format=" + format);
    }

    synchronized void add(int track, ByteBuffer data, MediaCodec.BufferInfo info) throws Exception {
        if (closed || info.size <= 0) return;
        boolean keyframe = track == VIDEO && (info.flags & MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0;
        if (track == VIDEO && (current == null || keyframe && current.firstVideoUs + 750_000L <= info.presentationTimeUs)) {
            if (current != null) current.writer.close();
            Chunk chunk = new Chunk();
            chunk.firstVideoUs = info.presentationTimeUs;
            chunk.file = new File(directory, String.format(Locale.US, "%05d.bin", serial++));
            chunk.writer = new RandomAccessFile(chunk.file, "rw");
            chunks.add(chunk);
            current = chunk;
            prune();
        }
        if (current == null) return; // no audio before the first independently decodable video frame
        long offset = current.writer.length();
        current.writer.seek(offset);
        ByteBuffer copy = data.duplicate();
        copy.position(info.offset);
        copy.limit(info.offset + info.size);
        byte[] bytes = new byte[info.size];
        copy.get(bytes);
        current.writer.write(bytes);
        current.samples.add(new Sample(track, info, offset));
        if (track == VIDEO) latestVideoUs = info.presentationTimeUs;
    }

    private void prune() {
        if (triggerUs >= 0) return;
        // Keep a full lookback plus a keyframe-alignment allowance.
        long boundary = latestVideoUs - lookbackUs - 2_000_000L;
        while (chunks.size() > 2 && chunks.get(1).firstVideoUs < boundary) {
            Chunk old = chunks.remove(0);
            if (!old.file.delete()) RcLog.w("buffer", "could not remove " + old.file);
            prunedSegments++;
            if (prunedSegments % 10 == 0) {
                long retainedBytes = 0;
                for (Chunk chunk : chunks) retainedBytes += chunk.file.length();
                RcLog.i("buffer", "pruned=" + prunedSegments + " chunks=" + chunks.size() + " retainedBytes=" + retainedBytes + " cachedUs=" + cachedDurationUs());
            }
        }
    }

    synchronized void trigger(long clickUs) {
        long deltaUs = clickUs - latestVideoUs;
        triggerUs = latestVideoUs >= 0 && Math.abs(deltaUs) < 2_000_000L ? Math.max(clickUs, latestVideoUs) : latestVideoUs;
        RcLog.i("trigger", "clickUs=" + clickUs + " latestVideoUs=" + latestVideoUs + " deltaUs=" + deltaUs + " chosenUs=" + triggerUs + " lookbackUs=" + lookbackUs + " chunks=" + chunks.size());
    }

    synchronized long cachedDurationUs() {
        return chunks.isEmpty() ? 0 : Math.max(0, latestVideoUs - chunks.get(0).firstVideoUs);
    }

    synchronized Uri save() throws Exception {
        closed = true;
        if (current != null) current.writer.close();
        if (videoFormat == null || chunks.isEmpty()) throw new IllegalStateException("No decodable video samples");
        long cutoff = Math.max(0, triggerUs - lookbackUs);
        int first = 0;
        for (int i = 0; i < chunks.size(); i++) {
            if (chunks.get(i).firstVideoUs <= cutoff) first = i;
            else break;
        }
        long startUs = chunks.get(first).firstVideoUs;
        RcLog.i("mux", "start firstChunk=" + first + " startUs=" + startUs + " requestedCutoffUs=" + cutoff + " latestUs=" + latestVideoUs);
        boolean alignedAudio = false;
        for (int i = first; i < chunks.size() && !alignedAudio; i++) {
            for (Sample sample : chunks.get(i).samples) {
                if (sample.track == AUDIO && sample.ptsUs >= startUs && sample.ptsUs <= latestVideoUs + 2_000_000L) {
                    alignedAudio = true;
                    break;
                }
            }
        }
        if (audioFormat != null && !alignedAudio) RcLog.w("mux", "dropping misaligned audio track; video remains playable");
        File temp = new File(directory, "output.mp4");
        MediaMuxer muxer = new MediaMuxer(temp.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
        muxer.setOrientationHint(orientationDegrees);
        boolean started = false;
        try {
            int videoTrack = muxer.addTrack(videoFormat);
            int audioTrack = audioFormat == null || !alignedAudio ? -1 : muxer.addTrack(audioFormat);
            muxer.start(); started = true;
            long lastVideo = -1, lastAudio = -1;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            for (int i = first; i < chunks.size(); i++) {
                Chunk chunk = chunks.get(i);
                try (RandomAccessFile file = new RandomAccessFile(chunk.file, "r")) {
                    for (Sample sample : chunk.samples) {
                        if (sample.ptsUs < startUs || sample.track == AUDIO && (audioTrack < 0 || sample.ptsUs > latestVideoUs + 2_000_000L)) continue;
                        long pts = sample.ptsUs - startUs;
                        if (sample.track == VIDEO && pts <= lastVideo || sample.track == AUDIO && pts <= lastAudio) continue;
                        byte[] bytes = new byte[sample.size];
                        file.seek(sample.offset);
                        file.readFully(bytes);
                        info.set(0, bytes.length, pts, sample.flags);
                        muxer.writeSampleData(sample.track == VIDEO ? videoTrack : audioTrack, ByteBuffer.wrap(bytes), info);
                        if (sample.track == VIDEO) lastVideo = pts; else lastAudio = pts;
                    }
                }
            }
            RcLog.i("mux", "completed videoDurationUs=" + lastVideo + " audioDurationUs=" + lastAudio + " bytes=" + temp.length());
        } finally {
            try { if (started) muxer.stop(); } finally { muxer.release(); }
        }
        if (temp.length() < 1024) throw new IllegalStateException("Muxed MP4 is empty");
        String base = "RetroCamera_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date());
        String filename;
        synchronized (RollingSamples.class) {
            sameSecondCount = base.equals(lastBase) ? sameSecondCount + 1 : 0;
            lastBase = base;
            filename = base + (sameSecondCount==0 ? "" : "_" + sameSecondCount) + ".mp4";
        }
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Video.Media.DISPLAY_NAME, filename);
        values.put(MediaStore.Video.Media.MIME_TYPE, "video/mp4");
        values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RetroCamera");
        values.put(MediaStore.Video.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IllegalStateException("MediaStore insert failed");
        try {
            try (java.io.InputStream in = new java.io.FileInputStream(temp);
                 java.io.OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("MediaStore output unavailable");
                byte[] bytes = new byte[65536]; int count;
                while ((count = in.read(bytes)) != -1) out.write(bytes, 0, count);
            }
            ContentValues ready = new ContentValues(); ready.put(MediaStore.Video.Media.IS_PENDING, 0);
            if (resolver.update(uri, ready, null, null) != 1) throw new IllegalStateException("MediaStore publish failed");
        } catch (Exception error) {
            resolver.delete(uri, null, null);
            throw error;
        }
        RcLog.i("storage", "published " + uri + " bytes=" + temp.length());
        discard();
        return uri;
    }

    synchronized void discard() {
        closed = true;
        try { if (current != null && current.writer != null) current.writer.close(); } catch (Exception ignored) {}
        File[] files = directory.listFiles();
        if (files != null) for (File file : files) if (!file.delete()) RcLog.w("buffer", "delete failed " + file);
        if (!directory.delete()) RcLog.w("buffer", "directory delete failed " + directory);
        chunks.clear(); current = null;
    }
}
