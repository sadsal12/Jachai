package com.jachai.app;

import android.os.Bundle;
import android.text.method.LinkMovementMethod;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.core.text.HtmlCompat;

/** Plain-language privacy policy: what Jachai stores, why, and how to delete it. Shown in the app's language. */
public class PrivacyActivity extends BaseActivity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        EdgeToEdge.enable(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_privacy);
        Insets.padForSystemBars(findViewById(R.id.scroll));
        findViewById(R.id.btn_back).setOnClickListener(v -> finish());
        TextView body = findViewById(R.id.privacy_body);
        body.setText(HtmlCompat.fromHtml(getString(R.string.privacy_body), HtmlCompat.FROM_HTML_MODE_COMPACT));
        body.setMovementMethod(LinkMovementMethod.getInstance());
    }
}
