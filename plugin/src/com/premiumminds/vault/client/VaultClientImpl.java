package com.premiumminds.vault.client;

import com.google.gson.FieldNamingPolicy;
import com.google.gson.GsonBuilder;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.Platform;

import java.io.FileInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

final class VaultClientImpl implements VaultClient {

    private static final ILog logger = Platform.getLog(VaultClient.class);

    private static final String X_VAULT_TOKEN = "X-Vault-Token";
    private static final String X_VAULT_NAMESPACE = "X-Vault-Namespace";

    private final String address;
    private final Optional<Path> certificate;
    private final Optional<String> namespace;
    private final VaultTokenLoader vaultTokenLoader;

    VaultClientImpl(final String address,
                    final Optional<Path> certificate,
                    final Optional<String> namespace,
                    final VaultTokenLoader vaultTokenLoader) {
        this.address = address;
        this.certificate = certificate;
        this.namespace = namespace;
        this.vaultTokenLoader = vaultTokenLoader;
    }

    private Optional<String> getLease(
            final String leaseId)
            throws Exception {

        final var uri = URI.create(address).resolve("/v1/sys/leases/lookup");

        final var gson = new GsonBuilder()
                .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
                .create();

        final var leaseRequest = new LeaseRequest();
        leaseRequest.setLeaseId(leaseId);

        final var httpClient = getClient(certificate);
        final var token = vaultTokenLoader.get();

        final var builder = HttpRequest.newBuilder()
                .POST(HttpRequest.BodyPublishers.ofString(gson.toJson(leaseRequest)))
                .header(X_VAULT_TOKEN, token)
                .uri(uri);
        namespace.ifPresent(s -> builder.header(X_VAULT_NAMESPACE, s));
        final var request = builder.build();

        final var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        if (response.statusCode() != HttpURLConnection.HTTP_OK) {
            logger.info("No lease found for " + leaseId);
            return Optional.empty();
        }

        return Optional.of(gson.fromJson(response.body(), LeaseResponse.class)).map(LeaseResponse::getLeaseId);
    }

    @Override
    public Credentials getCredentials(
            final String secret,
            final Request credentialsRequest) {
        try {
            final var uri = URI.create(address).resolve("/v1/").resolve(secret);

            final var httpClient = getClient(certificate);
            final var token = vaultTokenLoader.get();

            final var builder = HttpRequest.newBuilder()
                    .GET()
                    .header(X_VAULT_TOKEN, token)
                    .uri(uri);
            namespace.ifPresent(s -> builder.header(X_VAULT_NAMESPACE, s));
            final var request = builder.build();

            final var response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() != HttpURLConnection.HTTP_OK) {
                throw new RuntimeException("Problem connecting to Vault: " + response.body());
            }

            final var gson = new GsonBuilder()
                    .setFieldNamingPolicy(FieldNamingPolicy.LOWER_CASE_WITH_UNDERSCORES)
                    .create();

            // TODO: replace with JEP 441: Pattern Matching for switch in Java 21
            final var vaultResponse = gson.fromJson(response.body(), VaultResponse.class);
            if (credentialsRequest instanceof Request.StaticRequest) {
                final var username = (String) vaultResponse.getData().get("username");
                final var password = (String) vaultResponse.getData().get("password");
                final var ttl = (int)(double) vaultResponse.getData().get("ttl");
                final var end = Instant.now().plusSeconds(ttl);
                return new ResponseWithValidator(username, password, () -> Instant.now().isBefore(end));
            } else if (credentialsRequest instanceof Request.DynamicRequest) {
                final var username = (String) vaultResponse.getData().get("username");
                final var password = (String) vaultResponse.getData().get("password");
                return new ResponseWithValidator(username, password, () -> {
                    try {
                        return getLease(vaultResponse.getLeaseId()).isPresent();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });
            } else if (credentialsRequest instanceof Request.KV1Request kv1Request) {
                final var username = (String) vaultResponse.getData().get(kv1Request.userKey());
                final var password = (String) vaultResponse.getData().get(kv1Request.passKey());
                return new SimpleResponse(username, password);
            } else if (credentialsRequest instanceof Request.KV2Request kv2Request) {
                final var data = (Map<String, String>) vaultResponse.getData().get("data");
                final var username = data.get(kv2Request.userKey());
                final var password = data.get(kv2Request.passKey());
                return new SimpleResponse(username, password);
            } else {
                throw new IllegalStateException("Unknown request type: " + credentialsRequest.getClass().getName());
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    interface Validator {
        boolean isValid();
    }

    private record ResponseWithValidator(String username, String password, Validator validator) implements Credentials {
        @Override
        public boolean isValid() {
            return validator.isValid();
        }
    }

    private record SimpleResponse(String username, String password) implements Credentials {
    }

    private HttpClient getClient(Optional<Path> certificate) throws Exception {

        var builder = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10));
        if (certificate.isPresent()) {
            builder.sslContext(getSSLContext(certificate.get()));
        }
        return builder.build();
    }

    private SSLContext getSSLContext(Path certificate) throws Exception {
        CertificateFactory cf = CertificateFactory.getInstance("X.509");

        try (InputStream is = new FileInputStream(certificate.toFile())) {
            Certificate cert = cf.generateCertificate(is);

            KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
            ks.load(null, null);
            ks.setCertificateEntry("vault-cert", cert);

            TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            tmf.init(ks);

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, tmf.getTrustManagers(), new SecureRandom());

            return sslContext;
        }
    }
}
