package com.mcduel.card;

import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Only creates missing files. In particular, never create a live dummy cards.json:
 * even an empty pack would require its own rules database on the host. */
public final class CardConfig {
    private CardConfig() {}

    public static final String LIMITS_FILE="deck_limits.json";
    public static final String RARITIES_FILE="card_rarities.json";
    static Path limits(Path cards) { return cards.resolveSibling(LIMITS_FILE); }
    static Path rarities(Path cards) { return cards.resolveSibling(RARITIES_FILE); }

    public static void initialize() {
        Path cards = CardStore.resolveRoot();
        try {
            Files.createDirectories(cards);
            create(cards.resolve("cards.example.json"), """
                    {
                      "format": "mcduel-cardpack/2",
                      "cards": [
                        {"id": 12345678, "name": "示例通常怪兽", "type": 17, "alias": 0, "desc": "仅演示格式"}
                      ]
                    }
                    """);
            create(cards.resolve("卡包放这里.txt"), """
                    把完整卡包解压到这里，每包一个文件夹。不要只放压缩包，也不要把卡片填在 deck_limits.json 里。
                    例如：
                      我的卡包/cards.json            卡号、卡名、类型等卡片信息（UTF-8）
                      我的卡包/images/12345678.jpg   以卡号命名的卡图，也支持 png
                      我的卡包/closeup/12345678.png  可选的透明立绘
                      我的卡包/cdb/cards.cdb        主机决斗用的卡片数据库
                      我的卡包/script/c12345678.lua 对应的效果脚本（有需要时）
                    只加载名为 cards.json 的卡表。cards.example.json 只演示格式，不是完整卡包；不要把示例当成实卡导入。
                    编辑器按主机的 type 数字区分卡种，alias 用于同名卡。只有名字和图片不能运行决斗。
                    主机决定可用卡片；客户端可不装卡包，缺少的牌显示为未知，缺本局用牌不能参战。
                    决斗者信息终端的收藏页可打开本机卡包目录。主机用 /mcduel cards reload 重读，/mcduel cards info 查看数量。
                    主机 OP 用 /mcduel banlist 编辑禁限卡，/mcduel rarity 编辑罕贵度。默认无限制（同名合计最多 3 张）和 R。
                    主机 OP 用 /mcduel packs 制作可开启的卡包。booster_packs.json 记录编号、名称、标志卡和卡号列表。
                    主机 OP 用 /mcduel structures 制作预组，保存、修改和删除会更新 structure_decks.json，内含全部预组、标志卡和三个分区的卡号。
                    上一级目录的四份文件可单独分享。接收方须有相应卡库，每个抽卡卡池都要有 R、SR、UR。
                    先备份主机上的同名文件，再替换并用 /mcduel cards reload 刷新。预组文件整份替换，不合并，旧盒子靠预组编号识别。
                    禁限表 deck_limits.json 示例：{"limits":{"12345678":1}}。数字 0 禁止、1 限制、2 准限制、3 无限制。
                    罕贵度 card_rarities.json 示例：{"rarities":{"12345678":"UR"}}。可填 R、SR 或 UR。
                    """);
            // A missing rarity file may still be embedded in the old limits file.
            CardRules.read(cards, java.util.Map.of());
        } catch (IOException | SecurityException ex) {
            LoggerFactory.getLogger("mcduel/cards").error("无法初始化卡包目录或规则文件 {}，请检查文件内容和写入权限", cards, ex);
        }
    }

    private static void create(Path path, String content) throws IOException {
        try { Files.writeString(path, content, StandardOpenOption.CREATE_NEW); }
        catch (FileAlreadyExistsException ignored) { /* preserve local edits */ }
    }

}
