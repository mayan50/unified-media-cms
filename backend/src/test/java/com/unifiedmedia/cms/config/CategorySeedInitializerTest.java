package com.unifiedmedia.cms.config;

import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.pipeline.core.BookTaxonomy;
import com.unifiedmedia.cms.repository.CategoryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * W1（2026-11-04 复审）：启动分类初始化必须只复用 core book-taxonomy.json，
 * 不维护第二份硬编码词表；非空库不覆盖，重复启动幂等；建议词不是白名单。
 */
@ExtendWith(MockitoExtension.class)
class CategorySeedInitializerTest {

    private static final List<String> JSON_CATEGORIES = BookTaxonomy.suggestions("categories");

    @Mock
    CategoryRepository categoryRepository;

    @Test
    void emptyLibrarySeedsExactlyTheCoreJsonCategoriesAsBook() {
        when(categoryRepository.count()).thenReturn(0L);
        when(categoryRepository.findByNameAndMediaType(any(), eq("BOOK"))).thenReturn(Optional.empty());

        new CategorySeedInitializer(categoryRepository).initSeedCategories();

        var captor = ArgumentCaptor.forClass(Category.class);
        verify(categoryRepository, times(JSON_CATEGORIES.size())).save(captor.capture());
        var saved = captor.getAllValues();
        assertThat(saved).extracting(Category::getName)
                .containsExactlyElementsOf(JSON_CATEGORIES);
        assertThat(saved).allMatch(c -> "BOOK".equals(c.getMediaType()));
        // 不允许继续夹带独立维护的旧硬编码表：数量以 JSON 为准
        assertThat(JSON_CATEGORIES).hasSize(104);
        // 旧 53 项硬编码表中曾存在、而 core JSON 没有的词不得被重新引入
        // （旧表与 JSON 的真实差异项共 15 个，如 恋爱/纯爱/格斗/超自然/机甲/日常 等）
        assertThat(saved).extracting(Category::getName)
                .doesNotContain("格斗", "超自然", "机甲", "恋爱", "纯爱");
    }

    @Test
    void nonEmptyLibraryIsLeftUntouchedIncludingManualAndUnknownTerms() {
        when(categoryRepository.count()).thenReturn(3L);

        new CategorySeedInitializer(categoryRepository).initSeedCategories();

        verify(categoryRepository, never()).save(any());
        verify(categoryRepository, never()).delete(any());
    }

    @Test
    void repeatedStartupAfterSeedingIsIdempotentAndNeverDeletes() {
        // 第一次：空库写入；第二次：count 已为词表数量，整体跳过
        var currentCount = new AtomicLong(0);
        var stored = new ArrayList<Category>();
        when(categoryRepository.count()).thenAnswer(inv -> currentCount.get());
        when(categoryRepository.findByNameAndMediaType(any(), eq("BOOK")))
                .thenAnswer(inv -> stored.stream()
                        .filter(c -> c.getName().equals(inv.getArgument(0))).findFirst()
                        .map(Optional::of).orElse(Optional.empty()));
        when(categoryRepository.save(any())).thenAnswer(inv -> {
            Category c = inv.getArgument(0);
            stored.add(c);
            currentCount.set(stored.size());
            return c;
        });

        var initializer = new CategorySeedInitializer(categoryRepository);
        initializer.initSeedCategories();
        initializer.initSeedCategories();

        assertThat(stored).hasSize(JSON_CATEGORIES.size());
        verify(categoryRepository, times(JSON_CATEGORIES.size())).save(any());
        verify(categoryRepository, never()).delete(any());
    }

    @Test
    void partialRowsDoNotTriggerOverwriteAndJsonDuplicatesAreAbsent() {
        // 只要表非空（哪怕只有 1 个人工词）就不补写、不改名：未知人工词保留
        when(categoryRepository.count()).thenReturn(1L);
        new CategorySeedInitializer(categoryRepository).initSeedCategories();
        verify(categoryRepository, never()).save(any());

        assertThat(JSON_CATEGORIES).doesNotHaveDuplicates();
    }
}
