package dev.moduled.runtime;

import android.os.Build;
import dev.moduled.api.HookCallback;
import dev.moduled.api.HookHandle;
import dev.moduled.api.HookParam;
import dev.moduled.api.HookResult;
import java.lang.reflect.Constructor;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;
import top.canyie.pine.Pine;
import top.canyie.pine.PineConfig;
import top.canyie.pine.callback.MethodHook;

/**
 * Реальный Java/ART backend на RubPine.
 *
 * <p>Класс является только адаптером публичного контракта TModules. RubPine
 * собирается из исходников модуля {@code rubpine}, а native-библиотека загружается
 * под именем {@code libtmoduled-hook.so}, которое публикует патчер. Это важно,
 * потому что payload патчера не должен зависеть от имени библиотеки внешнего
 * поставщика.</p>
 *
 * <p>Backend намеренно не объявляет себя доступным до успешного вызова
 * {@link Pine#ensureInitialized()}. Поэтому отсутствующий ABI, неподходящая
 * версия Android или ошибка загрузки native-кода превращаются в явный отказ, а
 * не в фиктивно установленный hook.</p>
 */
public final class PineHookBackend implements HookBackend {

    public static final String NAME = "rubpine-0.1.0";
    public static final String LOADED_LIBRARY = "tmoduled-hook";

    private final Object initializationLock = new Object();
    private volatile boolean initialized;
    private volatile String failure;

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public boolean isAvailable() {
        return ensureAvailable();
    }

    @Override
    public String unavailabilityReason() {
        if (ensureAvailable()) {
            return "";
        }
        String reason = failure;
        return reason != null ? reason : "Pine not initialized";
    }

    @Override
    public HookResult hook(final Member target, final HookCallback callback) {
        if (target == null) {
            return HookResult.failed(HookResult.ERR_TARGET_NOT_FOUND,
                    "Target Member is null");
        }
        if (callback == null) {
            return HookResult.failed(HookResult.ERR_UNSUPPORTED_TARGET,
                    "Callback is null");
        }
        if (!isHookable(target)) {
            return HookResult.failed(HookResult.ERR_UNSUPPORTED_TARGET,
                    "Pine supports only non-abstract methods and constructors: " + target);
        }
        if (!ensureAvailable()) {
            return HookResult.failed(HookResult.ERR_BACKEND_UNAVAILABLE,
                    unavailabilityReason());
        }

        try {
            final MethodHook.Unhook unhook = Pine.hook(target, new MethodHook() {
                @Override
                public void beforeCall(Pine.CallFrame frame) throws Throwable {
                    HookParam param = newParam(frame);
                    Object[] originalArgs = frame.args;
                    try {
                        callback.before(param);
                    } catch (Throwable ignored) {
                        // Pine has the same failure policy: a broken callback must
                        // not break the host method. Do not leak partial changes.
                        frame.args = originalArgs;
                        return;
                    }
                    frame.args = param.args();
                    if (param.returnsImmediately()) {
                        applyImmediate(frame, param);
                    }
                }

                @Override
                public void afterCall(Pine.CallFrame frame) throws Throwable {
                    HookParam param = newParam(frame);
                    try {
                        callback.after(param);
                    } catch (Throwable ignored) {
                        // Keep Pine's current result/throwable when a module's
                        // after callback fails.
                        return;
                    }
                    frame.args = param.args();
                    if (param.throwable() != null) {
                        frame.setThrowable(param.throwable());
                    } else {
                        frame.setResult(param.result());
                    }
                }
            });
            if (unhook == null) {
                return HookResult.failed(HookResult.ERR_BACKEND_FAILURE,
                        "Pine returned a null handle");
            }
            return HookResult.hooked(new HookHandle() {
                private final AtomicBoolean active = new AtomicBoolean(true);

                @Override
                public String targetDescription() {
                    return target.toString();
                }

                @Override
                public boolean unhook() {
                    if (!active.compareAndSet(true, false)) {
                        return false;
                    }
                    try {
                        unhook.unhook();
                        return true;
                    } catch (Throwable ignored) {
                        return false;
                    }
                }
            });
        } catch (IllegalArgumentException e) {
            return HookResult.failed(HookResult.ERR_UNSUPPORTED_TARGET, e.toString());
        } catch (Throwable t) {
            return HookResult.failed(HookResult.ERR_BACKEND_FAILURE,
                    t.getClass().getName() + ": " + String.valueOf(t.getMessage()));
        }
    }

    @Override
    public Class<?> findClass(String className, ClassLoader classLoader) {
        if (className == null || className.isEmpty()) {
            return null;
        }
        try {
            return Class.forName(className, false,
                    classLoader != null ? classLoader : getClass().getClassLoader());
        } catch (ClassNotFoundException | LinkageError | RuntimeException ignored) {
            return null;
        }
    }

    private boolean ensureAvailable() {
        if (initialized) {
            return true;
        }
        synchronized (initializationLock) {
            if (initialized) {
                return true;
            }
            if (failure != null) {
                return false;
            }
            try {
                int sdk = Build.VERSION.SDK_INT;
                if (sdk < Build.VERSION_CODES.KITKAT) {
                    throw new UnsupportedOperationException(
                    "Pine requires API 19 or later; current API " + sdk);
                }
                if (!hasSupportedAbi()) {
                    throw new UnsupportedOperationException(
                    "RubPine payload contains only arm64-v8a and armeabi-v7a");
                }

                // Do not reject a newer Android release by its version alone or
                // disguise it as API 35: Pine selects ART layouts using this value.
                // Availability still requires successful native initialization.
                PineConfig.sdkLevel = sdk;
                PineConfig.debug = false;
                // Debug mode only changes Pine logging/checks. Runtime никогда не
                // полагается на него для доступности хука.
                PineConfig.debuggable = false;
                PineConfig.antiChecks = false;
                PineConfig.libLoader = new Pine.LibLoader() {
                    @Override
                    public void loadLib() {
                        try {
                            System.loadLibrary(LOADED_LIBRARY);
                        } catch (UnsatisfiedLinkError renamedLibraryMissing) {
                            // Полезно для demo-host и локальной проверки runtime,
                            // где AAR сохраняет исходное имя librubpine.so.
                            System.loadLibrary("rubpine");
                        }
                    }
                };
                Pine.ensureInitialized();
                initialized = true;
                return true;
            } catch (Throwable t) {
                failure = "Pine initialization failed on API " + Build.VERSION.SDK_INT
                        + ": " + t.getClass().getName() + ": " + String.valueOf(t.getMessage());
                return false;
            }
        }
    }

    private static boolean isHookable(Member member) {
        if (!(member instanceof Method) && !(member instanceof Constructor<?>)) {
            return false;
        }
        return !Modifier.isAbstract(member.getModifiers());
    }

    private static boolean hasSupportedAbi() {
        String[] abis = Build.SUPPORTED_ABIS;
        if (abis == null) {
            return false;
        }
        for (String abi : abis) {
            if ("arm64-v8a".equals(abi) || "armeabi-v7a".equals(abi)) {
                return true;
            }
        }
        return false;
    }

    private static HookParam newParam(Pine.CallFrame frame) {
        HookParam param = new HookParam(frame.thisObject, frame.args);
        if (frame.hasThrowable()) {
            param.setThrowable(frame.getThrowable());
        } else {
            param.setResult(frame.getResult());
        }
        param.clearImmediateReturn();
        return param;
    }

    private static void applyImmediate(Pine.CallFrame frame, HookParam param) {
        if (param.throwable() != null) {
            frame.setThrowable(param.throwable());
        } else {
            frame.setResult(param.result());
        }
    }
}
