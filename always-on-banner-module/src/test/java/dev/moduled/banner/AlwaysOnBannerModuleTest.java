package dev.moduled.banner;

import static org.junit.Assert.*;

import dev.moduled.api.HookApi;
import dev.moduled.api.HookCallback;
import dev.moduled.api.HookHandle;
import dev.moduled.api.HookParam;
import dev.moduled.api.HookResult;
import dev.moduled.api.HostInfo;
import dev.moduled.api.ModuleContext;
import dev.moduled.api.ModuleLogger;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/** Exercises callbacks and lifecycle with Java versions of the actual reader signatures. */
public class AlwaysOnBannerModuleTest {

    @Test
    public void bothFlagsAreAlwaysOneThroughSettingsAndExperimentReaders() throws Exception {
        Fixture f = new Fixture();
        f.load();
        assertEquals(17, f.hooks.callbacks.size());
        for (Method method : f.hooks.callbacks.keySet()) {
            for (String flag : List.of(AlwaysOnBannerModule.ALLOW_LIST,
                    AlwaysOnBannerModule.CONSUMPTION)) {
                HookParam param = f.hooks.call(method, flag);
                assertTrue(method.toString(), param.returnsImmediately());
                Class<?> type = method.getReturnType();
                Object expected;
                if (type == boolean.class) expected = Boolean.TRUE;
                else if (type == int.class) expected = Integer.valueOf(1);
                else if (type == long.class) expected = Long.valueOf(1L);
                else if (type == float.class) expected = Float.valueOf(1f);
                else expected = Double.valueOf(1d);
                assertEquals(method.toString(), expected, param.result());
                assertNull(param.throwable());
            }
        }
        assertEquals(2, f.logs.stream().filter(s -> s.startsWith("Banner flag read:")).count());
        assertEquals(List.of(AlwaysOnBannerModule.SETTINGS, AlwaysOnBannerModule.READER),
                f.hooks.lookups);
        assertSame(f.loader, f.hooks.loader);
    }

    @Test
    public void unrelatedNullAndSimilarKeysKeepTheOriginalBehavior() throws Exception {
        Fixture f = new Fixture();
        f.load();
        for (Method method : f.hooks.callbacks.keySet()) {
            for (String key : new String[]{null, "audio_comment_publish", "profile_left_align",
                    "profile_bg_in_allow_list_extra", "PROFILE_BG_IN_ALLOW_LIST"}) {
                HookParam param = f.hooks.call(method, key);
                assertFalse(method.toString(), param.returnsImmediately());
                assertEquals(f.hooks.original(method, key), param.result());
            }
        }
        assertFalse(f.logs.stream().anyMatch(s -> s.startsWith("Banner flag read:")));
    }

    @Test
    public void objectAndStringReadersAreNotHooked() throws Exception {
        Fixture f = new Fixture();
        f.load();
        assertTrue(f.hooks.callbacks.keySet().stream().noneMatch(m ->
                !m.getReturnType().isPrimitive() || m.getReturnType() == void.class));
        assertFalse(f.hooks.callbacks.containsKey(Reader.class.getDeclaredMethod(
                "ambiguous", String.class, String.class)));
        assertFalse(f.hooks.callbacks.containsKey(Reader.class.getDeclaredMethod(
                "objectArgument", String.class, Object.class)));
    }

    @Test
    public void originalExceptionsArePreservedForUnrelatedFlags() throws Exception {
        Fixture f = new Fixture();
        f.load();
        Method method = Reader.class.getDeclaredMethod("LJIIL", int.class, String.class);
        HookParam param = f.hooks.call(method, "throw");
        assertFalse(param.returnsImmediately());
        assertTrue(param.throwable() instanceof IllegalArgumentException);
    }

