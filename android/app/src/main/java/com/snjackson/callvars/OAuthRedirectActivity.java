package com.snjackson.callvars;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/** 4.4.22: invisible; the Microsoft sign-in page returns here (com.snjackson.callvars://outlook-auth), then back to the app. */
public final class OAuthRedirectActivity extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Uri u = getIntent() == null ? null : getIntent().getData();
        if (u != null) EmailOAuth.onOutlookRedirect(this, u);
        try {
            startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        } catch (Exception ignored) { }
        finish();
    }
}
