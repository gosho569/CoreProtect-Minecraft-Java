package net.coreprotect.language;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.net.URLEncoder;
import java.nio.channels.ClosedByInterruptException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.Map.Entry;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.coreprotect.config.ConfigFile;
import net.coreprotect.config.DatabaseConfigWriter;
import net.coreprotect.services.HttpRequestClient;
import net.coreprotect.services.HttpRequestClient.HttpResult;
import net.coreprotect.utility.ErrorReporter;
import net.coreprotect.utility.VersionUtils;

public final class LanguageService {
    static final String TRANSLATE_URL = "https://coreprotect.net/translate/";
    private static final Gson GSON = new Gson();
    private static final Object LOCK = ConfigFile.LANGUAGE_LOCK;
    private static final Set<LanguageService.TranslationRequest> IN_FLIGHT = new HashSet<>();

    private LanguageService() {
        throw new IllegalStateException("Utility class");
    }

    public static void loadLocal(Path dataDirectory, String language, Logger logger) {
        synchronized (LOCK) {
            ConfigFile.incrementLanguageEpoch();
            Language.loadPhrases();
            if (dataDirectory != null) {
                try {
                    ConfigFile.init(dataDirectory, "language.yml");
                    String languageCode = normalizeLanguage(language);
                    if (languageCode.startsWith("en") || languageCode.length() < 2) {
                        ConfigFile.resetCache(dataDirectory, ".language", "language.yml");
                        return;
                    }

                    String pluginVersion = VersionUtils.getPluginVersion();
                    if (isValidCache(dataDirectory, pluginVersion, languageCode)) {
                        try {
                            ConfigFile.init(dataDirectory, ".language");
                        } catch (IOException e) {
                            ErrorReporter.report(e);
                            if (logger != null) {
                                logger.log(Level.WARNING, "Unable to load CoreProtect language cache.", e);
                            }
                        }
                    }
                } catch (Exception e) {
                    ErrorReporter.report(e);
                    if (logger != null) {
                        logger.log(Level.WARNING, "Unable to load CoreProtect language phrases.", e);
                    }
                }
            }
        }
    }

    public static void translateIfNeeded(Path dataDirectory, String language, Logger logger) {
        translateIfNeeded(dataDirectory, language, logger, null, "https://coreprotect.net/translate/");
    }

    public static void translateIfNeeded(Path dataDirectory, String language, Logger logger, BooleanSupplier aborted) {
        translateIfNeeded(dataDirectory, language, logger, aborted, "https://coreprotect.net/translate/");
    }

    public static void translateIfNeeded(Path dataDirectory, String language, Logger logger, BooleanSupplier aborted, String translateUrl) {
        BooleanSupplier abortCheck = aborted != null ? aborted : () -> false;
        if (dataDirectory != null && !isAborted(abortCheck)) {
            String endpointUrl = translateUrl != null ? translateUrl : "https://coreprotect.net/translate/";
            Path normalizedDir = dataDirectory.toAbsolutePath().normalize();
            String languageCode = normalizeLanguage(language);
            String pluginVersion = VersionUtils.getPluginVersion();
            LanguageService.TranslationRequest currentRequest = null;

            try {
                Set<String> phraseNames;
                Map<String, String> requestPhrases;
                synchronized (LOCK) {
                    if (isAborted(abortCheck)) {
                        return;
                    }

                    if (languageCode.startsWith("en") || languageCode.length() < 2) {
                        ConfigFile.resetCache(normalizedDir, ".language", "language.yml");
                        return;
                    }

                    if (isValidCache(normalizedDir, pluginVersion, languageCode)) {
                        return;
                    }

                    if (isAborted(abortCheck)) {
                        return;
                    }

                    LanguageService.TranslationRequest request = new LanguageService.TranslationRequest(
                        normalizedDir, languageCode, ConfigFile.getLanguageEpoch()
                    );
                    if (!IN_FLIGHT.add(request)) {
                        return;
                    }

                    currentRequest = request;
                    phraseNames = new HashSet<>();
                    requestPhrases = new LinkedHashMap<>();

                    for (Phrase phrase : Phrase.values()) {
                        phraseNames.add(phrase.name());
                        String userPhrase = phrase.getUserPhrase();
                        requestPhrases.put(phrase.name(), userPhrase == null ? "" : userPhrase);
                    }

                    requestPhrases.put("DATA_VERSION", pluginVersion == null ? "" : pluginVersion);
                    requestPhrases.put("DATA_LANGUAGE", languageCode);
                }

                if (!isAborted(abortCheck)) {
                    Map<Phrase, String> translated = requestTranslation(endpointUrl, requestPhrases, phraseNames, abortCheck);
                    if (!translated.isEmpty() && !isAborted(abortCheck)) {
                        synchronized (LOCK) {
                            if (!isAborted(abortCheck) && ConfigFile.getLanguageEpoch() == currentRequest.generation) {
                                for (Entry<Phrase, String> entry : translated.entrySet()) {
                                    Phrase phrase = entry.getKey();
                                    if (Objects.equals(phrase.getPhrase(), phrase.getUserPhrase())) {
                                        Language.setTranslatedPhrase(phrase, entry.getValue());
                                    }
                                }

                                writeCache(normalizedDir.resolve(".language"), pluginVersion, languageCode, translated);
                            }
                        }
                    }
                }
            } catch (ClosedByInterruptException e) {
            } catch (Exception e) {
                if (!isAborted(abortCheck) && !Thread.currentThread().isInterrupted()) {
                    ErrorReporter.report(e);
                    if (logger != null) {
                        logger.log(Level.WARNING, "Unable to translate CoreProtect language phrases.", e);
                    }
                }
            } finally {
                if (currentRequest != null) {
                    synchronized (LOCK) {
                        IN_FLIGHT.remove(currentRequest);
                    }
                }
            }
        }
    }

