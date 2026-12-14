package dev.docindex.boot.embedded;

import dev.docindex.app.jdbc.ParserWorkerLauncher;
import java.util.List;

/** Start only the parser in an executable Boot JAR, without starting another application context. */
public final class BootWorkerLauncher implements ParserWorkerLauncher {
    @Override public List<String> launch(String mainClass) {
        var loader = getClass().getClassLoader();
        if (!loader.getClass().getName().equals("org.springframework.boot.loader.launch.LaunchedClassLoader")
                || ClassLoader.getSystemResource("org/springframework/boot/loader/launch/PropertiesLauncher.class") == null) {
            return List.of();
        }
        return List.of("-Dloader.main=" + mainClass, "org.springframework.boot.loader.launch.PropertiesLauncher");
    }
}
