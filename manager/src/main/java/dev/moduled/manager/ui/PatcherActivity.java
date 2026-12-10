package dev.moduled.manager.ui;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputLayout;
import dev.moduled.core.Limits;
import dev.moduled.core.Result;
import dev.moduled.manager.AppExecutors;
import dev.moduled.manager.R;
import dev.moduled.patcher.AbiSupport;
import dev.moduled.patcher.ApkAnalysis;
import dev.moduled.patcher.ApkAnalyzer;
import dev.moduled.patcher.CompatibilityProfile;
import dev.moduled.patcher.PatchOutcome;
import dev.moduled.patcher.PatchPlan;
import dev.moduled.patcher.PatcherEngine;
import dev.moduled.patcher.RuntimePayload;
import dev.moduled.patcher.SigningKeys;
import dev.moduled.patcher.SigningProfile;
import dev.moduled.ui.Clipboard;
import dev.moduled.ui.Dialogs;
import dev.moduled.ui.Formatters;
import dev.moduled.ui.Md3;
import dev.moduled.ui.Motion;
import dev.moduled.ui.Widgets;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Патчер хоста (ТЗ §7, §21.2 экран 2) в MD3-компоновке «действие + поток».
 *
 * <p>Снизу слева — главная кнопка «+» (выбор APK). После успешного анализа слева
 * от неё появляется вторая кнопка с галочкой, которая запускает патч. Сверху
 * растёт полоса прогресса: при ошибке она замирает на достигнутом значении и
 * краснеет. Под полосой — раскрывающийся лог, а над ним — карточка результата:
 * ошибка с «Копировать» либо «APK готов к установке» с кнопкой «Установить».</p>
 */
public final class PatcherActivity extends BaseScreenActivity {

    private static final int REQUEST_PICK_APK = 4101;
    private static final int REQUEST_PICK_KEYSTORE = 4102;
    private static final int MAX_LOG_LINES = 4000;
    /** Результат установки из сессии {@code PackageInstaller}. */
    private static final String ACTION_INSTALL_RESULT =
            "dev.moduled.manager.action.INSTALL_RESULT";

    private BroadcastReceiver installResultReceiver;

    private LinearLayout column;
    private MaterialCardView progressCard;
    private LinearProgressIndicator progressBar;
    private TextView stageText;
    private LinearLayout statusHost;
    private MaterialCardView logCard;
    private ScrollView logScroll;
    private TextView logView;
    private ImageView logChevron;
    private boolean logExpanded;
    private ExtendedFloatingActionButton pickFab;
    private ExtendedFloatingActionButton patchFab;
    private TextView signingStatus;
    private TextView payloadStatus;

    private final StringBuilder logBuffer = new StringBuilder();
    private String lastStage = "";
    private int progressValue;
    private boolean busy;
    private boolean progressActive;

    private File selectedApk;
    private ApkAnalysis analysis;
    private File payloadDex;
    private File payloadNativeRoot;
    private SigningKeys.Loaded signingKey;
    private volatile int signingGeneration;
    private volatile int apkSelectionGeneration;
    private volatile int patchGeneration;
    private boolean screenDestroyed;

    @Override
    protected void onCreateScreen(Bundle savedInstanceState) {
        toolbar.setTitle(R.string.screen_patcher);
        column = scrollContent();
        column.setPadding(dp(16), dp(4), dp(16), dp(132));

        column.addView(buildProgressCard(), Widgets.matchWidth(this, 12));
        statusHost = Widgets.column(this);
        column.addView(statusHost, Widgets.matchWidth(this, 0));
        column.addView(buildLogCard(), Widgets.matchWidth(this, 12));
        column.addView(buildOptionsCard(), Widgets.matchWidth(this, 8));
        addFloatingButtons();
        showIntroCard();

        initializeDefaultSigningKey();
        AppExecutors.get().background(this::preparePayload);
        revealContent(column);
    }

    @Override
    protected void onDestroy() {
        screenDestroyed = true;
        signingGeneration++;
        apkSelectionGeneration++;
        patchGeneration++;
        if (installResultReceiver != null) {
            try {
                unregisterReceiver(installResultReceiver);
            } catch (IllegalArgumentException ignored) {
                // Приёмник уже отключён: повторная отмена безопасна.
            }
            installResultReceiver = null;
        }
        super.onDestroy();
    }

    private boolean isScreenActive() {
        return !screenDestroyed && !isFinishing() && !isDestroyed();
    }

    // --- Верхний блок: прогресс ---------------------------------------------

