package dev.moduled.banner;

import android.content.pm.ApplicationInfo;
import dev.moduled.api.HookApi;
import dev.moduled.api.HookCallback;
import dev.moduled.api.HookHandle;
import dev.moduled.api.HookParam;
import dev.moduled.api.HookResult;
import dev.moduled.api.ModuleContext;
import dev.moduled.api.TModule;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * MargyT's profile banner flag overrides, implemented through the module Hook API.
 * Reference: MargyT c07936c617c41e37873fe5003a699c98ee3996bc,
 * inject/java/cat/narezany/margyt/Flags.java (BANNER group).
 */
public final class AlwaysOnBannerModule implements TModule {

    static final String ALLOW_LIST = "profile_bg_in_allow_list";
    static final String CONSUMPTION = "profile_bg_enable_consumption_group";
    static final String SETTINGS = "com.bytedance.ies.abmock.SettingsManager";
    // Verified from both flag call sites in TikTok 48.0.4, not MargyT's older X.09tK.
    static final String READER = "ms4.m";

    private final List<HookHandle> handles = new ArrayList<>();
    private final AtomicBoolean allowListSeen = new AtomicBoolean();
    private final AtomicBoolean consumptionSeen = new AtomicBoolean();
    private ModuleContext context;
    private volatile boolean active;

    @Override
    public void onLoad(ModuleContext context) throws Exception {
        this.context = context;
        if (!"com.zhiliaoapp.musically".equals(context.host().packageName())) {
            throw new UnsupportedOperationException("Always on banner requires the TikTok "
                    + "host; found " + context.host().packageName());
        }
        HookApi hooks = context.hooks();
        if (hooks == null || !hooks.isAvailable()) {
            throw new IllegalStateException("Always on banner: hook backend unavailable");
        }

        try {
            Class<?> settings = requireClass(hooks, SETTINGS);
            Class<?> reader = findReader(hooks);
            // Check the actual entry points before installing any hooks.
            if (!hasIntSettingsReader(settings)) {
                throw new IllegalStateException("Always on banner: incompatible SettingsManager");
            }
            installReaders(hooks, settings, true);
            installReaders(hooks, reader, false);
            active = true;
            context.log().i("Always on banner hooks installed: " + handles.size()
                    + "; both profile banner flags forced to 1 when read. "
                    + "Profile layout and server support still apply.");
        } catch (Exception | LinkageError error) {
            onUnload();
            throw error;
        }
    }

    private Class<?> requireClass(HookApi hooks, String name) {
        Class<?> type = hooks.findClass(name, context.hostClassLoader());
        if (type == null) {
            throw new IllegalStateException("Always on banner: missing target class " + name);
        }
        return type;
    }

    private Class<?> findReader(HookApi hooks) throws Exception {
        // Fast path for known builds. Names are hints, never sufficient evidence by themselves.
        for (String name : new String[]{READER, "X.09tK"}) {
            Class<?> candidate = hooks.findClass(name, context.hostClassLoader());
            if (candidate != null && compatibleReader(candidate)) {
                return candidate;
            }
        }
        if (context.hostContext() == null) {
            throw new IllegalStateException("Always on banner: no compatible experiment reader");
        }
        ApplicationInfo app = context.hostContext().getApplicationInfo();
        Set<String> paths = new LinkedHashSet<>();
        if (app.sourceDir != null) paths.add(app.sourceDir);
        if (app.splitSourceDirs != null) {
            java.util.Collections.addAll(paths, app.splitSourceDirs);
        }
        Set<String> names = new LinkedHashSet<>();
        for (String path : paths) {
            names.addAll(DexReaderDiscovery.findInApk(new java.io.File(path)));
        }
        Class<?> found = null;
        for (String name : names) {
            Class<?> candidate = hooks.findClass(name, context.hostClassLoader());
            if (candidate == null || !compatibleReader(candidate)) continue;
            if (found != null && found != candidate) {
                throw new IllegalStateException("Always on banner: ambiguous experiment readers");
            }
            found = candidate;
        }
        if (found == null) {
            throw new IllegalStateException("Always on banner: no compatible experiment reader");
        }
        context.log().i("Discovered experiment reader by DEX structure: " + found.getName());
        return found;
    }