    @Test
    public void unloadRemovesEveryHookAndDisablesPreviouslyCapturedCallbacks() throws Exception {
        Fixture f = new Fixture();
        f.load();
        f.module.onUnload();
        assertEquals(17, f.hooks.unhookAttempts.size());
        for (Map.Entry<Method, HookCallback> entry : f.hooks.callbacks.entrySet()) {
            HookParam param = f.hooks.call(entry.getKey(), AlwaysOnBannerModule.ALLOW_LIST);
            assertFalse(param.returnsImmediately());
        }
        f.module.onUnload();
        assertEquals(17, f.hooks.unhookAttempts.size());
    }

    @Test
    public void failedAndThrowingUnhooksDoNotLeaveOverridesActive() throws Exception {
        Fixture f = new Fixture();
        f.load();
        f.hooks.brokenUnhooks = true;
        f.module.onUnload();
        assertEquals(17, f.hooks.unhookAttempts.size());
        for (Method method : f.hooks.callbacks.keySet()) {
            assertFalse(f.hooks.call(method, AlwaysOnBannerModule.CONSUMPTION).returnsImmediately());
        }
    }

    @Test
    public void rejectedNullAndThrowingHookInstallationsRollBackEarlierHooks() {
        for (String failure : List.of("rejected", "null", "throw")) {
            Fixture f = new Fixture();
            f.hooks.failure = failure;
            assertThrows(IllegalStateException.class, f::load);
            assertTrue(f.hooks.callbacks.size() >= 5);
            assertEquals(f.hooks.callbacks.size(), f.hooks.unhookAttempts.size());
            for (Method method : f.hooks.callbacks.keySet()) {
                assertFalse(f.hooks.call(method, AlwaysOnBannerModule.ALLOW_LIST)
                        .returnsImmediately());
            }
        }
    }

    @Test
    public void missingClassesOrChangedReaderSignaturesFailBeforeInstallingHooks() {
        for (String missing : List.of(AlwaysOnBannerModule.SETTINGS, AlwaysOnBannerModule.READER)) {
            Fixture f = new Fixture();
            f.hooks.missing = missing;
            assertThrows(IllegalStateException.class, f::load);
            assertTrue(f.hooks.callbacks.isEmpty());
        }
        Fixture f = new Fixture();
        f.hooks.reader = ChangedReader.class;
        assertThrows(IllegalStateException.class, f::load);
        assertTrue(f.hooks.callbacks.isEmpty());
    }

    @Test
    public void unavailableBackendFailsExplicitly() {
        Fixture f = new Fixture();
        f.hooks.available = false;
        assertThrows(IllegalStateException.class, f::load);
        assertTrue(f.hooks.lookups.isEmpty());
        assertTrue(f.hooks.callbacks.isEmpty());
    }

    @Test
    public void incompatibleHostIsRejectedBeforeClassLookup() {
        Fixture f = new Fixture();
        f.packageName = "another.app";
        assertThrows(UnsupportedOperationException.class, f::load);
        assertTrue(f.hooks.lookups.isEmpty());
        assertTrue(f.hooks.callbacks.isEmpty());
    }

    @Test
    public void unverifiedAdapterDoesNotBlockModuleLoading() throws Exception {
        // Работоспособность модуля не зависит от версии TikTok: флаг адаптера
        // информационный и не блокирует загрузку.
        Fixture f = new Fixture();
        f.adapterSupported = false;
        f.load();
        assertFalse(f.hooks.callbacks.isEmpty());
    }

    @Test
    public void compatibleUpdatesAreAcceptedWithoutVersionOrMethodNamePinning() throws Exception {
        Fixture f = new Fixture();
        f.versionCode++;
        f.versionName = "48.0.5";
        f.load();
        assertEquals(17, f.hooks.callbacks.size());
        f.module.onUnload();
        f = new Fixture();
        f.hooks.reader = RenamedReader.class;
        f.versionCode += 10;
        f.versionName = "48.1.0";
        f.load();
        assertEquals(12, f.hooks.callbacks.size());
        assertTrue(AlwaysOnBannerModule.compatibleReader(RenamedReader.class));
        assertFalse(AlwaysOnBannerModule.compatibleReader(ChangedReader.class));
        assertFalse(AlwaysOnBannerModule.compatibleReader(SimilarReader.class));
    }

