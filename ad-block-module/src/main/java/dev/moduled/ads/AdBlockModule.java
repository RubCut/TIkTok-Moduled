package dev.moduled.ads;

import android.content.pm.ApplicationInfo;
import dev.moduled.api.HookApi;
import dev.moduled.api.HookCallback;
import dev.moduled.api.HookHandle;
import dev.moduled.api.HookParam;
import dev.moduled.api.HookResult;
import dev.moduled.api.ModuleContext;
import dev.moduled.api.TModule;
import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Independently implemented Module API hooks for MargyT's Feed/Flags approach. */
public final class AdBlockModule implements TModule {
    static final String AWEME = "com.ss.android.ugc.aweme.feed.model.Aweme";
    static final String FEED = "com.ss.android.ugc.aweme.feed.model.FeedItemList";
    static final String SEARCH = "com.ss.android.ugc.aweme.search.pages.result.topsearch.core.model.SearchMixFeedList";
    static final String SETTINGS = "com.bytedance.ies.abmock.SettingsManager";
    static final String READER = "ms4.m";
    static final String GSON = "com.google.gson.Gson";
    static final String TYPE_ADAPTER = "com.google.gson.TypeAdapter";
    static final String REFLECTIVE_ADAPTER = "com.google.gson.internal.bind.ReflectiveTypeAdapterFactory$Adapter";
    static final String COLLECTION_ADAPTER = "com.google.gson.internal.bind.CollectionTypeAdapterFactory$Adapter";

