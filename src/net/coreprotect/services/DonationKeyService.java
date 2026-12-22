package net.coreprotect.services;

import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.channels.ClosedByInterruptException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import net.coreprotect.config.DatabaseConfigWriter;
import net.coreprotect.language.Phrase;
import net.coreprotect.utility.Chat;
import net.coreprotect.utility.ErrorReporter;

public final class DonationKeyService {
    private static final String LICENSE_URL = "https://coreprotect.net/license/";
    private static final String LICENSE_FILE = ".license";
    private static final int LEGACY_CACHE_LENGTH = 8;
    private static final int CACHE_LENGTH = 73;
    private static final Pattern SUPPORT_ID = Pattern.compile("[A-Z0-9]{8}");
    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    private static final Object STATE_LOCK = new Object();
    static volatile String licenseBaseUrl = "https://coreprotect.net/license/";
    private static volatile DonationKeyService.VerifiedLicense verifiedLicense;
    private static long revision;

    private DonationKeyService() {
        throw new IllegalStateException("Utility class");
    }

    public static void setLicenseBaseUrlForTesting(String url) {
        licenseBaseUrl = url == null ? "https://coreprotect.net/license/" : url;
    }

    public static void resetBaseUrlForTesting() {
        licenseBaseUrl = "https://coreprotect.net/license/";
    }

    public static String verifiedSupportId() {
        DonationKeyService.VerifiedLicense current = verifiedLicense;
        return current == null ? null : current.supportId;
    }

    public static void reset() {
        synchronized (STATE_LOCK) {
            revision++;
            verifiedLicense = null;
        }
    }

    public static void loadCachedLicense(Path dataDirectory, String inMemoryKey) {
        if (dataDirectory != null) {
            synchronized (STATE_LOCK) {
                String configuredKey = resolveConfiguredKey(dataDirectory, inMemoryKey);
                DonationKeyService.CacheIdentity identity = cacheIdentity(dataDirectory, configuredKey);
                boolean allowLegacy = !Files.exists(dataDirectory.resolve("config.yml"));
                revision++;

                try {
                    String cached = readLicenseCache(identity, allowLegacy);
                    verifiedLicense = cached == null ? null : new DonationKeyService.VerifiedLicense(identity, cached);
                } catch (Exception var8) {
                }
            }
        }
    }

    public static void refreshBlocking(Path dataDirectory, String rawConfiguredKey, BooleanSupplier aborted) {
        if (dataDirectory != null) {
            BooleanSupplier abortCheck = aborted != null ? aborted : () -> false;
            if (!isAborted(abortCheck)) {
                long token;
                String configuredKey;
                DonationKeyService.CacheIdentity identity;
                synchronized (STATE_LOCK) {
                    token = ++revision;
                    configuredKey = rawConfiguredKey == null ? "" : rawConfiguredKey.trim();
                    identity = cacheIdentity(dataDirectory, configuredKey);
                    if (verifiedLicense != null && !verifiedLicense.identity.equals(identity)) {
                        verifiedLicense = null;
                    }
                }

                DonationKeyService.LicenseResponse response = configuredKey.isEmpty()
                    ? DonationKeyService.LicenseResponse.invalid()
                    : fetchLicense(configuredKey, abortCheck);
                if (!isAborted(abortCheck)) {
                    synchronized (STATE_LOCK) {
                        if (token == revision && !isAborted(abortCheck)) {
                            try {
                                if (response.validated && response.supportId == null) {
                                    verifiedLicense = null;
                                    if (!configuredKey.isEmpty()) {
                                        Chat.console(Phrase.build(Phrase.INVALID_DONATION_KEY) + " " + Phrase.build(Phrase.CHECK_CONFIG) + ".");
                                    }

                                    if (!isAborted(abortCheck)) {
                                        DatabaseConfigWriter.writeAtomically(identity.file, new byte[0]);
                                    }
                                } else if (response.validated) {
                                    verifiedLicense = new DonationKeyService.VerifiedLicense(identity, response.supportId);
                                    if (!isAborted(abortCheck)) {
                                        byte[] encoded = (identity.fingerprint + ":" + response.supportId).getBytes(StandardCharsets.US_ASCII);
                                        DatabaseConfigWriter.writeAtomically(identity.file, encoded);
                                    }
                                } else {
                                    boolean allowLegacy = !Files.exists(dataDirectory.resolve("config.yml"));
                                    String cached = readLicenseCache(identity, allowLegacy);
                                    verifiedLicense = cached == null ? null : new DonationKeyService.VerifiedLicense(identity, cached);
                                }
                            } catch (ClosedByInterruptException e) {
                                return;
                            } catch (Exception e) {
                                if (isAborted(abortCheck)) {
                                    return;
                                }

                                ErrorReporter.report(e);
                            }
                        }
                    }
                }
            }
        }
    }

