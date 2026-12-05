package dev.moduled.manager.ui;

import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import dev.moduled.manager.R;
import dev.moduled.ui.Motion;
import dev.moduled.ui.Widgets;

/**
 * Каталог — временная заглушка «Скоро» (ТЗ §13).
 *
 * <p>Полноценный экран каталога (источники, кэш, установка из источника) готов
 * и лежит в {@link CatalogBrowserActivity}, но пока не подключён к навигации:
 * приоритет — стабильность остального приложения. Здесь нет ни сети, ни
 * файловых операций, поэтому экран не может аварийно завершиться.</p>
 */
public final class CatalogActivity extends BaseScreenActivity {

    @Override
    protected int bottomNavigationSelection() {
        return R.id.navigation_catalog;
    }

    @Override
    protected boolean showsUpNavigation() {
        return false;
    }

    @Override
    protected void onCreateScreen(Bundle savedInstanceState) {
        toolbar.setTitle(R.string.screen_catalog);
        toolbar.setSubtitle(R.string.catalog_soon_subtitle);

        LinearLayout column = scrollContent();
        column.setPadding(dp(16), dp(4), dp(16), dp(28));

        column.addView(heroCard(), Widgets.matchWidth(this, 14));
        column.addView(availableCard(), Widgets.matchWidth(this, 14));
        column.addView(actionsCard(), Widgets.matchWidth(this, 14));
        column.addView(siteNote(), Widgets.matchWidth(this, 6));

        revealContent(column);
    }

    private MaterialCardView heroCard() {
        MaterialCardView card = Widgets.heroCard(this);
        card.setBackground(heroBackground());
        LinearLayout content = Widgets.content(card);
        content.setPadding(dp(20), dp(20), dp(20), dp(20));

        content.addView(Widgets.iconBadge(this, R.drawable.ic_explore,
                        com.google.android.material.R.attr.colorSecondaryContainer,
                        com.google.android.material.R.attr.colorOnSecondaryContainer, 56),
                Widgets.wrapWidth(this, 0));
        content.addView(Widgets.eyebrow(this, getString(R.string.catalog_soon_eyebrow)),
                Widgets.matchWidth(this, 0));
        content.addView(Widgets.text(this, getString(R.string.catalog_soon_title),
                        R.style.TextAppearance_Moduled_HeroTitle,
                        com.google.android.material.R.attr.colorOnPrimaryContainer),
                Widgets.matchWidth(this, 6));
        content.addView(Widgets.body(this, getString(R.string.catalog_soon_body)),
                Widgets.matchWidth(this, 0));
        return card;
    }

    private MaterialCardView availableCard() {
        MaterialCardView card = Widgets.card(this);
        LinearLayout content = Widgets.content(card);
        content.addView(Widgets.eyebrow(this, getString(R.string.catalog_soon_available)));
        addFeature(content, R.drawable.ic_download, R.string.catalog_soon_item_file);
        addFeature(content, R.drawable.ic_settings, R.string.catalog_soon_item_card);
        addFeature(content, R.drawable.ic_build, R.string.catalog_soon_item_patch);
        return card;
    }

    private void addFeature(LinearLayout parent, int iconRes, int textRes) {
        LinearLayout row = Widgets.row(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.addView(Widgets.iconBadge(this, iconRes,
                        com.google.android.material.R.attr.colorSurfaceContainerHighest,
                        com.google.android.material.R.attr.colorOnSurfaceVariant, 32),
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

    private MaterialCardView actionsCard() {
        MaterialCardView card = Widgets.card(this);
        LinearLayout content = Widgets.content(card);

        MaterialButton openModules = Widgets.filledButton(this,
                getString(R.string.catalog_soon_open_modules),
                v -> openTopLevel(ModulesActivity.class));
        openModules.setIconResource(R.drawable.ic_extension);
        openModules.setIconGravity(MaterialButton.ICON_GRAVITY_TEXT_START);
        content.addView(openModules, Widgets.matchWidth(this, 8));

        MaterialButton about = Widgets.outlinedButton(this,
                getString(R.string.catalog_soon_about), v -> showAbout());
        content.addView(about, Widgets.matchWidth(this, 0));
        return card;
    }

    private MaterialCardView siteNote() {
        MaterialCardView card = Widgets.softCard(this,
                com.google.android.material.R.attr.colorSurfaceContainerHigh);
        LinearLayout content = Widgets.content(card);
        content.setPadding(dp(16), dp(14), dp(16), dp(14));
        content.addView(Widgets.body(this, getString(R.string.catalog_soon_site)));
        return card;
    }

    /** Честное описание того, что будет в каталоге, когда его включат. */
    private void showAbout() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.catalog_soon_about)
                .setMessage(R.string.catalog_soon_about_body)
                .setPositiveButton(R.string.action_close, (dialog, which) -> { })
                .show();
        View root = findViewById(R.id.screen_root);
        if (root != null) {
            Motion.pulse(root);
        }
    }
}