    public static class Settings {
        public static boolean LIZ(String key, boolean fallback) { return false; }
        public static double LIZIZ(String key, double fallback) { return 0d; }
        public static float LIZJ(String key, float fallback) { return 0f; }
        public static int LJ(String key, int fallback) { return 0; }
        public static long LJFF(String key, long fallback) { return 0L; }
        public static String LJI(String key, String fallback) { return fallback; }
        public static int unrelated() { return 0; }
    }

    public static class Reader {
        public static Reader singleton() { return new Reader(); }
        public boolean LIZIZ(int a, int b, String key, boolean c, boolean d) { return false; }
        public boolean LIZJ(int a, String key, boolean b, boolean c) { return false; }
        public boolean LIZLLL(String key, boolean fallback) { return false; }
        public double LJFF(double fallback, int a, String key, boolean b) { return 0d; }
        public double LJI(boolean a, String key, int b, double fallback, int c) { return 0d; }
        public float LJII(float fallback, int a, int b, String key, boolean c) { return 0f; }
        public float LJIIIIZZ(int a, String key, boolean b, float fallback) { return 0f; }
        public int LJIIJ(int a, int b, int c, String key, boolean d) { return 0; }
        public int LJIIJJI(int a, int fallback, String key, boolean b) { return 0; }
        public int LJIIL(int a, String key) {
            if ("throw".equals(key)) throw new IllegalArgumentException("original failure");
            return 0;
        }
        public long LJIILIIL(int a, long fallback, String key, boolean b) { return 0L; }
        public long LJIILJJIL(int a, String key, int b, boolean c, long fallback) { return 0L; }
        public String LJIILLIIL(int a, String key, String fallback, boolean b) { return fallback; }
        public Object LJIJI(Class<?> type, Object fallback, String key, boolean b) { return fallback; }
        public int ambiguous(String first, String second) { return 0; }
        public int objectArgument(String key, Object fallback) { return 0; }
    }

    public static class RenamedReader {
        public static RenamedReader instance() { return new RenamedReader(); }
        public int a(int a, int b, String key, boolean c) { return 0; }
        public boolean b(int a, String key, boolean b, boolean c) { return false; }
        public long c(int a, long b, String key, boolean c) { return 0L; }
        public float d(int a, String key, boolean b, float c) { return 0f; }
        public double e(double a, int b, String key, boolean c) { return 0d; }
        public int f(int a, int b, int c, String key, boolean d) { return 0; }
        public int g(int a, String key) { return 0; }
    }

    public static class ChangedReader {
        public long LJIIJJI(int a, int fallback, String key, boolean b) { return 0L; }
    }

    // Mirrors the other reader found in 48.0.4: same primitive types, different int overloads.
    public static class SimilarReader {
        public static SimilarReader instance() { return new SimilarReader(); }
        public int a(int a, int b, String key, boolean c) { return 0; }
        public boolean b(int a, String key, boolean b, boolean c) { return false; }
        public long c(int a, long b, String key, boolean c) { return 0L; }
        public float d(int a, String key, boolean b, float c) { return 0f; }
        public double e(double a, int b, String key, boolean c) { return 0d; }
    }

    private static final class Fixture {
        final AlwaysOnBannerModule module = new AlwaysOnBannerModule();
        final RecordingHooks hooks = new RecordingHooks();
        final List<String> logs = new ArrayList<>();
        final ClassLoader loader = getClass().getClassLoader();
        String packageName = "com.zhiliaoapp.musically";
        String versionName = "48.0.4";
        long versionCode = 2024800040L;
        boolean adapterSupported = true;

