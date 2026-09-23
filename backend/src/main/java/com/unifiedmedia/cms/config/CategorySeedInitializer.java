package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.repository.CategoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 分类种子数据初始化器 — 检测 categories 表为空时自动导入受控词表。
 * <p>
 * 数据来源：旧项目 media-asset-pipeline 的 categorys.json。
 * 设计原则：分类控死（严格受控词表），确保 LLM 打标时有一致的分类标准。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CategorySeedInitializer {

    private final CategoryRepository categoryRepository;

    /**
     * 书籍分类受控词表 — 从旧项目 categorys.json 导入，去除不适宜的分类。
     * 分类是系统检索的骨架，放任 LLM 自由发挥会导致极度碎片化。
     */
    private static final List<String> BOOK_CATEGORIES = List.of(
            "恋爱", "爱情", "言情", "古代言情", "现代言情", "玄幻言情", "浪漫青春",
            "青春文学", "仙侠奇缘", "纯爱", "耽美", "百合", "无CP",
            "格斗", "动作", "体育", "运动", "游戏竞技",
            "军事", "超自然", "科幻", "科幻空间", "幻想未来",
            "奇幻", "玄幻", "仙侠", "武侠", "传奇", "冒险", "机甲",
            "悬疑", "推理", "惊悚", "恐怖",
            "历史", "架空历史", "近代现代",
            "现实", "都市", "校园", "日常",
            "后宫", "悲剧", "喜剧",
            "文学", "小说", "轻小说", "短篇", "传记",
            "散文", "寓言", "童话", "儿童小说"
    );

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void initSeedCategories() {
        long count = categoryRepository.count();
        if (count > 0) {
            log.info("[CategorySeedInitializer] categories 表已有 {} 条数据，跳过种子初始化", count);
            return;
        }

        log.info("[CategorySeedInitializer] categories 表为空，开始导入受控词表...");
        int imported = 0;
        for (String name : BOOK_CATEGORIES) {
            // 避免重复
            if (categoryRepository.findByNameAndMediaType(name, "BOOK").isEmpty()) {
                Category cat = Category.builder()
                        .name(name)
                        .mediaType("BOOK")
                        .build();
                categoryRepository.save(cat);
                imported++;
            }
        }
        log.info("[CategorySeedInitializer] ✅ 受控分类词表导入完成，共 {} 条", imported);
    }
}
