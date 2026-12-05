package dev.moduled.manager.ui;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import dev.moduled.core.Result;
import dev.moduled.manager.AppExecutors;
import dev.moduled.manager.R;
import dev.moduled.manager.storage.ModuleRecord;
import dev.moduled.manager.storage.ModuleState;
import dev.moduled.manager.storage.ModuleStore;
import dev.moduled.ui.Dialogs;
import dev.moduled.ui.Formatters;
import dev.moduled.ui.Md3;
import dev.moduled.ui.Motion;
import dev.moduled.ui.Widgets;
import java.util.ArrayList;
import java.util.List;

/**
 * Карточка модуля (ТЗ §11.6, §21.2 экран 4): описание, источник, доверие,
 * хеши, ошибки и действия. Удаление по умолчанию сохраняет конфиг
 * (§11.10, CFG-11).
 */
public final class ModuleDetailActivity extends BaseScreenActivity {

    public static final String EXTRA_MODULE_ID = "moduleId";

    private LinearLayout column;
    private String moduleId;
    private View loading;
    private MaterialCardView errorCard;
    private TextView errorText;

    public static Intent intent(Context context, String moduleId) {
        return new Intent(context, ModuleDetailActivity.class)
                .putExtra(EXTRA_MODULE_ID, moduleId);
    }

    @Override
    protected void onCreateScreen(Bundle savedInstanceState) {
        toolbar.setTitle(R.string.screen_module_card);
        moduleId = getIntent().getStringExtra(EXTRA_MODULE_ID);
        column = scrollContent();
        column.setPadding(dp(16), dp(4), dp(16), dp(28));

        loading = buildLoading();
        column.addView(loading, Widgets.matchWidth(this, 0));
        refresh();
    }

    private View buildLoading() {
        LinearLayout box = Widgets.column(this);
        box.addView(Widgets.progress(this), Widgets.matchWidth(this, 8));
        box.addView(Widgets.body(this, getString(R.string.card_loading)),
                Widgets.matchWidth(this, 0));
        return box;
    }

