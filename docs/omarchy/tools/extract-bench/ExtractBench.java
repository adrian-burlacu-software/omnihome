import com.github.luben.zstd.ZstdInputStream;
import com.phoshdroid.app.extraction.AssetExtractor;
import com.phoshdroid.app.extraction.LinkCreator;
import com.phoshdroid.app.extraction.OsLinkCreator;
import com.phoshdroid.app.extraction.ZstdFrameInputStream;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import kotlin.Unit;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

/**
 * Runs the app's own AssetExtractor outside the app, so the first-start extraction can be
 * timed on a device without an APK build and without touching an installed guest.
 *
 *   ExtractBench <mode> <archive> <entry|-> <scratch dir> [runs]
 *
 * archive is the image itself, or an APK whose stored entry (assets/rootfs.bin) is the
 * image. Modes split the run into its parts:
 *   digest   read the asset and hash it
 *   decode   read and decompress it
 *   parse    decompress and walk the tar members, reading every byte, writing nothing
 *   frames   decompress through the extractor's frame reader, which decodes the frames
 *            of a framed image side by side
 *   extract  AssetExtractor.extract into <scratch dir>/tree
 * With OMDROID_BENCH_TREE_DIGEST set, extract also prints one digest of the whole tree, so
 * two builds of the extractor can be shown to write the same files.
 * OMDROID_BENCH_DECODERS and OMDROID_BENCH_FRAME_MIB set the frame decoders and the frame
 * budget in MiB for frames and extract; without them extract uses the extractor's own.
 * The tree is removed before and after each extract run. Only a scratch directory whose
 * name contains "omdroid-extract-bench" is accepted, and nothing outside it is touched.
 */