    static final Set<String> AD_FLAGS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "enable_normal_splash_ad", "enable_normal_splash_ad_ab", "splash_ad_enable",
            "enable_live_splash", "search_ad_refactor_enable", "search_enable_mix_adgap",
            "commerce_enable")));

    private final List<HookHandle> handles = new ArrayList<>();
    private ModuleContext context;
    private AtomicBoolean active = new AtomicBoolean();

    @Override
    public void onLoad(ModuleContext context) throws Exception {
        if (!handles.isEmpty()) throw new IllegalStateException("Hide ads: already loaded");
        this.context = context;
        if (!"com.zhiliaoapp.musically".equals(context.host().packageName())) {
            throw new UnsupportedOperationException("Hide ads requires the TikTok host; found "
                    + context.host().packageName());
        }
        HookApi hooks = context.hooks();
        if (hooks == null || !hooks.isAvailable()) {
            throw new IllegalStateException("Hide ads: hook backend unavailable");
        }

        // Each load owns its guard: failed-to-unhook callbacks stay inert even after a reload.
        AtomicBoolean enabled = new AtomicBoolean();
        active = enabled;
        try {
            Class<?> feed = requireClass(hooks, FEED);
            Class<?> search = requireClass(hooks, SEARCH);
            AdFilter filter = new AdFilter(requireClass(hooks, AWEME), feed, search);
            Class<?> settings = requireClass(hooks, SETTINGS);
            Class<?> reader = findReader(hooks);
            Method feedGet = feed.getMethod("getItems");
            Method feedSet = feed.getMethod("setItems", List.class);
            if (feedGet.getReturnType() != List.class || feedSet.getReturnType() != void.class
                    || Modifier.isStatic(feedGet.getModifiers())
                    || Modifier.isStatic(feedSet.getModifiers())) {
                throw new IllegalStateException("Hide ads: incompatible feed accessors");
            }
            List<Method> settingsReaders = flagReaders(settings, true);
            List<Method> experimentReaders = flagReaders(reader, false);
            if (settingsReaders.isEmpty() || experimentReaders.isEmpty()) {
                throw new IllegalStateException("Hide ads: missing primitive flag readers");
            }
            Class<?> adapterBase = requireClass(hooks, TYPE_ADAPTER);
            Method adapterRead = null;
            for (Method method : adapterBase.getDeclaredMethods()) {
                if (method.getName().equals("read") && method.getParameterCount() == 1
                        && method.getReturnType() == Object.class
                        && Modifier.isAbstract(method.getModifiers())) {
                    if (adapterRead != null) throw new IllegalStateException("Hide ads: ambiguous JSON reader");
                    adapterRead = method;
                }
            }
            if (adapterRead == null) throw new IllegalStateException("Hide ads: no JSON reader");
            Set<Method> jsonReaders = new LinkedHashSet<>();
            for (String name : new String[]{REFLECTIVE_ADAPTER, COLLECTION_ADAPTER}) {
                Class<?> adapter = requireClass(hooks, name);
                if (!adapterBase.isAssignableFrom(adapter)) {
                    throw new IllegalStateException("Hide ads: incompatible JSON adapter " + name);
                }
                int before = jsonReaders.size();
                for (Method method : adapter.getDeclaredMethods()) {
                    if (method.getName().equals(adapterRead.getName()) && !method.isBridge()
                            && !method.isSynthetic() && !Modifier.isAbstract(method.getModifiers())
                            && !Modifier.isStatic(method.getModifiers())
                            && !method.getReturnType().isPrimitive()
                            && Arrays.equals(method.getParameterTypes(), adapterRead.getParameterTypes())) {
                        jsonReaders.add(method);
                    }
                }
                if (before == jsonReaders.size()) {
                    throw new IllegalStateException("Hide ads: missing adapter read " + name);
                }
            }
            // Gson entrypoints are obfuscated in TikTok. Select by signature, not method name.
            for (Method method : requireClass(hooks, GSON).getDeclaredMethods()) {
                Class<?>[] parameters = method.getParameterTypes();
                if (!Modifier.isStatic(method.getModifiers()) && !Modifier.isAbstract(method.getModifiers())
                        && method.getReturnType() == Object.class && parameters.length == 2
                        && !parameters[0].isPrimitive() && parameters[0] != Object.class
                        && (parameters[1] == Type.class || parameters[1] == Class.class)) {
                    jsonReaders.add(method);
                }
            }

            // Resolve and validate every required target before the first hook is installed.
            install(hooks, feedGet, resultFilter(filter, enabled, feedGet.getReturnType()));
            install(hooks, feedSet, new HookCallback() {
                @Override public void before(HookParam param) {
                    if (enabled.get() && param.arg(0) instanceof List<?>) {
                        List<?> original = (List<?>) param.arg(0);
                        List<?> filtered = filter.withoutAds(original);
                        if (filtered != original) param.setArg(0, filtered);
                    }
                }
            });
            for (Method method : jsonReaders) {
                install(hooks, method, resultFilter(filter, enabled, method.getReturnType()));
            }
            settingsReaders.addAll(experimentReaders);
            for (Method method : settingsReaders) {
                int key = keyIndex(method.getParameterTypes());
                Object off = disabledValue(method.getReturnType());
                install(hooks, method, new HookCallback() {
                    @Override public void before(HookParam param) {
                        Object requested = param.arg(key);
                        if (enabled.get() && requested instanceof String && AD_FLAGS.contains(requested)) {
                            param.setResult(off);
                        }
                    }
                });
            }
            enabled.set(true);
            context.log().i("Hide ads: " + handles.size() + " hooks installed; filtering ad posts, "
                    + "search ad cards and deserialized lists; overriding " + AD_FLAGS.size()
                    + " splash/search/commerce flags. Device verification is still required.");
        } catch (Exception | LinkageError error) {
            onUnload();
            throw error;
        }
    }

    private Class<?> requireClass(HookApi hooks, String name) {
        Class<?> type = hooks.findClass(name, context.hostClassLoader());
        if (type == null) throw new IllegalStateException("Hide ads: missing target " + name);
        return type;
    }

    private Class<?> findReader(HookApi hooks) throws Exception {
        for (String name : new String[]{READER, "X.09tK"}) {
            Class<?> type = hooks.findClass(name, context.hostClassLoader());
            if (type != null && ExperimentReaderDiscovery.compatible(type)) return type;
        }
        if (context.hostContext() == null) throw new IllegalStateException("Hide ads: no experiment reader");
        ApplicationInfo app = context.hostContext().getApplicationInfo();
        Set<String> paths = new LinkedHashSet<>();
        if (app.sourceDir != null) paths.add(app.sourceDir);
        if (app.splitSourceDirs != null) Collections.addAll(paths, app.splitSourceDirs);
        Set<String> names = new LinkedHashSet<>();
        for (String path : paths) names.addAll(ExperimentReaderDiscovery.findInApk(new File(path)));
        Class<?> found = null;
        for (String name : names) {
            Class<?> type = hooks.findClass(name, context.hostClassLoader());
            if (type == null || !ExperimentReaderDiscovery.compatible(type)) continue;
            if (found != null && found != type) throw new IllegalStateException("Hide ads: ambiguous experiment readers");
            found = type;
        }
        if (found == null) throw new IllegalStateException("Hide ads: no compatible experiment reader");
        context.log().i("Hide ads: experiment reader discovered by DEX structure: " + found.getName());
        return found;
    }

    private void install(HookApi hooks, Method method, HookCallback callback) {
        HookResult result = hooks.hook(method, callback);
        if (result == null || !result.isSuccess()) {
            throw new IllegalStateException("Hide ads: hook failed for " + method + ": "
                    + (result == null ? "empty result" : result.errorCode()));
        }
        handles.add(result.handle());
    }

    private static HookCallback resultFilter(AdFilter filter, AtomicBoolean enabled, Class<?> returned) {
        return new HookCallback() {
            @Override public void after(HookParam param) {
                if (!enabled.get() || param.throwable() != null) return;
                Object original = param.result();
                Object filtered = filter.filterResult(original);
                // A future adapter may return a concrete collection incompatible with ArrayList.
                if (filtered != original && returned.isInstance(filtered)) param.setResult(filtered);
            }
        };
    }

    static List<Method> flagReaders(Class<?> type, boolean isStatic) {
        List<Method> methods = new ArrayList<>();
        for (Method method : type.getDeclaredMethods()) {
            Class<?> returned = method.getReturnType();
            Class<?>[] parameters = method.getParameterTypes();
            int key = keyIndex(parameters);
            if (disabledValue(returned) == null || key < 0
                    || Modifier.isStatic(method.getModifiers()) != isStatic
                    || Modifier.isAbstract(method.getModifiers())
                    || (isStatic && (parameters.length != 2 || key != 0 || parameters[1] != returned))) continue;
            methods.add(method);
        }
        return methods;
    }

    private static int keyIndex(Class<?>[] parameters) {
        int key = -1;
        for (int i = 0; i < parameters.length; i++) {
            if (parameters[i] == String.class && key < 0) key = i;
            else if (!parameters[i].isPrimitive()) return -1;
        }
        return key;
    }

    private static Object disabledValue(Class<?> type) {
        if (type == boolean.class) return Boolean.FALSE;
        if (type == int.class) return Integer.valueOf(0);
        if (type == long.class) return Long.valueOf(0L);
        return null;
    }

    @Override
    public void onUnload() {
        active.set(false);
        for (int i = handles.size() - 1; i >= 0; i--) {
            HookHandle handle = handles.get(i);
            try {
                if (!handle.unhook()) context.log().w("Hide ads: could not remove " + handle.targetDescription());
            } catch (RuntimeException | LinkageError error) {
                context.log().w("Hide ads: could not remove hook: " + error);
            }
        }
        handles.clear();
    }
}