    private MaterialCardView buildProgressCard() {
        progressCard = Widgets.card(this);
        progressCard.setVisibility(View.INVISIBLE);
        LinearLayout content = Widgets.content(progressCard);
        content.setPadding(dp(16), dp(14), dp(16), dp(16));

        LinearLayout header = Widgets.row(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = Widgets.eyebrow(this, getString(R.string.patcher_progress_title));
        header.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stageText = Widgets.label(this, getString(R.string.patcher_progress_idle));
        header.addView(stageText);
        content.addView(header, Widgets.matchWidth(this, 10));

        progressBar = Widgets.progress(this);
        progressBar.setMax(100);
        progressBar.setProgressCompat(0, false);
        progressBar.setTrackCornerRadius(dp(6));
        progressBar.setTrackColor(themeColor(
                com.google.android.material.R.attr.colorSurfaceContainerHighest));
        progressBar.setIndicatorColor(themeColor(
                com.google.android.material.R.attr.colorPrimary));
        content.addView(progressBar, Widgets.matchWidth(this, 0));
        return progressCard;
    }

    private void showProgress() {
        progressActive = true;
        progressValue = 0;
        lastStage = "";
        progressBar.setProgressCompat(0, false);
        progressBar.setIndicatorColor(themeColor(
                com.google.android.material.R.attr.colorPrimary));
        progressBar.setTrackColor(themeColor(
                com.google.android.material.R.attr.colorSurfaceContainerHighest));
        stageText.setText(getString(R.string.patcher_progress_started));
        if (progressCard.getVisibility() != View.VISIBLE) {
            progressCard.setVisibility(View.VISIBLE);
            Motion.riseIn(progressCard, 0L);
        }
    }

    private void updateProgress(int percent, String stage) {
        progressValue = percent;
        if (progressBar.getProgress() != percent) {
            progressBar.setProgressCompat(percent, true);
        }
        stageText.setText(stage + " · " + percent + "%");
        // В лог попадает одна строка на этап: счётчики записей меняются на
        // каждой записи и не должны заливать лог тысячами строк.
        String stageKey = stage.replaceAll("[0-9/]", "").trim();
        if (!stageKey.equals(lastStage)) {
            lastStage = stageKey;
            appendLog(stage);
        }
    }

    /** Ошибка: полоса останавливается на достигнутом значении и краснеет. */
    private void freezeProgressWithError() {
        progressBar.setIndicatorColor(themeColor(
                com.google.android.material.R.attr.colorError));
        progressBar.setTrackColor(themeColor(
                com.google.android.material.R.attr.colorErrorContainer));
        stageText.setText(getString(R.string.patcher_stopped_at, progressValue));
        if (progressCard.getVisibility() != View.VISIBLE) {
            progressCard.setVisibility(View.VISIBLE);
            Motion.riseIn(progressCard, 0L);
        }
        Motion.shake(progressCard);
    }

    // --- Лог ----------------------------------------------------------------

    private MaterialCardView buildLogCard() {
        logCard = Widgets.card(this);
        LinearLayout content = Widgets.content(logCard);
        content.setPadding(dp(8), dp(6), dp(8), dp(8));

        LinearLayout header = Widgets.row(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(6), dp(4), dp(6));
        header.addView(Widgets.iconBadge(this, R.drawable.ic_monitor_heart,
                        com.google.android.material.R.attr.colorSurfaceContainerHighest,
                        com.google.android.material.R.attr.colorOnSurfaceVariant, 36),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView title = Widgets.title(this, getString(R.string.patcher_log_title));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.leftMargin = dp(12);
        header.addView(title, titleParams);
        logChevron = new ImageView(this);
        logChevron.setImageResource(R.drawable.ic_expand_more);
        Md3.tint(logChevron, themeColor(
                com.google.android.material.R.attr.colorOnSurfaceVariant));
        logChevron.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(logChevron, new LinearLayout.LayoutParams(dp(24), dp(24)));
        header.setOnClickListener(v -> setLogExpanded(!logExpanded));
        Motion.pressScale(header, 0.99f);
        content.addView(header, Widgets.matchWidth(this, 0));

        logView = Widgets.mono(this, getString(R.string.patcher_log_empty));
        logView.setTextSize(11f);

        logScroll = new ScrollView(this);
        logScroll.setVerticalScrollBarEnabled(true);
        logScroll.setBackground(Md3.rounded(this, themeColor(
                com.google.android.material.R.attr.colorSurfaceContainerLowest), 12));
        logScroll.setPadding(dp(10), dp(10), dp(10), dp(10));
        logScroll.addView(logView, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        logScroll.setVisibility(View.GONE);
        content.addView(logScroll, Widgets.matchWidth(this, 0));
        return logCard;
    }

    private void setLogExpanded(boolean expanded) {
        logExpanded = expanded;
        Motion.toggleExpanded(logScroll, expanded);
        logChevron.animate().rotation(expanded ? 180f : 0f)
                .setDuration(Motion.MEDIUM_1)
                .setInterpolator(Motion.standard())
                .start();
    }

    private void appendLog(String line) {
        if (line == null || line.isEmpty()) {
            return;
        }
        String stamp = new java.text.SimpleDateFormat("HH:mm:ss", Locale.ROOT)
                .format(new java.util.Date());
        logBuffer.append(stamp).append("  ").append(line).append('\n');
        String text = logBuffer.toString();
        if (countLines(text) > MAX_LOG_LINES) {
            int cut = text.indexOf('\n', text.length() - MAX_LOG_LINES * 40);
            if (cut > 0 && cut + 1 < text.length()) {
                logBuffer.setLength(0);
                logBuffer.append(text, cut + 1, text.length());
            }
        }
        if (logView != null) {
            logView.setText(logBuffer.toString());
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private static int countLines(String text) {
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    private void resetLog() {
        logBuffer.setLength(0);
        if (logView != null) {
            logView.setText(getString(R.string.patcher_log_empty));
        }
    }

    // --- Карточки состояния ---------------------------------------------------

    private void setStatusCard(View card) {
        statusHost.removeAllViews();
        statusHost.addView(card, Widgets.matchWidth(this, 12));
        Motion.riseIn(card, 0L);
    }

    private void showIntroCard() {
        statusHost.removeAllViews();
    }

    private void addStep(LinearLayout parent, int iconRes, int textRes) {
        LinearLayout row = Widgets.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(Widgets.iconBadge(this, iconRes,
                        com.google.android.material.R.attr.colorSecondaryContainer,
                        com.google.android.material.R.attr.colorOnSecondaryContainer, 32),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = dp(12);
        row.addView(Widgets.body(this, getString(textRes)), textParams);
        LinearLayout.LayoutParams params = Widgets.matchWidth(this, 0);
        params.topMargin = dp(10);
        parent.addView(row, params);
    }

    private void showAnalysisCard() {
        MaterialCardView card = Widgets.card(this);
        LinearLayout content = Widgets.content(card);
        content.addView(Widgets.eyebrow(this, getString(R.string.patcher_analysis_eyebrow)));
        LinearLayout header = Widgets.row(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Widgets.title(this, getString(R.string.patcher_analysis_title)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        com.google.android.material.chip.Chip chip = Widgets.statusChip(this, "APK",
                com.google.android.material.R.attr.colorSecondaryContainer,
                com.google.android.material.R.attr.colorOnSecondaryContainer);
        Motion.popIn(chip, 80L);
        header.addView(chip);
        content.addView(header, Widgets.matchWidth(this, 8));

        content.addView(Widgets.keyValue(this, getString(R.string.patcher_info_package),
                analysis.packageId), Widgets.matchWidth(this, 0));
        content.addView(Widgets.keyValue(this, getString(R.string.patcher_info_version),
                        analysis.versionName + " (" + analysis.versionCode + ")"),
                Widgets.matchWidth(this, 0));
        content.addView(Widgets.keyValue(this, getString(R.string.patcher_info_abi),
                        analysis.abis.isEmpty() ? "—" : String.join(", ", analysis.abis)),
                Widgets.matchWidth(this, 0));
        content.addView(Widgets.keyValue(this, getString(R.string.patcher_info_size),
                        Formatters.sizeWithBytes(analysis.sizeBytes)),
                Widgets.matchWidth(this, 0));

        if (analysis.looksLikeSplit) {
            TextView warning = Widgets.body(this, getString(R.string.patcher_apk_format_note));
            warning.setTextColor(themeColor(
                    com.google.android.material.R.attr.colorError));
            LinearLayout.LayoutParams warningParams = Widgets.matchWidth(this, 0);
            warningParams.topMargin = dp(10);
            content.addView(warning, warningParams);
        }
        setStatusCard(card);
    }

    private void showErrorCard(String summary, String technical) {
        MaterialCardView card = Widgets.card(this);
        card.setStrokeColor(themeColor(com.google.android.material.R.attr.colorError));
        LinearLayout content = Widgets.content(card);

        LinearLayout header = Widgets.row(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Widgets.iconBadge(this, R.drawable.ic_warning,
                        com.google.android.material.R.attr.colorErrorContainer,
                        com.google.android.material.R.attr.colorOnErrorContainer, 40),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView title = Widgets.title(this, getString(R.string.patcher_failed));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.leftMargin = dp(12);
        header.addView(title, titleParams);
        content.addView(header, Widgets.matchWidth(this, 10));

        content.addView(Widgets.body(this, summary), Widgets.matchWidth(this, 8));

        final String safeTechnical = redactSensitiveDetail(technical);
        if (!safeTechnical.isEmpty()) {
            LinearLayout details = Widgets.column(this);
            TextView detailView = Widgets.mono(this, safeTechnical);
            detailView.setTextSize(11f);
            details.addView(detailView, Widgets.matchWidth(this, 0));
            details.setVisibility(View.GONE);

            MaterialButton toggle = Widgets.textButton(this,
                    getString(R.string.patcher_details_show), v -> { });
            toggle.setOnClickListener(v -> {
                boolean show = details.getVisibility() != View.VISIBLE;
                Motion.toggleExpanded(details, show);
                toggle.setText(show ? R.string.patcher_details_hide
                        : R.string.patcher_details_show);
            });
            content.addView(toggle, Widgets.wrapWidth(this, 4));

            LinearLayout actions = Widgets.row(this);
            actions.addView(Widgets.outlinedButton(this,
                            getString(R.string.patcher_copy_error),
                            v -> Clipboard.copyText(this, "patcher-error", safeTechnical)),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            MaterialButton pickAgain = Widgets.textButton(this,
                    getString(R.string.patcher_fab_pick), v -> {
                        if (!busy) {
                            pickApk();
                        }
                    });
            LinearLayout.LayoutParams againParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            againParams.leftMargin = dp(8);
            actions.addView(pickAgain, againParams);
            content.addView(actions, Widgets.matchWidth(this, 8));
            content.addView(details, Widgets.matchWidth(this, 0));
        }
        setStatusCard(card);
    }

    private void showSuccessCard(PatchOutcome outcome) {
        MaterialCardView card = Widgets.card(this);
        card.setStrokeColor(themeColor(
                com.google.android.material.R.attr.colorPrimary));
        LinearLayout content = Widgets.content(card);

        LinearLayout header = Widgets.row(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(Widgets.iconBadge(this, R.drawable.ic_check,
                        com.google.android.material.R.attr.colorPrimaryContainer,
                        com.google.android.material.R.attr.colorOnPrimaryContainer, 40),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView title = Widgets.title(this,
                getString(R.string.patcher_ready_to_install));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.leftMargin = dp(12);
        header.addView(title, titleParams);
        content.addView(header, Widgets.matchWidth(this, 10));

        final File output = outcome.output;
        String path = output == null ? "" : output.getAbsolutePath();
        content.addView(Widgets.keyValue(this, getString(R.string.patcher_info_output), path),
                Widgets.matchWidth(this, 0));
        content.addView(Widgets.keyValue(this, getString(R.string.patcher_info_sha256),
                        Formatters.groupedHash(outcome.sha256)),
                Widgets.matchWidth(this, 0));
        if (!outcome.checks.isEmpty()) {
            // Итог проверки по требованиям установщика Android: сжатый
            // resources.arsc или невыровненные .so дают ошибку разбора пакета.
            content.addView(Widgets.keyValue(this,
                            getString(R.string.patcher_info_installer_check),
                            getString(R.string.patcher_check_passed, outcome.checks.size())),
                    Widgets.matchWidth(this, 0));
        }

        LinearLayout actions = Widgets.row(this);
        MaterialButton install = Widgets.filledButton(this,
                getString(R.string.patcher_install), v -> installApk(output));
        install.setIconResource(R.drawable.ic_download);
        install.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        actions.addView(install, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        MaterialButton copyPath = Widgets.textButton(this,
                getString(R.string.patcher_copy_path),
                v -> Clipboard.copyText(this, "patcher-output", path));
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        copyParams.leftMargin = dp(8);
        actions.addView(copyPath, copyParams);
        LinearLayout.LayoutParams actionParams = Widgets.matchWidth(this, 0);
        actionParams.topMargin = dp(12);
        content.addView(actions, actionParams);
        setStatusCard(card);
    }

    // --- Плавающие кнопки -----------------------------------------------------

    private void addFloatingButtons() {
        LinearLayout bar = Widgets.row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        patchFab = new ExtendedFloatingActionButton(this);
        patchFab.setText(R.string.patcher_fab_patch);
        patchFab.setIconResource(R.drawable.ic_check);
        patchFab.setVisibility(View.GONE);
        patchFab.setOnClickListener(v -> {
            if (!busy) {
                startPatch();
            }
        });
        LinearLayout.LayoutParams patchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        patchParams.rightMargin = dp(12);
        bar.addView(patchFab, patchParams);

        pickFab = new ExtendedFloatingActionButton(this);
        pickFab.setText(R.string.patcher_fab_pick);
        pickFab.setIconResource(R.drawable.ic_add);
        pickFab.setOnClickListener(v -> {
            if (!busy) {
                pickApk();
            }
        });
        bar.addView(pickFab, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.gravity = Gravity.BOTTOM | Gravity.START;
        params.setMargins(dp(16), 0, dp(16), dp(16));
        content.addView(bar, params);
    }

    private void revealPatchFab() {
        if (patchFab == null || patchFab.getVisibility() == View.VISIBLE) {
            return;
        }
        patchFab.setVisibility(View.VISIBLE);
        patchFab.setAlpha(0f);
        patchFab.setScaleX(0.6f);
        patchFab.setScaleY(0.6f);
        patchFab.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(Motion.MEDIUM_2)
                .setInterpolator(Motion.decelerate())
                .start();
    }

    private void setBusy(boolean value) {
        busy = value;
        if (pickFab != null) {
            pickFab.setEnabled(!value);
            pickFab.setAlpha(value ? 0.5f : 1f);
        }
        if (patchFab != null) {
            patchFab.setEnabled(!value);
            patchFab.setAlpha(value ? 0.5f : 1f);
        }
    }

    // --- Настройки подписи и полезной нагрузки --------------------------------

    private MaterialCardView buildOptionsCard() {
        MaterialCardView card = Widgets.card(this);
        LinearLayout content = Widgets.content(card);
        content.addView(Widgets.eyebrow(this, getString(R.string.patcher_section_signing)));

        signingStatus = Widgets.body(this, getString(R.string.patcher_signing_loading));
        signingStatus.setTextColor(themeColor(
                com.google.android.material.R.attr.colorOnSurface));
        content.addView(signingStatus, Widgets.matchWidth(this, 8));

        payloadStatus = Widgets.label(this, "");
        content.addView(payloadStatus, Widgets.matchWidth(this, 0));

        content.addView(Widgets.body(this, getString(R.string.patcher_signature_note)),
                Widgets.matchWidth(this, 10));

        MaterialButton importKey = Widgets.outlinedButton(this,
                getString(R.string.patcher_signing_import), v -> {
                    if (!busy) {
                        pickSigningKeystore();
                    }
                });
        content.addView(importKey, Widgets.matchWidth(this, 8));
        content.addView(Widgets.body(this, getString(R.string.patcher_output_note)),
                Widgets.matchWidth(this, 0));
        return card;
    }

    /**
     * Полезная нагрузка платформы извлекается из assets один раз (§7.2 PAT-05).
     * Если runtime DEX не встроен в сборку, экран честно сообщает об этом:
     * тихий отказ недопустим (§22).
     */
    private void preparePayload() {
        File dir = new File(app().storageRoot(), "payload");
        File dex = new File(dir, "runtime-classes.dex");
        // Payload перезаписывается на каждом запуске менеджера, чтобы обновление
        // приложения не оставило старую пару runtime/native.
        boolean ok = copyAsset("tmoduled/runtime-classes.dex", dex);
        File nativeRoot = new File(dir, "native");
        copyAsset("tmoduled/native/arm64-v8a/libtmoduled-hook.so",
                new File(nativeRoot, "arm64-v8a/libtmoduled-hook.so"));
        copyAsset("tmoduled/native/armeabi-v7a/libtmoduled-hook.so",
                new File(nativeRoot, "armeabi-v7a/libtmoduled-hook.so"));
        boolean ready = ok;
        AppExecutors.get().main(() -> {
            if (!isScreenActive()) {
                return;
            }
            if (ready) {
                payloadDex = dex;
                payloadNativeRoot = nativeRoot;
                if (payloadStatus != null) {
                    payloadStatus.setText(getString(R.string.patcher_payload_ready));
                }
            } else {
                if (payloadStatus != null) {
                    payloadStatus.setText(R.string.patcher_payload_missing);
                    payloadStatus.setTextColor(themeColor(
                            com.google.android.material.R.attr.colorError));
                }
                showErrorCard(getString(R.string.patcher_payload_missing), "");
            }
        });
    }

    private boolean copyAsset(String assetPath, File target) {
        try (InputStream in = getAssets().open(assetPath)) {
            File parent = target.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                return false;
            }
            try (OutputStream out = new FileOutputStream(target)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }
            return target.length() > 0;
        } catch (IOException e) {
            return false;
        }
    }

    // --- Выбор APK ------------------------------------------------------------

    private void pickApk() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/vnd.android.package-archive");
        try {
            startActivityForResult(intent, REQUEST_PICK_APK);
        } catch (android.content.ActivityNotFoundException e) {
            // Некоторые устройства не знают MIME APK: пробуем любой файл.
            Intent any = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            any.addCategory(Intent.CATEGORY_OPENABLE);
            any.setType("*/*");
            startActivityForResult(any, REQUEST_PICK_APK);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_PICK_KEYSTORE) {
            if (resultCode == RESULT_OK && data != null && data.getData() != null) {
                importSigningKeystore(data.getData());
            } else if (signingKey == null) {
                initializeDefaultSigningKey();
            }
            return;
        }
        if (requestCode != REQUEST_PICK_APK || resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        selectedApk = null;
        analysis = null;
        progressActive = false;
        final int generation = ++apkSelectionGeneration;
        patchGeneration++;
        patchFab.setVisibility(View.GONE);
        setBusy(false);
        resetLog();
        progressCard.setVisibility(View.INVISIBLE);
        AppExecutors.get().background(() -> {
            File work = new File(app().storageRoot(), "patcher-input");
            if (!work.isDirectory() && !work.mkdirs()) {
                AppExecutors.get().main(() -> {
                    if (isScreenActive() && generation == apkSelectionGeneration) {
                        fail("WORKSPACE", "Working directory unavailable");
                    }
                });
                return;
            }
            File partial = null;
            File copy = null;
            try {
                partial = File.createTempFile("input-", ".apk.part", work);
                String partialName = partial.getName();
                copy = new File(work, partialName.substring(0,
                        partialName.length() - ".part".length()));
                copyUri(uri, partial, Limits.MAX_APK_FILE_BYTES);
                if (!partial.renameTo(copy)) {
                    throw new IOException("Could not finish copying the APK "
                            + "to internal storage");
                }
            } catch (IOException e) {
                if (partial != null) {
                    //noinspection ResultOfMethodCallIgnored
                    partial.delete();
                }
                if (copy != null) {
                    //noinspection ResultOfMethodCallIgnored
                    copy.delete();
                }
                AppExecutors.get().main(() -> {
                    if (isScreenActive() && generation == apkSelectionGeneration) {
                        fail("READ_APK", "Could not read the file: " + e.getMessage());
                    }
                });
                return;
            }
            AppExecutors.get().main(() -> {
                if (isScreenActive() && generation == apkSelectionGeneration) {
                    appendLog("File copied to internal storage");
                }
            });
            Result<ApkAnalysis> analyzed = ApkAnalyzer.analyze(copy);
            File copiedApk = copy;
            AppExecutors.get().main(() -> {
                if (!isScreenActive() || generation != apkSelectionGeneration) {
                    //noinspection ResultOfMethodCallIgnored
                    copiedApk.delete();
                    return;
                }
                if (!analyzed.isOk()) {
                    //noinspection ResultOfMethodCallIgnored
                    copiedApk.delete();
                    fail(analyzed.errorCode(), analyzed.errorMessage());
                    return;
                }
                selectedApk = copiedApk;
                analysis = analyzed.value();
                appendLog("APK read: " + analysis.packageId + " " + analysis.versionName);
                appendLog("ABI entries: " + analysis.abis.size()
                        + ", .so: " + analysis.nativeLibraries.size()
                        + ", dex: " + analysis.dexEntries.size());
                showAnalysisCard();
                revealPatchFab();
            });
        });
    }

    /** Copies a selected document and rejects providers that silently truncate it. */
    private void copyUri(Uri uri, File target, long maxBytes) throws IOException {
        long expectedSize = queryDocumentSize(uri);
        if (expectedSize > maxBytes) {
            throw new IOException("File exceeds the limit of " + maxBytes
                    + " bytes (source reports " + expectedSize + " bytes)");
        }
        InputStream source;
        try {
            source = getContentResolver().openInputStream(uri);
        } catch (RuntimeException e) {
            throw new IOException("Cannot access the selected document: "
                    + e.getMessage(), e);
        }
        if (source == null) {
            throw new IOException("Content resolver returned null");
        }
        try (InputStream in = source; OutputStream out = new FileOutputStream(target)) {
            DocumentCopySupport.copy(in, out, expectedSize, maxBytes);
        } catch (RuntimeException e) {
            throw new IOException("Could not read the selected document: "
                    + e.getMessage(), e);
        }
    }

    /** Returns -1 when a document provider does not publish a reliable size. */
    private long queryDocumentSize(Uri uri) {
        try (Cursor cursor = getContentResolver().query(uri,
                new String[] {OpenableColumns.SIZE}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (index >= 0 && !cursor.isNull(index)) {
                    return cursor.getLong(index);
                }
            }
        } catch (RuntimeException ignored) {
            // Some cloud/document providers do not support metadata queries.
        }
        return -1;
    }

    // --- Патч -----------------------------------------------------------------

    private List<Integer> selectedAbis() {
        List<Integer> abis = new ArrayList<>();
        if (analysis != null) {
            if (analysis.abis.contains("arm64-v8a")) {
                abis.add(AbiSupport.ARM64_V8A);
            }
            if (analysis.abis.contains("armeabi-v7a")) {
                abis.add(AbiSupport.ARMEABI_V7A);
            }
            if (analysis.abis.contains("x86_64")) {
                abis.add(AbiSupport.X86_64);
            }
        }
        if (abis.isEmpty()) {
            abis.add(AbiSupport.ARM64_V8A);
        }
        return abis;
    }

    private CompatibilityProfile profileFor(ApkAnalysis analysis) {
        // Профиль первой поставки (§28): фактический вход и ABI выбранного APK.
        // Версия TikTok в профиль не входит: патч и модули не привязаны к ней.
        List<Integer> abis = selectedAbis();
        String abiName = AbiSupport.name(abis.get(0));
        CompatibilityProfile.Builder builder = CompatibilityProfile
                .builder(analysis.packageId + "-" + abiName)
                .packageId(analysis.packageId)
                .abiName(abiName)
                .baseApkOnly(true)
                .note("Profile created from analysis of the selected APK");
        builder.supportedAbis(abis.toArray(new Integer[0]));
        return builder.build();
    }

    private RuntimePayload payload() {
        RuntimePayload.Builder builder = RuntimePayload.builder()
                .dex(payloadDex)
                .runtimeVersion(dev.moduled.manager.TModulesApplication.VERSION)
                .adapterName("tiktok-generic");
        if (payloadNativeRoot != null) {
            File arm64 = new File(payloadNativeRoot, "arm64-v8a/libtmoduled-hook.so");
            File armV7 = new File(payloadNativeRoot, "armeabi-v7a/libtmoduled-hook.so");
            if (arm64.isFile()) {
                builder.nativeLibrary("arm64-v8a", arm64);
            }
            if (armV7.isFile()) {
                builder.nativeLibrary("armeabi-v7a", armV7);
            }
        }
        return builder.build();
    }

    /** Одна кнопка «Патчить»: план строится автоматически, без отдельного шага. */
    private boolean allFilesHintShown;

    private void startPatch() {
        SigningKeys.Loaded selectedSigningKey = signingKey;
        if (analysis == null || selectedApk == null) {
            return;
        }
        if (selectedSigningKey == null) {
            fail("SIGNING", getString(R.string.patcher_signing_missing));
            return;
        }
        if (payloadDex == null) {
            fail("PAYLOAD", getString(R.string.patcher_payload_missing));
            return;
        }
        maybeOfferAllFilesAccess();
        final int generation = ++patchGeneration;
        setBusy(true);
        resetLog();
        if (!logExpanded) {
            setLogExpanded(true);
        }
        showProgress();
        appendLog("Starting patch: " + analysis.packageId + " " + analysis.versionName);

        final File apk = selectedApk;
        final ApkAnalysis currentAnalysis = analysis;
        AppExecutors.get().background(() -> {
            PatcherEngine engine = new PatcherEngine(payload(),
                    new File(app().storageRoot(), "patcher-work"));
            Result<PatchPlan> planned = engine.plan(apk, profileFor(currentAnalysis),
                    selectedAbis(), null, selectedSigningKey.fingerprint, null);
            if (!planned.isOk()) {
                AppExecutors.get().main(() -> {
                    if (isScreenActive() && generation == patchGeneration) {
                        setBusy(false);
                        fail(planned.errorCode(), planned.errorMessage());
                    }
                });
                return;
            }
            PatchPlan plan = planned.value();
            AppExecutors.get().main(() -> {
                if (isScreenActive() && generation == patchGeneration) {
                    appendLog("Plan: " + (plan.canProceed() ? "ready to patch" : "blocked"));
                }
            });
            if (!plan.canProceed()) {
                AppExecutors.get().main(() -> {
                    if (isScreenActive() && generation == patchGeneration) {
                        setBusy(false);
                        fail("PLAN", String.join("\n", plan.blockers));
                    }
                });
                return;
            }
            File publicDir = publicOutputDir();
            AppExecutors.get().main(() -> {
                if (isScreenActive() && generation == patchGeneration) {
                appendLog("Output directory: " + publicDir);
                }
            });
            String outputName = currentAnalysis.packageId + "-tmoduled-v"
                    + currentAnalysis.versionName + ".apk";
            Result<PatchOutcome> patched = engine.patch(plan, apk, selectedSigningKey,
                    outputName, publicDir, (percent, stage) ->
                            AppExecutors.get().main(() -> {
                                if (isScreenActive() && generation == patchGeneration) {
                                    updateProgress(percent, stage);
                                }
                            }));
            AppExecutors.get().main(() -> {
                if (!isScreenActive() || generation != patchGeneration) {
                    return;
                }
                setBusy(false);
                if (!patched.isOk()) {
                    fail(patched.errorCode(), patched.errorMessage());
                    return;
                }
                PatchOutcome outcome = patched.value();
                saveLastPatchReport(outcome);
                if (!outcome.succeeded()) {
                    updateProgress(progressValue, "Checking result");
                    fail("VERIFY", String.join("\n", outcome.blockers));
                    return;
                }
                updateProgress(100, "Done");
                appendLog("Patched APK: " + outcome.output);
                appendLog("SHA-256: " + outcome.sha256);
                for (String check : outcome.checks) {
                    appendLog("Check: " + check);
                }
                showSuccessCard(outcome);
                snack(getString(R.string.patcher_ready_to_install));
            });
        });
    }

    private void fail(String code, String detail) {
        String summary = localizedErrorSummary(code);
        String technical = code == null || code.isEmpty()
                ? detail : code + (detail == null || detail.isEmpty() ? "" : ": " + detail);
        appendLog("ERROR: " + technical);
        if (progressActive) {
            // Ошибка во время патча: полоса замирает на достигнутом проценте.
            freezeProgressWithError();
        } else if (progressCard != null) {
            // Ошибка анализа/выбора файла: прогресса ещё нет, полосу не показываем.
            progressCard.setVisibility(View.INVISIBLE);
        }
        showErrorCard(summary, technical);
    }

    private String localizedErrorSummary(String code) {
        if ("APK_CHANGED".equals(code)) {
            return getString(R.string.patcher_error_apk_changed);
        }
        if ("APK_ENTRY_CORRUPT".equals(code)) {
            return getString(R.string.patcher_error_apk_corrupt);
        }
        if ("APK_ENTRY_UNREADABLE".equals(code)
                || "APK_UNSUPPORTED_COMPRESSION".equals(code)) {
            return getString(R.string.patcher_error_apk_entry_unreadable);
        }
        if ("APK_MANIFEST_UNREADABLE".equals(code)
                || "APK_NO_MANIFEST".equals(code)
                || "APK_NO_PACKAGE".equals(code)) {
            return getString(R.string.patcher_error_apk_manifest);
        }
        if ("SIGN_FAILED".equals(code)) {
            return getString(R.string.patcher_error_sign_failed);
        }
        if ("VERIFY_STRUCTURE".equals(code)) {
            return getString(R.string.patcher_error_verify_structure);
        }
        if ("PATCH_OUTPUT_CORRUPT".equals(code)) {
            return getString(R.string.patcher_error_output_corrupt);
        }
        if ("PATCH_OUTPUT_UNWRITABLE".equals(code)
                || "PATCH_NO_OUTDIR".equals(code)) {
            return getString(R.string.patcher_error_output_unwritable);
        }
        if (code != null && code.startsWith("APK_")) {
            return getString(R.string.patcher_error_apk_invalid);
        }
        return getString(R.string.patcher_error_generic);
    }

    private String redactSensitiveDetail(String detail) {
        if (detail == null) {
            return "";
        }
        StringBuilder safe = new StringBuilder(detail.length());
        boolean privateKey = false;
        for (String line : detail.split("\\r?\\n", -1)) {
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.contains("-----begin") && lower.contains("private key")) {
                privateKey = true;
                safe.append("[private key hidden]\n");
                continue;
            }
            if (privateKey) {
                if (lower.contains("-----end") && lower.contains("private key")) {
                    privateKey = false;
                }
                continue;
            }
            if (lower.contains("fingerprint") || lower.contains("alias")
                    || lower.contains("certificate") || lower.contains("sha-256")
                    || lower.contains("sha256") || lower.contains("signature")
                    || lower.contains("подпись") || lower.contains("private key")
                    || lower.contains("password") || lower.contains("passwd")
                    || lower.contains("passphrase") || lower.contains("secret")) {
                safe.append("[sensitive signing detail hidden]\n");
            } else {
                safe.append(line).append('\n');
            }
        }
        return safe.toString().trim();
    }

    // --- Подпись --------------------------------------------------------------

    /** Creates the persistent first-run key, or loads the existing default key. */
    private void initializeDefaultSigningKey() {
        final int generation = signingGeneration;
        AppExecutors.get().background(() -> {
            File keyDir = new File(app().storageRoot(), "keys");
            Result<SigningKeys.Loaded> result = SigningKeys.loadOrCreate(
                    keyDir, SigningKeys.DEFAULT_ALIAS,
                    SigningProfile.Kind.DEVELOPMENT_SELF_SIGNED);
            AppExecutors.get().main(() -> {
                if (!isScreenActive() || generation != signingGeneration || signingKey != null) {
                    return;
                }
                if (!result.isOk()) {
                    signingStatus.setText(R.string.patcher_signing_unavailable);
                    fail(result.errorCode(), result.errorMessage());
                    return;
                }
                signingKey = result.value();
                signingStatus.setText(R.string.patcher_signing_ready_default);
            });
        });
    }

    private void pickSigningKeystore() {
        signingGeneration++;
        signingKey = null;
        if (signingStatus != null) {
            signingStatus.setText(R.string.patcher_signing_loading);
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQUEST_PICK_KEYSTORE);
        } catch (android.content.ActivityNotFoundException e) {
            fail("KEYSTORE_PICKER", e.getMessage());
        }
    }

    private void importSigningKeystore(Uri uri) {
        final int generation = signingGeneration;
        AppExecutors.get().background(() -> {
            File keyDir = new File(app().storageRoot(), "keys");
            File target = new File(keyDir, "imported-signing-keystore");
            File temporary = null;
            try {
                if (!keyDir.isDirectory() && !keyDir.mkdirs()) {
                    throw new IOException("Could not create the internal signing key directory");
                }
                temporary = File.createTempFile("imported-signing-keystore-", ".tmp", keyDir);
                copyUri(uri, temporary, 64L * 1024 * 1024);
                File copiedKeystore = temporary;
                AppExecutors.get().main(() -> {
                    if (!isScreenActive() || generation != signingGeneration) {
                        //noinspection ResultOfMethodCallIgnored
                        copiedKeystore.delete();
                        return;
                    }
                    if (target.isFile() && !target.delete()) {
                        //noinspection ResultOfMethodCallIgnored
                        copiedKeystore.delete();
                        fail("KEYSTORE_IMPORT",
                                "Could not replace the previously imported keystore");
                        return;
                    }
                    if (!copiedKeystore.renameTo(target)) {
                        //noinspection ResultOfMethodCallIgnored
                        copiedKeystore.delete();
                        fail("KEYSTORE_IMPORT",
                                "Could not save the keystore to internal storage");
                        return;
                    }
                    promptKeystorePasswords(target, generation);
                });
            } catch (IOException e) {
                if (temporary != null) {
                    //noinspection ResultOfMethodCallIgnored
                    temporary.delete();
                }
                AppExecutors.get().main(() -> {
                    if (isScreenActive() && generation == signingGeneration) {
                        fail("KEYSTORE_IMPORT", e.getMessage());
                    }
                });
            }
        });
    }

    private void promptKeystorePasswords(File keystore, int generation) {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        int horizontal = dp(24);
        fields.setPadding(horizontal, dp(8), horizontal, 0);
        EditText storePassword = passwordField(fields,
                R.string.patcher_keystore_password, R.string.patcher_keystore_password);
        EditText keyPassword = passwordField(fields,
                R.string.patcher_key_password, R.string.patcher_key_password);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.patcher_keystore_password_title)
                .setMessage(R.string.patcher_keystore_password_note)
                .setView(fields)
                .setNegativeButton(R.string.action_cancel, (dialog, which) -> { })
                .setPositiveButton(R.string.action_ok, (dialog, which) -> {
                    char[] storeChars = storePassword.getText().toString().toCharArray();
                    char[] keyChars = keyPassword.getText().length() == 0
                            ? storeChars.clone() : keyPassword.getText().toString().toCharArray();
                    storePassword.setText("");
                    keyPassword.setText("");
                    loadImportedAliases(keystore, generation, storeChars, keyChars);
                })
                .show();
    }

    private EditText passwordField(LinearLayout parent, int hint, int contentDescription) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(hint);
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setContentDescription(getString(contentDescription));
        layout.addView(input, new TextInputLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(8);
        parent.addView(layout, params);
        return input;
    }

    private void loadImportedAliases(File keystore, int generation,
                                     char[] storePassword, char[] keyPassword) {
        AppExecutors.get().background(() -> {
            Result<List<String>> aliases = SigningKeys.aliases(keystore, storePassword);
            AppExecutors.get().main(() -> {
                if (!isScreenActive() || generation != signingGeneration) {
                    Arrays.fill(storePassword, '\0');
                    Arrays.fill(keyPassword, '\0');
                    return;
                }
                if (!aliases.isOk()) {
                    Arrays.fill(storePassword, '\0');
                    Arrays.fill(keyPassword, '\0');
                    fail(aliases.errorCode(), aliases.errorMessage());
                    return;
                }
                List<String> names = aliases.value();
                if (names.size() == 1) {
                    loadImportedKey(keystore, names.get(0), generation,
                            storePassword, keyPassword);
                    return;
                }
                String[] safeLabels = new String[names.size()];
                for (int i = 0; i < safeLabels.length; i++) {
                    safeLabels[i] = getString(R.string.patcher_keystore_key_option, i + 1);
                }
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.patcher_keystore_key_title)
                        .setItems(safeLabels, (dialog, which) ->
                                loadImportedKey(keystore, names.get(which), generation,
                                        storePassword, keyPassword))
                        .setOnCancelListener(dialog -> {
                            Arrays.fill(storePassword, '\0');
                            Arrays.fill(keyPassword, '\0');
                        })
                        .show();
            });
        });
    }

    private void loadImportedKey(File keystore, String alias, int generation,
                                 char[] storePassword, char[] keyPassword) {
        AppExecutors.get().background(() -> {
            Result<SigningKeys.Loaded> loaded;
            try {
                loaded = SigningKeys.loadExternal(keystore, storePassword, alias, keyPassword);
            } finally {
                Arrays.fill(storePassword, '\0');
                Arrays.fill(keyPassword, '\0');
            }
            AppExecutors.get().main(() -> {
                if (!isScreenActive() || generation != signingGeneration) {
                    return;
                }
                if (!loaded.isOk()) {
                    fail(loaded.errorCode(), loaded.errorMessage());
                    return;
                }
                signingKey = loaded.value();
                signingStatus.setText(R.string.patcher_signing_ready_external);
        appendLog("Custom signing key loaded");
            });
        });
    }

    // --- Установка результата -------------------------------------------------

    private void installApk(File apk) {
        if (apk == null || !apk.isFile()) {
            snack(getString(R.string.patcher_installer_missing));
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !getPackageManager().canRequestPackageInstalls()) {
            snack(getString(R.string.patcher_unknown_sources), getString(R.string.action_ok),
                    () -> {
                        Intent settings = new Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName()));
                        try {
                            startActivity(settings);
                        } catch (android.content.ActivityNotFoundException e) {
                            snack(getString(R.string.patcher_installer_missing));
                        }
                    });
            return;
        }
        installThroughSession(apk);
    }

    /**
     * Установка через {@link android.content.pm.PackageInstaller.Session}: байты
     * APK копирует сам менеджер, как это делают файловые менеджеры.
     *
     * <p>Прежний путь ({@code ACTION_VIEW} + {@code FileProvider}) зависел от
     * того, как системный установщик читает {@code content://} на файл из
     * {@code Android/data/<пакет>/files}: часть прошивок на этом ломается и
     * сообщает «There was a problem while parsing the package», хотя APK
     * корректен. Сессия же отдаёт байты напрямую и возвращает точный код
     * отказа установщика, который мы показываем пользователю.</p>
     */
    private void installThroughSession(File apk) {
        final long size = apk.length();
        appendLog(getString(R.string.patcher_install_copying));
        registerInstallResultReceiver();
        AppExecutors.get().background(() -> {
            String failure = null;
            try {
                android.content.pm.PackageInstaller installer =
                        getPackageManager().getPackageInstaller();
                android.content.pm.PackageInstaller.SessionParams params =
                        new android.content.pm.PackageInstaller.SessionParams(
                                android.content.pm.PackageInstaller.SessionParams
                                        .MODE_FULL_INSTALL);
                params.setSize(size);
                int sessionId = installer.createSession(params);
                Intent result = new Intent(ACTION_INSTALL_RESULT).setPackage(getPackageName());
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    flags |= PendingIntent.FLAG_MUTABLE;
                }
                PendingIntent pending = PendingIntent.getBroadcast(this, sessionId, result, flags);
                android.content.pm.PackageInstaller.Session session =
                        installer.openSession(sessionId);
                try {
                    try (OutputStream out = session.openWrite("base.apk", 0, size);
                         InputStream in = new FileInputStream(apk)) {
                        byte[] buffer = new byte[256 * 1024];
                        long copied = 0;
                        int loggedPercent = 0;
                        int read;
                        while ((read = in.read(buffer)) > 0) {
                            out.write(buffer, 0, read);
                            copied += read;
                            int percent = (int) (100L * copied / Math.max(1L, size));
                            if (percent / 25 > loggedPercent) {
                                loggedPercent = percent / 25;
                                final int shown = percent;
                                AppExecutors.get().main(() -> appendLog(
                                        getString(R.string.patcher_install_copying_progress,
                                                shown)));
                            }
                        }
                        out.flush();
                        session.fsync(out);
                    }
                    session.commit(pending.getIntentSender());
                } finally {
                    session.close();
                }
            } catch (Exception e) {
                failure = e.getClass().getSimpleName()
                        + (e.getMessage() == null ? "" : ": " + e.getMessage());
            }
            final String error = failure;
            AppExecutors.get().main(() -> {
                if (error == null) {
                    return;
                }
                // Сессия недоступна (запрет политики устройства, нет места):
                // прежний путь через FileProvider остаётся запасным вариантом.
                appendLog(getString(R.string.patcher_install_session_failed, error));
                installThroughIntent(apk);
            });
        });
    }

    /** Запасной путь: системный установщик с {@code content://} на опубликованный APK. */
    private void installThroughIntent(File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(this,
                    getPackageName() + ".fileprovider", apk);
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (IllegalArgumentException | android.content.ActivityNotFoundException e) {
            snack(getString(R.string.patcher_installer_missing));
        }
    }

    /** Результат установки из сессии: точный код отказа вместо «не удалось». */
    private void registerInstallResultReceiver() {
        if (installResultReceiver != null) {
            return;
        }
        installResultReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                int status = intent.getIntExtra(android.content.pm.PackageInstaller.EXTRA_STATUS,
                        android.content.pm.PackageInstaller.STATUS_FAILURE);
                String message = intent.getStringExtra(
                        android.content.pm.PackageInstaller.EXTRA_STATUS_MESSAGE);
                if (status == android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    android.os.Parcelable raw = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                    Intent confirmation = raw instanceof Intent ? (Intent) raw : null;
                    if (confirmation != null) {
                        try {
                            startActivity(confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                        } catch (android.content.ActivityNotFoundException e) {
                            snack(getString(R.string.patcher_installer_missing));
                        }
                    }
                    return;
                }
                if (status == android.content.pm.PackageInstaller.STATUS_SUCCESS) {
                    appendLog(getString(R.string.patcher_install_done));
                    snack(getString(R.string.patcher_install_done));
                    return;
                }
                String detail = message == null || message.isEmpty()
                        ? getString(R.string.patcher_install_status_unknown, status)
                        : message;
                appendLog(getString(R.string.patcher_install_failed, detail));
                new MaterialAlertDialogBuilder(PatcherActivity.this)
                        .setTitle(R.string.patcher_install_failed_title)
                        .setMessage(detail)
                        .setPositiveButton(R.string.action_ok, null)
                        .setNeutralButton(R.string.patcher_copy_error,
                                (dialog, which) -> Clipboard.copyText(
                                        PatcherActivity.this, "install-error", detail))
                        .show();
            }
        };
        IntentFilter filter = new IntentFilter(ACTION_INSTALL_RESULT);
        ContextCompat.registerReceiver(this, installResultReceiver, filter,
                ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    // --- Публикация и отчёты --------------------------------------------------

    /**
     * Android 11+ разрешает запись в /storage/emulated/0 только с доступом
     * «Все файлы». Без него патч работает (APK уходит в app-specific каталог),
     * но об этом стоит сказать один раз и дать кнопку на настройки.
     */
    private void maybeOfferAllFilesAccess() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || allFilesHintShown) {
            return;
        }
        if (Environment.isExternalStorageManager()) {
            return;
        }
        File shared = new File(Environment.getExternalStorageDirectory(), "tmoduled");
        if (isWritableDirectory(shared)) {
            return;
        }
        allFilesHintShown = true;
        snack(getString(R.string.patcher_all_files_hint),
                getString(R.string.patcher_all_files_hint_action), () -> {
                    try {
                        startActivity(new Intent(
                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (android.content.ActivityNotFoundException e) {
                        try {
                            startActivity(new Intent(
                                    Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                        } catch (android.content.ActivityNotFoundException ignored) {
                            snack(getString(R.string.patcher_all_files_hint_settings_missing));
                        }
                    }
                });
    }

    /**
     * Каталог, куда публикуется готовый APK. На Android 10+ scoped storage
     * запрещает запись в /storage/emulated/0 без разрешения «Все файлы»:
     * поэтому каталог проверяется реальной записью, а при отказе берётся
     * app-specific папка (она видна установщику через FileProvider).
     */
    private File publicOutputDir() {
        File shared = new File(Environment.getExternalStorageDirectory(), "tmoduled");
        if (isWritableDirectory(shared)) {
            return shared;
        }
        File appSpecific = getExternalFilesDir("tmoduled");
        if (appSpecific != null && isWritableDirectory(appSpecific)) {
            return appSpecific;
        }
        File internal = new File(app().storageRoot(), "out");
        isWritableDirectory(internal);
        return internal;
    }

    /** Проверяет каталог настоящей записью: `mkdirs()` на scoped storage врёт. */
    private boolean isWritableDirectory(File directory) {
        if (directory == null) {
            return false;
        }
        try {
            if (!directory.isDirectory() && !directory.mkdirs()) {
                return false;
            }
            File probe = new File(directory, ".write-probe-" + System.nanoTime());
            try (java.io.FileOutputStream ignored = new java.io.FileOutputStream(probe)) {
                ignored.write(0);
            }
            //noinspection ResultOfMethodCallIgnored
            probe.delete();
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private void saveLastPatchReport(PatchOutcome outcome) {
        try {
            java.nio.file.Files.write(
                    new File(app().storageRoot(), AccessActivity.LAST_PATCH_DIFF_FILE).toPath(),
                    redactSensitiveDetail(outcome.toReportText())
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException e) {
            // Отчёт не критичен для результата патча: экран доступов покажет пустое состояние.
        }
    }

}
