package com.mcduel.world;

import com.mcduel.card.Deck;
import com.mcduel.network.DuelWire;
import net.neoforged.fml.loading.FMLPaths;
import org.slf4j.LoggerFactory;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.zip.ZipInputStream;

/** The engine is a child of the logical server, never a public socket or a client host. */
final class WorldEngine implements AutoCloseable {
    record Output(int channel, byte[] data) {}
    final ArrayBlockingQueue<Output> output = new ArrayBlockingQueue<>(12);
    private final ArrayBlockingQueue<String> input = new ArrayBlockingQueue<>(32);
    private volatile Process process;
    private volatile boolean closed;
    private final Thread worker;

    WorldEngine(UUID id, Path cards, Deck first, Deck second) {
        worker = Thread.ofPlatform().daemon().name("mcduel-core-"+id).start(()->run(id,cards,first,second));
    }
    void submit(String action) { if (!closed) input.offer(action+"\n"); }
    private void run(UUID id, Path cards, Deck first, Deck second) {
        Path work=null;
        FileChannel lease=null;
        Thread writer=null;
        try {
            if (!System.getProperty("os.name", "").startsWith("Windows") || !System.getProperty("os.arch", "").matches("amd64|x86_64")) {
                fail("原规则引擎需要 Windows x64 主机。其他玩家仍可正常游玩世界。");
                return;
            }
            Path home=FMLPaths.CONFIGDIR.get().resolve("mcduel").toAbsolutePath();
            Path logs=home.resolve("logs/world");
            Files.createDirectories(logs);
            work=Files.createTempDirectory(home,"arena-");
            lease=ArenaWork.acquire(work);
            if (lease==null) throw new IOException("对局目录正被使用");
            Path root=unpack(work);
            Path decks=Files.createDirectories(root.resolve("ygopro/deck"));
            Files.writeString(decks.resolve("Seat0.ydk"),first.ydk());
            Files.writeString(decks.resolve("Seat1.ydk"),second.ydk());
            Path script=root.resolve("sidecar/world_bridge.py");
            try (InputStream in=resource("/assets/mcduel/textures/arena/token.png")) {
                Files.copy(in,script.resolveSibling("token.png"));
            }
            for (String file: new String[]{"world_bridge.py", "duel_ui.py", "token_rules.py", "tokens.json"}) {
                try (InputStream in=resource("/mcduel/"+file)) { Files.copy(in,script.resolveSibling(file)); }
            }
            try (InputStream in=resource("/mcduel/pendulum_watch.lua")) {
                Files.copy(in,root.resolve("ygopro/script/mcduel_pendulum.lua"));
            }
            if (closed) return;
            ProcessBuilder pb=new ProcessBuilder(root.resolve("python/python.exe").toString(),"-u","-X","utf8",
                    script.toString(),cards.toAbsolutePath().toString(),root.resolve("logs").toString());
            pb.directory(root.resolve("sidecar").toFile());
            pb.redirectError(logs.resolve(id+".log").toFile());
            Process child=pb.start();
            process=child;
            if (closed) return;
            writer=Thread.ofPlatform().daemon().name("mcduel-input-"+id).start(()->write(child));
            try (var in=new DataInputStream(new BufferedInputStream(child.getInputStream()))) {
                while (!closed) {
                    int kind=in.readUnsignedByte();
                    int size=in.readInt();
                    if (kind>5 || size<=0 || size>(kind<2 ? DuelWire.MAX_FRAME : 48000)) throw new IOException("Invalid engine output");
                    byte[] data=new byte[size];
                    in.readFully(data);
                    output.put(new Output(kind,data));
                    if (kind==3) return;
                }
            }
        } catch (Exception ex) {
            if (!closed) {
                LoggerFactory.getLogger("mcduel").warn("Duel {} stopped",id,ex);
                fail("决斗引擎未能继续，请主机检查 config/mcduel/logs/world 下的日志。");
            }
        } finally {
            if (writer!=null) writer.interrupt();
            if (process!=null) {
                process.destroyForcibly();
                Thread.interrupted();
                try { process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
            }
            if (lease!=null) try {
                try (var held=lease) {
                    if (process!=null && process.isAlive()) throw new IOException("决斗进程尚未退出");
                    ArenaWork.removeRuntime(work);
                }
                ArenaWork.finish(work);
            } catch (IOException e) { LoggerFactory.getLogger("mcduel").warn("下次启动将重试清理 {}",work,e); }
        }
    }
    private static InputStream resource(String path) throws IOException {
        InputStream in=WorldEngine.class.getResourceAsStream(path);
        if (in==null) throw new FileNotFoundException(path);
        return in;
    }
    private Path unpack(Path work) throws IOException {
        try (var zip=new ZipInputStream(new BufferedInputStream(resource("/assets/mcduel/runtime/mcduel-runtime.zip")))) {
            for (var entry=zip.getNextEntry(); entry!=null; entry=zip.getNextEntry()) {
                if (closed) throw new InterruptedIOException();
                Path dest=work.resolve(entry.getName()).normalize();
                if (!dest.startsWith(work)) throw new IOException("Invalid runtime path");
                if (entry.isDirectory()) Files.createDirectories(dest);
                else { Files.createDirectories(dest.getParent()); Files.copy(zip,dest); }
            }
        }
        return work.resolve("mcduel-runtime");
    }
    private void write(Process child) {
        try (var out=child.getOutputStream()) {
            while (!closed) {
                out.write(input.take().getBytes(StandardCharsets.US_ASCII)); out.flush();
            }
        } catch (InterruptedException | IOException ignored) { child.destroyForcibly(); }
    }
    private void fail(String message) {
        try { output.put(new Output(3,message.getBytes(StandardCharsets.UTF_8))); }
        catch (InterruptedException ignored) {}
    }
    public void close() {
        closed=true;
        if (process!=null) process.destroyForcibly();
        worker.interrupt();
    }
}
