package com.jachai.app.account;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/**
 * Catches jachai://pay/result?status=…&tran_id=… from the payment page and hands it to PlanActivity, closing the
 * browser tab above it. The status in the link is never trusted on its own: PlanActivity asks the server.
 */
public class PayReturnActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Uri data = getIntent().getData();
        String status = data != null ? data.getQueryParameter("status") : null;
        String tran = data != null ? data.getQueryParameter("tran_id") : null;
        Intent plan = PlanActivity.intent(this, PlanActivity.REASON_UPGRADE)
                .putExtra(PlanActivity.EXTRA_PAY_STATUS, status != null ? status : "unknown")
                .putExtra(PlanActivity.EXTRA_TRAN_ID, tran)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (Account.isSignedIn(this)) startActivity(plan);
        finish();
    }
}
