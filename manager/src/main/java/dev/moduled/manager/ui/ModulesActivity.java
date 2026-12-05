package dev.moduled.manager.ui;

import android.annotation.SuppressLint;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DefaultItemAnimator;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.materialswitch.MaterialSwitch;
import dev.moduled.core.Result;
import dev.moduled.manager.AppExecutors;
import dev.moduled.manager.R;
import dev.moduled.manager.storage.InstallOutcome;
import dev.moduled.manager.storage.InstallRequest;
import dev.moduled.manager.storage.ModuleRecord;
import dev.moduled.manager.storage.ModuleStore;
import dev.moduled.manager.storage.SnapshotStore;
import dev.moduled.ui.Dialogs;
import dev.moduled.ui.Md3;
import dev.moduled.ui.Motion;
import dev.moduled.ui.Widgets;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Список модулей (ТЗ §11.3, §11.4, §21.2 экран 3): состояние, включение с
 * предупреждением о доверенном DEX, массовое отключение, установка из файла
 * без сети и отметка «ожидает применения» (§11.9).
 *
 * <p>Список построен на RecyclerView: прокрутка остаётся плавной при любом
 * количестве модулей, а добавление и удаление карточек анимируется.</p>
 */
public final class ModulesActivity extends BaseScreenActivity {

    private static final int REQUEST_PICK_MODULE = 4201;

    private LinearLayout column;
    private RecyclerView list;
    private ModuleAdapter adapter;
    private View emptyState;
    private TextView countLabel;
    private long generation;
    private String filter = FILTER_ALL;

    private static final String FILTER_ALL = "all";
    private static final String FILTER_ON = "on";
    private static final String FILTER_OFF = "off";

    private final List<ModuleRecord> records = new ArrayList<>();

    @Override
    protected boolean showsUpNavigation() {
        return false;
    }

    @Override
    protected int bottomNavigationSelection() {
        return R.id.navigation_modules;
    }

    @Override
    protected void onCreateScreen(Bundle savedInstanceState) {
        toolbar.setTitle(R.string.screen_modules);
        column = scrollContent();
        column.setPadding(dp(16), dp(8), dp(16), dp(24));

        column.addView(actionCard(), Widgets.matchWidth(this, 18));

        LinearLayout filterRow = Widgets.row(this);
        filterRow.setPadding(0, 0, 0, dp(4));
        filterRow.addView(filterChip(R.string.modules_filter_all, FILTER_ALL),
                Widgets.wrapWidth(this, 0));
        LinearLayout.LayoutParams onParams = Widgets.wrapWidth(this, 0);
        onParams.leftMargin = dp(8);
        filterRow.addView(filterChip(R.string.modules_filter_enabled, FILTER_ON), onParams);
        LinearLayout.LayoutParams offParams = Widgets.wrapWidth(this, 0);
        offParams.leftMargin = dp(8);
        filterRow.addView(filterChip(R.string.modules_filter_disabled, FILTER_OFF), offParams);
        column.addView(filterRow, Widgets.matchWidth(this, 10));

        countLabel = Widgets.label(this, "");
        column.addView(countLabel, Widgets.matchWidth(this, 8));

        list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setItemAnimator(new DefaultItemAnimator());
        list.setClipToPadding(false);
        list.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        list.setNestedScrollingEnabled(false);
        adapter = new ModuleAdapter();
        list.setAdapter(adapter);
        column.addView(list, Widgets.matchWidth(this, 0));

        emptyState = buildEmptyState();
        emptyState.setVisibility(View.GONE);
        column.addView(emptyState, Widgets.matchWidth(this, 0));
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh(false);
    }

    private View buildEmptyState() {
        return Widgets.emptyState(this, R.drawable.ic_extension,
                getString(R.string.modules_empty_title),
                getString(R.string.modules_empty),
                getString(R.string.modules_empty_action),
                v -> openTopLevel(CatalogActivity.class));
    }

    private Chip filterChip(int labelRes, String value) {
        Chip chip = new Chip(this);
        chip.setText(labelRes);
        chip.setCheckable(true);
        chip.setChecked(filter.equals(value));
        chip.setEnsureMinTouchTargetSize(false);
        chip.setMinHeight(dp(36));
        chip.setTextAppearance(
                com.google.android.material.R.style.TextAppearance_Material3_LabelLarge);
        chip.setOnClickListener(v -> {
            filter = value;
            render();
        });
        return chip;
    }

