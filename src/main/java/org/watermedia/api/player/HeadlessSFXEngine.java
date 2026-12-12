package org.watermedia.api.player;

import org.watermedia.api.util.SampleType;

import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Headless {@link SFXEngine} that records the PCM a player pushes instead of playing it.
 * <p>
 * There is no audio device: uploads are counted and kept, which lets a {@link MediaPlayer} run its
 * full audio pipeline where no sound card is available (CI, headless validation) and lets callers
 * assert what the pipeline produced ({@link #uploadedBytes()}, {@link #lastUpload()},
 * {@link #channels()}, {@link #sampleRate()}). It needs no device but, like every engine and media
 * player, it only exists on a client.
 * <p>
 * The counters are atomic and the state flags {@code volatile} because the player's lifecycle thread writes
 * them while another thread may read them.
 */
public final class HeadlessSFXEngine extends SFXEngine {
    private static final ChannelSupport[] CHANNELS = {
            new ChannelSupport(1, SampleType.U8, SampleType.S16, SampleType.S32, SampleType.FLT),
            new ChannelSupport(2, SampleType.U8, SampleType.S16, SampleType.S32, SampleType.FLT),
    };
    private static final SampleType[] TYPES = { SampleType.U8, SampleType.S16, SampleType.S32, SampleType.FLT };

    private final AtomicLong uploaded = new AtomicLong();
    private final AtomicLong pendingFrames = new AtomicLong();
    private volatile ByteBuffer lastUpload;
    private volatile boolean playing;

    HeadlessSFXEngine() {
        // THE BASE CONSTRUCTOR REFUSES A SERVER-SIDE ENVIRONMENT
    }

    // ==========================================================================
    // PUBLIC API
    // ==========================================================================

    /** Bytes of PCM the player uploaded so far. */
    public long uploadedBytes() { return this.uploaded.get(); }

    /** Copy of the last chunk the player uploaded, or null before the first one. */
    public ByteBuffer lastUpload() { return this.lastUpload; }

    /** Sample frames uploaded but not yet accounted as played. */
    public long pendingFrames() { return this.pendingFrames.get(); }

    /** Whether the player asked the engine to play since the last pause. */
    public boolean playing() { return this.playing; }

    // ==========================================================================
    // ENGINE API
    // ==========================================================================
    @Override
    public ChannelSupport[] supportedChannels() {
        final ChannelSupport[] copy = new ChannelSupport[CHANNELS.length];
        System.arraycopy(CHANNELS, 0, copy, 0, CHANNELS.length);
        return copy;
    }

    @Override
    public SampleType[] supportedTypes() { return TYPES.clone(); }

    @Override
    public boolean canSpeed() { return false; }

    @Override
    boolean apply(final SampleType type, final int channels, final int sampleRate) {
        this.sampleType = type;
        this.channels = channels;
        this.sampleRate = sampleRate;
        this.pendingFrames.set(0L);
        return true;
    }

    @Override
    boolean push(final ByteBuffer data, final long positionMillis) {
        final ByteBuffer copy = ByteBuffer.allocate(data.remaining());
        copy.put(data.duplicate()).flip();
        this.lastUpload = copy;
        this.uploaded.addAndGet(copy.remaining());
        this.pendingFrames.addAndGet(copy.remaining() / ((long) this.channels * this.sampleType.bytes()));
        return true;
    }

    @Override
    void flush() {
        this.pendingFrames.set(0L);
    }

    @Override
    long pendingMs() {
        if (this.sampleRate <= 0) return 0L;
        // NOTHING PLAYS, SO EVERY QUEUED SAMPLE IS STILL PENDING: THE PLAYER SEES A DEVICE THAT NEVER DRAINS, KEEPS ITS
        // AUDIO CLOCK AT THE START AND KEEPS DECODING INTO THE QUEUES, WHICH IS ENOUGH TO OBSERVE THE PIPELINE
        return this.pendingFrames.get() * 1_000L / this.sampleRate;
    }

    @Override
    void pause() { this.playing = false; }

    @Override
    void play() { this.playing = true; }

    @Override
    boolean speed(final float speed) { return false; }

    @Override
    void gain() {
        // NOTHING PLAYS, SO THE GAIN ONLY HAS TO STAY RECORDED BY THE BASE
    }

    @Override
    void destroy() {
        this.playing = false;
        this.pendingFrames.set(0L);
        this.lastUpload = null;
    }
}
