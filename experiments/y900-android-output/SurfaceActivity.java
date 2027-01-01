package org.omaroid.surface;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Presentation;
import android.content.res.ColorStateList;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.os.Bundle;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.PointerIcon;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ToggleButton;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Toast;

public abstract class SurfaceActivity extends Activity implements SurfaceHolder.Callback, InputManager.InputDeviceListener {
    private Host host;
    private DesktopView view;
    private int generation;
    private Mode mode = Mode.BALANCED;
    private Presentation presentation;
    private boolean touch, pad, changing, invalidating, keyboardWanted;
    private int latch;
    private boolean composing;
    private static final int ACCESSORY=-2;

    private void press(int code, boolean down) { controls.key(ACCESSORY,code,down); }
    private LinearLayout accessory;
    private final ToggleButton[] latches = new ToggleButton[2];
    private final Controls controls = new Controls(this::send);

    private void invalidateInput() {
        if (invalidating || view == null) return;
        invalidating = true;
        view.post(() -> {
            clearLatch();
            composing=false;
            controls.clear();
            view.cancel();
            invalidating = false;
        });
    }

    private void send(int kind, int a, int b) {
        if (!invalidating && (host == null || !host.send(kind, a, b))) invalidateInput();
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        System.loadLibrary("surface");
        if (!prepareDisplay()) return;
        mode=Mode.saved(getSharedPreferences("ui",MODE_PRIVATE).getString("outputMode",null));
        view = new DesktopView(this);
        view.getHolder().setFixedSize(mode.width,mode.height);
        view.setPointerIcon(PointerIcon.getSystemIcon(this, PointerIcon.TYPE_NULL));
        view.getHolder().addCallback(this);
        view.setOnTouchListener((v,e) -> motion(e, false));
        view.setOnGenericMotionListener((v,e) -> motion(e, false));
        view.setOnCapturedPointerListener((v,e) -> motion(e, true));
        setContentView(view);
        view.requestFocus();
        touch=getSharedPreferences("ui",MODE_PRIVATE).getBoolean("touch",false);
        addContentView(accessory=accessoryKeys(),new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));
        accessory.setOnApplyWindowInsetsListener((v,insets)->{
            int bottom=insets.getInsets(WindowInsets.Type.ime()).bottom;
            FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)v.getLayoutParams();
            params.bottomMargin=bottom;
            v.setLayoutParams(params);
            v.setVisibility(keyboardWanted && bottom>0 ? View.VISIBLE : View.GONE);
            if (bottom==0) clearLatch();
            return insets;
        });
        getWindow().getInsetsController().hide(WindowInsets.Type.systemBars());
        getSystemService(InputManager.class).registerInputDeviceListener(this, null);
        startHost();
    }

    boolean prepareDisplay() { return true; }
    void outputClosed() { finish(); }
    void closeDisplay() { finish(); }
    String displayTitle() { return "Surface Lab · UID " + android.os.Process.myUid(); }
    String closeLabel() { return "표시 앱 닫기"; }
    void notice(String value) { Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }

    final void reopenDisplay() {
        if (host==null && !isDestroyed() && !isFinishing()) startHost();
    }

    private void startHost() {
        int id = ++generation;
        try {
            host = mode.start(0, android.os.Process.myUid(), () -> runOnUiThread(() -> {
                if (generation != id || isDestroyed() || isFinishing()) return;
                host = null;
                if (changing) {
                    changing = false;
                    view.getHolder().setFixedSize(mode.width,mode.height);
                    startHost();
                }
                else outputClosed();
            }));
            attachPrimary(view.getHolder());
        } catch (IllegalStateException ex) {
            notice("Surface 연결을 열 수 없습니다");
            finish();
        }
    }

    private void attachPrimary(SurfaceHolder holder) {
        android.graphics.Rect frame=holder.getSurfaceFrame();
        if (host!=null && !changing && frame.width()==mode.width && frame.height()==mode.height) attach(host,holder,mode);
    }

    private static void attach(Host output, SurfaceHolder holder, Mode mode) {
        Surface s = holder.getSurface();
        if (!s.isValid()) return;
        s.setFrameRate(mode.hz, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT);
        output.attach(s);
    }

    final Mode outputMode() { return mode; }
    final String outputStatistics() { return host==null ? "출력 대기 중" : host.statistics(); }

    final void select(Mode target) {
        if (changing || host == null || mode == target) return;
        reset();
        mode = target;
        getSharedPreferences("ui",MODE_PRIVATE).edit().putString("outputMode",mode.name()).apply();
        changing = true;
        host.close();
        notice(mode.toString());
    }

    private void external() {
        if (presentation != null) { presentation.dismiss(); return; }
        Display[] displays = getSystemService(DisplayManager.class).getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
        if (displays.length == 0) { notice("사용할 수 있는 외부 화면이 없습니다"); return; }
        String[] names = new String[displays.length];
        for (int i = 0; i < names.length; i++) names[i] = displays[i].getName();
        new AlertDialog.Builder(this).setTitle("신뢰하는 화면에만 표시하세요").setItems(names, (d,n) -> {
            Display target = displays[n];
            Mode displayMode = target.getMode().getPhysicalWidth() >= 3840 ? Mode.UHD : Mode.BALANCED;
            Presentation screen = new Presentation(this, target);
            SurfaceView surface = new SurfaceView(screen.getContext());
            screen.setContentView(surface);
            try {
                Host output = displayMode.start(1, android.os.Process.myUid(), () -> runOnUiThread(screen::dismiss));
                screen.setOnDismissListener(dialog -> { output.close(); if (presentation == screen) presentation = null; });
                surface.getHolder().addCallback(new SurfaceHolder.Callback() {
                    public void surfaceCreated(SurfaceHolder h) {}
                    public void surfaceChanged(SurfaceHolder h, int f, int w, int height) { attach(output, h, displayMode); }
                    public void surfaceDestroyed(SurfaceHolder h) { output.attach(null); }
                });
                try { screen.show(); presentation = screen; }
                catch (WindowManager.InvalidDisplayException ex) { output.close(); notice("화면 연결이 끊겼습니다"); }
            } catch (IllegalStateException ex) { notice("외부 출력이 이미 사용 중입니다"); }
        }).show();
    }

    final void shortcut(int scanCode) {
        view.postDelayed(()->{
            if (isFinishing() || isDestroyed() || !hasWindowFocus() || host==null) return;
            controls.chord(ACCESSORY,scanCode,true,8);
            controls.chord(ACCESSORY,scanCode,false,0);
        },150);
    }

    final void terminalClipboard(boolean paste) {
        view.postDelayed(()->{
            if (isFinishing() || isDestroyed() || !hasWindowFocus() || host==null) return;
            clearLatch();
            press(Controls.CTRL,true);
            press(Controls.SHIFT,true);
            key(Controls.scan(paste ? 'v' : 'c'));
            press(Controls.SHIFT,false);
            press(Controls.CTRL,false);
        },150);
    }

    String[] extraActions() { return new String[0]; }
    void extraAction(int index) {}

    private static int scan(KeyEvent event) {
        switch (event.getKeyCode()) {
            case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER: return Controls.ENTER;
            case KeyEvent.KEYCODE_DEL: return Controls.BACKSPACE;
            case KeyEvent.KEYCODE_ESCAPE: return Controls.ESCAPE;
            case KeyEvent.KEYCODE_TAB: return Controls.TAB;
            case KeyEvent.KEYCODE_SPACE: return 57;
            case KeyEvent.KEYCODE_DPAD_LEFT: return 105;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 106;
            case KeyEvent.KEYCODE_DPAD_UP: return 103;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 108;
            case KeyEvent.KEYCODE_MOVE_HOME: return 102;
            case KeyEvent.KEYCODE_MOVE_END: return 107;
            case KeyEvent.KEYCODE_PAGE_UP: return 104;
            case KeyEvent.KEYCODE_PAGE_DOWN: return 109;
            case KeyEvent.KEYCODE_FORWARD_DEL: return 111;
            default:
                int function=event.getKeyCode()-KeyEvent.KEYCODE_F1;
                if (function>=0 && function<12) return function<10 ? 59+function : 77+function;
                char label=event.getDisplayLabel();
                return label>0 ? Controls.scan(label) : 0;
        }
    }

    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }

    private LinearLayout accessoryKeys() {
        LinearLayout row=new LinearLayout(this);
        row.setBackgroundColor(0xff141b22);
        String[] labels={"Esc","Tab","Ctrl","Alt","Home","End","PgUp","PgDn","←","↑","↓","→"};
        int[] codes={Controls.ESCAPE,Controls.TAB,Controls.CTRL,Controls.ALT,102,107,104,109,105,103,108,106};
        for (int i=0;i<labels.length;i++) {
            boolean modifier=i==2 || i==3;
            Button button=modifier ? new ToggleButton(this) : new Button(this);
            button.setText(labels[i]);
            if (modifier) { ((ToggleButton)button).setTextOn(labels[i]); ((ToggleButton)button).setTextOff(labels[i]); latches[i-2]=(ToggleButton)button; }
            button.setAllCaps(false);
            button.setTextSize(13);
            button.setBackgroundTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{-android.R.attr.state_checked}},new int[]{0xff92edc7,0xff2a3440}));
            button.setTextColor(new ColorStateList(new int[][]{{android.R.attr.state_checked},{-android.R.attr.state_checked}},new int[]{0xff141b22,0xffe5edf4}));
            button.setPadding(0,0,0,0);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setMinHeight(0);
            button.setMinimumHeight(0);
            row.addView(button,new LinearLayout.LayoutParams(0,dp(44),1));
            int code=codes[i];
            if (modifier) button.setOnClickListener(v->{ latch=latch==code ? 0 : code; showLatch(); });
            else button.setOnClickListener(v->key(code));
        }
        return row;
    }

    void accessory(boolean show) {
        keyboardWanted=show;
        if (!show) clearLatch();
        if (!show) accessory.setVisibility(View.GONE);
        accessory.requestApplyInsets();
    }

    private void showLatch() { for (int i=0;i<latches.length;i++) latches[i].setChecked(latch!=0 && latch==(i==0 ? Controls.CTRL : Controls.ALT)); }

    private void key(int code) {
        int modifier=latch;
        clearLatch();
        if (modifier!=0) press(modifier,true);
        press(code,true);
        press(code,false);
        if (modifier!=0) press(modifier,false);
    }

    private boolean specialKey(char action,CharSequence text) {
        char c=text.length()==1 ? text.charAt(0) : 0;
        boolean letter=action=='C' && (c>='a' && c<='z' || c>='A' && c<='Z');
        int code=action=='D' ? Controls.BACKSPACE : letter ? Controls.scan(c) : 0;
        if (code<=0 || latch==0) return false;
        boolean shift=letter && Controls.shifted(c);
        int modifier=latch;
        clearLatch();
        if (modifier!=0) press(modifier,true);
        if (shift) press(Controls.SHIFT,true);
        press(code,true);
        press(code,false);
        if (shift) press(Controls.SHIFT,false);
        if (modifier!=0) press(modifier,false);
        return true;
    }

    @Override public void onBackPressed() {
        if (view.hasPointerCapture()) { view.releasePointerCapture(); return; }
        String[] items = {"화면 모드 · " + mode, "키보드 표시", "마우스 캡처", "멀티터치 · " + (touch ? "켜짐" : "꺼짐"),
                "게임패드 키 매핑 · " + (pad ? "켜짐" : "꺼짐"), presentation == null ? "외부 화면 연결" : "외부 화면 해제", closeLabel()};
        String[] extra=extraActions();
        String[] choices=java.util.Arrays.copyOf(items,items.length+extra.length);
        System.arraycopy(extra,0,choices,items.length,extra.length);
        new AlertDialog.Builder(this).setTitle(displayTitle()).setItems(choices, (d,n) -> {
            if (n == 0) new AlertDialog.Builder(this).setTitle("출력 모드").setItems(java.util.Arrays.stream(Mode.values()).map(Mode::toString).toArray(String[]::new), (dialog,i) -> select(Mode.values()[i])).show();
            if (n == 1) view.postDelayed(view::toggleKeyboard, 150);
            if (n == 2) view.postDelayed(view::requestPointerCapture, 150);
            if (n == 3) {
                touch = !touch;
                getSharedPreferences("ui",MODE_PRIVATE).edit().putBoolean("touch",touch).apply();
            }
            if (n == 4) pad = !pad;
            if (n == 5) external();
            if (n == 6) closeDisplay();
            if (n >= items.length) extraAction(n-items.length);
        }).show();
    }

    boolean compose(char action, CharSequence text) { return compose(action,text,true); }

    boolean compose(char action, CharSequence text, boolean chord) {
        if (invalidating || text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 2048) return false;
        if (action=='C' && "\n".contentEquals(text)) {
            clearLatch();
            composing=false;
            text="\r";
        }
        if (chord && host!=null && specialKey(action,text)) { composing=false; host.text('R',""); return true; }
        if (host != null && host.text(action, text)) {
            if (action=='P') composing=!text.toString().isEmpty();
            else if (action=='C' || action=='R') composing=false;
            return true;
        }
        invalidateInput();
        return false;
    }

    boolean composing() { return composing; }
    private static int unit(float value, int size) { return Math.max(0, Math.min(65535, Math.round(value * 65535 / Math.max(1, size)))); }
    private void point(int kind, MotionEvent e, int i) {
        int x = unit(e.getX(i), view.getWidth()), y = unit(e.getY(i), view.getHeight());
        send(kind, e.getPointerId(i), (x << 16) | y);
    }

    private boolean gesture(MotionEvent e, int action) {
        Controls.Contact event;
        switch (action) {
            case MotionEvent.ACTION_DOWN: case MotionEvent.ACTION_POINTER_DOWN:
                event=Controls.Contact.DOWN; break;
            case MotionEvent.ACTION_MOVE:
                event=Controls.Contact.MOVE; break;
            case MotionEvent.ACTION_UP: case MotionEvent.ACTION_POINTER_UP:
                if ((e.getFlags() & MotionEvent.FLAG_CANCELED)!=0) {
                    controls.cancelPointer(e.getDeviceId());
                    return true;
                }
                event=Controls.Contact.UP; break;
            default: return false;
        }
        int count=e.getPointerCount();
        float density=getResources().getDisplayMetrics().density;
        float x=0, y=0;
        for (int i=0;i<count;i++) { x+=e.getX(i); y+=e.getY(i); }
        double span=count==2 ? Math.hypot(e.getX(1)-e.getX(0),e.getY(1)-e.getY(0))/density : 0;
        controls.finger(e.getDeviceId(),event,count,e.getEventTime()-e.getDownTime(),
                x/count/density,y/count/density,span,unit(e.getX(),view.getWidth()),unit(e.getY(),view.getHeight()));
        if (count==2 && event==Controls.Contact.UP) {
            int other=1-e.getActionIndex();
            controls.remainingFinger(e.getDeviceId(),e.getX(other)/density,e.getY(other)/density);
        }
        return true;
    }

    private boolean motion(MotionEvent e, boolean captured) {
        if (host == null || !hasWindowFocus() || (!captured && !e.isFromSource(InputDevice.SOURCE_CLASS_POINTER))) return false;
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) { controls.cancelPointer(e.getDeviceId()); return true; }
        boolean finger = e.isFromSource(InputDevice.SOURCE_TOUCHSCREEN);
        if (finger && touch) {
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) point(7, e, e.getActionIndex());
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) point(9, e, e.getActionIndex());
            if (action == MotionEvent.ACTION_MOVE) for (int i = 0; i < e.getPointerCount(); i++) point(8, e, i);
            return true;
        }
        if (finger && !captured && e.getToolType(0)==MotionEvent.TOOL_TYPE_FINGER && gesture(e,action)) return true;
        if (captured && action == MotionEvent.ACTION_MOVE) {
            boolean padMotion = e.isFromSource(InputDevice.SOURCE_TOUCHPAD);
            int x = padMotion ? MotionEvent.AXIS_RELATIVE_X : MotionEvent.AXIS_X;
            int y = padMotion ? MotionEvent.AXIS_RELATIVE_Y : MotionEvent.AXIS_Y;
            float dx = e.getAxisValue(x), dy = e.getAxisValue(y);
            for (int i = 0; i < e.getHistorySize(); i++) { dx += e.getHistoricalAxisValue(x,i); dy += e.getHistoricalAxisValue(y,i); }
            send(6, Math.round(dx * 256), Math.round(dy * 256));
        } else if (!captured) send(1, unit(e.getX(), view.getWidth()), unit(e.getY(), view.getHeight()));
        controls.buttons(e.getDeviceId(), e.getButtonState() | (finger && action != MotionEvent.ACTION_UP ? 1 : 0));
        if (action == MotionEvent.ACTION_SCROLL) {
            double vertical = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            double horizontal = e.getAxisValue(MotionEvent.AXIS_HSCROLL);
            for (int i = 0; i < e.getHistorySize(); i++) {
                vertical += e.getHistoricalAxisValue(MotionEvent.AXIS_VSCROLL, i);
                horizontal += e.getHistoricalAxisValue(MotionEvent.AXIS_HSCROLL, i);
            }
            controls.scroll(e.getDeviceId(), vertical, horizontal);
        }
        return true;
    }

    @Override public boolean dispatchGenericMotionEvent(MotionEvent e) {
        if (pad && hasWindowFocus() && e.isFromSource(InputDevice.SOURCE_JOYSTICK)) {
            controls.stick(e.getDeviceId(), e.getX()+e.getAxisValue(MotionEvent.AXIS_HAT_X), e.getY()+e.getAxisValue(MotionEvent.AXIS_HAT_Y));
            return true;
        }
        return super.dispatchGenericMotionEvent(e);
    }

    private int gameKey(int key) {
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT: return 105;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return 106;
            case KeyEvent.KEYCODE_DPAD_UP: return 103;
            case KeyEvent.KEYCODE_DPAD_DOWN: return 108;
            case KeyEvent.KEYCODE_BUTTON_A: return 57;
            case KeyEvent.KEYCODE_BUTTON_B: return 1;
            case KeyEvent.KEYCODE_BUTTON_X: return 19;
            case KeyEvent.KEYCODE_BUTTON_Y: return 21;
            case KeyEvent.KEYCODE_BUTTON_START: return 28;
            default: return 0;
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (host == null || !hasWindowFocus() || e.getAction() == KeyEvent.ACTION_MULTIPLE || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_BACK)
            return super.dispatchKeyEvent(e);
        boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        if (code == KeyEvent.KEYCODE_F9 || code == KeyEvent.KEYCODE_F10) {
            if (down && e.getRepeatCount() == 0) {
                if (code == KeyEvent.KEYCODE_F9) select(mode.next());
                else if (view.hasPointerCapture()) view.releasePointerCapture();
                else view.requestPointerCapture();
            }
            return true;
        }
        int scan = e.getScanCode();
        boolean synthesized=scan<=0 && e.isFromSource(InputDevice.SOURCE_KEYBOARD);
        if (e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_DPAD)) scan = pad ? gameKey(code) : 0;
        else if (!e.isFromSource(InputDevice.SOURCE_KEYBOARD)) return super.dispatchKeyEvent(e);
        else if (scan<=0) scan=scan(e);
        if (scan <= 0 || scan >= 768) return super.dispatchKeyEvent(e);
        if (e.getRepeatCount() == 0) {
            if (synthesized) {
                int mask=(e.isShiftPressed()?1:0) | (e.isCtrlPressed()?2:0) | (e.isAltPressed()?4:0) | (e.isMetaPressed()?8:0);
                controls.chord(e.getDeviceId(),scan,down,mask);
            } else controls.key(e.getDeviceId(),scan,down);
        }
        return true;
    }

    void clearLatch() { if (latch!=0) { latch=0; showLatch(); } }

    private void reset() { clearLatch(); composing=false; controls.reset(); if (view != null) view.cancel(); }
    @Override public void onInputDeviceAdded(int id) {}
    @Override public void onInputDeviceRemoved(int id) { controls.remove(id); }
    @Override public void onInputDeviceChanged(int id) { controls.remove(id); }
    @Override public void onPointerCaptureChanged(boolean captured) { super.onPointerCaptureChanged(captured); controls.cancelPointers(); }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused); if (!focused) reset(); }
    @Override public void surfaceCreated(SurfaceHolder h) {}
    @Override public void surfaceChanged(SurfaceHolder h, int f, int width, int height) { attachPrimary(h); }
    @Override public void surfaceDestroyed(SurfaceHolder h) { reset(); if (host != null) host.attach(null); }
    @Override public void onDestroy() {
        getSystemService(InputManager.class).unregisterInputDeviceListener(this);
        if (presentation != null) presentation.dismiss();
        if (host != null) host.close();
        super.onDestroy();
    }
}
