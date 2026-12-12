package dev.moduled.manager.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import dev.moduled.manager.repo.OfficialRepository;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** §13.2: источники, кеш с датой обновления, изолированные ошибки источника. */
public class RepositoryStoreTest {

    private static final String CATALOG = "{\"schemaVersion\":1,\"name\":\"Каталог\","
            + "\"modules\":[{\"id\":\"org.author.example\",\"name\":\"Пример\","
            + "\"description\":\"описание\",\"manifestUrl\":\"https://author.example/m.json\"}]}";

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private RepositoryStore repositories;

    @Before
    public void setUp() throws IOException {
        repositories = new RepositoryStore(tmp.newFolder("repository"));
    }

    @Test
    public void seedsOfficialSourceAlongsideCustomSourcesOnlyOnce() throws IOException {
        SettingsStore settings = new SettingsStore(tmp.newFile("settings"));
        assertTrue(repositories.addSource("https://custom.example/catalog.json", "Custom").isOk());
        assertTrue(repositories.initializeOfficialSource(settings).isOk());
        assertEquals(OfficialRepository.CATALOG_URL, repositories.sources().get(0).url);
        assertEquals(2, repositories.sources().size());
        assertTrue(repositories.removeSource(OfficialRepository.CATALOG_URL).isOk());
        assertTrue(repositories.initializeOfficialSource(settings).isOk());
        assertEquals(1, repositories.sources().size()); // Do not resurrect user-deleted sources.
    }

    @Test
    public void migratesOldDefaultWithoutEnablingItOrChangingCustomSources() throws IOException {
        SettingsStore settings = new SettingsStore(tmp.newFile("settings"));
        settings.setBoolean("catalogDefaultSourceSeeded", true);
        repositories.addSource(OfficialRepository.LEGACY_CATALOG_URL, "Old");
        repositories.setEnabled(OfficialRepository.LEGACY_CATALOG_URL, false);
        repositories.addSource("https://custom.example/catalog.json", "Custom");
        repositories.setEnabled("https://custom.example/catalog.json", false);
        assertTrue(repositories.initializeOfficialSource(settings).isOk());
        List<RepositoryStore.Source> sources = new RepositoryStore(repositories.directoryForTest()).sources();
        assertEquals(2, sources.size());
        assertEquals(OfficialRepository.CATALOG_URL, sources.get(0).url);
        assertFalse(sources.get(0).enabled);
        assertEquals("Custom", sources.get(1).name);
        assertFalse(sources.get(1).enabled);
    }

    @Test
    public void migrationRespectsPreviouslyRemovedDefault() throws IOException {
        SettingsStore settings = new SettingsStore(tmp.newFile("settings"));
        settings.setBoolean("catalogDefaultSourceSeeded", true);
        repositories.addSource("https://custom.example/catalog.json", "Custom");
        assertTrue(repositories.initializeOfficialSource(settings).isOk());
        assertEquals(1, repositories.sources().size());
        assertEquals("https://custom.example/catalog.json", repositories.sources().get(0).url);
    }

    @Test
    public void migrationDoesNotDuplicateCurrentSourceOrCarryLegacyCache() throws IOException {
        SettingsStore settings = new SettingsStore(tmp.newFile("settings"));
        repositories.addSource(OfficialRepository.CATALOG_URL, "My official source");
        repositories.setEnabled(OfficialRepository.CATALOG_URL, false);
        repositories.addSource(OfficialRepository.LEGACY_CATALOG_URL, "Old");
        repositories.cacheCatalog(OfficialRepository.LEGACY_CATALOG_URL, CATALOG.getBytes(StandardCharsets.UTF_8));
        assertTrue(repositories.initializeOfficialSource(settings).isOk());
        assertEquals(1, repositories.sources().size());
        assertEquals("My official source", repositories.sources().get(0).name);
        assertFalse(repositories.sources().get(0).enabled);
        assertFalse(repositories.cachedCatalog(OfficialRepository.LEGACY_CATALOG_URL).isOk());
        assertFalse(repositories.cachedCatalog(OfficialRepository.CATALOG_URL).isOk());
    }

    @Test
    public void addsAndRemovesHttpsSources() {
        assertTrue(repositories.addSource("https://catalog.example/index.json", "Основной").isOk());
        assertEquals(1, repositories.sources().size());
        assertEquals("Основной", repositories.sources().get(0).name);

        assertEquals("REPOSITORY_DUPLICATE",
                repositories.addSource("https://catalog.example/index.json", "Дубль").errorCode());
        assertEquals("URL_NOT_HTTPS",
                repositories.addSource("http://catalog.example/index.json", "HTTP").errorCode());
        assertEquals("URL_NOT_ALLOWED",
                repositories.addSource("https://localhost/index.json", "Локальный").errorCode());

        assertTrue(repositories.removeSource("https://catalog.example/index.json").isOk());
        assertTrue(repositories.sources().isEmpty());
        assertEquals("REPOSITORY_NOT_FOUND",
                repositories.removeSource("https://catalog.example/index.json").errorCode());
    }