    private static DonationKeyService.LicenseResponse fetchLicense(String configuredKey, BooleanSupplier abortCheck) {
        try {
            String encodedKey = URLEncoder.encode(configuredKey, StandardCharsets.UTF_8).replace("+", "%20");
            HttpRequestClient.HttpResult result = HttpRequestClient.execute(licenseBaseUrl + encodedKey, "GET", "CoreProtect", null, null, false, abortCheck);
            if (result.status() != 200) {
                return DonationKeyService.LicenseResponse.notValidated();
            }

            String response = result.body();
            if (response != null && !response.isEmpty()) {
                String[] remoteKey = response.replaceAll("[^a-zA-Z0-9;]", "").split(";");
                if (remoteKey.length > 1 && "1".equals(remoteKey[1]) && remoteKey[0].length() == 8) {
                    String supportId = remoteKey[0];
                    return SUPPORT_ID.matcher(supportId).matches()
                        ? DonationKeyService.LicenseResponse.valid(supportId)
                        : DonationKeyService.LicenseResponse.invalid();
                } else {
                    return remoteKey.length > 1 ? DonationKeyService.LicenseResponse.invalid() : DonationKeyService.LicenseResponse.notValidated();
                }
            } else {
                return DonationKeyService.LicenseResponse.notValidated();
            }
        } catch (Exception e) {
            return DonationKeyService.LicenseResponse.notValidated();
        }
    }

    private static String readLicenseCache(DonationKeyService.CacheIdentity identity, boolean allowLegacy) throws IOException {
        if (!Files.isReadable(identity.file)) {
            return null;
        }

        try (InputStream input = Files.newInputStream(identity.file)) {
            byte[] bytes = input.readNBytes(74);
            if (bytes.length == 73) {
                if (identity.configuredKey.isEmpty()) {
                    return null;
                }

                String cached = new String(bytes, StandardCharsets.US_ASCII);
                String prefix = identity.fingerprint + ":";
                if (!cached.startsWith(prefix)) {
                    return null;
                }

                String supportId = cached.substring(prefix.length());
                return SUPPORT_ID.matcher(supportId).matches() ? supportId : null;
            } else if (allowLegacy && bytes.length == 8) {
                String legacy = new String(bytes, StandardCharsets.UTF_8);
                return SUPPORT_ID.matcher(legacy).matches() ? legacy : null;
            } else {
                return null;
            }
        }
    }

    private static String resolveConfiguredKey(Path dataDirectory, String inMemoryKey) {
        return inMemoryKey != null && !inMemoryKey.trim().isEmpty() ? inMemoryKey.trim() : readConfiguredDonationKey(dataDirectory);
    }

