package com.qprobe.gemini;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;

/**
 * "Gemini" launcher for Meta Quest.
 *
 * GMS cannot be installed on HorizonOS as a user app (the platform rejects
 * packages declaring com.google.android.c2dm.permission.SEND), so the official
 * Gemini app cannot run. Google also blocks sign-in from embedded WebViews
 * ("this browser or app may not be secure"), so instead of a WebView we hand the
 * URL to the platform's real browser, which keeps the Google session valid.
 */
public class Main extends Activity {
    private static final String URL = "https://gemini.google.com/";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(URL));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            i.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(i);
        } catch (Throwable ignored) {
            // nothing else we can do; close quietly
        }
        finish();
    }
}
