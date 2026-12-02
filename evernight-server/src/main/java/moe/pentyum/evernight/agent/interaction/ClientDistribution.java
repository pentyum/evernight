package moe.pentyum.evernight.agent.interaction;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** Files explicitly offered to an Agent. The application chooses the language and the permitted sources. */
public final class ClientDistribution {
    public static final String MARKDOWN = "text/markdown;charset=UTF-8";
    public static final String PYTHON = "text/x-python;charset=UTF-8";

    public record Descriptor(String name, String sha256, int size) {}

    public record Asset(String name, String contentType, Supplier<byte[]> reader) {
        public Asset {
            if (name.isBlank() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\")) {
                throw new IllegalArgumentException("Expected a public file name: " + name);
            }
            Objects.requireNonNull(contentType);
            Objects.requireNonNull(reader);
        }

        public byte[] read() { return reader.get(); }

        public Descriptor describe() {
            byte[] body = read();
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(body);
                return new Descriptor(name, HexFormat.of().formatHex(digest), body.length);
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private final LinkedHashMap<String, Asset> assets = new LinkedHashMap<>();

    public ClientDistribution(Asset... files) {
        for (Asset file : files) {
            if (assets.putIfAbsent(file.name(), file) != null) {
                throw new IllegalArgumentException("Duplicate public file name: " + file.name());
            }
        }
    }

    public Optional<Asset> find(String name) {
        return Optional.ofNullable(assets.get(name));
    }

    public List<Descriptor> manifest() {
        return assets.values().stream().map(Asset::describe).toList();
    }

    /** The override and resource are application-owned paths, never taken from the HTTP request. */
    public static byte[] readTemplate(Path override, Class<?> anchor, String resource) {
        try {
            if (override != null && Files.isRegularFile(override)) {
                return Files.readAllBytes(override);
            }
            try (InputStream stream = anchor.getResourceAsStream(resource)) {
                if (stream == null) throw new java.io.FileNotFoundException(resource);
                return stream.readAllBytes();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