    private static String readConfiguredDonationKey(Path dataDirectory) {
        Path configPath = dataDirectory.resolve("config.yml");
        if (Files.isRegularFile(configPath) && Files.isReadable(configPath)) {
            try {
                List<String> lines = Files.readAllLines(configPath, StandardCharsets.UTF_8);

                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (i == 0 && !line.isEmpty() && line.charAt(0) == '\ufeff') {
                        line = line.substring(1);
                    }

                    String trimmed = line.trim();
                    if (!trimmed.isEmpty() && !trimmed.startsWith("#")) {
                        int colon = line.indexOf(58);
                        if (colon >= 0) {
                            String key = line.substring(0, colon).trim();
                            if ("donation-key".equalsIgnoreCase(key)) {
                                String rawValue = stripInlineComment(line.substring(colon + 1)).trim();
                                return unquoteScalar(rawValue).trim();
                            }
                        }
                    }
                }
            } catch (IOException var9) {
            }

            return "";
        } else {
            return "";
        }
    }

    private static String stripInlineComment(String raw) {
        int start = 0;

        while (start < raw.length() && Character.isWhitespace(raw.charAt(start))) {
            start++;
        }

        char quote = start < raw.length() ? raw.charAt(start) : '\u0000';
        boolean quoted = quote == '\'' || quote == '"';

        for (int index = quoted ? start + 1 : start; index < raw.length(); index++) {
            char c = raw.charAt(index);
            if (quoted) {
                if (quote == '"' && c == '\\') {
                    index++;
                } else if (c == quote) {
                    if (quote == '\'' && index + 1 < raw.length() && raw.charAt(index + 1) == quote) {
                        index++;
                    } else {
                        quoted = false;
                    }
                }
            } else if (c == '#' && (index == start || Character.isWhitespace(raw.charAt(index - 1)))) {
                return raw.substring(0, index);
            }
        }

        return raw;
    }

    private static String unquoteScalar(String value) {
        if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
            return value.substring(1, value.length() - 1).replace("''", "'");
        }

        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            String inner = value.substring(1, value.length() - 1);
            StringBuilder sb = new StringBuilder(inner.length());

            for (int i = 0; i < inner.length(); i++) {
                char c = inner.charAt(i);
                if (c == '\\' && i + 1 < inner.length()) {
                    char next = inner.charAt(i + 1);
                    if (next == '"' || next == '\\') {
                        sb.append(next);
                        i++;
                        continue;
                    }
                }

                sb.append(c);
            }

            return sb.toString();
        } else {
            return value;
        }
    }

    private static DonationKeyService.CacheIdentity cacheIdentity(Path dataDirectory, String configuredKey) {
        Path file = dataDirectory.resolve(".license").toAbsolutePath().normalize();

        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(configuredKey.getBytes(StandardCharsets.UTF_8));
            return new DonationKeyService.CacheIdentity(file, configuredKey, toHex(hash));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static String toHex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2];

        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 255;
            chars[i * 2] = HEX_DIGITS[value >>> 4];
            chars[i * 2 + 1] = HEX_DIGITS[value & 15];
        }

        return new String(chars);
    }

    private static boolean isAborted(BooleanSupplier abortCheck) {
        return abortCheck.getAsBoolean() || Thread.currentThread().isInterrupted();
    }

    private static final class CacheIdentity {
        private final Path file;
        private final String configuredKey;
        private final String fingerprint;

        private CacheIdentity(Path file, String configuredKey, String fingerprint) {
            this.file = file;
            this.configuredKey = configuredKey;
            this.fingerprint = fingerprint;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }

            if (!(obj instanceof DonationKeyService.CacheIdentity)) {
                return false;
            }

            DonationKeyService.CacheIdentity other = (DonationKeyService.CacheIdentity)obj;
            return Objects.equals(this.file, other.file) && Objects.equals(this.fingerprint, other.fingerprint);
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.file, this.fingerprint);
        }
    }

    private static final class LicenseResponse {
        private final boolean validated;
        private final String supportId;

        private LicenseResponse(boolean validated, String supportId) {
            this.validated = validated;
            this.supportId = supportId;
        }

        private static DonationKeyService.LicenseResponse valid(String supportId) {
            return new DonationKeyService.LicenseResponse(true, supportId);
        }

        private static DonationKeyService.LicenseResponse invalid() {
            return new DonationKeyService.LicenseResponse(true, null);
        }

        private static DonationKeyService.LicenseResponse notValidated() {
            return new DonationKeyService.LicenseResponse(false, null);
        }
    }

    private static final class VerifiedLicense {
        private final DonationKeyService.CacheIdentity identity;
        private final String supportId;

        private VerifiedLicense(DonationKeyService.CacheIdentity identity, String supportId) {
            this.identity = identity;
            this.supportId = supportId;
        }
    }
}
