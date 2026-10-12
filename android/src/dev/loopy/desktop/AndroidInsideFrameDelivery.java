package dev.loopy.desktop;

import dev.loopy.desktop.AndroidInsideProtocol.Frame;
import dev.loopy.desktop.AndroidInsideProtocol.TaskObservation;
import dev.loopy.desktop.AndroidInsideWire.Message;

/** Payload preparation never substitutes for the live ownership witness before frame admission. */
public final class AndroidInsideFrameDelivery {
    public interface Witness { TaskObservation observe() throws Exception; }
    public static Message offer(AndroidInsideBrokerPolicy policy, Frame frame, byte[] pixels,
            boolean compact, Witness witness) throws Exception {
        AndroidInsideProtocol.require(policy != null && witness != null, "inside-frame-delivery");
        Message message = Message.frame(frame, pixels, compact);
        TaskObservation current = witness.observe();
        return policy.offerFrame(frame, current) ? message : null;
    }
    private AndroidInsideFrameDelivery() { }
}