    static boolean compatibleReader(Class<?> type) {
        boolean singleton = false;
        int mask = 0;
        for (Method method : type.getDeclaredMethods()) {
            if (Modifier.isAbstract(method.getModifiers())) continue;
            if (Modifier.isStatic(method.getModifiers())) {
                singleton |= method.getReturnType() == type && method.getParameterCount() == 0;
            } else {
                mask |= DexReaderDiscovery.readerShape(method.getReturnType(),
                        method.getParameterTypes());
            }
        }
        return singleton && mask == DexReaderDiscovery.ALL_SHAPES;
    }

    private static boolean hasIntSettingsReader(Class<?> type) {
        for (Method method : type.getDeclaredMethods()) {
            if (Modifier.isStatic(method.getModifiers()) && method.getReturnType() == int.class
                    && java.util.Arrays.equals(method.getParameterTypes(),
                    new Class<?>[]{String.class, int.class})) return true;
        }
        return false;
    }

    private void installReaders(HookApi hooks, Class<?> type, boolean isStatic) {
        for (Method method : type.getDeclaredMethods()) {
            Object enabledValue = enabledValue(method.getReturnType());
            if (enabledValue == null || Modifier.isStatic(method.getModifiers()) != isStatic
                    || Modifier.isAbstract(method.getModifiers())) {
                continue;
            }
            Class<?>[] parameters = method.getParameterTypes();
            int keyIndex = keyIndex(parameters);
            if (keyIndex < 0 || (isStatic && (parameters.length != 2 || keyIndex != 0
                    || parameters[1] != method.getReturnType()))) {
                continue;
            }
            HookResult result = hooks.hook(method, new HookCallback() {
                @Override
                public void before(HookParam param) {
                    if (!active) {
                        return;
                    }
                    Object key = param.arg(keyIndex);
                    AtomicBoolean seen;
                    if (ALLOW_LIST.equals(key)) {
                        seen = allowListSeen;
                    } else if (CONSUMPTION.equals(key)) {
                        seen = consumptionSeen;
                    } else {
                        return;
                    }
                    param.setResult(enabledValue);
                    if (seen.compareAndSet(false, true)) {
                        context.log().i("Banner flag read: " + key + " = " + enabledValue);
                    }
                }
            });
            if (result == null || !result.isSuccess()) {
                throw new IllegalStateException("Always on banner: hook failed for " + method
                        + ": " + (result == null ? "empty result" : result.errorCode()));
            }
            handles.add(result.handle());
        }
    }

    private static int keyIndex(Class<?>[] parameters) {
        int index = -1;
        for (int i = 0; i < parameters.length; i++) {
            if (parameters[i] == String.class && index < 0) {
                index = i;
            } else if (!parameters[i].isPrimitive()) {
                // Object readers and methods with multiple String arguments stay untouched.
                return -1;
            }
        }
        return index;
    }

    private static Object enabledValue(Class<?> type) {
        if (type == int.class) return Integer.valueOf(1);
        if (type == boolean.class) return Boolean.TRUE;
        if (type == long.class) return Long.valueOf(1L);
        if (type == float.class) return Float.valueOf(1f);
        if (type == double.class) return Double.valueOf(1d);
        return null;
    }

    @Override
    public void onUnload() {
        // Disable callbacks first, including any whose backend fails to remove the hook.
        active = false;
        for (int i = handles.size() - 1; i >= 0; i--) {
            HookHandle handle = handles.get(i);
            try {
                if (!handle.unhook()) {
                    context.log().w("Could not remove banner hook: " + handle.targetDescription());
                }
            } catch (RuntimeException | LinkageError error) {
                context.log().w("Could not remove banner hook: " + error);
            }
        }
        handles.clear();
        allowListSeen.set(false);
        consumptionSeen.set(false);
    }
}
