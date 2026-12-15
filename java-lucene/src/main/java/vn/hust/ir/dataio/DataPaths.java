package vn.hust.ir.dataio;

import java.nio.file.Files;
import java.nio.file.Path;

public final class DataPaths {
    private DataPaths() {}

    public static Path resolve() {
        String env = System.getenv("BKSEARCH_DATA_DIR");
        if (env != null && !env.isBlank()) return Path.of(env.trim());
        Path cwd = Path.of("").toAbsolutePath();
        if (cwd.getFileName() != null && cwd.getFileName().toString().equals("java-lucene")) {
            return cwd.resolve("..").resolve("data").normalize();
        }
        if (Files.isRegularFile(cwd.resolve("raw-documents.json"))
                || Files.isDirectory(cwd.resolve("data"))) return cwd.resolve("data");
        return cwd.resolve("data").normalize();
    }

    public static Path resolve(Path dataDir) {
        return dataDir == null ? resolve() : dataDir;
    }
}
