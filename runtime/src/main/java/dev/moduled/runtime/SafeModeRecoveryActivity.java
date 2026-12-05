package dev.moduled.runtime;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Минимальный экран восстановления в safe mode (ТЗ §18.1 CR-03: «минимальная
 * часть runtime для диагностики и восстановления остаётся»).
 *
 * <p>Намеренно построен на базовых виджетах Android без Material Components:
 * MD3-библиотеки не переносятся внутрь хоста (PAT-07, §21.1). Активность
 * объявляется патчером в manifest хоста; без объявления она не доступна, и это
 * фиксируется в отчёте патчинга.</p>
 */
public final class SafeModeRecoveryActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        root.setPadding(padding, padding, padding, padding);

        TextView title = new TextView(this);
        title.setText("TikTok Moduled: safe mode");
        title.setTextSize(20f);
        root.addView(title);

        TextView body = new TextView(this);
        body.setText("Crash protection is active after two consecutive crashed launches "
                + "or damaged safety state. Modules are disabled. "
                + "The app is running without modules, "
                + "including the region module and in-app manager.");
        body.setPadding(0, dp(12), 0, dp(12));
        root.addView(body);

        RuntimeBootstrap bootstrap = RuntimeBootstrap.get();
        TextView details = new TextView(this);
        if (bootstrap == null) {
            details.setText("Runtime is not initialized in this process: reopen the app "
                    + "or use TModules for diagnostics.");
        } else {
            details.setText(bootstrap.diagnostics().toReport());
            details.setTextIsSelectable(true);
        }
        root.addView(details);

        Button reset = new Button(this);
        reset.setText("Exit safe mode and enable modules");
        reset.setMinimumHeight(dp(48));
        reset.setOnClickListener(view -> {
            RuntimeBootstrap current = RuntimeBootstrap.get();
            if (current != null) {
                current.resetSafeMode("SafeModeRecoveryActivity");
            }
            TextView note = new TextView(SafeModeRecoveryActivity.this);
            note.setText("Safe mode reset. Close and reopen the app: "
                    + "modules load only when the process next starts.");
            note.setPadding(0, dp(12), 0, 0);
            root.addView(note);
            reset.setEnabled(false);
        });
        LinearLayout.LayoutParams resetParams =
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        resetParams.topMargin = dp(16);
        resetParams.gravity = Gravity.START;
        root.addView(reset, resetParams);

        Button close = new Button(this);
        close.setText("Close");
        close.setMinimumHeight(dp(48));
        close.setOnClickListener(view -> finish());
        root.addView(close, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    /** Проверка доступности экрана для патчера и диагностики. */
    public static boolean isDeclared(android.content.Context context) {
        try {
            android.content.pm.ActivityInfo[] activities = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(),
                            android.content.pm.PackageManager.GET_ACTIVITIES).activities;
            // NameNotFoundException обрабатывается общим catch ниже.
            if (activities == null) {
                return false;
            }
            for (android.content.pm.ActivityInfo info : activities) {
                if (SafeModeRecoveryActivity.class.getName().equals(info.name)) {
                    return true;
                }
            }
            return false;
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }
}