        void load() throws Exception {
            HostInfo host = (HostInfo) Proxy.newProxyInstance(loader, new Class<?>[]{HostInfo.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "packageName": return packageName;
                            case "versionName": return versionName;
                            case "versionCode": return versionCode;
                            case "adapterSupported": return adapterSupported;
                            default: throw new AssertionError(method);
                        }
                    });
            ModuleLogger log = new ModuleLogger() {
                @Override public void log(Level level, String message) { logs.add(message); }
                @Override public void log(Level level, String message, Throwable error) {
                    logs.add(message);
                }
            };
            ModuleContext context = (ModuleContext) Proxy.newProxyInstance(loader,
                    new Class<?>[]{ModuleContext.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "host": return host;
                            case "hooks": return hooks;
                            case "hostClassLoader": return loader;
                            case "hostContext": return null;
                            case "log": return log;
                            default: throw new AssertionError(method);
                        }
                    });
            module.onLoad(context);
        }
    }

    private static final class RecordingHooks implements HookApi {
        final Map<Method, HookCallback> callbacks = new LinkedHashMap<>();
        final List<Method> unhookAttempts = new ArrayList<>();
        final List<String> lookups = new ArrayList<>();
        ClassLoader loader;
        Class<?> reader = Reader.class;
        String missing;
        String failure;
        boolean available = true;
        boolean brokenUnhooks;

        @Override public String backendName() { return "test"; }
        @Override public boolean isAvailable() { return available; }
        @Override public Class<?> findClass(String name) {
            throw new AssertionError("Must use the host class loader explicitly");
        }
        @Override public Class<?> findClass(String name, ClassLoader loader) {
            this.loader = loader;
            lookups.add(name);
            if (name.equals(missing)) return null;
            if (name.equals(AlwaysOnBannerModule.SETTINGS)) return Settings.class;
            if (name.equals(AlwaysOnBannerModule.READER)) return reader;
            if (name.equals("X.09tK")) return null;
            throw new AssertionError(name);
        }
        @Override public HookResult hook(Member target, HookCallback callback) {
            Method method = (Method) target;
            if (method.getDeclaringClass() == Reader.class && failure != null) {
                if (failure.equals("null")) return null;
                if (failure.equals("throw")) throw new IllegalStateException("test failure");
                return HookResult.failed(HookResult.ERR_BACKEND_FAILURE, "test failure");
            }
            callbacks.put(method, callback);
            return HookResult.hooked(new HookHandle() {
                @Override public String targetDescription() { return method.toString(); }
                @Override public boolean unhook() {
                    unhookAttempts.add(method);
                    if (brokenUnhooks && unhookAttempts.size() % 2 == 0) {
                        throw new IllegalStateException("test unhook failure");
                    }
                    return !brokenUnhooks;
                }
            });
        }

        HookParam call(Method method, String key) {
            HookParam param = new HookParam(receiver(method), arguments(method, key));
            try {
                callbacks.get(method).before(param);
                if (!param.returnsImmediately()) {
                    try {
                        param.setResult(original(method, key));
                        param.clearImmediateReturn();
                    } catch (InvocationTargetException error) {
                        param.setThrowable(error.getCause());
                        param.clearImmediateReturn();
                    }
                }
                callbacks.get(method).after(param);
                return param;
            } catch (Throwable error) {
                throw new AssertionError(error);
            }
        }

        Object original(Method method, String key) throws Exception {
            return method.invoke(receiver(method), arguments(method, key));
        }

        private Object receiver(Method method) {
            return method.getDeclaringClass() == Reader.class ? new Reader() : null;
        }

        private Object[] arguments(Method method, String key) {
            Class<?>[] types = method.getParameterTypes();
            Object[] args = new Object[types.length];
            for (int i = 0; i < types.length; i++) {
                if (types[i] == String.class) args[i] = key;
                else if (types[i] == boolean.class) args[i] = false;
                else if (types[i] == long.class) args[i] = 0L;
                else if (types[i] == float.class) args[i] = 0f;
                else if (types[i] == double.class) args[i] = 0d;
                else args[i] = 0;
            }
            return args;
        }
    }
}