    private MaterialCardView actionCard() {
        MaterialCardView card = Widgets.filledCard(this);
        LinearLayout inner = Widgets.content(card);
        inner.addView(Widgets.eyebrow(this, getString(R.string.modules_action_eyebrow)));
        inner.addView(Widgets.title(this, getString(R.string.screen_modules)),
                Widgets.matchWidth(this, 10));
        inner.addView(Widgets.body(this, getString(R.string.modules_action_note)),
                Widgets.matchWidth(this, 14));

        MaterialButton install = Widgets.filledButton(this,
                getString(R.string.modules_install_file), v -> pickModuleFile());
        install.setIconResource(R.drawable.ic_extension);
        install.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        inner.addView(install, Widgets.matchWidth(this, 8));

        LinearLayout secondary = Widgets.row(this);
        MaterialButton restart = Widgets.textButton(this,
                getString(R.string.modules_restart_host), v -> restartHost());
        restart.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        secondary.addView(restart);
        MaterialButton disableAll = Widgets.textButton(this,
                getString(R.string.modules_disable_all),
                com.google.android.material.R.attr.colorError, v -> confirmDisableAll());
        disableAll.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        secondary.addView(disableAll);
        inner.addView(secondary, Widgets.matchWidth(this, 2));
        return card;
    }