public final class ExtractBench {
    private static final int CHUNK = 256 * 1024;

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("usage: ExtractBench <digest|decode|parse|frames|extract> <archive> <entry|-> <scratch dir> [runs]");
            System.exit(2);
        }
        String mode = args[0];
        File archive = new File(args[1]);
        String entry = args[2];
        File scratch = new File(args[3]).getAbsoluteFile();
        int runs = args.length > 4 ? Integer.parseInt(args[4]) : 1;
        if (!scratch.getName().contains("omdroid-extract-bench") || Files.isSymbolicLink(scratch.toPath())) {
            throw new IllegalArgumentException("scratch dir must be a real directory named *omdroid-extract-bench*");
        }
        System.out.println("vm=" + System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version")
            + " cpus=" + Runtime.getRuntime().availableProcessors() + " mode=" + mode + " entry=" + entry);
        for (int run = 1; run <= runs; run++) {
            long started = System.nanoTime();
            String detail;
            switch (mode) {
                case "digest": detail = digest(archive, entry); break;
                case "decode": detail = decode(archive, entry); break;
                case "parse": detail = parse(archive, entry); break;
                case "frames": detail = frames(archive, entry); break;
                case "extract": detail = extract(archive, entry, scratch); break;
                default: throw new IllegalArgumentException("unknown mode " + mode);
            }
            System.out.println("run=" + run + " " + detail + " total_ms=" + (System.nanoTime() - started) / 1_000_000);
        }
    }

    private static InputStream open(File archive, String entry) throws IOException {
        if ("-".equals(entry)) return new FileInputStream(archive);
        final ZipFile zip = new ZipFile(archive);
        ZipEntry member = zip.getEntry(entry);
        if (member == null) throw new IOException(entry + " is not in " + archive);
        if (member.getMethod() != ZipEntry.STORED) throw new IOException(entry + " is not stored uncompressed");
        final InputStream in = zip.getInputStream(member);
        return new InputStream() {
            @Override public int read() throws IOException { return in.read(); }
            @Override public int read(byte[] b, int off, int len) throws IOException { return in.read(b, off, len); }
            @Override public void close() throws IOException { in.close(); zip.close(); }
        };
    }

    private static InputStream decompress(BufferedInputStream in) throws IOException {
        in.mark(4);
        byte[] magic = new byte[4];
        int read = 0;
        while (read < 4) {
            int n = in.read(magic, read, 4 - read);
            if (n < 0) break;
            read += n;
        }
        in.reset();
        if (read >= 2 && (magic[0] & 0xff) == 0x1f && (magic[1] & 0xff) == 0x8b) return new GZIPInputStream(in);
        return new ZstdInputStream(in);
    }

    private static String digest(File archive, String entry) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[CHUNK];
        long bytes = 0;
        long started = System.nanoTime();
        try (InputStream in = open(archive, entry)) {
            for (int n; (n = in.read(buffer)) >= 0; ) { sha.update(buffer, 0, n); bytes += n; }
        }
        return "ms=" + ms(started) + " asset_bytes=" + bytes + " sha256=" + hex(sha.digest()).substring(0, 12);
    }

    private static String decode(File archive, String entry) throws Exception {
        byte[] buffer = new byte[CHUNK];
        long bytes = 0;
        long started = System.nanoTime();
        try (InputStream in = decompress(new BufferedInputStream(open(archive, entry)))) {
            for (int n; (n = in.read(buffer)) >= 0; ) bytes += n;
        }
        return "ms=" + ms(started) + " expanded_bytes=" + bytes;
    }

    private static String parse(File archive, String entry) throws Exception {
        byte[] buffer = new byte[CHUNK];
        long bytes = 0;
        int members = 0;
        long started = System.nanoTime();
        try (TarArchiveInputStream tar = new TarArchiveInputStream(decompress(new BufferedInputStream(open(archive, entry))))) {
            for (TarArchiveEntry member; (member = tar.getNextEntry()) != null; ) {
                members++;
                for (int n; (n = tar.read(buffer)) > 0; ) bytes += n;
            }
        }
        return "ms=" + ms(started) + " members=" + members + " file_bytes=" + bytes;
    }

    private static String frames(File archive, String entry) throws Exception {
        byte[] buffer = new byte[CHUNK];
        long bytes = 0;
        int decoders = envInt("OMDROID_BENCH_DECODERS", 3);
        long budget = (long) envInt("OMDROID_BENCH_FRAME_MIB", 64) << 20;
        long started = System.nanoTime();
        ZstdFrameInputStream in = new ZstdFrameInputStream(
            new BufferedInputStream(open(archive, entry)), decoders, budget, "guest-image-decoder");
        try {
            for (int n; (n = in.read(buffer)) >= 0; ) bytes += n;
        } finally {
            in.close();
        }
        return "ms=" + ms(started) + " expanded_bytes=" + bytes + " frames=" + in.getParallelFrames()
            + " streamed=" + in.getStreamed() + " peak_mib=" + (in.getPeakHeldBytes() >> 20)
            + " decoders=" + decoders + " budget_mib=" + (budget >> 20);
    }

    private static int envInt(String name, int fallback) {
        String value = System.getenv(name);
        return value == null || value.isEmpty() ? fallback : Integer.parseInt(value);
    }

    private static String extract(File archive, String entry, File scratch) throws Exception {
        File tree = new File(scratch, "tree");
        long started = System.nanoTime();
        removeTree(tree);
        long removedBefore = ms(started);
        if (!tree.mkdirs()) throw new IOException("cannot create " + tree);
        AssetExtractor extractor = newExtractor();
        started = System.nanoTime();
        String sha;
        try (InputStream in = open(archive, entry)) {
            sha = extractor.extract(in, -1L, tree, name -> false, percent -> Unit.INSTANCE);
        }
        long extractMs = ms(started);
        final long[] counts = new long[3];
        Files.walkFileTree(tree.toPath(), new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isSymbolicLink()) counts[1]++; else { counts[0]++; counts[2] += attrs.size(); }
                return FileVisitResult.CONTINUE;
            }
        });
        String digest = System.getenv("OMDROID_BENCH_TREE_DIGEST") != null ? " tree=" + treeDigest(tree) : "";
        started = System.nanoTime();
        removeTree(tree);
        return "ms=" + extractMs + digest + " files=" + counts[0] + " symlinks=" + counts[1] + " file_bytes=" + counts[2]
            + " skipped_links=" + extractor.getSkippedLinks() + " frames=" + extractor.getParallelFrames()
            + " sha256=" + sha.substring(0, 12)
            + " cleanup_ms=" + (removedBefore + ms(started));
    }

    /**
     * The production extractor on a device. A desktop JVM has no android.system.Os, so
     * there the links are made through java.nio with the same replace-if-present rule.
     */
    private static AssetExtractor newExtractor() {
        boolean device = "Dalvik".equals(System.getProperty("java.vm.name"));
        boolean tuned = System.getenv("OMDROID_BENCH_DECODERS") != null || System.getenv("OMDROID_BENCH_FRAME_MIB") != null;
        if (device && !tuned) return new AssetExtractor();
        LinkCreator links = device ? OsLinkCreator.INSTANCE : (target, link) -> {
            Path path = Paths.get(link);
            try {
                try {
                    Files.createSymbolicLink(path, Paths.get(target));
                } catch (FileAlreadyExistsException present) {
                    Files.delete(path);
                    Files.createSymbolicLink(path, Paths.get(target));
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        };
        if (!tuned) return new AssetExtractor(links);
        int writers = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
        return new AssetExtractor(links, writers, envInt("OMDROID_BENCH_DECODERS", 3),
            (long) envInt("OMDROID_BENCH_FRAME_MIB", 64) << 20);
    }

    /**
     * One digest for the whole tree: every path with its kind, and for a file its size,
     * execute bits and content hash, for a link its target. Two extractors that print the
     * same value wrote the same tree.
     */
    private static String treeDigest(File tree) throws Exception {
        final Path base = tree.toPath();
        final List<String> lines = new ArrayList<>();
        final byte[] buffer = new byte[CHUNK];
        Files.walkFileTree(base, new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                lines.add(base.relativize(dir) + "|dir");
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String name = base.relativize(file).toString();
                if (attrs.isSymbolicLink()) {
                    lines.add(name + "|link|" + Files.readSymbolicLink(file));
                    return FileVisitResult.CONTINUE;
                }
                MessageDigest sha;
                try { sha = MessageDigest.getInstance("SHA-256"); } catch (Exception e) { throw new IOException(e); }
                try (InputStream in = Files.newInputStream(file)) {
                    for (int n; (n = in.read(buffer)) >= 0; ) sha.update(buffer, 0, n);
                }
                StringBuilder execute = new StringBuilder();
                Set<PosixFilePermission> modes = Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS);
                execute.append(modes.contains(PosixFilePermission.OWNER_EXECUTE) ? 'x' : '-')
                    .append(modes.contains(PosixFilePermission.GROUP_EXECUTE) ? 'x' : '-')
                    .append(modes.contains(PosixFilePermission.OTHERS_EXECUTE) ? 'x' : '-');
                lines.add(name + "|file|" + attrs.size() + "|" + execute + "|" + hex(sha.digest()));
                return FileVisitResult.CONTINUE;
            }
        });
        Collections.sort(lines);
        MessageDigest all = MessageDigest.getInstance("SHA-256");
        for (String line : lines) all.update((line + "\n").getBytes(StandardCharsets.UTF_8));
        return hex(all.digest()).substring(0, 16) + "/" + lines.size();
    }

    /** Removes the bench's own tree; never follows a link out of it. */
    private static void removeTree(File tree) throws IOException {
        if (!Files.exists(tree.toPath(), LinkOption.NOFOLLOW_LINKS)) return;
        if (!tree.getName().equals("tree") || !tree.getParentFile().getName().contains("omdroid-extract-bench")) {
            throw new IOException("refusing to remove " + tree);
        }
        Files.walkFileTree(tree.toPath(), new SimpleFileVisitor<Path>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                if (error != null) throw error;
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static long ms(long startedNanos) { return (System.nanoTime() - startedNanos) / 1_000_000; }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(String.format("%02x", b));
        return out.toString();
    }
}
