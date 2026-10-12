package dev.loopy.desktop;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Button;

/** Test-only preparatory user selection; obtains a real existing SAF read grant. */
public final class OmarchyExistingGrantFixture extends Activity {
    static volatile Uri selected;
    static volatile String error;
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved); selected = null; error = null;
        Button choose = new Button(this); choose.setText("Keep public read grant");
        choose.setOnClickListener(view -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION), 1));
        setContentView(choose);
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        try {
            if (request != 1 || result != RESULT_OK || data == null || data.getData() == null)
                throw new IllegalStateException("Preparatory public selection failed");
            Uri uri = data.getData();
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            selected = uri;
        } catch (RuntimeException failure) { error = failure.toString(); }
        finish();
    }
}
