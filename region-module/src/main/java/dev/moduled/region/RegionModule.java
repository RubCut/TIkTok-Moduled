package dev.moduled.region;

import dev.moduled.api.ConfigSnapshot;
import dev.moduled.api.HookHandle;
import dev.moduled.api.ModuleContext;
import dev.moduled.api.TModule;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Configurable, process-local region overrides for TikTok's Android APIs. */
public final class RegionModule implements TModule {

    private static final String TIKTOK_PACKAGE = "com.zhiliaoapp.musically";
    private static final String DEMO_PACKAGE = "dev.moduled.demo.host";

    private ModuleContext context;
    private RegionConfig config = RegionConfig.defaults();
    private final List<HookHandle> hookHandles = new ArrayList<>();
    private Locale originalLocale;
    private Locale appliedLocale;
    private volatile boolean applied;

    @Override
    public void onLoad(ModuleContext context) {
        this.context = context;
        String packageName = context.host().packageName();
        if (!TIKTOK_PACKAGE.equals(packageName) && !DEMO_PACKAGE.equals(packageName)) {
            context.log().w("The region module targets TikTok; host "
                    + packageName + " left unchanged");
            return;
        }

        ConfigSnapshot snapshot = context.config();
        config = RegionConfig.parse(snapshot != null && !snapshot.isEmpty()
                ? snapshot.text() : "");
        if (!config.unknownKeys.isEmpty()) {
            context.log().w("Unknown or invalid config keys: "
                    + config.unknownKeys.keySet());
        }
        if (!config.enabled) {
            context.log().i("Region override disabled by config (enabled=false)");
            return;
        }
        if (config.isEmpty()) {
            context.log().i("Region config is empty: no overrides applied");
            return;
        }

        applyLocale();
        hookHandles.addAll(RegionHooks.install(context.hooks(), config, context.log()));
        if (config.verifyServerResponse) {
            context.log().w("verifyServerResponse=true: this is a reminder for manual verification; "
                    + "the module does not intercept server responses or verify the account region");
        }

        applied = appliedLocale != null || !hookHandles.isEmpty();
        context.log().i("Region config applied locally: locale="
                + (appliedLocale == null ? "unchanged" : appliedLocale)
                + ", telephonyHooks=" + hookHandles.size()
                + ", fakeSim=" + config.fakeSimEnabled()
                + ". IP, GPS, account region and server responses are unchanged.");
    }

    private void applyLocale() {
        if (config.language.isEmpty()) {
            return;
        }
        originalLocale = Locale.getDefault();
        appliedLocale = config.locale();
        Locale.setDefault(appliedLocale);
    }

    @Override
    public void onUnload() {
        for (int i = hookHandles.size() - 1; i >= 0; i--) {
            HookHandle handle = hookHandles.get(i);
            try {
                if (!handle.unhook() && context != null) {
                    context.log().w("Could not remove region hook: "
                            + handle.targetDescription());
                }
            } catch (RuntimeException ignored) {
                // Best-effort cleanup; the runtime may already be shutting down.
            }
        }
        hookHandles.clear();
        if (originalLocale != null && appliedLocale != null
                && Locale.getDefault().equals(appliedLocale)) {
            Locale.setDefault(originalLocale);
        }
        originalLocale = null;
        appliedLocale = null;
        applied = false;
    }

    public boolean isApplied() {
        return applied;
    }

    public RegionConfig config() {
        return config;
    }
}
