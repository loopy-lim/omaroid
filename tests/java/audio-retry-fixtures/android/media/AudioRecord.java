package android.media;
public class AudioRecord {
    public static volatile int creations;
    public AudioRecord() { creations++; throw new AssertionError("Output retry attempted microphone capture"); }
}
