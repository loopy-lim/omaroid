package android.media;
public class AudioFormat {
    public static final int CHANNEL_OUT_STEREO = 12, ENCODING_PCM_16BIT = 2;
    public static class Builder {
        public Builder setEncoding(int ignored) { return this; }
        public Builder setSampleRate(int ignored) { return this; }
        public Builder setChannelMask(int ignored) { return this; }
        public AudioFormat build() { return new AudioFormat(); }
    }
}
