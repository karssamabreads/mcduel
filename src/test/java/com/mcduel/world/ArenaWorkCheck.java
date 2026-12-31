package com.mcduel.world;

import java.nio.file.*;

public final class ArenaWorkCheck {
    public static void verify(Path home) throws Exception {
        Files.createDirectories(home);
        Path legacy=home.resolve("arena-112233"), busy=home.resolve("arena-77"), partial=home.resolve("arena-88");
        var root=legacy.resolve("mcduel-runtime");
        Files.createFile(Files.createDirectories(root.resolve("sidecar")).resolve("world_bridge.py"));
        var decks=Files.createDirectories(root.resolve("ygopro/deck"));
        Files.createFile(decks.resolve("Seat0.ydk")); Files.createFile(decks.resolve("Seat1.ydk"));
        var interrupted=home.resolve("arena-89/mcduel-runtime/python");
        Files.createDirectories(interrupted.resolve("Lib"));
        Files.createFile(interrupted.resolve("python.exe"));
        Files.createFile(interrupted.resolve("LICENSE.txt"));
        var other=Files.createFile(Files.createDirectories(home.resolve("arena-99")).resolve("my-notes"));
        var config=Files.createFile(home.resolve("structure_decks.json"));
        var keep=Files.createFile(Files.createDirectories(home.resolve("arena-backup")).resolve(".mcduel-arena.lock"));
        try (var lease=ArenaWork.acquire(Files.createDirectories(partial))) {
            if (lease==null) throw new AssertionError();
        }
        if (!System.getProperty("os.name").startsWith("Windows")) {
            Files.createSymbolicLink(root.resolve("unrelated"),config.toAbsolutePath());
            Files.createSymbolicLink(home.resolve("arena-100"),other.getParent().toAbsolutePath());
        }
        try (var lease=ArenaWork.acquire(Files.createDirectories(busy))) {
            ArenaWork.cleanup(home);
            if (lease==null || !Files.isDirectory(busy) || Files.exists(legacy) || Files.exists(partial)
                    || Files.exists(home.resolve("arena-89"))) throw new AssertionError();
        }
        ArenaWork.cleanup(home);
        if (Files.exists(busy) || !Files.exists(config) || !Files.exists(other) || !Files.exists(keep)) throw new AssertionError();
        System.out.println("启动清理：旧目录、未完整解压、占用锁、相似目录及配置保护通过");
    }
}
