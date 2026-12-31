package com.mcduel.card;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Host-wide definitions. Only recipe data belongs in the file sent to other hosts. */
public final class StructureFile {
    public static final String FILE="structure_decks.json";
    private static final Gson JSON=new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Path file;
    private String source;

    private record Recipe(UUID id,String name,int cover,List<Integer> main,List<Integer> extra,List<Integer> side) {
        Recipe(DeckBook.Entry e) { this(e.id(),e.name(),e.cover(),e.deck().main(),e.deck().extra(),e.deck().side()); }
        DeckBook.Entry entry() { return new DeckBook.Entry(id,name,cover,new Deck(main,extra,side)); }
    }
    private record Library(List<Recipe> structures,RewardNumbers rewards) {}
    private RewardNumbers rewards=RewardNumbers.EMPTY;
    private RewardNumbers numbered(DeckBook book) {
        return rewards.update(book.entries().stream().map(DeckBook.Entry::id).toList());
    }
    public int number(UUID id) { return rewards.number(id); }
    public UUID byNumber(int number) { return rewards.find(number); }

    public StructureFile(Path cards) { file=cards.resolveSibling(FILE); }

    // Card availability and the current banlist are checked when issuing a box, not when
    // importing the library: a temporarily missing card pack must not erase any recipes.
    private static void validate(DeckBook book) {
        if (book.entries().size()>DeckBook.MAX) throw new IllegalArgumentException("预组数量超出上限");
        Set<UUID> ids=new HashSet<>();
        Set<String> names=new HashSet<>();
        for (var e:book.entries()) {
            if (e.id()==null || e.id().equals(DeckBook.NONE) || !ids.add(e.id()))
                throw new IllegalArgumentException("预组编号无效或重复");
            String name=e.name();
            if (name==null || name.isBlank() || !name.equals(name.strip()) || name.length()>32 ||
                    name.codePoints().anyMatch(c->c=='§' || Character.isISOControl(c)) || !names.add(name))
                throw new IllegalArgumentException("预组名称无效或重复");
            Deck deck=e.deck();
            if (deck.main().size()>60 || deck.extra().size()>15 || deck.side().size()>15)
                throw new IllegalArgumentException("预组卡片数量超出上限");
            boolean cover=false;
            for (int i=0;i<3;i++) for (int card:deck.zone(i)) {
                if (card<=0) throw new IllegalArgumentException("预组卡号必须为正数");
                if (card==e.cover()) cover=true;
            }
            if (!cover) throw new IllegalArgumentException("预组中没有指定的标志卡");
        }
    }
    private static String encode(DeckBook book,RewardNumbers numbers) {
        validate(book);
        return JSON.toJson(new Library(book.entries().stream().map(Recipe::new).toList(),numbers))+"\n";
    }
    private String read() throws IOException {
        if (Files.size(file)>1024*1024) throw new IOException("预组文件过大");
        return Files.readString(file);
    }
    public DeckBook load(DeckBook previous,boolean legacy) throws IOException {
        if (Files.notExists(file)) {
            Files.createDirectories(file.getParent());
            var numbers=numbered(previous);
            String initial=encode(previous,numbers);
            Files.writeString(file,initial,StandardOpenOption.CREATE_NEW);
            rewards=numbers; source=initial;
            return previous;
        }
        String text=read();
        DeckBook loaded;
        try {
            var library=JSON.fromJson(text,Library.class);
            loaded=new DeckBook(library.structures().stream().map(Recipe::entry).toList(),DeckBook.NONE);
            validate(loaded);
            rewards=library.rewards()==null?RewardNumbers.EMPTY:library.rewards();
        } catch (RuntimeException ex) { throw new IOException("预组文件格式错误",ex); }
        source=text;
        if (legacy && !previous.entries().isEmpty() && !previous.equals(loaded)) {
            // A fresh world may have created an empty file before an older world was opened.
            if (loaded.entries().isEmpty()) {
                save(previous);
                return previous;
            }
            // A different host library is already installed. Keep the old world's recipes separately.
            String backup=encode(previous,numbered(previous));
            Files.writeString(Files.createTempFile(file.getParent(),"structure_decks-legacy-",".json"),backup);
        }
        if (!numbered(loaded).equals(rewards)) save(loaded);
        return loaded;
    }
    public void save(DeckBook book) throws IOException {
        var numbers=numbered(book);
        String text=encode(book,numbers);
        Path temp=Files.createTempFile(file.getParent(),"structures-",".tmp");
        try {
            Files.writeString(temp,text);
            if (source==null || Files.notExists(file) || !source.equals(read()))
                throw new IllegalArgumentException("预组文件已变化，请执行 /mcduel cards reload");
            try { Files.move(temp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING); }
            rewards=numbers; source=text;
        } finally { Files.deleteIfExists(temp); }
    }
}