    @Test
    public void cachesValidCatalogWithTimestamp() {
        String url = "https://catalog.example/index.json";
        assertTrue(repositories.addSource(url, null).isOk());
        assertEquals("catalog.example", repositories.sources().get(0).name);

        assertTrue(repositories.cacheCatalog(url, CATALOG.getBytes(StandardCharsets.UTF_8)).isOk());
        RepositoryStore.CachedCatalog cached = repositories.cachedCatalog(url).value();
        assertEquals("Каталог", cached.index.name);
        assertTrue(cached.updatedMs > 0);
        assertTrue(cached.ageMs(System.currentTimeMillis()) < 60_000);
    }

    /** Невалидный каталог не затирает последний валидный кеш. */
    @Test
    public void invalidCatalogDoesNotDestroyCache() {
        String url = "https://catalog.example/index.json";
        assertTrue(repositories.addSource(url, "Основной").isOk());
        assertTrue(repositories.cacheCatalog(url, CATALOG.getBytes(StandardCharsets.UTF_8)).isOk());

        assertEquals("CATALOG_BAD_JSON",
                repositories.cacheCatalog(url, "{oops".getBytes(StandardCharsets.UTF_8)).errorCode());
        assertTrue("Кеш обязан остаться валидным", repositories.cachedCatalog(url).isOk());
        assertEquals("Каталог", repositories.cachedCatalog(url).value().index.name);
    }

    @Test
    public void errorOfOneSourceDoesNotAffectOthers() {
        String first = "https://one.example/index.json";
        String second = "https://two.example/index.json";
        assertTrue(repositories.addSource(first, "Первый").isOk());
        assertTrue(repositories.addSource(second, "Второй").isOk());
        assertTrue(repositories.cacheCatalog(second, CATALOG.getBytes(StandardCharsets.UTF_8)).isOk());

        assertTrue(repositories.recordError(first, "timeout").isOk());
        List<RepositoryStore.Source> sources = repositories.sources();
        assertEquals("timeout", sources.get(0).lastError);
        assertEquals("", sources.get(1).lastError);
        assertTrue(repositories.cachedCatalog(second).isOk());
        assertEquals("CATALOG_NO_CACHE", repositories.cachedCatalog(first).errorCode());
    }

    @Test
    public void sourcesSurviveReload() {
        String url = "https://catalog.example/index.json";
        assertTrue(repositories.addSource(url, "Основной").isOk());
        assertTrue(repositories.setEnabled(url, false).isOk());
        assertTrue(repositories.cacheCatalog(url, CATALOG.getBytes(StandardCharsets.UTF_8)).isOk());

        RepositoryStore reloaded = new RepositoryStore(repositories.directoryForTest());
        assertEquals(1, reloaded.sources().size());
        assertFalse(reloaded.sources().get(0).enabled);
        assertTrue(reloaded.cachedCatalog(url).isOk());
    }

    @Test
    public void separateInstancesDoNotLoseEachOthersUpdates() throws IOException {
        File directory = tmp.newFolder("shared-repository");
        RepositoryStore first = new RepositoryStore(directory);
        RepositoryStore second = new RepositoryStore(directory);

        assertTrue(first.addSource("https://one.example/catalog.json", "One").isOk());
        // second still holds the empty snapshot it loaded before the first write.
        assertTrue(second.addSource("https://two.example/catalog.json", "Two").isOk());

        List<RepositoryStore.Source> reloaded = new RepositoryStore(directory).sources();
        assertEquals(2, reloaded.size());
        assertEquals("https://one.example/catalog.json", reloaded.get(0).url);
        assertEquals("https://two.example/catalog.json", reloaded.get(1).url);
    }

    @Test
    public void oversizedCatalogIsRejected() {
        String url = "https://catalog.example/index.json";
        assertTrue(repositories.addSource(url, "Основной").isOk());
        byte[] huge = new byte[3 * 1024 * 1024];
        java.util.Arrays.fill(huge, (byte) 'a');
        assertEquals("CATALOG_TOO_LARGE", repositories.cacheCatalog(url, huge).errorCode());
        assertEquals("CATALOG_EMPTY", repositories.cacheCatalog(url, new byte[0]).errorCode());
    }
}
