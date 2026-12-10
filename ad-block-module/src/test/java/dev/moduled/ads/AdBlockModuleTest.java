package dev.moduled.ads;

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
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class AdBlockModuleTest {
    @Test public void feedGetterAndSetterFilterWithoutChangingTheCallersList() throws Throwable {
        Fixture f = new Fixture(); f.load();
        AdFilterTest.Feed page = new AdFilterTest.Feed();
        List<?> source = List.of(new AdFilterTest.Post(false, null), new AdFilterTest.Post(true, null));
        page.items = source;
        assertEquals(1, ((List<?>) f.call(page, "getItems").result()).size());
        assertSame(source, page.items);
        f.call(page, "setItems", source);
        assertEquals(1, page.items.size());
        assertEquals(2, source.size());
        f.call(page, "setItems", (Object) null);
        assertNull(page.items);
    }

    @Test public void jsonHooksCoverRawFeedAndSearchFieldsAndNestedCollections() throws Throwable {
        Fixture f = new Fixture(); f.load();
        List<?> source = List.of(new AdFilterTest.Post(false, null), new AdFilterTest.Post(true, null));
        AdFilterTest.Search search = new AdFilterTest.Search(); search.mItems = source;
        assertSame(search, f.call(new ReflectiveAdapter(), "read", new JsonReader(search)).result());
        assertEquals(1, search.mItems.size());
        assertTrue(search.hasMore);
        AdFilterTest.Feed feed = new AdFilterTest.Feed(); feed.items = source;
        f.call(new ReflectiveAdapter(), "read", new JsonReader(feed));
        assertEquals(1, feed.items.size());
        HookParam collection = f.call(new CollectionAdapter(), "read", new JsonReader(source));
        assertEquals(1, ((List<?>) collection.result()).size());
        assertEquals(2, source.size());
    }

    @Test public void obfuscatedGsonEntrypointsFilterCustomAdapterResults() throws Throwable {
        Fixture f = new Fixture(); f.load();
        Gson gson = new Gson();
        AdFilterTest.Search search = new AdFilterTest.Search();
        search.mItems = List.of(new AdFilterTest.Card(null, new Object(), null));
        gson.value = search;
        assertSame(search, f.call(gson, "renamed", "json", (Type) AdFilterTest.Search.class).result());
        assertTrue(search.mItems.isEmpty());
    }

    @Test public void allSevenAdFlagsAreOffThroughSettingsAndExperimentReaders() throws Throwable {
        Fixture f = new Fixture(); f.load();
        int tested = 0;
        for (Method method : f.callbacks.keySet()) {
            if (method.getDeclaringClass() != Settings.class && method.getDeclaringClass() != Reader.class) continue;
            for (String key : AdBlockModule.AD_FLAGS) {
                HookParam call = f.invoke(method, receiver(method), arguments(method, key));
                assertTrue(method.toString(), call.returnsImmediately());
                Object expected;
                if (method.getReturnType() == boolean.class) expected = Boolean.FALSE;
                else if (method.getReturnType() == long.class) expected = Long.valueOf(0L);
                else expected = Integer.valueOf(0);
                assertEquals(method.toString(), expected, call.result());
                tested++;
            }
        }
        assertTrue(tested >= 7 * 7);
        assertTrue(f.callbacks.keySet().stream().noneMatch(m ->
                m.getReturnType() == float.class || m.getReturnType() == double.class));
    }

    @Test public void unrelatedFlagsNullKeysAndOriginalExceptionsSurvive() throws Throwable {
        Fixture f = new Fixture(); f.load();
        Method method = Settings.class.getMethod("read", String.class, boolean.class);
        for (String key : Arrays.asList(null, "audio_comment_publish", "profile_bg_in_allow_list",
                "enable_normal_splash_ad_extra", "COMMERCE_ENABLE")) {
            HookParam call = f.invoke(method, null, key, true);
            assertEquals(Boolean.TRUE, call.result());
            assertFalse(call.returnsImmediately());
        }
        HookParam failure = f.invoke(method, null, "throw", true);
        assertTrue(failure.throwable() instanceof IllegalArgumentException);
        assertFalse(failure.returnsImmediately());
        IllegalStateException parseError = new IllegalStateException("invalid JSON");
        HookParam brokenJson = new HookParam(new ReflectiveAdapter(), new Object[]{new JsonReader(null)});
        brokenJson.setThrowable(parseError);
        f.callbacks.get(ReflectiveAdapter.class.getMethod("read", JsonReader.class)).after(brokenJson);
        assertSame(parseError, brokenJson.throwable());
    }

    @Test public void missingRequiredTargetsFailBeforeAnyHookIsInstalled() {
        for (String target : List.of(AdBlockModule.FEED, AdBlockModule.SEARCH, AdBlockModule.AWEME,
                AdBlockModule.SETTINGS, AdBlockModule.TYPE_ADAPTER, AdBlockModule.COLLECTION_ADAPTER,
                AdBlockModule.REFLECTIVE_ADAPTER, AdBlockModule.GSON)) {
            Fixture f = new Fixture(); f.missing = target;
            assertThrows(target, IllegalStateException.class, f::load);
            assertTrue(target, f.callbacks.isEmpty());
        }
    }

    @Test public void hookFailuresRollBackAndRetainedCallbacksAreInert() throws Throwable {
        for (String failure : List.of("null", "throw", "rejected")) {
            Fixture f = new Fixture(); f.failure = failure;
            assertThrows(IllegalStateException.class, f::load);
            assertEquals(3, f.callbacks.size());
            assertEquals(3, f.unhooks.size());
            assertInert(f);
        }
    }

    @Test public void unloadIsIdempotentAndDisablesCallbacksEvenWhenUnhookingFails() throws Throwable {
        Fixture f = new Fixture(); f.load(); f.brokenUnhooks = true;
        int count = f.callbacks.size();
        f.module.onUnload();
        assertEquals(count, f.unhooks.size());
        assertInert(f);
        f.module.onUnload();
        assertEquals(count, f.unhooks.size());
    }

    @Test public void callbacksFromAnEarlierLoadStayDisabledAfterReload() throws Throwable {
        Fixture f = new Fixture(); f.load();
        Method getter = AdFilterTest.Feed.class.getMethod("getItems");
        HookCallback old = f.callbacks.get(getter);
        f.module.onUnload(); f.load();
        List<?> ads = List.of(new AdFilterTest.Post(true, null));
        HookParam param = new HookParam(null, null); param.setResult(ads); param.clearImmediateReturn();
        old.after(param);
        assertSame(ads, param.result());
        f.callbacks.get(getter).after(param);
        assertTrue(((List<?>) param.result()).isEmpty());
    }

    @Test public void unsupportedHostAndBackendAreRejected() {
        for (int variant = 0; variant < 2; variant++) {
            Fixture f = new Fixture();
            if (variant == 0) f.packageName = "another.app";
            if (variant == 1) f.available = false;
            if (variant == 1) assertThrows(IllegalStateException.class, f::load);
            else assertThrows(UnsupportedOperationException.class, f::load);
            assertTrue(f.callbacks.isEmpty());
            assertTrue(f.lookups.isEmpty());
        }
    }

    @Test public void unverifiedAdapterDoesNotBlockModuleLoading() throws Exception {
        // Работоспособность модуля не зависит от версии TikTok: флаг адаптера
        // информационный и не блокирует загрузку.
        Fixture f = new Fixture();
        f.adapterSupported = false;
        f.load();
        assertFalse(f.callbacks.isEmpty());
    }

    @Test public void knownReaderNamesAreHintsAndLegacyReaderCanBeUsed() throws Exception {
        Fixture f = new Fixture(); f.classes.put(AdBlockModule.READER, Object.class);
        f.classes.put("X.09tK", Reader.class); f.load();
        assertTrue(f.lookups.contains("X.09tK"));
        assertFalse(ExperimentReaderDiscovery.compatible(Object.class));
        assertTrue(ExperimentReaderDiscovery.compatible(Reader.class));
    }

    private static void assertInert(Fixture f) throws Throwable {
        for (Map.Entry<Method, HookCallback> entry : f.callbacks.entrySet()) {
            Method method = entry.getKey();
            HookParam param = new HookParam(receiver(method), arguments(method, "commerce_enable"));
            List<?> ads = List.of(new AdFilterTest.Post(true, null));
            param.setResult(ads); param.clearImmediateReturn();
            entry.getValue().before(param); entry.getValue().after(param);
            assertFalse(method.toString(), param.returnsImmediately());
            assertSame(ads, param.result());
        }
    }

    static Object receiver(Method method) {
        return method.getDeclaringClass() == Reader.class ? new Reader() : null;
    }

    static Object[] arguments(Method method, String key) {
        Class<?>[] types = method.getParameterTypes();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            if (types[i] == String.class) args[i] = key;
            else if (types[i] == boolean.class) args[i] = true;
            else if (types[i] == long.class) args[i] = 1L;
            else if (types[i] == int.class) args[i] = 1;
        }
        return args;
    }

    public static class Settings {
        public static boolean read(String key, boolean fallback) {
            if ("throw".equals(key)) throw new IllegalArgumentException();
            return fallback;
        }
        public static int read(String key, int fallback) { return fallback; }
        public static long read(String key, long fallback) { return fallback; }
        public static String read(String key, String fallback) { return fallback; }
    }
    public static class Reader {
        public static Reader instance() { return new Reader(); }
        public boolean a(int a, String key, boolean b, boolean c) { return true; }
        public boolean b(String key, boolean fallback) { return fallback; }
        public int c(int a, int b, String key, boolean c) { return 1; }
        public int d(int a, int b, int c, String key, boolean d) { return 1; }
        public int e(int a, String key) { return 1; }
        public long f(int a, long b, String key, boolean c) { return 1L; }
        public float g(int a, String key, boolean b, float c) { return 1f; }
        public double h(double a, int b, String key, boolean c) { return 1d; }
        public String ambiguous(String key, String other) { return other; }
    }
    public static class JsonReader {
        final Object value;
        JsonReader(Object value) { this.value = value; }
    }
    public abstract static class TypeAdapter { public abstract Object read(JsonReader reader); }
    public static class ReflectiveAdapter extends TypeAdapter {
        @Override public Object read(JsonReader reader) { return reader.value; }
    }
    public static class CollectionAdapter extends TypeAdapter {
        @Override public List<?> read(JsonReader reader) { return (List<?>) reader.value; }
    }
    public static class Gson {
        Object value;
        public Object renamed(String json, Type type) { return value; }
        public Object renamedAgain(JsonReader reader, Type type) { return reader.value; }
        public String serialize(Object value, Type type) { return "unrelated"; }
    }

    static final class Fixture implements HookApi {
        final AdBlockModule module = new AdBlockModule();
        final Map<String, Class<?>> classes = new LinkedHashMap<>();
        final Map<Method, HookCallback> callbacks = new LinkedHashMap<>();
        final List<String> lookups = new ArrayList<>(), logs = new ArrayList<>();
        final List<Method> unhooks = new ArrayList<>();
        final ClassLoader loader = getClass().getClassLoader();
        String packageName = "com.zhiliaoapp.musically", missing, failure;
        boolean adapterSupported = true, available = true, brokenUnhooks;

        Fixture() {
            classes.put(AdBlockModule.FEED, AdFilterTest.Feed.class);
            classes.put(AdBlockModule.SEARCH, AdFilterTest.Search.class);
            classes.put(AdBlockModule.AWEME, AdFilterTest.Post.class);
            classes.put(AdBlockModule.SETTINGS, Settings.class);
            classes.put(AdBlockModule.READER, Reader.class);
            classes.put(AdBlockModule.GSON, Gson.class);
            classes.put(AdBlockModule.TYPE_ADAPTER, TypeAdapter.class);
            classes.put(AdBlockModule.REFLECTIVE_ADAPTER, ReflectiveAdapter.class);
            classes.put(AdBlockModule.COLLECTION_ADAPTER, CollectionAdapter.class);
        }

        void load() throws Exception {
            HostInfo host = (HostInfo) Proxy.newProxyInstance(loader, new Class<?>[]{HostInfo.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "packageName": return packageName;
                            case "adapterSupported": return adapterSupported;
                            case "versionName": return "48.0.4";
                            case "versionCode": return 2024800040L;
                            default: throw new AssertionError(method);
                        }
                    });
            ModuleLogger logger = new ModuleLogger() {
                @Override public void log(Level level, String message) { logs.add(message); }
                @Override public void log(Level level, String message, Throwable error) { logs.add(message); }
            };
            ModuleContext context = (ModuleContext) Proxy.newProxyInstance(loader,
                    new Class<?>[]{ModuleContext.class}, (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "host": return host;
                            case "hooks": return this;
                            case "log": return logger;
                            case "hostClassLoader": return loader;
                            case "hostContext": return null;
                            default: throw new AssertionError(method);
                        }
                    });
            module.onLoad(context);
        }

        HookParam call(Object receiver, String name, Object... args) throws Throwable {
            Method found = null;
            for (Method method : callbacks.keySet()) {
                if (method.getDeclaringClass() == receiver.getClass() && method.getName().equals(name)
                        && method.getParameterCount() == args.length) {
                    if (found != null) throw new AssertionError("Ambiguous fixture method");
                    found = method;
                }
            }
            if (found == null) throw new AssertionError("Missing fixture method " + name);
            return invoke(found, receiver, args);
        }

        HookParam invoke(Method method, Object receiver, Object... args) throws Throwable {
            HookParam param = new HookParam(receiver, args);
            HookCallback callback = callbacks.get(method);
            callback.before(param);
            if (!param.returnsImmediately()) {
                try { param.setResult(method.invoke(receiver, param.args())); }
                catch (InvocationTargetException error) { param.setThrowable(error.getCause()); }
                param.clearImmediateReturn();
            }
            callback.after(param);
            return param;
        }

        @Override public String backendName() { return "recording"; }
        @Override public boolean isAvailable() { return available; }
        @Override public Class<?> findClass(String name) { throw new AssertionError("Use host loader"); }
        @Override public Class<?> findClass(String name, ClassLoader loader) {
            assertSame(this.loader, loader); lookups.add(name);
            return name.equals(missing) ? null : classes.get(name);
        }
        @Override public HookResult hook(Member member, HookCallback callback) {
            Method method = (Method) member;
            if (failure != null && callbacks.size() == 3) {
                if (failure.equals("null")) return null;
                if (failure.equals("throw")) throw new IllegalStateException("fixture failure");
                return HookResult.failed(HookResult.ERR_BACKEND_FAILURE, "fixture failure");
            }
            callbacks.put(method, callback);
            return HookResult.hooked(new HookHandle() {
                @Override public String targetDescription() { return method.toString(); }
                @Override public boolean unhook() {
                    unhooks.add(method);
                    if (brokenUnhooks && unhooks.size() % 2 == 0) throw new IllegalStateException("fixture failure");
                    return !brokenUnhooks;
                }
            });
        }
    }
}
