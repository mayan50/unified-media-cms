package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.pipeline.core.BookTaxonomy;
import com.unifiedmedia.cms.repository.CategoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 分类初始化器 — 仅当 categories 表为空时写入内置建议词。
 * <p>
 * 唯一词表来源是 pipeline-core 的 {@code taxonomy/book-taxonomy.json}，经
 * {@link BookTaxonomy#suggestions(String)} 读取（当前 104 个书籍分类），
 * 本类不再维护第二份硬编码词表（依据 2026-11-04 W1 复审决定）。
 * <p>
 * 边界：
 * <ul>
 *   <li>表非空即整体跳过：人工词条、未知词条、既有非空库一律不覆盖、不删除；</li>
 *   <li>建议词不是白名单，采用归一化允许任何有据新词入库；</li>
 *   <li>清库事务结束时 categories 仍为 0；这些内置项只在服务启动后出现，
 *       复机核对以 core JSON 为准，不与业务作品数据混算。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CategorySeedInitializer {

    static final String MEDIA_TYPE_BOOK = "BOOK";

    private final CategoryRepository categoryRepository;

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void initSeedCategories() {
        long count = categoryRepository.count();
        if (count > 0) {
            log.info("[CategorySeedInitializer] categories 表已有 {} 条数据（含人工/未知词条），跳过内置初始化", count);
            return;
        }

        var builtIn = BookTaxonomy.suggestions("categories");
        log.info("[CategorySeedInitializer] categories 表为空，按 core book-taxonomy.json 写入 {} 个内置分类建议...", builtIn.size());
        int imported = 0;
        for (String name : builtIn) {
            // 唯一约束为 (name, media_type)；空库再跑/并发启动时仍避免重复写入
            if (categoryRepository.findByNameAndMediaType(name, MEDIA_TYPE_BOOK).isEmpty()) {
                categoryRepository.save(Category.builder()
                        .name(name)
                        .mediaType(MEDIA_TYPE_BOOK)
                        .build());
                imported++;
            }
        }
        log.info("[CategorySeedInitializer] 内置分类建议写入完成，共 {} 条（来源：book-taxonomy.json）", imported);
    }
}
