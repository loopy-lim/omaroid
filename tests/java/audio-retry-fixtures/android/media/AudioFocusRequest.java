package android.media;
public class AudioFocusRequest {
    public interface Listener { void changed(int value); }
    public static class Builder {
        public Builder(int ignored) { }
        public Builder setAudioAttributes(AudioAttributes ignored) { return this; }
        public Builder setAcceptsDelayedFocusGain(boolean ignored) { return this; }
        public Builder setOnAudioFocusChangeListener(Listener ignored, android.os.Handler handler) { return this; }
        public AudioFocusRequest build() { return new AudioFocusRequest(); }
    }
}
