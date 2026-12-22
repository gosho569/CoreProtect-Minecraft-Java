package net.coreprotect.services;

import java.io.BufferedReader;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.channels.ClosedByInterruptException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.function.BooleanSupplier;

public final class HttpRequestClient {
    public static final int HTTP_TIMEOUT_MILLIS = 5000;
    public static final int MAX_HTTP_REDIRECTS = 5;

    private HttpRequestClient() {
        throw new IllegalStateException("Utility class");
    }

    public static HttpRequestClient.HttpResult execute(
        String initialUrl, String method, String userAgent, String contentType, byte[] postBody, boolean readFullBody
    ) throws IOException {
        return execute(initialUrl, method, userAgent, contentType, postBody, readFullBody, null);
    }

    public static HttpRequestClient.HttpResult execute(
        String initialUrl, String method, String userAgent, String contentType, byte[] postBody, boolean readFullBody, BooleanSupplier aborted
    ) throws IOException {
        BooleanSupplier abortCheck = aborted != null ? aborted : () -> false;
        String currentUrl = initialUrl;
        String requestMethod = method;
        byte[] requestBody = postBody;

        for (int redirectCount = 0; redirectCount <= 5; redirectCount++) {
            if (isAborted(abortCheck)) {
                throw new ClosedByInterruptException();
            }

            URL url = URI.create(currentUrl).toURL();
            String currentScheme = url.getProtocol() == null ? "" : url.getProtocol().toLowerCase(Locale.ROOT);
            if (!"http".equals(currentScheme) && !"https".equals(currentScheme)) {
                throw new IOException("Unsupported HTTP scheme: " + currentScheme);
            }

            HttpURLConnection connection = (HttpURLConnection)url.openConnection();

            try {
                connection.setRequestMethod(requestMethod);
                connection.setRequestProperty("Accept-Charset", "UTF-8");
                connection.setRequestProperty("User-Agent", userAgent);
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(5000);
                connection.setReadTimeout(5000);
                if (requestBody != null && "POST".equals(requestMethod)) {
                    connection.setRequestProperty("Content-Type", contentType);
                    connection.setRequestProperty("Content-Length", Integer.toString(requestBody.length));
                    connection.setDoOutput(true);

                    try (DataOutputStream outputStream = new DataOutputStream(connection.getOutputStream())) {
                        outputStream.write(requestBody);
                    }
                } else {
                    connection.connect();
                }

                int status = connection.getResponseCode();
                if (isAborted(abortCheck)) {
                    throw new ClosedByInterruptException();
                }

                if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
                    String body = null;
                    if (status == 200) {
                        try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                            if (!readFullBody) {
                                body = reader.readLine();
                            } else {
                                StringBuilder responseBuilder = new StringBuilder();

                                String line;
                                while ((line = reader.readLine()) != null) {
                                    if (isAborted(abortCheck)) {
                                        throw new ClosedByInterruptException();
                                    }

                                    responseBuilder.append(line.trim());
                                }

                                body = responseBuilder.toString();
                            }
                        }
                    }

                    if (isAborted(abortCheck)) {
                        throw new ClosedByInterruptException();
                    }

                    return new HttpRequestClient.HttpResult(status, body);
                }

                String location = connection.getHeaderField("Location");
                if (location == null || location.trim().isEmpty() || redirectCount == 5) {
                    return new HttpRequestClient.HttpResult(status, null);
                }

                URI nextUri;
                try {
                    nextUri = url.toURI().resolve(location.trim());
                } catch (Exception e) {
                    throw new IOException("Invalid redirect URI", e);
                }

                String nextScheme = nextUri.getScheme() == null ? "" : nextUri.getScheme().toLowerCase(Locale.ROOT);
                if (!"http".equals(nextScheme) && !"https".equals(nextScheme)) {
                    throw new IOException("Unsupported redirect scheme: " + nextScheme);
                }

                if ("https".equals(currentScheme) && "http".equals(nextScheme)) {
                    throw new IOException("Refusing HTTPS to HTTP downgrade redirect");
                }

                if (status == 303 && "POST".equals(requestMethod)) {
                    requestMethod = "GET";
                    requestBody = null;
                }

                currentUrl = nextUri.toString();
            } finally {
                connection.disconnect();
            }
        }

        throw new IOException("Too many redirects");
    }

    private static boolean isAborted(BooleanSupplier abortCheck) {
        return abortCheck.getAsBoolean() || Thread.currentThread().isInterrupted();
    }

    public static final class HttpResult {
        private final int status;
        private final String body;

        public HttpResult(int status, String body) {
            this.status = status;
            this.body = body;
        }

        public int status() {
            return this.status;
        }

        public String body() {
            return this.body;
        }
    }
}
