package com.overdrive.app.daemon;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Ensures AccSentryDaemon resolves the framework IAccModeManager$Stub via runtime descriptor
 * and framework classloader (immune to R8 stub rewriting), and ServiceLauncher does not fire
 * blind raw transaction codes via `service call accmodemanager`.
 */
public class AccSentryWhitelistStubContractTest {

    @Test
    public void whitelistResolvesFrameworkStubWithoutLiteralAppClassLoad() throws Exception {
        String source = read("app/src/main/java/com/overdrive/app/daemon/AccSentryDaemon.java");
        int start = source.indexOf("private static boolean whitelistAccPackage(String pkg)");
        int end = source.indexOf("DATA-CACHE WHITELIST", start);
        assertTrue(start >= 0 && end > start);
        String method = source.substring(start, end);
        assertTrue(method.contains("String descriptor = binder.getInterfaceDescriptor();"));
        assertTrue(method.contains("!\"android.os.IAccModeManager\".equals(descriptor)"));
        assertTrue(method.contains("descriptor + \"$Stub\", false, IBinder.class.getClassLoader()"));
        assertTrue(method.contains("Class<?> ifaceClass = Class.forName("));
        assertTrue(method.contains("ifaceClass.getMethod(\"setPkg2AccWhiteList\", String.class)"));
        assertFalse(method.contains("manager.getClass().getMethod("));
        assertFalse(method.contains("Class.forName(\"android.os.IAccModeManager$Stub\")"));
        // A call number taken from another firmware (e.g. TX code 2 = rmPkg2AccWhiteList)
        // can remove the app from the ACC whitelist instead of adding it.
        assertFalse(method.contains(".transact("));
    }

    @Test
    public void serviceLauncherDoesNotIssueBlindAccModeManagerServiceCalls() throws Exception {
        String launcher = read("app/src/main/java/com/overdrive/app/launcher/ServiceLauncher.kt");
        assertFalse(launcher.contains("service call accmodemanager"));
    }

    private static String read(String relative) throws Exception {
        for (Path dir = Paths.get(System.getProperty("user.dir")).toAbsolutePath().normalize();
                dir != null; dir = dir.getParent()) {
            Path p = dir.resolve(relative);
            if (Files.isRegularFile(p)) {
                return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            }
            Path fromModule = dir.resolve(relative.replaceFirst("^app/", ""));
            if (Files.isRegularFile(fromModule)) {
                return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }
}
