package dev.moduled.region;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import dev.moduled.api.ConfigSnapshot;
import dev.moduled.api.HostInfo;
import dev.moduled.api.ModuleContext;
import dev.moduled.api.RestartResult;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.Test;

/** Module lifecycle tests built from API proxies and the telephony Java fixtures. */
public class RegionModuleTest {

    private static final String TIKTOK_PACKAGE = "com.zhiliaoapp.musically";

    @Test
    public void emptyInvalidAndDisabledConfigsDoNotApply() {
        Locale previous = Locale.getDefault();
        try {
            Locale initial = Locale.CANADA_FRENCH;
            Locale.setDefault(initial);
            List<String> configs = List.of("", "region=not-a-country\n", "enabled=false\n");
            for (String config : configs) {
                RegionHooksTest.RecordingHookApi hooks = new RegionHooksTest.RecordingHookApi();
                RegionModule module = new RegionModule();
                module.onLoad(context(TIKTOK_PACKAGE, true, config, hooks,
                        new RegionHooksTest.RecordingLogger()));

                assertFalse("No action for config: " + config, module.isApplied());
                assertTrue("No hooks for config: " + config, hooks.callbacks.isEmpty());
                assertEquals(initial, Locale.getDefault());
            }
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void regionAloneDoesNotChangeProcessLocale() {
        Locale previous = Locale.getDefault();
        try {
            Locale initial = Locale.CANADA_FRENCH;
            Locale.setDefault(initial);
            RegionHooksTest.RecordingHookApi hooks = new RegionHooksTest.RecordingHookApi();
            RegionModule module = new RegionModule();

            module.onLoad(context(TIKTOK_PACKAGE, true,
                    "region=US\nfakeSim=false\n", hooks,
                    new RegionHooksTest.RecordingLogger()));

            assertEquals(initial, Locale.getDefault());
            assertTrue("Telephony hooks can still apply the region", module.isApplied());
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void explicitLanguageSetsLocaleAndUnloadRestoresIt() {
        Locale previous = Locale.getDefault();
        try {
            Locale initial = Locale.CANADA_FRENCH;
            Locale.setDefault(initial);
            RegionHooksTest.RecordingHookApi hooks = new RegionHooksTest.RecordingHookApi();
            hooks.available = false;
            RegionModule module = new RegionModule();

            module.onLoad(context(TIKTOK_PACKAGE, true,
                    "language=en\nregion=US\n", hooks,
                    new RegionHooksTest.RecordingLogger()));

            assertEquals(Locale.US, Locale.getDefault());
            assertTrue(module.isApplied());
            module.onUnload();
            assertEquals(initial, Locale.getDefault());
            assertFalse(module.isApplied());
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void unloadDoesNotOverwriteLocaleChangedByAnotherModule() {
        Locale previous = Locale.getDefault();
        try {
            Locale initial = Locale.CANADA_FRENCH;
            Locale changedByOtherModule = Locale.JAPAN;
            Locale.setDefault(initial);
            RegionHooksTest.RecordingHookApi hooks = new RegionHooksTest.RecordingHookApi();
            hooks.available = false;
            RegionModule module = new RegionModule();
            module.onLoad(context(TIKTOK_PACKAGE, true,
                    "language=en\nregion=US\n", hooks,
                    new RegionHooksTest.RecordingLogger()));

            Locale.setDefault(changedByOtherModule);
            module.onUnload();

            assertEquals(changedByOtherModule, Locale.getDefault());
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void unverifiedAdapterStillAppliesConfig() {
        // Работоспособность модуля не зависит от версии TikTok: даже при
        // неподтверждённом адаптере конфиг применяется, а хуки устанавливаются.
        Locale previous = Locale.getDefault();
        try {
            Locale initial = Locale.CANADA_FRENCH;
            Locale.setDefault(initial);
            RegionHooksTest.RecordingHookApi hooks = new RegionHooksTest.RecordingHookApi();
            RegionModule module = new RegionModule();

            module.onLoad(context(TIKTOK_PACKAGE, false,
                    "language=en\nregion=US\n", hooks,
                    new RegionHooksTest.RecordingLogger()));

            assertFalse("The unverified adapter flag must not block hooks",
                    hooks.callbacks.isEmpty());
            assertTrue(module.isApplied());
            assertEquals(Locale.US, Locale.getDefault());
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void unavailableBackendDoesNotTurnRegionIntoLocaleOrAppliedState() {
        Locale previous = Locale.getDefault();
        try {
            Locale initial = Locale.CANADA_FRENCH;
            Locale.setDefault(initial);
            RegionHooksTest.RecordingHookApi hooks = new RegionHooksTest.RecordingHookApi();
            hooks.available = false;
            RegionModule module = new RegionModule();

            module.onLoad(context(TIKTOK_PACKAGE, true,
                    "region=US\nfakeSim=false\n", hooks,
                    new RegionHooksTest.RecordingLogger()));

            assertEquals(initial, Locale.getDefault());
            assertFalse(module.isApplied());
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    public void unloadAttemptsEveryHandleAfterFalseAndThrowingUnhook() {
        RegionHooksTest.RecordingHookApi hooks = new RegionHooksTest.RecordingHookApi();
        hooks.falseUnhookMethods.add("getNetworkCountryIso");
        hooks.throwingUnhookMethods.add("getSimCountryIso");
        RegionModule module = new RegionModule();

        module.onLoad(context(TIKTOK_PACKAGE, true,
                "simCountry=GB\nfakeSim=false\n", hooks,
                new RegionHooksTest.RecordingLogger()));
        assertTrue("The setup should install multiple independently removable hooks",
                hooks.handles.size() >= 2);

        module.onUnload();

        assertEquals("Unload should attempt every installed handle",
                hooks.handles.size(), hooks.unhookedTargets.size());
        assertTrue(hooks.unhookedTargets.contains("getNetworkCountryIso"));
        assertTrue(hooks.unhookedTargets.contains("getSimCountryIso"));
        assertFalse(module.isApplied());
    }

    private static ModuleContext context(String packageName, boolean adapterSupported,
                                         String configText,
                                         RegionHooksTest.RecordingHookApi hooks,
                                         RegionHooksTest.RecordingLogger logger) {
        HostInfo host = new HostInfo() {
            @Override
            public String packageName() {
                return packageName;
            }

            @Override
            public String versionName() {
                return "1.0-test";
            }

            @Override
            public long versionCode() {
                return 1;
            }

            @Override
            public String adapterName() {
                return "region-test-adapter";
            }

            @Override
            public String adapterVersion() {
                return "1";
            }

            @Override
            public boolean adapterSupported() {
                return adapterSupported;
            }

            @Override
            public String[] primaryAbis() {
                return new String[0];
            }
        };
        ConfigSnapshot snapshot = new TextSnapshot(configText);
        return (ModuleContext) Proxy.newProxyInstance(
                ModuleContext.class.getClassLoader(), new Class<?>[]{ModuleContext.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "hostContext":
                            return null;
                        case "hostClassLoader":
                        case "moduleClassLoader":
                            return RegionModuleTest.class.getClassLoader();
                        case "moduleId":
                            return "dev.moduled.region";
                        case "moduleVersion":
                            return "1.0.0-test";
                        case "moduleVersionCode":
                            return 1L;
                        case "apiVersion":
                            return ModuleContext.API_VERSION;
                        case "runtimeVersion":
                            return "test-runtime";
                        case "processName":
                            return packageName;
                        case "isMainProcess":
                            return true;
                        case "dataDirectory":
                            return new File(System.getProperty("java.io.tmpdir"),
                                    "region-module-test");
                        case "config":
                            return snapshot;
                        case "log":
                            return logger;
                        case "hooks":
                            return hooks;
                        case "host":
                            return host;
                        case "requestRestart":
                            return RestartResult.of(RestartResult.Status.UNAVAILABLE, "test");
                        case "toString":
                            return "RegionModuleTestContext{" + packageName + '}';
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return proxy == args[0];
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }

    private static final class TextSnapshot implements ConfigSnapshot {
        private final byte[] bytes;

        TextSnapshot(String text) {
            bytes = text.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }

        @Override
        public String text() {
            return new String(bytes, StandardCharsets.UTF_8);
        }

        @Override
        public String sha256() {
            return "test-config-hash";
        }

        @Override
        public long generation() {
            return 1;
        }

        @Override
        public boolean isEmpty() {
            return bytes.length == 0;
        }
    }
}
