package dev.moduled.runtime;

import static org.junit.Assert.*;

import android.os.Build;
import dev.moduled.api.HookCallback;
import dev.moduled.api.HookResult;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.util.ReflectionHelpers;
import top.canyie.pine.Pine;
import top.canyie.pine.PineConfig;

/** Tests the version/ABI gate with a simulated initializer, not native ART compatibility. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE, instrumentedPackages = "top.canyie.pine",
        shadows = PineHookBackendTest.ShadowPine.class)
public class PineHookBackendTest {
    @Before public void setUp() {
        ShadowPine.calls = 0;
        ShadowPine.sdk = 0;
        ShadowPine.error = null;
        ReflectionHelpers.setStaticField(Build.class, "SUPPORTED_ABIS", new String[]{"arm64-v8a"});
    }

    @Test public void android15Android16AndLaterReachNativeInitializationWithTheirRealSdk() {
        // The local Robolectric version runs API 28; only the gate's inputs are changed.
        // These assertions must not be reported as an Android 16 device test.
        for (int sdk : new int[]{35, 36, 37, 10000}) {
            ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", sdk);
            PineHookBackend backend = new PineHookBackend();
            int calls = ShadowPine.calls;
            assertTrue("API " + sdk + ": " + backend.unavailabilityReason(), backend.isAvailable());
            assertEquals(sdk, ShadowPine.sdk);
            assertEquals(calls + 1, ShadowPine.calls);
            assertTrue(backend.isAvailable());
            assertEquals("", backend.unavailabilityReason());
            assertEquals("Successful initialization is cached", calls + 1, ShadowPine.calls);
        }
    }

    @Test public void android16NativeFailureIsReportedAndNeverBecomesAvailable() throws Exception {
        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", 36);
        ShadowPine.error = new UnsatisfiedLinkError("missing native symbol");
        PineHookBackend backend = new PineHookBackend();

        assertFalse(backend.isAvailable());
        assertTrue(backend.unavailabilityReason().contains("API 36"));
        assertTrue(backend.unavailabilityReason().contains("missing native symbol"));
        HookResult result = backend.hook(PineHookBackendTest.class.getDeclaredMethod("probe"),
                new HookCallback() { });
        assertFalse(result.isSuccess());
        assertEquals(HookResult.ERR_BACKEND_UNAVAILABLE, result.errorCode());
        assertEquals(1, ShadowPine.calls);
    }

    @Test public void android16Arm32AlsoReachesNativeInitialization() {
        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", 36);
        ReflectionHelpers.setStaticField(Build.class, "SUPPORTED_ABIS", new String[]{"armeabi-v7a"});
        assertTrue(new PineHookBackend().isAvailable());
        assertEquals(36, ShadowPine.sdk);
        assertEquals(1, ShadowPine.calls);
    }

    @Test public void unsupportedAbiIsStillRejectedBeforeNativeInitialization() {
        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", 36);
        ReflectionHelpers.setStaticField(Build.class, "SUPPORTED_ABIS", new String[]{"x86_64"});
        PineHookBackend backend = new PineHookBackend();
        assertFalse(backend.isAvailable());
        assertTrue(backend.unavailabilityReason().contains("arm64-v8a and armeabi-v7a"));
        assertEquals(0, ShadowPine.calls);
    }

    @Test public void belowMinimumSdkIsStillRejectedBeforeNativeInitialization() {
        ReflectionHelpers.setStaticField(Build.VERSION.class, "SDK_INT", 18);
        PineHookBackend backend = new PineHookBackend();
        assertFalse(backend.isAvailable());
        assertTrue(backend.unavailabilityReason().contains("API 19 or later"));
        assertEquals(0, ShadowPine.calls);
    }

    private static int probe() { return 1; }

    @Implements(value = Pine.class, isInAndroidSdk = false)
    public static class ShadowPine {
        static int calls;
        static int sdk;
        static Error error;

        @Implementation protected static void ensureInitialized() {
            calls++;
            sdk = PineConfig.sdkLevel;
            if (error != null) throw error;
        }
    }
}
