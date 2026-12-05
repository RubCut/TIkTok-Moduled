package dev.moduled.runtime;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.Build;
import android.os.Bundle;
import android.system.Os;
import android.system.OsConstants;
import dev.moduled.api.HookCallback;
import dev.moduled.api.HookParam;
import dev.moduled.api.HookResult;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;
import top.canyie.pine.Pine;
import top.canyie.pine.PineConfig;

/** Real ART/JNI acceptance. No Robolectric or system hidden-API policy overrides. */
public final class RubPineInstrumentation extends Instrumentation {
    private Bundle arguments;
    private final PineHookBackend backend = new PineHookBackend();

    @Override public void onCreate(Bundle arguments) {
        this.arguments = arguments == null ? new Bundle() : arguments;
        super.onCreate(arguments);
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            int minimum = Integer.parseInt(arguments.getString("minApi", "36"));
            long pageSize = Os.sysconf(OsConstants._SC_PAGESIZE);
            emit("DEVICE API=" + Build.VERSION.SDK_INT + " ABIs="
                    + Arrays.toString(Build.SUPPORTED_ABIS) + " pageSize=" + pageSize
                    + " targetSdk=" + getTargetContext().getApplicationInfo().targetSdkVersion
                    + " fingerprint=" + Build.FINGERPRINT);
            check(Build.VERSION.SDK_INT >= minimum, "Device is older than API " + minimum);
            String requiredPageSize = arguments.getString("pageSize");
            if (requiredPageSize != null) {
                check(pageSize == Long.parseLong(requiredPageSize), "Wrong memory page size");
            }
            check(getTargetContext().getApplicationInfo().targetSdkVersion >= 36,
                    "Test APK must use Android 16 target SDK restrictions");
            try {
                Class.forName("dalvik.system.VMRuntime")
                        .getDeclaredMethod("setHiddenApiExemptions", String[].class);
                emit("BASELINE hidden API exemption method was already visible");
            } catch (NoSuchMethodException expected) {
                emit("BASELINE hidden API exemption method is restricted");
            }
            check(backend.isAvailable(), backend.unavailabilityReason());
            check(PineConfig.sdkLevel == Build.VERSION.SDK_INT, "SDK was spoofed");
            emit("PASS native initialization " + backend.name() + " actual API=" + PineConfig.sdkLevel);
            hiddenApi();
            argumentsAndResult();
            earlyReturn();
            exceptionReplacement();
            constructor();
            mixedArguments();
            frameworkHook();
            result.putString("stream", "PASS RubPine real ART acceptance\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable failure) {
            emit("FAIL: " + android.util.Log.getStackTraceString(failure));
            result.putString("stream", "FAIL: " + failure + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private void hiddenApi() throws Exception {
        // Restricted for ordinary target-36 applications unless the bypass works.
        Class<?> vm = Class.forName("dalvik.system.VMRuntime");
        Method runtime = vm.getDeclaredMethod("getRuntime");
        runtime.setAccessible(true);
        check(runtime.invoke(null) != null, "VMRuntime instance unavailable");
        vm.getDeclaredMethod("setHiddenApiExemptions", String[].class);
        emit("PASS hidden API reflection");
    }

    private void argumentsAndResult() throws Exception {
        Probe receiver = new Probe(1);
        Method method = Probe.class.getDeclaredMethod("calculate", int.class);
        int[] calls = new int[2];
        check((Integer) method.invoke(receiver, 10) == 11, "Original result");
        HookResult hook = installed(backend.hook(method, new HookCallback() {
            @Override public void before(HookParam param) {
                if (param.thisObject() == receiver) calls[0]++;
                param.setArg(0, ((Integer) param.arg(0)) + 1);
            }
            @Override public void after(HookParam param) {
                calls[1]++;
                param.setResult(((Integer) param.result()) + 100);
            }
        }));
        try {
            check((Integer) method.invoke(receiver, 10) == 112, "Argument/result hook");
            check(calls[0] == 1 && calls[1] == 1, "Callback count/receiver");
            check((Integer) Pine.invokeOriginalMethod(method, receiver, 10) == 11,
                    "Explicit original invocation");
        } finally {
            check(hook.handle().unhook(), "Unhook");
        }
        check((Integer) method.invoke(receiver, 10) == 11, "Original restored after unhook");
        check(calls[0] == 1 && calls[1] == 1, "Callbacks after unhook");
        emit("PASS argument/result callbacks, invokeOriginal and unhook");
    }

    private void earlyReturn() throws Exception {
        Probe receiver = new Probe(1);
        Method method = Probe.class.getDeclaredMethod("calculate", int.class);
        HookResult hook = installed(backend.hook(method, new HookCallback() {
            @Override public void before(HookParam param) { param.setResult(77); }
        }));
        try {
            check((Integer) method.invoke(receiver, 10) == 77, "Early result");
            check(receiver.originalCalls == 0, "Original ran during early return");
        } finally {
            check(hook.handle().unhook(), "Unhook early result");
        }
        emit("PASS early result skips original");
    }

    private void exceptionReplacement() throws Exception {
        Method method = Probe.class.getDeclaredMethod("fail");
        boolean[] observed = new boolean[1];
        HookResult hook = installed(backend.hook(method, new HookCallback() {
            @Override public void after(HookParam param) {
                observed[0] = param.throwable() instanceof IllegalStateException;
                param.setResult("recovered");
            }
        }));
        try {
            check("recovered".equals(method.invoke(null)), "Exception result replacement");
            check(observed[0], "Original exception not observed");
        } finally {
            check(hook.handle().unhook(), "Unhook exception");
        }
        emit("PASS original exception and recovery");
    }

    private void constructor() throws Exception {
        Constructor<Probe> constructor = Probe.class.getDeclaredConstructor(int.class);
        HookResult hook = installed(backend.hook(constructor, new HookCallback() {
            @Override public void before(HookParam param) { param.setArg(0, 9); }
        }));
        try {
            check(constructor.newInstance(1).offset == 9, "Constructor argument");
        } finally {
            check(hook.handle().unhook(), "Unhook constructor");
        }
        emit("PASS constructor hook");
    }

    private void mixedArguments() throws Exception {
        Method method = Probe.class.getDeclaredMethod("mixed", long.class, double.class,
                String.class, int.class, int.class, int.class, int.class, int.class, int.class);
        HookResult hook = installed(backend.hook(method, new HookCallback() {
            @Override public void before(HookParam param) {
                param.setArg(0, 40L);
                param.setArg(1, 2.5d);
                param.setArg(2, "rubpine");
                param.setArg(8, 99);
            }
        }));
        try {
            check("40:2.5:rubpine:1:2:3:4:5:99".equals(
                    method.invoke(null, 1L, 1d, "original", 1, 2, 3, 4, 5, 6)),
                    "Mixed register/stack arguments");
        } finally {
            check(hook.handle().unhook(), "Unhook mixed arguments");
        }
        emit("PASS wide/reference arguments and stack overflow arguments");
    }

    private void frameworkHook() throws Exception {
        Method method = android.telephony.TelephonyManager.class.getDeclaredMethod("getNetworkCountryIso");
        Object receiver = getTargetContext().getSystemService(android.content.Context.TELEPHONY_SERVICE);
        HookResult hook = installed(backend.hook(method, new HookCallback() {
            @Override public void before(HookParam param) { param.setResult("rp"); }
        }));
        try {
            check("rp".equals(method.invoke(receiver)), "Boot class method result");
        } finally {
            check(hook.handle().unhook(), "Unhook boot class method");
        }
        emit("PASS actual telephony framework hook used by region module");
    }

    private static HookResult installed(HookResult hook) {
        check(hook.isSuccess(), "Hook installation failed: " + hook.message());
        return hook;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private void emit(String message) {
        Bundle status = new Bundle();
        status.putString("stream", message + "\n");
        sendStatus(0, status);
    }

    public static final class Probe {
        int offset;
        int originalCalls;
        public Probe(int offset) { this.offset = offset; }
        public int calculate(int value) { originalCalls++; return value + offset; }
        public static String fail() { throw new IllegalStateException("original"); }
        public static String mixed(long wide, double decimal, String reference,
                int a, int b, int c, int d, int e, int f) {
            return wide + ":" + decimal + ":" + reference + ":" + a + ":" + b + ":" + c
                    + ":" + d + ":" + e + ":" + f;
        }
    }
}