    private void refresh(boolean animate) {
        AppExecutors.get().background(() -> {
            ModuleStore store = new ModuleStore(app().modulesRoot());
            SnapshotStore snapshots = new SnapshotStore(app().storageRoot());
            Result<List<ModuleRecord>> listed = store.list();
            long currentGeneration = snapshots.currentGeneration();
            AppExecutors.get().main(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                generation = currentGeneration;
                records.clear();
                if (listed.isOk()) {
                    records.addAll(listed.value());
                    records.sort((a, b) -> a.id().compareTo(b.id()));
                    render();
                } else {
                    render();
                    snack(getString(R.string.state_error) + ": " + listed.errorCode());
                }
            });
        });
    }

    private void render() {
        if (list == null) {
            return;
        }
        List<ModuleRecord> visible = new ArrayList<>();
        for (ModuleRecord record : records) {
            if (FILTER_ON.equals(filter) && !record.state.enabled) {
                continue;
            }
            if (FILTER_OFF.equals(filter) && record.state.enabled) {
                continue;
            }
            visible.add(record);
        }
        adapter.submit(visible, generation);
        boolean empty = visible.isEmpty();
        Motion.setVisibleAnimated(list, !empty);
        Motion.setVisibleAnimated(emptyState, empty);
        countLabel.setText(getString(R.string.modules_count, records.size(), visible.size()));
    }

    // --- Действия -----------------------------------------------------------

    private void confirmDisableAll() {
        Dialogs.confirmWithConsequences(this,
                getString(R.string.modules_disable_all),
                getString(R.string.modules_confirm_disable_all),
                "all modules will stop loading the next time the host starts; "
                        + "configs will be kept",
                getString(R.string.action_ok),
                () -> AppExecutors.get().background(() -> {
                    ModuleStore store = new ModuleStore(app().modulesRoot());
                    Result<List<ModuleRecord>> listed = store.list();
                    if (listed.isOk()) {
                        for (ModuleRecord record : listed.value()) {
                            store.setEnabled(record.id(), false);
                        }
                    }
                    AppExecutors.get().main(() -> refresh(true));
                }));
    }

    private void restartHost() {
        HostRestartController.Result result = HostRestartController.restart(this);
        snack(HostRestartController.message(this, result));
    }

    private void pickModuleFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/zip", "application/octet-stream"});
        startActivityForResult(intent, REQUEST_PICK_MODULE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_PICK_MODULE || resultCode != RESULT_OK || data == null) {
            return;
        }
        Uri uri = data.getData();
        if (uri == null) {
            return;
        }
        AppExecutors.get().background(() -> {
            File downloads = app().downloadsRoot();
            if (!downloads.isDirectory() && !downloads.mkdirs()) {
                AppExecutors.get().main(() -> Dialogs.showError(this,
                        getString(R.string.state_error), "Download directory unavailable"));
                return;
            }
            File copy = new File(downloads, "module-" + System.currentTimeMillis() + ".zip");
            try {
                copyUri(uri, copy);
            } catch (IOException e) {
                AppExecutors.get().main(() -> Dialogs.showError(this,
                        getString(R.string.state_error),
                        "Could not read the file: " + e.getMessage()));
                return;
            }
            installLocal(copy);
        });
    }

    private void copyUri(Uri uri, File target) throws IOException {
        try (InputStream in = getContentResolver().openInputStream(uri);
             OutputStream out = new FileOutputStream(target)) {
            if (in == null) {
                throw new IOException("Content resolver returned null");
            }
            byte[] buffer = new byte[65536];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
    }

    private void installLocal(File archive) {
        ModuleStore store = new ModuleStore(app().modulesRoot());
        Result<InstallOutcome> first = store.install(InstallRequest.fromFile(archive).build());
        if (first.isOk()) {
            AppExecutors.get().main(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                snack(getString(R.string.modules_new_installed_disabled));
                refresh(true);
            });
            return;
        }
        if ("INSTALL_REQUIRES_CONFIRMATION".equals(first.errorCode())) {
            // Замена существующего ID: отдельное подтверждение (§11.7, PKG-06).
            AppExecutors.get().main(() -> Dialogs.confirmReplaceModule(this,
                    archive.getName(), first.errorMessage(), () ->
                            AppExecutors.get().background(() -> {
                                Result<InstallOutcome> confirmed = store.install(
                                        InstallRequest.fromFile(archive)
                                                .confirmReplace(true).build());
                                finishInstall(confirmed);
                            })));
            return;
        }
        if ("INSTALL_KEY_CHANGED".equals(first.errorCode())) {
            AppExecutors.get().main(() -> Dialogs.confirmReplaceModule(this,
                    archive.getName(), first.errorMessage(), () ->
                            AppExecutors.get().background(() -> {
                                Result<InstallOutcome> confirmed = store.install(
                                        InstallRequest.fromFile(archive)
                                                .confirmReplace(true)
                                                .confirmNewKey(true).build());
                                finishInstall(confirmed);
                            })));
            return;
        }
        finishInstall(first);
    }

    private void finishInstall(Result<InstallOutcome> result) {
        AppExecutors.get().main(() -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (!result.isOk()) {
                Dialogs.showError(this, getString(R.string.state_error),
                        result.errorCode() + ": " + result.errorMessage());
            } else {
                snack(getString(R.string.modules_new_installed_disabled));
            }
            refresh(true);
        });
    }

    private void applyEnabled(ModuleRecord record, boolean enable) {
        AppExecutors.get().background(() -> {
            ModuleStore store = new ModuleStore(app().modulesRoot());
            Result<Void> done = store.setEnabled(record.id(), enable);
            AppExecutors.get().main(() -> {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                if (!done.isOk()) {
                    Dialogs.showError(this, getString(R.string.state_error),
                            done.errorCode() + ": " + done.errorMessage());
                }
                refresh(true);
            });
        });
    }

    private boolean brokenState(ModuleRecord record) {
        return record.dexSha256 == null || record.dexSha256.isEmpty();
    }

    // --- Список -------------------------------------------------------------

    private final class ModuleAdapter extends RecyclerView.Adapter<ModuleViewHolder> {

        private final List<ModuleRecord> items = new ArrayList<>();
        private long currentGeneration;
        private int lastAnimatedPosition = -1;

        void submit(List<ModuleRecord> next, long generationValue) {
            items.clear();
            items.addAll(next);
            currentGeneration = generationValue;
            lastAnimatedPosition = -1;
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public ModuleViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            MaterialCardView card = Widgets.card(ModulesActivity.this);
            LinearLayout.LayoutParams params = Widgets.matchWidth(ModulesActivity.this, 10);
            params.leftMargin = 0;
            card.setLayoutParams(params);
            ModuleViewHolder holder = new ModuleViewHolder(card);
            card.addView(holder.content);
            return holder;
        }

        /**
         * Позиция используется сразу же, в том же кадре, только для одноразового
         * каскада появления и не сохраняется в слушателях — поэтому подавляем
         * предупреждение RecyclerView осознанно.
         */
        @SuppressLint("RecyclerView")
        @Override
        public void onBindViewHolder(@NonNull ModuleViewHolder holder, int position) {
            ModuleRecord record = items.get(position);
            holder.bind(record);
            if (position > lastAnimatedPosition) {
                lastAnimatedPosition = position;
                holder.itemView.setAlpha(0f);
                holder.itemView.setTranslationY(Md3.dp(ModulesActivity.this, 14));
                holder.itemView.animate().alpha(1f).translationY(0f)
                        .setDuration(Motion.MEDIUM_2)
                        .setStartDelay(Math.min(position, 6) * Motion.STAGGER)
                        .setInterpolator(Motion.decelerate())
                        .start();
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private final class ModuleViewHolder extends RecyclerView.ViewHolder {
        final LinearLayout content;
        final MaterialCardView card;
        final LinearLayout iconSlot;
        final TextView name;
        final TextView meta;
        final TextView pending;
        final Chip status;
        final MaterialSwitch toggle;
        final MaterialButton open;

        ModuleViewHolder(MaterialCardView card) {
            super(card);
            this.card = card;
            content = Widgets.column(ModulesActivity.this);
            content.setPadding(dp(16), dp(14), dp(16), dp(10));

            LinearLayout header = Widgets.row(ModulesActivity.this);
            iconSlot = Widgets.column(ModulesActivity.this);
            header.addView(iconSlot, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout labels = Widgets.column(ModulesActivity.this);
            name = Widgets.title(ModulesActivity.this, "");
            labels.addView(name);
            meta = Widgets.label(ModulesActivity.this, "");
            labels.addView(meta);
            LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            labelParams.leftMargin = dp(12);
            header.addView(labels, labelParams);
            status = Widgets.statusChip(ModulesActivity.this, "",
                    com.google.android.material.R.attr.colorSurfaceContainerHighest,
                    com.google.android.material.R.attr.colorOnSurfaceVariant);
            header.addView(status);
            content.addView(header, Widgets.matchWidth(ModulesActivity.this, 0));

            pending = Widgets.label(ModulesActivity.this, "");
            pending.setVisibility(View.GONE);
            content.addView(pending, Widgets.matchWidth(ModulesActivity.this, 6));

            LinearLayout controls = Widgets.row(ModulesActivity.this);
            toggle = new MaterialSwitch(ModulesActivity.this);
            toggle.setMinHeight(dp(48));
            controls.addView(toggle, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            open = Widgets.outlinedButton(ModulesActivity.this,
                    getString(R.string.screen_module_card), null);
            controls.addView(open);
            content.addView(controls, Widgets.matchWidth(ModulesActivity.this, 4));
        }

        void bind(final ModuleRecord record) {
            boolean broken = brokenState(record);
            name.setText(record.manifest.name);
            StringBuilder metaText = new StringBuilder(record.id())
                    .append(" · ").append(record.manifest.version);
            meta.setText(metaText.toString());

            iconSlot.removeAllViews();
            MaterialCardView badge = Widgets.iconBadge(ModulesActivity.this,
                    record.state.enabled ? R.drawable.ic_extension : R.drawable.ic_security,
                    record.state.enabled
                            ? com.google.android.material.R.attr.colorPrimaryContainer
                            : com.google.android.material.R.attr.colorSurfaceContainerHighest,
                    record.state.enabled
                            ? com.google.android.material.R.attr.colorOnPrimaryContainer
                            : com.google.android.material.R.attr.colorOnSurfaceVariant,
                    40);
            iconSlot.addView(badge);

            status.setText(broken
                    ? getString(R.string.modules_state_broken)
                    : record.state.enabled
                    ? getString(R.string.modules_state_enabled)
                    : getString(R.string.modules_state_disabled));
            status.setTextColor(themeColor(broken
                    ? com.google.android.material.R.attr.colorOnErrorContainer
                    : record.state.enabled
                    ? com.google.android.material.R.attr.colorOnSecondaryContainer
                    : com.google.android.material.R.attr.colorOnSurfaceVariant));
            status.setChipBackgroundColor(ColorStateList.valueOf(themeColor(broken
                    ? com.google.android.material.R.attr.colorErrorContainer
                    : record.state.enabled
                    ? com.google.android.material.R.attr.colorSecondaryContainer
                    : com.google.android.material.R.attr.colorSurfaceContainerHighest)));

            if (record.pendingApply(generation)) {
                pending.setText(getString(R.string.modules_pending_apply)
                        + " · " + getString(R.string.modules_restart_host));
                Motion.setVisibleAnimated(pending, true);
            } else {
                Motion.setVisibleAnimated(pending, false);
            }

            toggle.setOnCheckedChangeListener(null);
            toggle.setChecked(record.state.enabled);
            toggle.setText("");
            toggle.setContentDescription(record.id() + ": " + status.getText());
            toggle.setOnCheckedChangeListener((view, checked) -> {
                if (checked == record.state.enabled) {
                    return;
                }
                if (checked && !record.state.trustConfirmed) {
                    // §14.1: включение стороннего кода только после предупреждения.
                    view.setChecked(false);
                    Dialogs.showTrustedDexWarning(ModulesActivity.this,
                            record.manifest.name, () -> applyEnabled(record, true));
                    return;
                }
                applyEnabled(record, checked);
            });

            open.setOnClickListener(v ->
                    startActivity(ModuleDetailActivity.intent(ModulesActivity.this, record.id())));
            card.setContentDescription(record.manifest.name + ", " + status.getText());
        }
    }
}
