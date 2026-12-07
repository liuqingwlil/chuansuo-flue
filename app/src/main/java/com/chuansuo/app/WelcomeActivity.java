package com.chuansuo.app;

import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.CheckBox;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.preference.PreferenceManager;

import com.chuansuo.utils.AppUtils;

/** 显示首次启动的协议和隐私确认，并在确认后进入地图。开发：YH（工具类引用调整） */
public class WelcomeActivity extends AppCompatActivity {
    private SharedPreferences preferences;
    private CheckBox checkBox;
    private boolean agreementAccepted;
    private boolean privacyAccepted;
    private boolean renderingConsent;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_welcome);
        SecondaryChrome.applySystemBars(this, getWindow());

        PreferenceManager.setDefaultValues(this, R.xml.preferences_main, false);

        TextView credit = findViewById(R.id.welcome_credit);
        credit.setText(getString(R.string.welcome_credit, getString(R.string.app_author)));
        findViewById(R.id.startButton).setOnClickListener(view -> startMainActivity());
        findViewById(R.id.welcome_agreement).setOnClickListener(view -> showPolicy(true));
        findViewById(R.id.welcome_privacy).setOnClickListener(view -> showPolicy(false));

        preferences = AppConsent.preferences(this);
        agreementAccepted = preferences.getBoolean(AppConsent.AGREEMENT, false);
        privacyAccepted = preferences.getBoolean(AppConsent.PRIVACY, false);
        checkBox = findViewById(R.id.check_agreement);
        renderConsent();
        checkBox.setOnCheckedChangeListener((button, checked) -> {
            if (renderingConsent) return;
            if (checked && !hasConsent()) {
                AppUtils.DisplayToast(this, getString(R.string.app_error_read));
                renderConsent();
            } else if (!checked) {
                agreementAccepted = false;
                privacyAccepted = false;
                saveConsent();
            }
        });
    }

    private void startMainActivity() {
        if (!hasConsent()) {
            AppUtils.DisplayToast(this, getString(R.string.app_error_agreement));
            return;
        }
        ((ChuanSuoApplication) getApplication()).initializeMapSdkIfConsented();
        startActivity(new Intent(this, MainActivity.class));
        finish();
    }

    private boolean hasConsent() {
        return agreementAccepted && privacyAccepted;
    }

    private void renderConsent() {
        renderingConsent = true;
        checkBox.setChecked(hasConsent());
        renderingConsent = false;
    }

    private void saveConsent() {
        preferences.edit()
                .putBoolean(AppConsent.AGREEMENT, agreementAccepted)
                .putBoolean(AppConsent.PRIVACY, privacyAccepted)
                .apply();
    }

    private void showPolicy(boolean agreement) {
        Dialog dialog = new Dialog(this, android.R.style.Theme_Material_Light_NoActionBar);
        dialog.setContentView(R.layout.user_agreement);

        Toolbar toolbar = dialog.findViewById(R.id.policy_toolbar);
        toolbar.setTitle(agreement ? R.string.app_agreement : R.string.app_privacy);
        toolbar.setNavigationOnClickListener(view -> dialog.dismiss());
        TextView content = dialog.findViewById(R.id.tv_content);
        content.setText(agreement ? R.string.app_agreement_content : R.string.app_privacy_content);
        dialog.findViewById(R.id.tv_cancel).setOnClickListener(view -> setPolicyResult(dialog, agreement, false));
        dialog.findViewById(R.id.tv_agree).setOnClickListener(view -> setPolicyResult(dialog, agreement, true));

        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            window.setBackgroundDrawableResource(R.color.ui_canvas);
            SecondaryChrome.applySystemBars(this, window);
        }
    }

    private void setPolicyResult(Dialog dialog, boolean agreement, boolean accepted) {
        if (agreement) {
            agreementAccepted = accepted;
        } else {
            privacyAccepted = accepted;
        }
        saveConsent();
        renderConsent();
        dialog.dismiss();
    }

}
