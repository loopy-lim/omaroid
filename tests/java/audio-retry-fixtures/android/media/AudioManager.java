package android.media;
public class AudioManager {
    public static final AudioManager INSTANCE = new AudioManager();
    public static final int AUDIOFOCUS_GAIN = 1, AUDIOFOCUS_LOSS = -1,
        AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK = -3, AUDIOFOCUS_REQUEST_GRANTED = 1;
    public static volatile int requests, abandons;
    public int requestAudioFocus(AudioFocusRequest ignored) { requests++; return AUDIOFOCUS_REQUEST_GRANTED; }
    public int abandonAudioFocusRequest(AudioFocusRequest ignored) { abandons++; return 1; }
}