    static boolean isValidCache(Path dataDirectory, String pluginVersion, String languageCode) throws IOException {
        if (dataDirectory != null && pluginVersion != null && !pluginVersion.isEmpty() && languageCode != null && !languageCode.isEmpty()) {
            Path languagePath = dataDirectory.resolve("language.yml");
            Path languageCachePath = dataDirectory.resolve(".language");
            if (Files.isRegularFile(languagePath)
                && Files.isReadable(languagePath)
                && Files.isRegularFile(languageCachePath)
                && Files.isReadable(languageCachePath)) {
                try (BufferedReader reader = Files.newBufferedReader(languageCachePath, StandardCharsets.UTF_8)) {
                    String headerString = reader.readLine();
                    if (headerString == null) {
                        return false;
                    }

                    if (!headerString.isEmpty() && headerString.charAt(0) == '\ufeff') {
                        headerString = headerString.substring(1);
                    }

                    String expectedHeader = "# CoreProtect v" + pluginVersion + " Language Cache (" + languageCode + ")";
                    return !expectedHeader.equals(headerString)
                        ? false
                        : Files.getLastModifiedTime(languagePath).toMillis() < Files.getLastModifiedTime(languageCachePath).toMillis();
                } catch (IOException e) {
                    return false;
                }
            } else {
                return false;
            }
        } else {
            return false;
        }
    }

    private static void writeCache(Path cachePath, String pluginVersion, String languageCode, Map<Phrase, String> translated) throws IOException {
        StringBuilder cacheContent = new StringBuilder();
        cacheContent.append("# CoreProtect v").append(pluginVersion).append(" Language Cache (").append(languageCode).append(")");
        cacheContent.append("\n");

        for (Entry<Phrase, String> entry : translated.entrySet()) {
            String key = entry.getKey().name();
            String value = ConfigFile.escapeQuotedValue(entry.getValue());
            cacheContent.append("\n");
            cacheContent.append(key);
            cacheContent.append(": ");
            cacheContent.append('"').append(value).append('"');
        }

        DatabaseConfigWriter.writeAtomically(cachePath, cacheContent.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Map<Phrase, String> requestTranslation(String translateUrl, Map<String, String> phrases, Set<String> phraseNames, BooleanSupplier abortCheck) {
        try {
            byte[] postData = buildFormPayload(phrases).getBytes(StandardCharsets.UTF_8);
            HttpResult result = HttpRequestClient.execute(
                translateUrl, "POST", "CoreProtect", "application/x-www-form-urlencoded; charset=utf-8", postData, true, abortCheck
            );
            if (result.status() == 200 && result.body() != null && !isAborted(abortCheck)) {
                return parseTranslationResponse(result.body(), phraseNames);
            }
        } catch (Exception var6) {
        }

        return Collections.emptyMap();
    }

    static String buildFormPayload(Map<String, String> phrases) {
        String json = GSON.toJson(phrases);
        return "data=" + URLEncoder.encode(json, StandardCharsets.UTF_8);
    }

    static Map<Phrase, String> parseTranslationResponse(String rawResponse, Set<String> phraseNames) {
        String response = rawResponse == null ? "" : rawResponse.trim();
        if (!response.isEmpty() && response.startsWith("{") && response.endsWith("}")) {
            JsonElement root;
            try {
                root = new JsonParser().parse(response);
            } catch (JsonParseException ignored) {
                return Collections.emptyMap();
            }

            if (root != null && root.isJsonObject()) {
                JsonObject jsonObject = root.getAsJsonObject();
                Map<Phrase, String> translated = new TreeMap<>();

                for (Entry<String, JsonElement> entry : jsonObject.entrySet()) {
                    if (phraseNames.contains(entry.getKey())) {
                        JsonElement element = entry.getValue();
                        if (element != null && element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
                            String value = element.getAsString().trim();
                            if (!value.isEmpty()) {
                                try {
                                    translated.put(Phrase.valueOf(entry.getKey()), value);
                                } catch (IllegalArgumentException var11) {
                                }
                            }
                        }
                    }
                }

                return translated;
            } else {
                return Collections.emptyMap();
            }
        } else {
            return Collections.emptyMap();
        }
    }

    private static String normalizeLanguage(String language) {
        return language == null ? "en" : language.trim().toLowerCase(Locale.ROOT);
    }

    private static boolean isAborted(BooleanSupplier abortCheck) {
        return abortCheck.getAsBoolean() || Thread.currentThread().isInterrupted();
    }

    private static final class TranslationRequest {
        private final Path dataDirectory;
        private final String language;
        private final long generation;

        private TranslationRequest(Path dataDirectory, String language, long generation) {
            this.dataDirectory = dataDirectory;
            this.language = language;
            this.generation = generation;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }

            if (!(obj instanceof LanguageService.TranslationRequest)) {
                return false;
            }

            LanguageService.TranslationRequest other = (LanguageService.TranslationRequest)obj;
            return this.generation == other.generation
                && Objects.equals(this.dataDirectory, other.dataDirectory)
                && Objects.equals(this.language, other.language);
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.dataDirectory, this.language, this.generation);
        }
    }
}
