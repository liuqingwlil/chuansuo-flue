package com.chuansuo.root;

import android.os.Build;

import java.util.Arrays;

/** 仅判断本次适配的设备范围。授权是否有效需要另行确认。 */
public enum RootCompatibility {
    SUPPORTED, OTHER_MODEL, OTHER_ANDROID, OTHER_ABI;

    public static RootCompatibility current() {
        return evaluate(Build.MODEL, Build.DEVICE, Build.VERSION.SDK_INT, Build.SUPPORTED_64_BIT_ABIS);
    }

    static RootCompatibility evaluate(String model, String device, int api, String[] abis) {
        // POCO F5 Pro 也使用 mondrian，不能只按设备代号识别。
        if (!"23013RK75C".equalsIgnoreCase(model) || !"mondrian".equalsIgnoreCase(device)) {
            return OTHER_MODEL;
        }
        if (api != 35) return OTHER_ANDROID;
        if (!Arrays.asList(abis).contains("arm64-v8a")) return OTHER_ABI;
        return SUPPORTED;
    }
}
