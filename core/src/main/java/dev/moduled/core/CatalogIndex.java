package dev.moduled.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Индекс статического каталога (ТЗ §13.1).
 *
 * <pre>
 * {"schemaVersion":1,"name":"...","modules":[
 *   {"id":"org.author.example","name":"...","description":"...",
 *    "manifestUrl":"https://author.example/module.json"}]}
 * </pre>
 *
 * <p>TModules читает машинные метаданные, а не HTML: веб-каталог — только
 * браузерное представление того же JSON.</p>
 */
public final class CatalogIndex {

    public static final int SCHEMA_VERSION = 1;

    public final String name;
    public final List<Entry> modules;
    public final List<Category> categories;
    private final byte[] validatedJson;

    public CatalogIndex(String name, List<Entry> modules) {
        this(name, modules, Collections.emptyList(), null);
    }

    private CatalogIndex(String name, List<Entry> modules, List<Category> categories, byte[] json) {
        this.name = name;
        this.modules = Collections.unmodifiableList(new ArrayList<>(modules));
        this.categories = Collections.unmodifiableList(new ArrayList<>(categories));
        this.validatedJson = json == null ? null : json.clone();
    }

    public static final class Category {
        public final String id;
        public final String label;
        public final String description;
        public final List<String> aliases;

        private Category(Map<String, Object> map) {
            id = text(map, "id");
            label = text(map, "label");
            description = text(map, "description");
            aliases = strings(map.get("aliases"));
        }
    }

    public static final class Entry {
        public final String id;
        public final String name;
        public final String description;
        public final String manifestUrl;
        public final String summary;
        public final String type;
        public final List<String> tags;
        public final String authorName;
        public final String updatedAt;
        public final String status;
        public final String version;
        public final long versionCode;
        public final String sourceUrl;
        public final String testingAndLimitations;

        public Entry(String id, String name, String description, String manifestUrl) {
            this(id, name, description, manifestUrl, Collections.emptyMap());
        }

        private Entry(String id, String name, String description, String manifestUrl,
                      Map<String, Object> metadata) {
            this.id = id;
            this.name = name;
            this.description = description;
            this.manifestUrl = manifestUrl;
            summary = text(metadata, "summary");
            type = text(metadata, "type");
            tags = strings(metadata.get("tags"));
            Object author = metadata.get("author");
            String nestedName = author instanceof Map ? text((Map<?, ?>) author, "name") : "";
            authorName = nestedName.isEmpty() ? text(metadata, "authorName") : nestedName;
            updatedAt = text(metadata, "updatedAt");
            status = text(metadata, "status").isEmpty() ? "listed" : text(metadata, "status");
            version = text(metadata, "version");
            versionCode = metadata.get("versionCode") instanceof Long ? (Long) metadata.get("versionCode") : 0L;
            String source = text(metadata, "repository");
            sourceUrl = source.isEmpty() ? text(metadata, "sourceUrl") : source;
            testingAndLimitations = text(metadata, "testingAndLimitations");
        }
    }

