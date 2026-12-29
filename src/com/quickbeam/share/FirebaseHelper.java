package com.quickbeam.share;

import android.content.Context;
import java.lang.reflect.Method;

/**
 * Safely initializes Firebase Analytics and Crashlytics when bundled via google-services.json.
 * Uses reflection so the app still compiles cleanly when built without Firebase config.
 */
public final class FirebaseHelper {
    private static volatile boolean initialized = false;

    private FirebaseHelper() {}

    public static void init(Context context) {
        if (initialized) return;
        initialized = true;
        try {
            Context appCtx = context.getApplicationContext();
            Class<?> optionsCls = Class.forName("com.google.firebase.FirebaseOptions");
            Method fromResource = optionsCls.getMethod("fromResource", Context.class);
            Object options = fromResource.invoke(null, appCtx);
            if (options == null) return;

            Class<?> appCls = Class.forName("com.google.firebase.FirebaseApp");
            Method getApps = appCls.getMethod("getApps", Context.class);
            java.util.List<?> apps = (java.util.List<?>) getApps.invoke(null, appCtx);
            if (apps == null || apps.isEmpty()) {
                Method initApp = appCls.getMethod("initializeApp", Context.class);
                initApp.invoke(null, appCtx);
            }

            Class<?> analyticsCls = Class.forName("com.google.firebase.analytics.FirebaseAnalytics");
            Method getAnalytics = analyticsCls.getMethod("getInstance", Context.class);
            getAnalytics.invoke(null, appCtx);

            Class<?> crashCls = Class.forName("com.google.firebase.crashlytics.FirebaseCrashlytics");
            Method getCrash = crashCls.getMethod("getInstance");
            Object crashInstance = getCrash.invoke(null);
            Method setEnabled = crashCls.getMethod("setCrashlyticsCollectionEnabled", boolean.class);
            setEnabled.invoke(crashInstance, true);
        } catch (Throwable ignored) {
            // Firebase SDK not bundled in this build; no-op.
        }
    }
}
