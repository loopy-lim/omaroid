package dev.loopy.desktop;

/** Reason attribution remains distinct from authorization: every formerly unsafe row is refused. */
public final class AndroidInsideFocusReasonTests {
    static int checks;
    static final Object TOKEN=new Object(),OTHER=new Object();
    static final AndroidInsideFocus.Scope OWN=new AndroidInsideFocus.Scope(17,186,10347,2,320,240);
    static AndroidInsideFocus.Sample row(Object token,int uid,int pid,int type,boolean visible,boolean focusable,boolean focused) {
        return new AndroidInsideFocus.Sample(token,uid,pid,type,visible,focusable,focused);
    }
    static AndroidInsideFocus.Snapshot snapshot(long version,AndroidInsideFocus.Sample... rows) {
        return new AndroidInsideFocus.Snapshot(OWN,version,320,240,rows);
    }
    static void denied(String wanted,AndroidInsideFocus.Sample sample) throws Exception {
        AndroidInsideFocus.Snapshot current=snapshot(1,sample);
        try {AndroidInsideFocus.decide(OWN,current,current);throw new AssertionError("unsafe row admitted");}
        catch(AndroidInsideDisplay.FixedFailure refusal) {
            check(wanted.equals(refusal.code),"expected "+wanted+" but got "+refusal.code);
            AndroidInsideChildDiagnostic.Scanner scanner=new AndroidInsideChildDiagnostic.Scanner();
            byte[] line=("LOOPY_INSIDE_FAILURE stage=CAPTURE reason="+refusal.code+" sequence=2\n")
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
            scanner.accept(line,0,line.length);
            check(scanner.first()!=null&&scanner.first().reason.equals(wanted),"fixed reason lost before native query");
        }
    }
    public static void main(String[] args) throws Exception {
        denied("inside-focus-window-token",null);
        denied("inside-focus-window-token",row(null,10347,111,1,true,true,true));
        denied("inside-focus-window-owner",row(TOKEN,10347,0,1,true,true,true));
        denied("inside-focus-foreign-window",row(TOKEN,1000,111,1,true,true,true));
        denied("inside-focus-window-type",row(TOKEN,10347,111,0,true,true,true));
        denied("inside-focus-window-type",row(TOKEN,10347,111,2000,true,true,true));
        denied("inside-focus-window-flags",row(TOKEN,10347,111,1,false,true,true));
        denied("inside-focus-window-flags",row(TOKEN,10347,111,1,true,false,true));
        AndroidInsideFocus.Sample own=row(TOKEN,10347,111,1,true,true,true);
        AndroidInsideFocus.Snapshot yes=snapshot(1,own);
        check(AndroidInsideFocus.decide(OWN,yes,yes),"unchanged own focus refused");
        AndroidInsideFocus.Snapshot no=snapshot(1,row(TOKEN,10347,111,1,true,true,false));
        check(!AndroidInsideFocus.decide(OWN,no,no),"unfocused own row granted");
        AndroidInsideFocus.Snapshot popup=snapshot(1,row(TOKEN,10347,111,1,true,true,false),
            row(OTHER,10347,112,1000,true,true,true));
        check(AndroidInsideFocus.decide(OWN,popup,popup),"existing own popup admission changed");
        check(!AndroidInsideFocus.decide(OWN,yes,snapshot(2,own)),"stale version granted");
        check(!AndroidInsideFocus.decide(OWN,snapshot(1),snapshot(1)),"empty own snapshot granted");
        AndroidInsideFocus.Snapshot duplicate=snapshot(1,own,own);
        try {AndroidInsideFocus.decide(OWN,duplicate,duplicate);throw new AssertionError("duplicate token admitted");}
        catch(AndroidInsideDisplay.FixedFailure expected){check(expected.code.equals("inside-focus-ambiguous"),"duplicate guard changed");}
        System.out.println("checks="+checks);
    }
    static void check(boolean condition,String reason){checks++;if(!condition)throw new AssertionError(reason);}
}
