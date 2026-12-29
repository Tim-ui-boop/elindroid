package com.winlator.alsaserver;  // Modified by D2Android (changes 2026-10-09 to 2026-11-16).

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.SystemClock;

import com.winlator.core.KeyValueSet;
import com.winlator.sysvshm.SysVSharedMemory;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class ALSAClient {
    public static final boolean USE_SHARED_MEMORY = true;
    public static final byte BUFFER_OFFSET = 4;
    public enum DataType {
        U8(1), S16LE(2), S16BE(2), FLOATLE(4), FLOATBE(4);
        public final byte byteCount;

        DataType(int byteCount) {
            this.byteCount = (byte)byteCount;
        }
    }
    private DataType dataType = DataType.U8;
    private AudioTrack audioTrack = null;
    private byte channels = 2;
    private int sampleRate = 0;
    private int position;
    private int bufferSize;
    private byte frameBytes;
    private short previousUnderrunCount = 0;
    private int bufferCapacity;
    private ByteBuffer sharedBuffer;
    private ByteBuffer auxBuffer;
    protected final Options options;
    private static int framesPerBuffer = ALSABufferSize.DEFAULT_BURST;
    private final ALSAMute.Track muteTrack = new ALSAMute.Track();
    private final ALSATrackCheck trackCheck = new ALSATrackCheck();
    private boolean deviceNoted;
    private long deviceTriedAt = Long.MIN_VALUE / 2;

    // Session-wide diagnostics read by GuestScreen's heartbeat.
    public static volatile int writeErrors;
    public static volatile int lastWriteError;
    public static volatile int maxAbsSample;
    public static volatile int lastChunkPeak;
    public static volatile int lastPlayState;
    public static volatile int lastUnderrunCount;
    public static volatile long lastWriteMs;
    public static volatile int stopCalls;
    public static volatile int pauseCalls;
    public static volatile int drainCalls;
    public static volatile int releaseCalls;
    private static volatile int loggedWriteErrors;

    public static void resetStats() {
        writeErrors = 0;
        lastWriteError = 0;
        maxAbsSample = 0;
        lastChunkPeak = 0;
        lastPlayState = 0;
        lastUnderrunCount = 0;
        lastWriteMs = 0;
        stopCalls = 0;
        pauseCalls = 0;
        drainCalls = 0;
        releaseCalls = 0;
        loggedWriteErrors = 0;
    }

    public static class Options {
        public short latencyMillis = 16;
        public byte performanceMode = AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
        public float volume = 1.0f;

        public static Options fromKeyValueSet(KeyValueSet config) {
            if (config == null || config.isEmpty()) return new Options();
            Options options = new Options();
            switch (config.get("performanceMode")) {
                case "0" :
                    options.performanceMode = AudioTrack.PERFORMANCE_MODE_NONE;
                    break;
                case "1" :
                    options.performanceMode = AudioTrack.PERFORMANCE_MODE_LOW_LATENCY;
                    break;
                case "2" :
                    options.performanceMode = AudioTrack.PERFORMANCE_MODE_POWER_SAVING;
                    break;
            }

            options.volume = config.getFloat("volume", 1.0f);
            options.latencyMillis = (short)config.getInt("latencyMillis", 16);
            return options;
        }
    }

    public ALSAClient(Options options) {
        this.options = options;
    }

    public void release() {
        if (sharedBuffer != null) {
            SysVSharedMemory.unmapSHMSegment(sharedBuffer, sharedBuffer.capacity());
            sharedBuffer = null;
        }

        if (audioTrack != null) {
            releaseCalls++;
            int ps = -1, ur = -1;
            try {
                ps = audioTrack.getPlayState();
                ur = audioTrack.getUnderrunCount();
            }
            catch (Exception ignored) {}
            long lastW = lastWriteMs;
            String age = lastW > 0 ? ((System.currentTimeMillis() - lastW) + "ms") : "never";
            com.winlator.d2.D2Trace.log("audio: release (#" + releaseCalls + ") ps=" + ps + " ur=" + ur + " lastW=" + age);
            audioTrack.pause();
            audioTrack.flush();
            audioTrack.release();
            audioTrack = null;
        }
    }

    public static int getPCMEncoding(DataType dataType) {
        switch (dataType) {
            case U8:
                return AudioFormat.ENCODING_PCM_8BIT;
            case S16LE:
            case S16BE:
                return AudioFormat.ENCODING_PCM_16BIT;
            case FLOATLE:
            case FLOATBE:
                return AudioFormat.ENCODING_PCM_FLOAT;
            default:
                return AudioFormat.ENCODING_DEFAULT;
        }
    }

    public static int getChannelConfig(int channels) {
        return channels <= 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
    }

    public void prepare() {
        position = 0;
        previousUnderrunCount = 0;
        frameBytes = (byte)(channels * dataType.byteCount);
        release();

        if (!isValidBufferSize()) {
            com.winlator.d2.D2Trace.log("audio: prepare invalid buffer ch=" + channels + " fmt=" + dataType + " rate=" + sampleRate + " buf=" + bufferSize + " frameBytes=" + frameBytes);
            return;
        }

        try {
            audioTrack = buildTrack();
        }
        catch (Throwable e) {
            com.winlator.d2.D2Trace.log("audio: buildTrack FAILED " + e + " ch=" + channels + " fmt=" + dataType + " rate=" + sampleRate + " bufBytes=" + getBufferSizeInBytes());
            audioTrack = null;
            return;
        }
        int state = audioTrack.getState();
        com.winlator.d2.D2Trace.log("audio: prepare ch=" + channels + " fmt=" + dataType + " rate=" + sampleRate
            + " buf=" + bufferSize + " bytes=" + getBufferSizeInBytes()
            + " perf=" + options.performanceMode + " lat=" + options.latencyMillis
            + " state=" + state + " cap=" + audioTrack.getBufferCapacityInFrames());
        com.winlator.d2.D2Telemetry.audioTrack(state == AudioTrack.STATE_INITIALIZED);
        if (state != AudioTrack.STATE_INITIALIZED) {
            audioTrack.release();
            audioTrack = null;
            return;
        }
        startTrack(true);
    }


    private AudioTrack buildTrack() {
        int encoding = getPCMEncoding(dataType);
        int channelMask = getChannelConfig(channels);
        AudioFormat format = new AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build();

        AudioAttributes attrs = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build();

        int minBytes = AudioTrack.getMinBufferSize(sampleRate, channelMask, encoding);
        int bufBytes = getBufferSizeInBytes();
        if (minBytes > bufBytes) {
            com.winlator.d2.D2Trace.log("audio: raising track bufBytes " + bufBytes + " -> minBytes " + minBytes);
            bufBytes = minBytes;
        }

        return new AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setPerformanceMode(options.performanceMode)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufBytes)
            .build();
    }


    private void startTrack(boolean play) {
        trackCheck.remade();
        deviceNoted = false;
        bufferCapacity = audioTrack.getBufferCapacityInFrames();

        float volume = muteTrack.prepared(options.volume);
        if (volume != 1.0f) audioTrack.setVolume(volume);
        if (play) audioTrack.play();
        lastPlayState = audioTrack.getPlayState();
    }





    private boolean remakeTrack(String reason) {
        AudioTrack old = audioTrack;
        boolean playing;
        try {
            playing = old.getPlayState() == AudioTrack.PLAYSTATE_PLAYING;
        }
        catch (Exception e) {
            playing = true;
        }
        AudioTrack fresh = null;
        try {
            fresh = buildTrack();
        }
        catch (Exception e) {

        }
        if (fresh == null || fresh.getState() != AudioTrack.STATE_INITIALIZED) {
            if (fresh != null) fresh.release();
            com.winlator.d2.D2Trace.log("audio: track remake failed (" + reason + ")");
            return false;
        }
        try {
            old.pause();
            old.flush();
        }
        catch (Exception e) {

        }
        old.release();
        audioTrack = fresh;
        previousUnderrunCount = 0;
        startTrack(playing);
        com.winlator.d2.D2Telemetry.audioTrack(true);
        com.winlator.d2.D2Trace.log("audio: track remade (" + reason + "), buffer " + bufferSize + "/" + bufferCapacity
            + " frames, rate " + sampleRate + ", " + (playing ? "playing" : "not playing"));
        return true;
    }

    public void start() {
        if (audioTrack != null && audioTrack.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) {
            audioTrack.play();
            lastPlayState = audioTrack.getPlayState();
            com.winlator.d2.D2Trace.log("audio: start ps=" + lastPlayState);
        }
    }

    public void stop() {
        stopCalls++;
        if (stopCalls <= 10) com.winlator.d2.D2Trace.log("audio: stop (#" + stopCalls + ")");
        if (audioTrack != null) {
            audioTrack.stop();
            audioTrack.flush();
            lastPlayState = audioTrack.getPlayState();
        }
    }

    public void pause() {
        pauseCalls++;
        if (pauseCalls <= 10) com.winlator.d2.D2Trace.log("audio: pause (#" + pauseCalls + ")");
        if (audioTrack != null) {
            audioTrack.pause();
            lastPlayState = audioTrack.getPlayState();
        }
    }

    public void drain() {
        drainCalls++;
        if (drainCalls <= 10) com.winlator.d2.D2Trace.log("audio: drain (#" + drainCalls + ")");
        if (audioTrack != null) audioTrack.flush();
    }

    public void writeDataToTrack(ByteBuffer data) {
        if (dataType == DataType.S16LE || dataType == DataType.FLOATLE) {
            data.order(ByteOrder.LITTLE_ENDIAN);
        }
        else if (dataType == DataType.S16BE || dataType == DataType.FLOATBE) {
            data.order(ByteOrder.BIG_ENDIAN);
        }

        if (audioTrack != null) {
            data.position(0);
            if (data.remaining() == 0) return;

            int peak = measurePeak(data);
            lastChunkPeak = peak;
            if (peak > maxAbsSample) maxAbsSample = peak;

            float volume = muteTrack.beforeWrite(options.volume);
            if (volume >= 0f) audioTrack.setVolume(volume);

            if (volume == 0f) trackCheck.device(routedDeviceId());
            if (muteTrack.takeResume()) checkAfterResume();

            int error = writeAll(data);
            if (error < 0) {
                writeErrors++;
                lastWriteError = error;
                if (loggedWriteErrors < 10) {
                    loggedWriteErrors++;
                    int ps = -1;
                    try { ps = audioTrack.getPlayState(); } catch (Exception ignored) {}
                    com.winlator.d2.D2Trace.log("audio: write error " + error + " rem=" + data.remaining()
                        + " ps=" + ps + " (#" + writeErrors + ")");
                }
                if (trackCheck.writeFailed(error, data.remaining(), SystemClock.uptimeMillis())
                        && remakeTrack("write error " + error)) {
                    int again = writeAll(data);
                    if (again < 0) {
                        writeErrors++;
                        lastWriteError = again;
                        trackCheck.writeFailed(again, data.remaining(), SystemClock.uptimeMillis());
                    }
                }
            }
            else if (!deviceNoted) noteDevice();

            lastWriteMs = System.currentTimeMillis();
            if (audioTrack != null) {
                try {
                    lastPlayState = audioTrack.getPlayState();
                    lastUnderrunCount = audioTrack.getUnderrunCount();
                }
                catch (Exception ignored) {}
            }

            position += data.limit();
            if (frameBytes > 0) ALSAMute.written(data.limit() / frameBytes, sampleRate);
            data.rewind();
        }
    }

    private int measurePeak(ByteBuffer data) {
        int lim = data.limit();
        int peak = 0;
        if (dataType == DataType.S16LE || dataType == DataType.S16BE) {
            for (int i = 0; i + 1 < lim; i += 2) {
                int s = data.getShort(i);
                int a = s < 0 ? -s : s;
                if (a > peak) peak = a;
            }
        }
        else if (dataType == DataType.FLOATLE || dataType == DataType.FLOATBE) {
            for (int i = 0; i + 3 < lim; i += 4) {
                float f = Math.abs(data.getFloat(i));
                if (!Float.isNaN(f)) {
                    int a = (int)Math.min(32767f, f * 32767f);
                    if (a > peak) peak = a;
                }
            }
        }
        else if (dataType == DataType.U8) {
            for (int i = 0; i < lim; i++) {
                int a = Math.abs((data.get(i) & 0xFF) - 128) * 256;
                if (a > peak) peak = a;
            }
        }
        return peak;
    }

    private int writeAll(ByteBuffer data) {
        int bytesWritten;
        int zeroWrites = 0;
        if (data.remaining() == 0) return 0;
        do {
            try {
                bytesWritten = audioTrack.write(data, data.remaining(), AudioTrack.WRITE_BLOCKING);
                if (bytesWritten < 0) return bytesWritten;
                if (bytesWritten == 0) {
                    if (++zeroWrites >= 2) return AudioTrack.ERROR_INVALID_OPERATION;
                }
                else {
                    zeroWrites = 0;
                }
                increaseBufferSizeIfUnderrunOccurs();
            }
            catch (Exception e) {
                if (loggedWriteErrors < 10) {
                    loggedWriteErrors++;
                    com.winlator.d2.D2Trace.log("audio: write exception " + e);
                }
                return AudioTrack.ERROR;
            }
        }
        while (data.position() != data.limit());
        return 0;
    }






    private void noteDevice() {
        long now = SystemClock.uptimeMillis();
        if (now - deviceTriedAt < 1000) return;
        deviceTriedAt = now;
        int id = routedDeviceId();
        if (id == 0) return;
        deviceNoted = true;
        trackCheck.device(id);
    }


    private int routedDeviceId() {
        try {
            AudioDeviceInfo device = audioTrack.getRoutedDevice();
            return device != null ? device.getId() : 0;
        }
        catch (Exception e) {
            return 0;
        }
    }






    private void checkAfterResume() {
        int state, playState, underruns, size, capacity, rate, deviceType = 0, deviceId = 0, outputRate;
        try {
            state = audioTrack.getState();
            playState = audioTrack.getPlayState();
            underruns = audioTrack.getUnderrunCount();
            size = audioTrack.getBufferSizeInFrames();
            capacity = audioTrack.getBufferCapacityInFrames();
            rate = audioTrack.getPlaybackRate();
            AudioDeviceInfo device = audioTrack.getRoutedDevice();
            if (device != null) {
                deviceId = device.getId();
                deviceType = device.getType();
            }
            outputRate = AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC);
        }
        catch (Exception e) {
            com.winlator.d2.D2Trace.log("audio: after resume: track check failed (" + e + ")");
            return;
        }
        int before = trackCheck.deviceId();
        String reason = trackCheck.afterResume(state == AudioTrack.STATE_INITIALIZED, deviceId);
        com.winlator.d2.D2Trace.log("audio: after resume: track state " + state + ", play state " + playState
            + ", device " + deviceId + " type " + deviceType + " (before " + before + "), underruns " + underruns
            + ", buffer " + size + "/" + capacity + " frames, rate " + rate + "/" + sampleRate + " (output " + outputRate
            + "), failed writes " + trackCheck.takeErrors() + (reason != null ? ", remaking: " + reason : ", kept"));
        if (reason != null) remakeTrack(reason);
    }

    private void increaseBufferSizeIfUnderrunOccurs() {
        int underrunCount = audioTrack.getUnderrunCount();
        if (underrunCount > previousUnderrunCount && bufferSize < bufferCapacity) {
            previousUnderrunCount = (short)underrunCount;
            bufferSize = Math.min(bufferCapacity, bufferSize + framesPerBuffer);
            audioTrack.setBufferSizeInFrames(bufferSize);
        }
    }

    public int pointer() {
        return audioTrack != null ? position / frameBytes : 0;
    }

    public void setDataType(DataType dataType) {
        this.dataType = dataType;
    }

    public void setChannels(int channels) {
        this.channels = (byte)channels;
    }

    public void setSampleRate(int sampleRate) {
        this.sampleRate = sampleRate;
    }

    public void setBufferSize(int bufferSize) {
        this.bufferSize = bufferSize;
    }

    public ByteBuffer getSharedBuffer() {
        return sharedBuffer;
    }

    public void setSharedBuffer(ByteBuffer sharedBuffer) {
        if (sharedBuffer != null) {
            auxBuffer = ByteBuffer.allocateDirect(getBufferSizeInBytes()).order(ByteOrder.LITTLE_ENDIAN);
            this.sharedBuffer = sharedBuffer.order(ByteOrder.LITTLE_ENDIAN);
        }
        else {
            auxBuffer = null;
            this.sharedBuffer = null;
        }
    }

    public ByteBuffer getAuxBuffer() {
        return auxBuffer;
    }

    public DataType getDataType() {
        return dataType;
    }

    public byte getChannels() {
        return channels;
    }

    public int getSampleRate() {
        return sampleRate;
    }

    public int getBufferSize() {
        return bufferSize;
    }

    public int getBufferSizeInBytes() {
        return bufferSize * frameBytes;
    }

    public static int bufferSizeToLatencyMillis(int bufferSizeInBytes, int channels, DataType dataType, int sampleRate) {
        byte frameBytes = (byte)(channels * dataType.byteCount);
        float bufferSize = (float)bufferSizeInBytes / frameBytes;
        return (int)((bufferSize / sampleRate) * 1000);
    }

    public static int latencyMillisToBufferSize(int latencyMillis, int channels, DataType dataType, int sampleRate) {
        byte frameBytes = (byte)(channels * dataType.byteCount);


        int bufferSize = ALSABufferSize.frames(latencyMillis, sampleRate, framesPerBuffer, frameBytes);
        return bufferSize * frameBytes;
    }

    private boolean isValidBufferSize() {



        return frameBytes > 0 && bufferSize > 0;
    }

    public static void assignFramesPerBuffer(Context context) {
        try {
            AudioManager am = (AudioManager)context.getSystemService(Context.AUDIO_SERVICE);


            framesPerBuffer = ALSABufferSize.burstFrames(am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER));
        }
        catch (Exception e) {
            framesPerBuffer = ALSABufferSize.DEFAULT_BURST;
        }
    }
}