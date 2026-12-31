package com.mcduel.card;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Plain YDK, not a grant: IDs and order only. Never read paths or counts from a comment. */
public final class Ydk {
    private static final int MAX=32768;
    private static final List<String> MARKERS=List.of("#main","#extra","!side");
    private Ydk() {}

    public static String encode(Deck deck) { return "#created by MCDUEL\n"+deck.ydk(); }
    public static Deck parse(String code) {
        if (code.length()>MAX) throw new IllegalArgumentException("卡组码过长，最多 32 KB");
        var parts=List.of(new ArrayList<Integer>(),new ArrayList<Integer>(),new ArrayList<Integer>());
        int zone=-1,lineNo=0;
        for (String raw:code.replaceFirst("^\uFEFF","").split("\\R")) {
            lineNo++;
            String line=raw.strip();
            if (line.isEmpty()) continue;
            int next=MARKERS.indexOf(line.toLowerCase(Locale.ROOT));
            if (next>=0) {
                if (next<=zone || zone<0 && next!=0) throw new IllegalArgumentException("第 "+lineNo+" 行分区重复或顺序不对，请从 #main 开始");
                zone=next;
            } else if (!line.startsWith("#")) {
                if (zone<0) throw new IllegalArgumentException("请粘贴包含 #main 的完整 YDK 卡组码");
                int id;
                try { id=Integer.parseInt(line); }
                catch (NumberFormatException e) { id=0; }
                if (id<=0 || line.startsWith("+")) throw new IllegalArgumentException("第 "+lineNo+" 行不是有效卡号");
                if (parts.get(zone).size()>=(zone==0?60:15))
                    throw new IllegalArgumentException(switch(zone) {case 0->"主卡组最多 60 张";case 1->"额外卡组最多 15 张";default->"副卡组最多 15 张";});
                parts.get(zone).add(id);
            }
        }
        Deck deck=new Deck(parts.get(0),parts.get(1),parts.get(2));
        if (deck.equals(Deck.EMPTY)) throw new IllegalArgumentException("没有读到卡片，请检查卡组码");
        return deck;
    }
    public static Deck read(Path file) throws IOException {
        if (!file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".ydk") || !Files.isRegularFile(file))
            throw new IllegalArgumentException("请选择一个 .ydk 卡组文件");
        try (var in=Files.newInputStream(file)) {
            byte[] bytes=in.readNBytes(MAX+1);
            if (bytes.length>MAX) throw new IllegalArgumentException("文件过大，最多 32 KB");
            return parse(new String(bytes,StandardCharsets.UTF_8));
        }
    }
    public static String title(String raw) {
        String s=raw.replaceAll("[\\p{Cc}§]","").strip();
        if (s.isBlank()) return "导入卡组";
        if (s.length()<=32) return s;
        return s.substring(0,Character.isHighSurrogate(s.charAt(31))?31:32);
    }
    public static Path export(Path dir,String name,Deck deck) throws IOException {
        Files.createDirectories(dir);
        String base=title(name).replaceAll("[\\\\/:*?\"<>|.]","_");
        if (base.matches("(?i)CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]")) base="_"+base;
        for (int i=1;i<=999;i++) {
            Path file=dir.resolve(base+(i==1?"":" ("+i+")")+".ydk");
            try { return Files.writeString(file,encode(deck),StandardOpenOption.CREATE_NEW); }
            catch (FileAlreadyExistsException ignored) { }
        }
        throw new IOException("同名卡组文件过多");
    }
}