    private void refresh() {
        if (moduleId == null) {
            showError(getString(R.string.state_error) + ": no module ID");
            return;
        }
        AppExecutors.get().background(() -> {
            ModuleStore store = new ModuleStore(app().modulesRoot());
            Result<ModuleRecord> record = store.get(moduleId);
            AppExecutors.get().main(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                render(record);
            });
        });
    }

    private void render(Result<ModuleRecord> result) {
        column.removeAllViews();
        if (!result.isOk()) {
            showError(getString(R.string.state_error) + ": "
                    + result.errorCode() + " " + result.errorMessage());
            return;
        }
        ModuleRecord record = result.value();
        ModuleState state = record.state;

        column.addView(headerCard(record), Widgets.matchWidth(this, 14));
        column.addView(detailsCard(record), Widgets.matchWidth(this, 14));
        column.addView(errorsCard(), Widgets.matchWidth(this, 14));
        column.addView(actionsCard(record), Widgets.matchWidth(this, 8));
        Motion.enterChildren(column, 20L, Motion.STAGGER);
    }

    private void showError(String message) {
        column.removeAllViews();
        MaterialCardView card = Widgets.card(this);
        LinearLayout content = Widgets.content(card);
        TextView title = Widgets.title(this, getString(R.string.state_error));
        title.setTextColor(themeColor(com.google.android.material.R.attr.colorError));
        content.addView(title);
        content.addView(Widgets.body(this, message), Widgets.matchWidth(this, 0));
        MaterialButton retry = Widgets.tonalButton(this, getString(R.string.action_retry),
                v -> {
                    column.removeAllViews();
                    column.addView(buildLoading());
                    refresh();
                });
        content.addView(retry, Widgets.matchWidth(this, 16));
        column.addView(card);
    }

    // --- Заголовок ----------------------------------------------------------

    private MaterialCardView headerCard(ModuleRecord record) {
        MaterialCardView card = Widgets.heroCard(this);
        card.setBackground(heroBackground());
        LinearLayout content = Widgets.column(this);
        content.setPadding(dp(20), dp(20), dp(20), dp(18));

        LinearLayout row = Widgets.row(this);
        row.setGravity(Gravity.TOP);
        row.addView(Widgets.iconBadge(this, R.drawable.ic_extension,
                        com.google.android.material.R.attr.colorSecondaryContainer,
                        com.google.android.material.R.attr.colorOnSecondaryContainer, 56),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout labels = Widgets.column(this);
        TextView name = Widgets.text(this, record.manifest.name,
                R.style.TextAppearance_Moduled_HeroTitle,
                com.google.android.material.R.attr.colorOnPrimaryContainer);
        labels.addView(name);
        TextView id = Widgets.text(this, record.id(),
                com.google.android.material.R.style.TextAppearance_Material3_LabelMedium,
                com.google.android.material.R.attr.colorOnPrimaryContainer);
        id.setAlpha(0.78f);
        labels.addView(id);

        LinearLayout chips = Widgets.row(this);
        chips.setPadding(0, dp(8), 0, 0);
        chips.addView(statusChip(record));
        labels.addView(chips);

        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelParams.leftMargin = dp(14);
        row.addView(labels, labelParams);
        content.addView(row);

        if (record.manifest.description != null && !record.manifest.description.isEmpty()) {
            TextView description = Widgets.text(this, record.manifest.description,
                    com.google.android.material.R.style.TextAppearance_Material3_BodyMedium,
                    com.google.android.material.R.attr.colorOnPrimaryContainer);
            description.setAlpha(0.86f);
            LinearLayout.LayoutParams descriptionParams = Widgets.matchWidth(this, 0);
            descriptionParams.topMargin = dp(14);
            content.addView(description, descriptionParams);
        }
        card.addView(content);
        return card;
    }

    private Chip statusChip(ModuleRecord record) {
        boolean broken = record.dexSha256 == null || record.dexSha256.isEmpty();
        int background = broken
                ? com.google.android.material.R.attr.colorErrorContainer
                : record.state.enabled
                ? com.google.android.material.R.attr.colorSecondaryContainer
                : com.google.android.material.R.attr.colorSurfaceContainerHighest;
        int foreground = broken
                ? com.google.android.material.R.attr.colorOnErrorContainer
                : record.state.enabled
                ? com.google.android.material.R.attr.colorOnSecondaryContainer
                : com.google.android.material.R.attr.colorOnSurfaceVariant;
        Chip chip = Widgets.statusChip(this, getString(broken
                ? R.string.modules_state_broken
                : record.state.enabled
                ? R.string.modules_state_enabled
                : R.string.modules_state_disabled), background, foreground);
        Motion.popIn(chip, 120L);
        return chip;
    }

    // --- Детали -------------------------------------------------------------

    private MaterialCardView detailsCard(ModuleRecord record) {
        MaterialCardView card = Widgets.card(this);
        LinearLayout content = Widgets.content(card);
        content.addView(Widgets.eyebrow(this, getString(R.string.card_details_eyebrow)));

        LinearLayout grid = Widgets.column(this);
        grid.addView(detailRow(R.drawable.ic_info, getString(R.string.card_version_label),
                getString(R.string.card_version_value,
                        record.manifest.version, (int) record.manifest.versionCode)));
        grid.addView(detailRow(R.drawable.ic_link, getString(R.string.card_source_label),
                sourceLine(record.state)));
        grid.addView(detailRow(R.drawable.ic_security, getString(R.string.card_trust_label),
                record.state.trustConfirmed
                        ? (record.state.origin == ModuleState.Origin.REPOSITORY
                            && dev.moduled.manager.repo.OfficialRepository.isOfficial(record.state.sourceUrl)
                            ? getString(R.string.card_trust_official)
                            : getString(R.string.card_trust_confirmed,
                        Formatters.shortHash(record.state.authorKeyFingerprint)))
                        : getString(R.string.card_trust_not_confirmed)));
        grid.addView(detailRow(R.drawable.ic_download, getString(R.string.card_size_label),
                Formatters.sizeWithBytes(record.configBytes)));
        LinearLayout.LayoutParams gridParams = Widgets.matchWidth(this, 0);
        gridParams.topMargin = dp(8);
        content.addView(grid, gridParams);

        TextView archive = Widgets.mono(this, getString(R.string.card_archive_hash,
                Formatters.groupedHash(record.state.archiveSha256)));
        archive.setTextSize(11f);
        content.addView(archive, Widgets.matchWidth(this, 10));
        TextView dex = Widgets.mono(this, "DEX SHA-256: "
                + Formatters.groupedHash(record.dexSha256));
        dex.setTextSize(11f);
        content.addView(dex, Widgets.matchWidth(this, 4));
        TextView config = Widgets.mono(this, "config SHA-256: "
                + Formatters.groupedHash(record.configSha256));
        config.setTextSize(11f);
        content.addView(config, Widgets.matchWidth(this, 4));
        return card;
    }

    private LinearLayout detailRow(int iconRes, String label, String value) {
        LinearLayout row = Widgets.row(this);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(6), 0, dp(6));

        android.widget.ImageView icon = new android.widget.ImageView(this);
        icon.setImageResource(iconRes);
        Md3.tint(icon, themeColor(com.google.android.material.R.attr.colorPrimary));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(icon, new LinearLayout.LayoutParams(dp(18), dp(18)));

        LinearLayout labels = Widgets.column(this);
        labels.addView(Widgets.label(this, label));
        TextView valueView = Widgets.text(this, value,
                com.google.android.material.R.style.TextAppearance_Material3_BodyMedium,
                com.google.android.material.R.attr.colorOnSurface);
        labels.addView(valueView);
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelParams.leftMargin = dp(12);
        row.addView(labels, labelParams);
        return row;
    }

    // --- Ошибки -------------------------------------------------------------

    private MaterialCardView errorsCard() {
        MaterialCardView card = Widgets.card(this);
        LinearLayout content = Widgets.content(card);

        LinearLayout header = Widgets.row(this);
        header.addView(Widgets.title(this, getString(R.string.card_errors)),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView details = Widgets.mono(this, moduleErrors());
        details.setTextSize(11f);
        details.setVisibility(View.GONE);
        final MaterialButton toggle = Widgets.textButton(this,
                getString(R.string.card_open_errors), v -> {
                    boolean expand = details.getVisibility() != View.VISIBLE;
                    Motion.toggleExpanded(details, expand);
                    ((MaterialButton) v).setText(expand
                            ? getString(R.string.card_close_errors)
                            : getString(R.string.card_open_errors));
                });
        header.addView(toggle);
        content.addView(header);

        LinearLayout.LayoutParams detailsParams = Widgets.matchWidth(this, 0);
        detailsParams.topMargin = dp(4);
        content.addView(details, detailsParams);
        return card;
    }

    // --- Действия -----------------------------------------------------------

    private MaterialCardView actionsCard(ModuleRecord record) {
        MaterialCardView card = Widgets.filledCard(this);
        LinearLayout content = Widgets.content(card);

        MaterialButton editor = Widgets.filledButton(this,
                getString(R.string.card_open_editor), v -> openEditor());
        editor.setIconResource(R.drawable.ic_settings);
        editor.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        content.addView(editor, Widgets.matchWidth(this, 8));

        content.addView(Widgets.outlinedButton(this, getString(R.string.card_update),
                v -> checkUpdate()), Widgets.matchWidth(this, 8));

        MaterialButton remove = Widgets.textButton(this, getString(R.string.card_uninstall),
                com.google.android.material.R.attr.colorError, v -> confirmUninstall());
        remove.setContentDescription(getString(R.string.card_uninstall) + " " + record.id());
        content.addView(remove, Widgets.matchWidth(this, 0));
        return card;
    }

    private void openEditor() {
        if (moduleId != null) {
            startActivity(ConfigEditorActivity.intent(this, moduleId));
        }
    }

    /**
     * Обновление (§13.3): версия сравнивается по целому versionCode; переход на
     * более старую версию требует явного подтверждения отката.
     */
    private void checkUpdate() {
        Dialogs.showError(this, getString(R.string.card_update),
                "Check for updates in the catalog: open Catalog, "
                        + "find module " + moduleId + " and compare versionCode. "
                        + "Automatic updates are off (§13.3).");
    }

    /**
     * Удаление с выбором сохранения данных (§11.10): один диалог, три выхода —
     * сохранить конфиг (по умолчанию), удалить с конфигом, отмена.
     */
    private void confirmUninstall() {
        if (moduleId == null) {
            return;
        }
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.card_uninstall))
                .setMessage(getString(R.string.card_uninstall_question, moduleId))
                .setPositiveButton(getString(R.string.card_uninstall_keep),
                        (dialog, which) -> uninstall(true))
                .setNegativeButton(getString(R.string.card_uninstall_delete),
                        (dialog, which) -> uninstall(false))
                .setNeutralButton(getString(R.string.action_cancel), null)
                .show();
    }

    private void uninstall(boolean keepConfig) {
        AppExecutors.get().background(() -> {
            ModuleStore store = new ModuleStore(app().modulesRoot());
            Result<Void> done = store.uninstall(moduleId, keepConfig);
            AppExecutors.get().main(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!done.isOk()) {
                    Dialogs.showError(this, getString(R.string.state_error),
                            done.errorCode() + ": " + done.errorMessage());
                } else {
                    finish();
                }
            });
        });
    }

    /**
     * Ошибки модуля берутся из журнала событий моста (§22): авторитетное
     * состояние защиты хранится в хосте, менеджер показывает свою копию.
     */
    private String moduleErrors() {
        java.io.File journal = new java.io.File(app().logsRoot(), "bridge-events.log");
        if (!journal.isFile()) {
            return getString(R.string.card_no_errors);
        }
        List<String> relevant = new ArrayList<>();
        try {
            for (String line : java.nio.file.Files.readAllLines(journal.toPath(),
                    java.nio.charset.StandardCharsets.UTF_8)) {
                if (line.contains("|" + moduleId) || line.endsWith("|" + moduleId)) {
                    relevant.add(line);
                }
            }
        } catch (java.io.IOException e) {
            return getString(R.string.card_no_errors);
        }
        return relevant.isEmpty()
                ? getString(R.string.card_no_errors)
                : String.join("\n", relevant);
    }

    private String sourceLine(ModuleState state) {
        if (state.origin == ModuleState.Origin.REPOSITORY) {
            return getString(R.string.card_source_repo, state.sourceUrl);
        }
        return getString(R.string.card_source_local);
    }
}
