package dev.loopy.desktop;

import android.os.IBinder;
import android.view.InputWindowHandle;
import android.window.WindowInfosListener;

/** The real listener and focused() body execute; only platform transport is a test double. */
public final class AndroidInsideEmbeddedFocusTests {
    static final int DISPLAY=71, TASK=261, UID=10313;
    static final IBinder MAIN=new Token(), SECONDARY=new Token(), POPUP=new Token();
    static final AndroidInsideProtocol.Geometry GEOMETRY=new AndroidInsideProtocol.Geometry(1,2512,1592);
    static int queries;
    static final class Token implements IBinder {}
    static InputWindowHandle row(IBinder token,int uid,int pid,int type,int config) {
        InputWindowHandle value=new InputWindowHandle(); value.displayId=DISPLAY;
        value.windowToken=token; value.ownerUid=uid; value.ownerPid=pid;
        value.layoutParamsType=type; value.inputConfig=config; return value;
    }
    static InputWindowHandle main(){return row(MAIN,UID,5963,1,0);}
    static InputWindowHandle secondary(){return row(SECONDARY,UID,6132,0,2048);}
    static void emit(InputWindowHandle... rows){WindowInfosListener.emit(rows,DISPLAY,2512,1592);}
    static AndroidInsideFocus focus() throws Exception {
        AndroidInsideFocus focus=new AndroidInsideFocus(); focus.watch(DISPLAY,UID,GEOMETRY); queries=0;return focus;
    }
    static boolean focused(AndroidInsideFocus focus,boolean mainFocused) throws Exception {
        return focus.focused(DISPLAY,TASK,UID,GEOMETRY,token->{
            check(token!=SECONDARY,"secondary input surface was queried as an authentic IWindow");
            queries++; return token==MAIN&&mainFocused;
        });
    }
    static void denied(String reason,InputWindowHandle... rows) throws Exception {
        try(AndroidInsideFocus focus=focus()) {
            emit(rows);
            try{focused(focus,true);throw new AssertionError("unsafe metadata granted focus");}
            catch(AndroidInsideDisplay.FixedFailure expected){check(reason.equals(expected.code),"expected "+reason+" got "+expected.code);}
            check(queries==0,"invalid metadata reached focus relay");
        }
    }
    public static void main(String[] args) throws Exception {
        switch(args[0]) {
            case "main":try(AndroidInsideFocus focus=focus()){
                emit(main(),secondary());check(focused(focus,true),"authentic own main focus was lost");
                check(queries==1,"own main must be the sole focus witness");}break;
            case "alone":try(AndroidInsideFocus focus=focus()){
                emit(secondary());check(!focused(focus,true),"secondary-only metadata granted focus");
                check(queries==0,"secondary-only metadata reached WindowId relay");}break;
            case "unfocused":try(AndroidInsideFocus focus=focus()){
                emit(main(),secondary());check(!focused(focus,false),"unfocused main promoted by secondary");
                check(queries==1,"unfocused main was not actually queried");}break;
            case "identity":
                denied("inside-focus-foreign-window",main(),row(SECONDARY,1000,6132,0,2048));
                denied("inside-focus-window-token",main(),row(null,UID,6132,0,2048));
                denied("inside-focus-window-owner",main(),row(SECONDARY,UID,0,0,2048));break;
            case "shape":
                denied("inside-focus-window-type",main(),row(SECONDARY,UID,6132,0,0));
                denied("inside-focus-window-type",main(),row(SECONDARY,UID,6132,0,2056));
                denied("inside-focus-window-type",main(),row(SECONDARY,UID,6132,2038,2048));
                denied("inside-focus-ambiguous",main(),row(MAIN,UID,6132,0,2048));break;
            case "legacy":
                try(AndroidInsideFocus focus=focus()){
                    InputWindowHandle foreign=row(SECONDARY,1000,0,0,0);foreign.displayId=0;foreign.forbidTokenRead=true;
                    emit(main(),foreign,row(SECONDARY,1000,0,0,13));
                    check(focused(focus,true),"existing foreign-display/invisible filter changed");
                    check(queries==1&&foreign.tokenReads==0,"foreign-display metadata read or focus queried");
                    emit(main(),row(POPUP,UID,6000,1000,0));
                    check(focus.focused(DISPLAY,TASK,UID,GEOMETRY,token->{queries++;return token==POPUP;}),"ordinary own popup focus changed");
                }
                InputWindowHandle[] tooMany=new InputWindowHandle[65];
                for(int at=0;at<tooMany.length;at++)tooMany[at]=row(new Token(),UID,6132,0,2048);
                denied("inside-focus-shape",tooMany);break;
            case "race":try(AndroidInsideFocus focus=focus()){
                emit(main(),secondary());
                try{
                    focus.focused(DISPLAY,TASK,UID,GEOMETRY,token->{
                        check(token==MAIN,"secondary queried during race");
                        emit(main(),row(SECONDARY,1000,6132,0,2048));return true;
                    });throw new AssertionError("foreign snapshot change during focus query granted focus");
                }catch(AndroidInsideDisplay.FixedFailure expected){check(expected.code.equals("inside-focus-foreign-window"),"changed foreign UID refusal lost");}
            }break;
            default:throw new AssertionError("unknown case");
        }
        System.out.println("case="+args[0]+" pass");
    }
    static void check(boolean value,String reason){if(!value)throw new AssertionError(reason);}
}