    public static Result<CatalogIndex> validate(byte[] indexBytes) {
        if (indexBytes == null || indexBytes.length == 0) {
            return Result.fail("CATALOG_EMPTY", "Catalog index is empty");
        }
        if (indexBytes.length > Limits.MAX_CATALOG_BYTES) {
            return Result.fail("CATALOG_TOO_LARGE",
                    "Catalog index exceeds " + Limits.MAX_CATALOG_BYTES + " bytes");
        }
        Object parsed;
        try {
            parsed = JsonParser.parse(ManifestValidator.StrictUtf8.decode(indexBytes));
        } catch (IllegalArgumentException e) {
            return Result.fail("CATALOG_NOT_UTF8", "Catalog index is not valid UTF-8");
        } catch (JsonParser.JsonException e) {
            return Result.fail("CATALOG_BAD_JSON", "Catalog index is not valid JSON: " + e.getMessage());
        }
        if (!(parsed instanceof Map)) {
            return Result.fail("CATALOG_NOT_OBJECT", "Catalog index must be a JSON object");
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> map = (Map<String, Object>) parsed;
        for (String key : map.keySet()) {
            switch (key) {
                case "schemaVersion":
                case "name":
                case "modules":
                case "updatedAt":
                case "generatedAt":
                case "catalogUrl":
                case "repositoryUrl":
                case "websiteUrl":
                case "categories":
                    break;
                default:
                    return Result.fail("CATALOG_UNKNOWN_FIELD", "Unknown catalog field: " + key);
            }
        }
        Object schema = map.get("schemaVersion");
        if (!(schema instanceof Long) || ((Long) schema) != SCHEMA_VERSION) {
            return Result.fail("CATALOG_UNSUPPORTED_SCHEMA",
                    "Catalog schemaVersion " + schema + " is not supported (expected "
                            + SCHEMA_VERSION + ')');
        }
        Object name = map.get("name");
        if (!(name instanceof String) || ((String) name).isEmpty()) {
            return Result.fail("CATALOG_BAD_NAME", "Catalog 'name' must be a non-empty string");
        }
        Object modulesObj = map.get("modules");
        if (!(modulesObj instanceof List)) {
            return Result.fail("CATALOG_BAD_MODULES", "Catalog 'modules' must be an array");
        }
        List<Entry> entries = new ArrayList<>();
        List<Category> categories = new ArrayList<>();
        if (map.containsKey("categories")) {
            if (!(map.get("categories") instanceof List)) {
                return Result.fail("CATALOG_BAD_METADATA", "Catalog categories must be an array");
            }
            java.util.Set<String> categoryIds = new java.util.HashSet<>();
            for (Object value : (List<?>) map.get("categories")) {
                if (!(value instanceof Map)) return Result.fail("CATALOG_BAD_METADATA", "Invalid category");
                @SuppressWarnings("unchecked") Map<String, Object> category = (Map<String, Object>) value;
                if (text(category, "id").isEmpty() || text(category, "label").isEmpty()
                        || !categoryIds.add(text(category, "id")) || !stringArray(category, "aliases")) {
                    return Result.fail("CATALOG_BAD_METADATA", "Invalid category metadata");
                }
                categories.add(new Category(category));
            }
        }
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Object item : (List<?>) modulesObj) {
            if (!(item instanceof Map)) {
                return Result.fail("CATALOG_BAD_MODULES", "Catalog entry must be an object");
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> entry = (Map<String, Object>) item;
            for (String key : entry.keySet()) {
                switch (key) {
                    case "id":
                    case "name":
                    case "description":
                    case "manifestUrl":
                    case "summary":
                    case "type":
                    case "tags":
                    case "author":
                    case "authorName":
                    case "authorUrl":
                    case "updatedAt":
                    case "status":
                    case "version":
                    case "versionCode":
                    case "apiVersion":
                    case "entrypoint":
                    case "targetPackages":
                    case "downloadUrl":
                    case "archiveSha256":
                    case "repository":
                    case "sourceUrl":
                    case "compatibility":
                    case "license":
                    case "testingAndLimitations":
                        break;
                    default:
                        return Result.fail("CATALOG_UNKNOWN_FIELD",
                                "Unknown catalog entry field: " + key);
                }
            }
            Object id = entry.get("id");
            if (!(id instanceof String) || !ModuleId.isValid((String) id)) {
                return Result.fail("CATALOG_BAD_ID", "Invalid module id in catalog: " + id);
            }
            if (!seen.add((String) id)) {
                // §13.2: повторный ID из разных источников требует выбора источника.
                return Result.fail("CATALOG_DUPLICATE_ID",
                        "Duplicate module id in catalog: " + id
                            + " (explicit source selection required)");
            }
            Object entryName = entry.get("name");
            if (!(entryName instanceof String) || ((String) entryName).isEmpty()) {
                return Result.fail("CATALOG_BAD_NAME", "Catalog entry name must be non-empty");
            }
            Object description = entry.get("description");
            if (!(description instanceof String)) {
                return Result.fail("CATALOG_BAD_DESCRIPTION",
                        "Catalog entry description must be a string");
            }
            Object manifestUrl = entry.get("manifestUrl");
            if (!(manifestUrl instanceof String)
                    || !UrlPolicy.isAllowedHttps((String) manifestUrl)) {
                return Result.fail("CATALOG_BAD_URL",
                        "Catalog entry manifestUrl must be an allowed HTTPS URL: " + manifestUrl);
            }
            for (String field : new String[] {"summary", "type", "authorName", "authorUrl",
                    "updatedAt", "status", "version", "repository", "sourceUrl", "testingAndLimitations"}) {
                if (entry.containsKey(field) && !(entry.get(field) instanceof String)) {
                    return Result.fail("CATALOG_BAD_METADATA", "Catalog " + field + " must be a string");
                }
            }
            if (!stringArray(entry, "tags") || (entry.containsKey("author") && !(entry.get("author") instanceof Map))
                    || (entry.containsKey("versionCode") && (!(entry.get("versionCode") instanceof Long)
                        || (Long) entry.get("versionCode") < 0))) {
                return Result.fail("CATALOG_BAD_METADATA", "Invalid module presentation metadata");
            }
            Entry module = new Entry((String) id, (String) entryName, (String) description,
                    (String) manifestUrl, entry);
            if (!module.sourceUrl.isEmpty() && !UrlPolicy.isAllowedHttps(module.sourceUrl)) {
                return Result.fail("CATALOG_BAD_URL", "Catalog sourceUrl must be an allowed HTTPS URL");
            }
            entries.add(module);
        }
        return Result.ok(new CatalogIndex((String) name, entries, categories, indexBytes));
    }

    /** Cache the exact validated index, including presentation metadata. */
    public byte[] toJsonBytes() {
        if (validatedJson != null) return validatedJson.clone();
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        map.put("schemaVersion", SCHEMA_VERSION);
        map.put("name", name);
        List<Map<String, Object>> list = new ArrayList<>();
        for (Entry entry : modules) {
            Map<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("id", entry.id);
            item.put("name", entry.name);
            item.put("description", entry.description);
            item.put("manifestUrl", entry.manifestUrl);
            list.add(item);
        }
        map.put("modules", list);
        return JsonWriter.writeValue(map).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static String text(Map<?, ?> map, String key) {
        return map.get(key) instanceof String ? (String) map.get(key) : "";
    }

    private static boolean stringArray(Map<?, ?> map, String key) {
        if (!map.containsKey(key)) return true;
        if (!(map.get(key) instanceof List)) return false;
        for (Object value : (List<?>) map.get(key)) if (!(value instanceof String)) return false;
        return true;
    }

    private static List<String> strings(Object value) {
        if (!(value instanceof List)) return Collections.emptyList();
        List<String> strings = new ArrayList<>();
        for (Object item : (List<?>) value) if (item instanceof String) strings.add((String) item);
        return Collections.unmodifiableList(strings);
    }

    /** Поиск по названию, ID и описанию (§13.2). Регистр не учитывается. */
    public List<Entry> search(String query) {
        if (query == null || query.trim().isEmpty()) {
            return modules;
        }
        String needle = query.trim().toLowerCase(java.util.Locale.ROOT);
        List<Entry> found = new ArrayList<>();
        for (Entry entry : modules) {
            if (entry.id.toLowerCase(java.util.Locale.ROOT).contains(needle)
                    || entry.name.toLowerCase(java.util.Locale.ROOT).contains(needle)
                    || entry.description.toLowerCase(java.util.Locale.ROOT).contains(needle)
                    || entry.summary.toLowerCase(java.util.Locale.ROOT).contains(needle)
                    || entry.authorName.toLowerCase(java.util.Locale.ROOT).contains(needle)
                    || entry.type.toLowerCase(java.util.Locale.ROOT).contains(needle)
                    || String.join(" ", entry.tags).toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                found.add(entry);
            }
        }
        return found;
    }
}
