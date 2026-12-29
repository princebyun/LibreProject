import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Single source of truth for Android 15+ 16KB ELF page-alignment, 64-bit ABI filtering,
 * uncompressed APK jniLibs packaging (STORED), and optional Full LibreOfficeKit asset checks (#61).
 *
 * Invoked directly by:
 *   - root Gradle task `:verify16KbPageAlignment`
 *   - `scripts/verify_16kb_elf_alignment.sh`
 *   - `scripts/build-android-apk.sh`
 *   - `scripts/build-android-apk.ps1`
 *
 * Usage (JDK 11+ single-file source launcher):
 *   java scripts/Verify16KbElfAlignment.java [--root <dir>] [--allowed-abis <csv>] \
 *       [--readelf <path>] [--expect-full-lok] [target.apk|target.aab|target.so|dir ...]
 */
public final class Verify16KbElfAlignment {

    private static final long PAGE_SIZE_16KB = 16384L;
    private static final Set<String> SUPPORTED_64BIT_ABIS = Set.of("arm64-v8a", "x86_64");
    private static final Pattern DISALLOWED_32BIT_ABI = Pattern.compile("\\b(armeabi-v7a|x86)\\b");
    private static final Pattern ARCHIVE_SO_LAYOUT = Pattern.compile("(?:^|/)lib/([^/]+)/([^/]+\\.so)$");
    private static final Pattern FUNDAMENTAL_RC = Pattern.compile("(?:^|/)assets/program/fundamentalrc$");
    private static final Pattern SOFFICE_RC = Pattern.compile("(?:^|/)assets/unpack/program/sofficerc$");

    public static void main(String[] args) {
        try {
            int exitCode = run(args);
            if (exitCode != 0) {
                System.exit(exitCode);
            }
        } catch (Exception e) {
            System.err.println("FAIL: " + e.getMessage());
            System.exit(1);
        }
    }

    private static int run(String[] args) throws IOException, InterruptedException {
        Path rootDir = Path.of("").toAbsolutePath().normalize();
        String allowedAbisArg = System.getenv("LIBRE_ALLOWED_ABIS");
        String explicitReadelf = null;
        boolean expectFullLok = false;
        boolean skipConfig = false;
        List<String> targetArgs = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--root":
                    rootDir = Path.of(requireArgValue(args, ++i, "--root")).toAbsolutePath().normalize();
                    break;
                case "--allowed-abis":
                    allowedAbisArg = requireArgValue(args, ++i, "--allowed-abis");
                    break;
                case "--readelf":
                    explicitReadelf = requireArgValue(args, ++i, "--readelf");
                    break;
                case "--expect-full-lok":
                    expectFullLok = true;
                    break;
                case "--skip-config":
                    skipConfig = true;
                    break;
                default:
                    if (arg.startsWith("--")) {
                        throw new IllegalArgumentException("Unknown option: " + arg);
                    }
                    targetArgs.add(arg);
                    break;
            }
        }

        List<String> errors = new ArrayList<>();

        Set<String> allowedAbis = parseAllowedAbis(allowedAbisArg, errors);

        if (!skipConfig) {
            verifyBuildConfiguration(rootDir, errors);
        }

        List<Path> looseSoFiles = new ArrayList<>();
        List<Path> packagedArchives = new ArrayList<>();
        collectTargets(rootDir, targetArgs, looseSoFiles, packagedArchives, errors);

        String readelfPath = null;
        if (!looseSoFiles.isEmpty() || !packagedArchives.isEmpty()) {
            readelfPath = resolveReadelfPath(rootDir, explicitReadelf);
            if (readelfPath == null) {
                errors.add(
                    "Neither llvm-readelf nor readelf found (checked --readelf, local.properties, ANDROID_HOME, PATH) "
                        + "to inspect " + looseSoFiles.size() + " loose .so file(s) and "
                        + packagedArchives.size() + " packaged archive(s)."
                );
            }
        }

        int packagedSoCount = 0;
        if (readelfPath != null) {
            for (Path soFile : looseSoFiles) {
                verifyElfFile(readelfPath, soFile.toString(), soFile, errors);
            }
            for (Path archive : packagedArchives) {
                packagedSoCount += verifyArchive(
                    readelfPath,
                    archive,
                    allowedAbis,
                    expectFullLok,
                    errors
                );
            }
        }

        if (!errors.isEmpty()) {
            System.err.println("FAIL: 16KB ELF Page Alignment verification failed:");
            for (String error : errors) {
                System.err.println("  - " + error);
            }
            return 1;
        }

        String toolName = readelfPath != null ? Path.of(readelfPath).getFileName().toString() : "none";
        String lokTag = expectFullLok ? " + Full LOK assets" : "";
        System.out.println(
            "PASS: 16KB ELF Page Alignment verified cleanly (flags + 64-bit ABIs"
                + lokTag
                + "; tool=" + toolName
                + "; loose .so=" + looseSoFiles.size()
                + ", packaged .so=" + packagedSoCount
                + " across " + packagedArchives.size() + " archive(s))."
        );
        return 0;
    }

    private static String requireArgValue(String[] args, int index, String flag) {
        if (index >= args.length || args[index].isBlank()) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    private static Set<String> parseAllowedAbis(String raw, List<String> errors) {
        if (raw == null || raw.isBlank()) {
            return new LinkedHashSet<>(Arrays.asList("arm64-v8a", "x86_64"));
        }
        Set<String> result = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                result.add(trimmed);
            }
        }
        if (result.isEmpty()) {
            return new LinkedHashSet<>(Arrays.asList("arm64-v8a", "x86_64"));
        }
        for (String abi : result) {
            if (!SUPPORTED_64BIT_ABIS.contains(abi)) {
                errors.add("Disallowed ABI in allowed-abis: '" + abi + "' (allowed: " + SUPPORTED_64BIT_ABIS + ")");
            }
        }
        return result;
    }

    private static void verifyBuildConfiguration(Path rootDir, List<String> errors) throws IOException {
        Path androidMk = rootDir.resolve("core/lok-engine/src/main/cpp/Android.mk");
        Path applicationMk = rootDir.resolve("core/lok-engine/src/main/cpp/Application.mk");
        Path appPlugin = rootDir.resolve("build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt");
        Path ndkPlugin = rootDir.resolve("build-logic/convention/src/main/kotlin/AndroidNdkConventionPlugin.kt");

        if (!Files.isRegularFile(androidMk) || !Files.readString(androidMk).contains("-Wl,-z,max-page-size=16384")) {
            errors.add("Missing -Wl,-z,max-page-size=16384 in " + androidMk);
        }

        String appMkText = Files.isRegularFile(applicationMk) ? Files.readString(applicationMk) : "";
        if (!appMkText.contains("arm64-v8a") || DISALLOWED_32BIT_ABI.matcher(appMkText).find()) {
            errors.add("Application.mk must target 64-bit ABIs (arm64-v8a, x86_64) only.");
        }

        for (Path plugin : List.of(appPlugin, ndkPlugin)) {
            if (!Files.isRegularFile(plugin) || !Files.readString(plugin).contains("useLegacyPackaging = false")) {
                errors.add("Missing useLegacyPackaging = false in " + plugin);
            }
        }

        String appPluginText = Files.isRegularFile(appPlugin) ? Files.readString(appPlugin) : "";
        if (!appPluginText.contains("abiFilters")
            || !appPluginText.contains("arm64-v8a")
            || !appPluginText.contains("x86_64")) {
            errors.add("AndroidApplicationConventionPlugin.kt must restrict defaultConfig.ndk.abiFilters to arm64-v8a and x86_64.");
        }
    }

    private static void collectTargets(
        Path rootDir,
        List<String> targetArgs,
        List<Path> looseSoFiles,
        List<Path> packagedArchives,
        List<String> errors
    ) throws IOException {
        if (targetArgs.isEmpty()) {
            for (Path dir : List.of(rootDir.resolve("core/lok-engine/build"), rootDir.resolve("app/build"))) {
                if (Files.isDirectory(dir)) {
                    try (Stream<Path> walk = Files.walk(dir)) {
                        walk.filter(Files::isRegularFile)
                            .filter(p -> p.getFileName().toString().endsWith(".so"))
                            .sorted()
                            .forEach(looseSoFiles::add);
                    }
                }
            }
            Path outputsDir = rootDir.resolve("app/build/outputs");
            if (Files.isDirectory(outputsDir)) {
                try (Stream<Path> walk = Files.walk(outputsDir)) {
                    walk.filter(Files::isRegularFile)
                        .filter(Verify16KbElfAlignment::isArchivePath)
                        .sorted()
                        .forEach(packagedArchives::add);
                }
            }
            return;
        }

        for (String rawTarget : targetArgs) {
            Path target = Path.of(rawTarget).toAbsolutePath().normalize();
            if (Files.isRegularFile(target) && isArchivePath(target)) {
                packagedArchives.add(target);
            } else if (Files.isRegularFile(target) && target.getFileName().toString().endsWith(".so")) {
                looseSoFiles.add(target);
            } else if (Files.isDirectory(target)) {
                try (Stream<Path> walk = Files.walk(target)) {
                    walk.filter(Files::isRegularFile)
                        .filter(p -> p.getFileName().toString().endsWith(".so"))
                        .sorted()
                        .forEach(looseSoFiles::add);
                }
            } else {
                errors.add("Target not found or unsupported: " + rawTarget);
            }
        }
    }

    private static boolean isArchivePath(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".apk") || name.endsWith(".aab");
    }

    private static int verifyArchive(
        String readelfPath,
        Path archive,
        Set<String> allowedAbis,
        boolean expectFullLok,
        List<String> errors
    ) throws IOException, InterruptedException {
        boolean isApk = archive.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".apk");
        int inspected = 0;
        Set<String> lokBridgeAbis = new LinkedHashSet<>();
        Set<String> lokCoreAbis = new LinkedHashSet<>();
        boolean hasFundamentalRc = false;
        boolean hasSofficeRc = false;

        try (ZipFile zip = new ZipFile(archive.toFile())) {
            List<ZipEntry> soEntries = new ArrayList<>();
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                if (name.endsWith(".so")) {
                    soEntries.add(entry);
                } else if (expectFullLok) {
                    if (FUNDAMENTAL_RC.matcher(name).find()) hasFundamentalRc = true;
                    if (SOFFICE_RC.matcher(name).find()) hasSofficeRc = true;
                }
            }

            if (soEntries.isEmpty()) {
                errors.add("No native .so libraries found inside " + archive);
                return 0;
            }

            for (ZipEntry entry : soEntries) {
                String name = entry.getName();
                Matcher matcher = ARCHIVE_SO_LAYOUT.matcher(name);
                if (!matcher.find()) {
                    errors.add("Unexpected .so layout in " + archive.getFileName() + ": " + name);
                    continue;
                }
                String abi = matcher.group(1);
                String soName = matcher.group(2);
                if (!allowedAbis.contains(abi)) {
                    errors.add("Disallowed ABI native library in " + archive.getFileName() + ": " + name
                        + " (allowed: " + allowedAbis + ")");
                } else {
                    if ("liblok_bridge.so".equals(soName)) lokBridgeAbis.add(abi);
                    if ("liblo-native-code.so".equals(soName)) lokCoreAbis.add(abi);
                }

                if (isApk && entry.getMethod() != ZipEntry.STORED) {
                    errors.add("Compressed .so inside APK (must be STORED for Android 15+ mmap): "
                        + archive.getFileName() + "!" + name);
                }

                Path tempSo = Files.createTempFile("elf16k_", ".so");
                try {
                    try (InputStream in = zip.getInputStream(entry)) {
                        Files.copy(in, tempSo, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    }
                    verifyElfFile(readelfPath, archive.getFileName() + "!" + name, tempSo, errors);
                    inspected++;
                } finally {
                    Files.deleteIfExists(tempSo);
                }
            }

            for (String requiredAbi : allowedAbis) {
                if (!lokBridgeAbis.contains(requiredAbi)) {
                    errors.add("Missing liblok_bridge.so for ABI " + requiredAbi + " in " + archive.getFileName());
                }
                if (expectFullLok && !lokCoreAbis.contains(requiredAbi)) {
                    errors.add("Missing liblo-native-code.so for ABI " + requiredAbi + " in " + archive.getFileName());
                }
            }
            if (expectFullLok && (!hasFundamentalRc || !hasSofficeRc)) {
                errors.add("Missing LibreOffice runtime assets (fundamentalrc / sofficerc) inside " + archive.getFileName());
            }
        }
        return inspected;
    }

    private static void verifyElfFile(
        String readelfPath,
        String label,
        Path soFile,
        List<String> errors
    ) throws IOException, InterruptedException {
        Process proc = new ProcessBuilder(readelfPath, "-lW", soFile.toString())
            .redirectErrorStream(true)
            .start();
        List<Long> loadAligns = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.startsWith("LOAD ")) continue;
                String[] tokens = trimmed.split("\\s+");
                if (tokens.length == 0) continue;
                String last = tokens[tokens.length - 1];
                String hex = last.startsWith("0x") || last.startsWith("0X") ? last.substring(2) : last;
                try {
                    loadAligns.add(Long.parseLong(hex, 16));
                } catch (NumberFormatException ignored) {
                    // Skip malformed line; empty loadAligns below catches unreadable ELF.
                }
            }
        }
        int exitCode = proc.waitFor();
        boolean tooSmall = loadAligns.stream().anyMatch(align -> align < PAGE_SIZE_16KB);
        if (exitCode != 0 || loadAligns.isEmpty() || tooSmall) {
            errors.add("ELF PT_LOAD alignment < 16KB in " + label + ": " + loadAligns);
        }
    }

    private static String resolveReadelfPath(Path rootDir, String explicitReadelf) throws IOException {
        if (explicitReadelf != null && !explicitReadelf.isBlank() && Files.isRegularFile(Path.of(explicitReadelf))) {
            return Path.of(explicitReadelf).toAbsolutePath().normalize().toString();
        }
        boolean isWindows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        List<String> sdkCandidates = new ArrayList<>();
        Path localProps = rootDir.resolve("local.properties");
        if (Files.isRegularFile(localProps)) {
            Properties props = new Properties();
            try (InputStream in = new FileInputStream(localProps.toFile())) {
                props.load(in);
            }
            String sdk = props.getProperty("sdk.dir");
            if (sdk != null && !sdk.isBlank()) sdkCandidates.add(sdk);
        }
        for (String envKey : List.of("ANDROID_HOME", "ANDROID_SDK_ROOT")) {
            String val = System.getenv(envKey);
            if (val != null && !val.isBlank()) sdkCandidates.add(val);
        }

        Set<String> targetNames = isWindows
            ? Set.of("llvm-readelf.exe", "llvm-readelf")
            : Set.of("llvm-readelf");

        for (String sdk : new LinkedHashSet<>(sdkCandidates)) {
            Path ndkDir = Path.of(sdk, "ndk");
            if (!Files.isDirectory(ndkDir)) continue;
            List<Path> versionDirs;
            try (Stream<Path> list = Files.list(ndkDir)) {
                versionDirs = list.filter(Files::isDirectory)
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
            }
            for (Path versionDir : versionDirs) {
                try (Stream<Path> walk = Files.walk(versionDir, 6)) {
                    Path found = walk.filter(Files::isRegularFile)
                        .filter(p -> targetNames.contains(p.getFileName().toString()))
                        .findFirst()
                        .orElse(null);
                    if (found != null) return found.toAbsolutePath().normalize().toString();
                } catch (IOException ignored) {
                    // Continue searching other NDK versions.
                }
            }
        }

        String lookupCmd = isWindows ? "where.exe" : "which";
        List<String> pathCandidates = isWindows
            ? List.of("llvm-readelf.exe", "llvm-readelf", "readelf.exe", "readelf")
            : List.of("llvm-readelf", "readelf");
        for (String candidate : pathCandidates) {
            try {
                Process proc = new ProcessBuilder(lookupCmd, candidate).start();
                String firstLine;
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    firstLine = reader.lines().map(String::trim).filter(s -> !s.isEmpty()).findFirst().orElse(null);
                }
                if (proc.waitFor() == 0 && firstLine != null && new File(firstLine).isFile()) {
                    return firstLine;
                }
            } catch (Exception ignored) {
                // Try next PATH candidate.
            }
        }
        return null;
    }
}
