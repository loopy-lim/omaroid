package android.view;

/** Single-pointer public MotionEvent factories used by focused input tests. */
public final class MotionEvent {
    public static final int ACTION_DOWN = 0, ACTION_UP = 1, ACTION_MOVE = 2,
        ACTION_CANCEL = 3, ACTION_HOVER_MOVE = 7, ACTION_SCROLL = 8,
        ACTION_POINTER_DOWN = 5, ACTION_POINTER_UP = 6,
        ACTION_BUTTON_PRESS = 11, ACTION_BUTTON_RELEASE = 12, ACTION_MASK = 255;
    public static final int BUTTON_PRIMARY = 1, BUTTON_SECONDARY = 2, BUTTON_TERTIARY = 4,
        BUTTON_BACK = 8, BUTTON_FORWARD = 16;
    public static final int AXIS_X = 0, AXIS_Y = 1, AXIS_VSCROLL = 9, AXIS_HSCROLL = 10,
        AXIS_RELATIVE_X = 27, AXIS_RELATIVE_Y = 28,
        AXIS_GESTURE_X_OFFSET = 48, AXIS_GESTURE_Y_OFFSET = 49,
        AXIS_GESTURE_SCROLL_X_DISTANCE = 50, AXIS_GESTURE_SCROLL_Y_DISTANCE = 51,
        CLASSIFICATION_TWO_FINGER_SWIPE = 3, TOOL_TYPE_MOUSE = 3;
    private final int action, buttons, source;
    private final PointerCoords[] coordinates;
    private final PointerProperties[] properties;
    private final long eventTime;
    private int classification, actionButton;
    private final java.util.List<PointerCoords[]> history = new java.util.ArrayList<>();
    private MotionEvent(int action, PointerProperties[] properties, PointerCoords[] coordinates, int buttons, int source, long time) {
        this.action = action; this.properties = properties; this.coordinates = coordinates;
        this.buttons = buttons; this.source = source; this.eventTime = time;
    }
    public static MotionEvent obtain(long downTime, long eventTime, int action,
            float x, float y, int metaState) {
        PointerCoords point = new PointerCoords(); point.x = x; point.y = y;
        PointerProperties property = new PointerProperties(); property.id = 0;
        return new MotionEvent(action, new PointerProperties[]{property}, new PointerCoords[]{point}, 0, 0, eventTime);
    }
    public static MotionEvent obtain(long downTime, long eventTime, int action, int pointerCount,
            PointerProperties[] properties, PointerCoords[] coordinates, int metaState,
            int buttonState, float xPrecision, float yPrecision, int deviceId,
            int edgeFlags, int source, int flags) {
        if (pointerCount != properties.length || pointerCount != coordinates.length)
            throw new IllegalArgumentException("Pointer arrays differ");
        for (PointerProperties property : properties)
            if (property.id < 0 || property.id > 31) throw new IllegalArgumentException("Invalid pointer ID");
        return new MotionEvent(action, properties, coordinates, buttonState, source, eventTime);
    }
    public int getActionMasked() { return action & ACTION_MASK; }
    public int getActionIndex() { return action >> 8 & 255; }
    public float getX() { return getX(0); }
    public float getY() { return getY(0); }
    public float getX(int index) { return coordinates[index].x; }
    public float getY(int index) { return coordinates[index].y; }
    public int getPointerCount() { return coordinates.length; }
    public int getPointerId(int index) { return properties[index].id; }
    public long getEventTime() { return eventTime; }
    public int getClassification() { return classification; }
    public MotionEvent withClassification(int value) { classification = value; return this; }
    public int getButtonState() { return buttons; }
    public int getActionButton() { return actionButton; }
    public MotionEvent withActionButton(int value) { actionButton = value; return this; }
    public boolean isFromSource(int candidate) { return (source & candidate) == candidate; }
    public float getAxisValue(int axis) { return coordinates[0].getAxisValue(axis); }
    public int getHistorySize() { return history.size(); }
    public float getHistoricalAxisValue(int axis, int position) { return history.get(position)[0].getAxisValue(axis); }
    public void addBatch(long time, PointerCoords[] points, int metaState) {
        if (points.length != coordinates.length) throw new IllegalArgumentException("Pointer arrays differ");
        history.add(coordinates.clone());
        System.arraycopy(points, 0, coordinates, 0, points.length);
    }
    public void recycle() { }
    public static final class PointerProperties { public int id = -1, toolType; }
    public static final class PointerCoords {
        public float x, y;
        private final java.util.Map<Integer, Float> axes = new java.util.HashMap<>();
        public void setAxisValue(int axis, float value) {
            if (axis == AXIS_X) x = value;
            else if (axis == AXIS_Y) y = value;
            else axes.put(axis, value);
        }
        public float getAxisValue(int axis) {
            if (axis == AXIS_X) return x;
            if (axis == AXIS_Y) return y;
            return axes.containsKey(axis) ? axes.get(axis) : 0;
        }
    }
}
