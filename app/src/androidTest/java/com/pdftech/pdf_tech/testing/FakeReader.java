package com.pdftech.pdf_tech.testing;

import android.app.Activity;
import android.os.Bundle;

/** Un lecteur de PDF d'une autre appli, qui se referme aussitôt. En Java pour la même raison que {@link FickleProvider}. */
public final class FakeReader extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        finish();
    }
}
