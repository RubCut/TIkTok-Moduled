package dev.moduled.manager.ui;

import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.navigation.NavigationBarView;
import com.google.android.material.snackbar.Snackbar;
import dev.moduled.manager.R;
import dev.moduled.manager.TModulesApplication;
import dev.moduled.ui.Md3;
import dev.moduled.ui.Motion;
import dev.moduled.ui.Widgets;

/**
 * Каркас экрана TModules (ТЗ §21.2, §21.7): MaterialToolbar, edge-to-edge,
 * системные insets, плавающая нижняя навигация и единая система движения.
 *
 * <p>Все переходы анимированы: экран появляется каскадом, верхняя панель
 * получает тон и тень при прокрутке, навигация прячется при чтении длинного
 * списка и возвращается при прокрутке вверх.</p>
 */
public abstract class BaseScreenActivity extends AppCompatActivity {

    protected MaterialToolbar toolbar;
    protected FrameLayout content;
    protected LinearLayout root;

    private BottomNavigationView bottomNavigation;
    private MaterialCardView navigationCard;
    private boolean scrolledState;
    private boolean navigationHidden;
    private int lastScrollY;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_screen);
        root = findViewById(R.id.screen_root);
        toolbar = findViewById(R.id.toolbar);
        toolbar.setTitleCentered(false);
        content = findViewById(R.id.screen_content);
        if (showsUpNavigation()) {
            toolbar.setNavigationIcon(R.drawable.ic_arrow_back);
            toolbar.setNavigationIconTint(themeColor(
                    com.google.android.material.R.attr.colorOnSurfaceVariant));
            // Up должна идти через диспетчер «Назад», чтобы дочерние экраны
            // могли защитить несохранённые изменения.
            toolbar.setNavigationOnClickListener(v ->
                    getOnBackPressedDispatcher().onBackPressed());
        }
        onCreateScreen(savedInstanceState);
        ScreenTitleFonts.applyTo(toolbar);
        addBottomNavigation();
        applySystemInsets();
        animateEntry();
    }

    /** Точка расширения экрана: сюда добавляется содержимое. */
    protected abstract void onCreateScreen(Bundle savedInstanceState);

    /** Возвращает ID пункта нижней навигации, или 0, если навигация не нужна. */
    protected int bottomNavigationSelection() {
        return 0;
    }

    protected boolean showsUpNavigation() {
        return true;
    }

    // --- Появление экрана ---------------------------------------------------

    private void animateEntry() {
        toolbar.setAlpha(0f);
        toolbar.animate().alpha(1f).setDuration(Motion.MEDIUM_2)
                .setInterpolator(Motion.decelerate()).start();
        if (content.getChildCount() > 0) {
            View host = content.getChildAt(0);
            host.setAlpha(0f);
            host.animate().alpha(1f).setDuration(Motion.MEDIUM_2).start();
        }
        if (navigationCard != null) {
            final float offset = Md3.dp(this, 96);
            navigationCard.setAlpha(0f);
            navigationCard.setTranslationY(offset);
            navigationCard.postDelayed(() -> navigationCard.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(Motion.LONG_1)
                    .setInterpolator(Motion.decelerate())
                    .start(), 80L);
        }
    }

    /**
     * Каскадное появление дочерних элементов прокручиваемого содержимого.
     * Вызывается экраном после того, как данные отрисованы.
     */
    protected void revealContent(ViewGroup column) {
        Motion.enterScreen(column);
    }

    // --- Нижняя навигация ---------------------------------------------------

    private void addBottomNavigation() {
        int selected = bottomNavigationSelection();
        if (selected == 0) {
            return;
        }
        int navigationSurface = themeColor(
                com.google.android.material.R.attr.colorSurfaceContainer);
        int outline = themeColor(com.google.android.material.R.attr.colorOutlineVariant);

        bottomNavigation = new BottomNavigationView(this);
        bottomNavigation.inflateMenu(R.menu.main_navigation);
        bottomNavigation.setLabelVisibilityMode(
                NavigationBarView.LABEL_VISIBILITY_LABELED);
        bottomNavigation.setBackgroundColor(navigationSurface);
        bottomNavigation.setItemActiveIndicatorColor(ColorStateList.valueOf(themeColor(
                com.google.android.material.R.attr.colorSecondaryContainer)));
        bottomNavigation.setElevation(0f);
        bottomNavigation.setClipToPadding(false);
        bottomNavigation.setItemHorizontalTranslationEnabled(true);
        bottomNavigation.setSelectedItemId(selected);
        bottomNavigation.setOnItemSelectedListener(item -> {
            if (item.getItemId() == selected) {
                return true;
            }
            Class<?> destination;
            int id = item.getItemId();
            if (id == R.id.navigation_home) {
                destination = MainActivity.class;
            } else if (id == R.id.navigation_modules) {
                destination = ModulesActivity.class;
            } else if (id == R.id.navigation_catalog) {
                destination = CatalogActivity.class;
            } else if (id == R.id.navigation_settings) {
                destination = SettingsActivity.class;
            } else {
                return false;
            }
            openTopLevel(destination);
            return true;
        });

        navigationCard = new MaterialCardView(this);
        navigationCard.setCardBackgroundColor(navigationSurface);
        navigationCard.setRadius(Md3.dp(this, Md3.CORNER_XL));
        navigationCard.setCardElevation(Md3.dp(this, 4));
        navigationCard.setStrokeColor(outline);
        navigationCard.setStrokeWidth(Md3.dp(this, 1));
        navigationCard.setUseCompatPadding(false);
        navigationCard.setPreventCornerOverlap(false);
        navigationCard.addView(bottomNavigation, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = Md3.dp(this, 16);
        params.rightMargin = Md3.dp(this, 16);
        params.bottomMargin = Md3.dp(this, 12);
        root.addView(navigationCard, params);
    }

    /** Скрывает/показывает навигацию при прокрутке — без прыжков и мигания. */
    private void setNavigationHidden(boolean hidden) {
        if (navigationCard == null || navigationHidden == hidden) {
            return;
        }
        navigationHidden = hidden;
        float offset = Md3.dp(this, 120);
        navigationCard.animate().cancel();
        navigationCard.animate()
                .translationY(hidden ? offset : 0f)
                .alpha(hidden ? 0f : 1f)
                .setDuration(Motion.MEDIUM_1)
                .setInterpolator(hidden ? Motion.accelerate() : Motion.decelerate())
                .start();
    }

    // --- Верхняя панель -----------------------------------------------------

    /** Тон и тень тулбара появляются при прокрутке содержимого. */
    private void applyScrolledState(boolean scrolled) {
        if (scrolledState == scrolled) {
            return;
        }
        scrolledState = scrolled;
        int from = themeColor(scrolled ? com.google.android.material.R.attr.colorSurface
                : com.google.android.material.R.attr.colorSurfaceContainer);
        int to = themeColor(scrolled ? com.google.android.material.R.attr.colorSurfaceContainer
                : com.google.android.material.R.attr.colorSurface);
        Motion.animateBackground(toolbar, from, to);
        toolbar.animate().cancel();
        toolbar.animate().translationZ(scrolled ? Md3.dp(this, 3) : 0f)
                .setDuration(Motion.MEDIUM_1).start();
    }

    /**
     * Реакция каркаса на прокрутку контента: тон верхней панели и автоскрытие
     * нижней навигации. Экраны с собственным прокручиваемым списком вызывают
     * этот метод из слушателя прокрутки.
     */
    protected void onContentScrolled(int scrollY) {
        applyScrolledState(scrollY > dp(4));
        int delta = scrollY - lastScrollY;
        lastScrollY = scrollY;
        if (Math.abs(delta) > dp(3)) {
            setNavigationHidden(delta > 0 && scrollY > dp(80));
        }
    }

    // --- Системные insets ---------------------------------------------------

    private void applySystemInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            androidx.core.graphics.Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout());
            androidx.core.graphics.Insets ime = windowInsets.getInsets(
                    WindowInsetsCompat.Type.ime());
            view.setPadding(bars.left, bars.top, bars.right,
                    Math.max(bars.bottom, ime.bottom));
            boolean keyboardVisible = windowInsets.isVisible(WindowInsetsCompat.Type.ime());
            if (navigationCard != null && keyboardVisible) {
                setNavigationHidden(true);
            }
            return windowInsets;
        });
        ViewCompat.requestApplyInsets(root);
    }

    // --- Хелперы экранов ----------------------------------------------------

    protected TModulesApplication app() {
        return (TModulesApplication) getApplication();
    }

    /** Открывает верхнеуровневый экран, не дублируя его в стеке задач. */
    protected void openTopLevel(Class<?> destination) {
        startActivity(new Intent(this, destination)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    /** Семантический цвет темы, включая динамическую палитру. */
    protected int themeColor(int attribute) {
        return MaterialColors.getColor(this, attribute, 0);
    }

    protected int dp(int value) {
        return Md3.dp(this, value);
    }

    /**
     * Прокручиваемое содержимое с отступами 16 dp, плавной анимацией вставки и
     * удаления элементов и реакцией верхней панели на прокрутку.
     */
    protected LinearLayout scrollContent() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        // Тонкая прокрутка без «залипания» на краях.
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        final LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(16);
        column.setPadding(padding, padding, padding, dp(28));
        Motion.animateLayoutChanges(column);
        scroll.addView(column, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        scroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) ->
                onContentScrolled(scrollY));
        return column;
    }

    /** Прокручиваемое содержимое без внутренних отступов (для своих заголовков). */
    protected LinearLayout scrollContentRaw() {
        LinearLayout column = scrollContent();
        column.setPadding(0, 0, 0, 0);
        return column;
    }

    /** Короткое сообщение о результате операции (MD3 snackbar). */
    protected void snack(CharSequence message) {
        Snackbar bar = Snackbar.make(root, message, Snackbar.LENGTH_LONG);
        bar.setAnchorView(navigationCard);
        View view = bar.getView();
        view.setBackgroundTintList(ColorStateList.valueOf(
                themeColor(com.google.android.material.R.attr.colorSurfaceInverse)));
        view.setAlpha(0f);
        bar.show();
        view.animate().alpha(1f).setDuration(Motion.MEDIUM_2).start();
    }

    protected void snack(CharSequence message, CharSequence actionLabel, Runnable action) {
        Snackbar bar = Snackbar.make(root, message, Snackbar.LENGTH_LONG)
                .setAction(actionLabel, v -> {
                    if (action != null) {
                        action.run();
                    }
                });
        bar.setAnchorView(navigationCard);
        bar.getView().setBackgroundTintList(ColorStateList.valueOf(
                themeColor(com.google.android.material.R.attr.colorSurfaceInverse)));
        bar.show();
    }

    /** Кнопка высотой не менее 48 dp (§21.6). */
    protected com.google.android.material.button.MaterialButton button(String text,
                                                                      View.OnClickListener onClick) {
        com.google.android.material.button.MaterialButton button =
                Widgets.filledButton(this, text, onClick);
        button.setLayoutParams(Widgets.matchWidth(this, 10));
        return button;
    }

    protected com.google.android.material.button.MaterialButton tonalButton(
            String text, View.OnClickListener onClick) {
        com.google.android.material.button.MaterialButton button =
                Widgets.tonalButton(this, text, onClick);
        button.setLayoutParams(Widgets.matchWidth(this, 10));
        return button;
    }

    protected android.widget.TextView title(String text) {
        android.widget.TextView view = new android.widget.TextView(this);
        view.setText(text);
        view.setTextAppearance(R.style.Widget_Moduled_SectionTitle);
        ViewCompat.setAccessibilityHeading(view, true);
        view.setPadding(0, dp(16), 0, dp(8));
        return view;
    }

    protected android.widget.TextView body(String text) {
        android.widget.TextView view = new android.widget.TextView(this);
        view.setText(text);
        view.setTextAppearance(R.style.Widget_Moduled_Body);
        view.setTextColor(themeColor(
                com.google.android.material.R.attr.colorOnSurfaceVariant));
        view.setLineSpacing(0f, 1.15f);
        return view;
    }

    protected android.widget.TextView mono(String text) {
        android.widget.TextView view = new android.widget.TextView(this);
        view.setText(text);
        view.setTextAppearance(R.style.Widget_Moduled_MonoBody);
        view.setTextIsSelectable(true);
        view.setFocusable(true);
        view.setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface));
        return view;
    }

    /**
     * Фон hero-карточки: ровная тональная заливка без градиента.
     *
     * <p>Диагональный переход primaryContainer → secondaryContainer в тёмной
     * теме читался как «полоса» и спорил с заголовком; MD3 для таких
     * поверхностей и так предполагает один тон, а глубину даёт обводка.</p>
     */
    protected GradientDrawable heroBackground() {
        return Md3.outlined(this,
                themeColor(com.google.android.material.R.attr.colorPrimaryContainer),
                Md3.alpha(themeColor(com.google.android.material.R.attr.colorPrimary), 0.32f),
                1f,
                Md3.CORNER_XL);
    }
}
