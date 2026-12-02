package com.chuansuo.app;

import android.content.Context;
import android.content.SharedPreferences;

final class AppConsent {
    static final String AGREEMENT = "KEY_ACCEPT_AGREEMENT";
    static final String PRIVACY = "KEY_ACCEPT_PRIVACY";

    private AppConsent() { }

    static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences(AGREEMENT, Context.MODE_PRIVATE);
    }

    static boolean isAccepted(Context context) {
        SharedPreferences consent = preferences(context);
        return consent.getBoolean(AGREEMENT, false) && consent.getBoolean(PRIVACY, false);
    }
}
