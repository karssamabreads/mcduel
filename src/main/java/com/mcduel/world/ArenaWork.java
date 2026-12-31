package com.mcduel.world;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import org.slf4j.LoggerFactory;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** A process-scoped lease: a crash releases the OS lock but leaves the marker for next launch. */
final class ArenaWork {
    private static final String LOCK=".mcduel-arena.lock", ROOT="mcduel-runtime";
    private static final org.slf4j.Logger LOG=LoggerFactory.getLogger("mcduel");

    static FileChannel acquire(Path work) throws IOException {
        FileChannel channel=FileChannel.open(work.resolve(LOCK),CREATE,WRITE,NOFOLLOW_LINKS);
        try {
            if (channel.tryLock()!=null) return channel;
        } catch (OverlappingFileLockException busy) {
            // Another arena in the same JVM holds this directory.
        } catch (IOException | RuntimeException ex) {
            channel.close(); throw ex;
        }
        channel.close(); return null;
    }

    private static boolean recognized(Path work) throws IOException {
        if (!work.getFileName().toString().matches("arena-[0-9]{1,20}") || !Files.isDirectory(work,NOFOLLOW_LINKS)) return false;
        boolean marked=false;
        try (var children=Files.newDirectoryStream(work)) {
            for (Path child:children) {
                String name=child.getFileName().toString();
                if (name.equals(ROOT) && Files.isDirectory(child,NOFOLLOW_LINKS)) continue;
                if (!name.equals(LOCK) || !Files.isRegularFile(child,NOFOLLOW_LINKS) || Files.size(child)!=0) return false;
                marked=true;
            }
        }
        if (marked) return true;
        // Old releases didn't have a lease. A name alone is not proof of ownership.
        Path root=work.resolve(ROOT);
        if (Files.isRegularFile(root.resolve("sidecar/world_bridge.py"),NOFOLLOW_LINKS)
                && Files.isRegularFile(root.resolve("ygopro/deck/Seat0.ydk"),NOFOLLOW_LINKS)
                && Files.isRegularFile(root.resolve("ygopro/deck/Seat1.ydk"),NOFOLLOW_LINKS)) return true;
        // Legacy cleanup worked in reverse name order. A locked executable
        // often left only the bundled interpreter after both decks were gone.
        return Files.isDirectory(root.resolve("python"),NOFOLLOW_LINKS)
                && Files.isRegularFile(root.resolve("python/python.exe"),NOFOLLOW_LINKS)
                && Files.isRegularFile(root.resolve("python/LICENSE.txt"),NOFOLLOW_LINKS)
                && Files.isDirectory(root.resolve("python/Lib"),NOFOLLOW_LINKS);
    }

    static void cleanup(Path home) {
        if (!Files.isDirectory(home,NOFOLLOW_LINKS)) return;
        try (var dirs=Files.newDirectoryStream(home,"arena-*")) {
            for (Path work:dirs) try {
                if (!recognized(work)) continue;
                try (var lease=acquire(work)) {
                    if (lease==null) continue;
                    // Also protect a running pre-lease engine or an orphan still exiting.
                    Path exe=work.resolve(ROOT+"/python/python.exe").toAbsolutePath();
                    try (var processes=ProcessHandle.allProcesses()) {
                        if (processes.anyMatch(p->p.info().command().map(cmd->Path.of(cmd).equals(exe)).orElse(false))) continue;
                    }
                    removeRuntime(work);
                }
                finish(work);
            } catch (IOException | RuntimeException ex) { LOG.warn("跳过暂时无法清理的对局目录 {}",work,ex); }
        } catch (IOException | RuntimeException ex) { LOG.warn("检查对局临时目录失败",ex); }
    }

    static void removeRuntime(Path work) throws IOException {
        Path root=work.resolve(ROOT);
        if (Files.notExists(root,NOFOLLOW_LINKS)) return;
        // Walk only our own subtree; never follow symbolic links or junctions.
        Files.walkFileTree(root,new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path p,BasicFileAttributes attrs) throws IOException {
                Files.delete(p); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir,IOException error) throws IOException {
                if (error!=null) throw error;
                Files.delete(dir); return FileVisitResult.CONTINUE;
            }
        });
    }
    static void finish(Path work) throws IOException {
        Files.deleteIfExists(work.resolve(LOCK));
        Files.deleteIfExists(work);
    }
}
