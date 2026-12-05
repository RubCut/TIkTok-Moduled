package dev.moduled.manager.repo;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Транспорт для каталога (ТЗ §13.2). Интерфейс позволяет проверять поведение
 * клиента JVM-тестами: таймауты, подмену архива, отказ источника, лимиты.
 */
public interface HttpFetcher {

    /** Exact size from an HTTPS HEAD response; unknown sizes are never guessed from HTML. */
    default long contentLength(String url, int timeoutMs, int maxRedirects,
                               AtomicBoolean cancel) throws IOException {
        throw new IOException("The transport cannot determine the update APK size");
    }

    /** Called on the download thread with the actual streamed byte count. */
    interface ProgressListener {
        void onProgress(long bytesRead);
    }

    /**
     * Скачивает ресурс целиком в память с ограничением размера.
     *
     * @param url           HTTPS-адрес
     * @param maxBytes      жёсткий лимит байтов
     * @param timeoutMs     таймаут соединения и чтения
     * @param maxRedirects  лимит перенаправлений, каждое перепроверяется политикой URL
     * @param cancel        флаг отмены пользователем
     */
    byte[] fetch(String url, long maxBytes, int timeoutMs, int maxRedirects, boolean[] cancel)
            throws IOException;

    /**
     * Atomic-token overload for callers that cancel from another thread.
     * Implementations should override this to observe cancellation while fetching. The default
     * keeps existing implementations source-compatible and checks cancellation around the
     * legacy call; it cannot interrupt that implementation while it is in progress.
     */
    default byte[] fetch(String url, long maxBytes, int timeoutMs, int maxRedirects,
                         AtomicBoolean cancel) throws IOException {
        if (cancel != null && cancel.get()) {
            throw new IOException("Download cancelled");
        }
        byte[] data = fetch(url, maxBytes, timeoutMs, maxRedirects, new boolean[1]);
        if (cancel != null && cancel.get()) {
            throw new IOException("Download cancelled");
        }
        return data;
    }

    /**
     * Скачивает ресурс во временный файл (для архивов модулей): лимит
     * контролируется по потоку, а не по заявленному Content-Length.
     *
     * @return число записанных байтов
     */
    long fetchToFile(String url, java.io.File target, long maxBytes, int timeoutMs,
                     int maxRedirects, boolean[] cancel) throws IOException;

    /**
     * Atomic-token overload for callers that cancel from another thread. Existing
     * implementations inherit a source-compatible fallback; override it for in-flight checks.
     */
    default long fetchToFile(String url, java.io.File target, long maxBytes, int timeoutMs,
                             int maxRedirects, AtomicBoolean cancel) throws IOException {
        if (cancel != null && cancel.get()) {
            throw new IOException("Download cancelled");
        }
        long written = fetchToFile(url, target, maxBytes, timeoutMs, maxRedirects,
                new boolean[1]);
        if (cancel != null && cancel.get()) {
            //noinspection ResultOfMethodCallIgnored
            target.delete();
            throw new IOException("Download cancelled");
        }
        return written;
    }

    default long fetchToFile(String url, java.io.File target, long maxBytes, int timeoutMs,
                             int maxRedirects, AtomicBoolean cancel,
                             ProgressListener progress) throws IOException {
        long written = fetchToFile(url, target, maxBytes, timeoutMs, maxRedirects, cancel);
        if (progress != null) progress.onProgress(written);
        return written;
    }
}
