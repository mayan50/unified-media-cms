package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.product.BookTaskResumption;
import com.unifiedmedia.cms.repository.PipelineTaskRepository;
import com.unifiedmedia.cms.entity.PipelineTask;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real Spring proxy, not a direct Java call pretending to test @Async. */
class BookTaskResumptionAsyncTest {
    @Configuration @EnableAsync
    static class Config {
        @Bean BookTaskResumption resume(PipelineJobService jobs,PipelineTaskRepository tasks){return new BookTaskResumption(jobs,tasks);}
        @Bean ThreadPoolTaskExecutor pipelineTaskExecutor(){
            var pool=new ThreadPoolTaskExecutor();pool.setCorePoolSize(1);pool.setMaxPoolSize(1);
            pool.setQueueCapacity(0);pool.setThreadNamePrefix("resume-test-");return pool;
        }
    }

    private AnnotationConfigApplicationContext context() {
        var context=new AnnotationConfigApplicationContext();
        // Register collaborators as ready singletons; do not inject production fields into mocks.
        context.getBeanFactory().registerSingleton("jobs",mock(PipelineJobService.class));
        context.getBeanFactory().registerSingleton("tasks",mock(PipelineTaskRepository.class));
        context.register(Config.class);context.refresh();return context;
    }

    @Test void asyncReturnsWhileWorkerBlockedAndPoolRejectionRemainsVisible() throws Exception {
        try(var context=context()) {
            var jobs=context.getBean(PipelineJobService.class);var resume=context.getBean(BookTaskResumption.class);
            var task=UUID.randomUUID();var run=UUID.randomUUID();
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);var done=new CountDownLatch(1);
            doAnswer(call->{entered.countDown();try{assertThat(release.await(5,TimeUnit.SECONDS)).isTrue();}finally{done.countDown();}return null;})
                    .when(jobs).executeBookTask(task,run);
            var caller=Executors.newSingleThreadExecutor();
            try {
                caller.submit(()->resume.resumeTask(task,run)).get(2,TimeUnit.SECONDS);
                assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
                assertThat(done.getCount()).isEqualTo(1);
                assertThatThrownBy(()->resume.resumeTask(UUID.randomUUID(),run))
                        .isInstanceOf(org.springframework.core.task.TaskRejectedException.class);
            } finally {release.countDown();caller.shutdownNow();assertThat(done.await(2,TimeUnit.SECONDS)).isTrue();}
            verify(jobs,times(1)).executeBookTask(task,run);
            verifyNoInteractions(context.getBean(PipelineTaskRepository.class));
        }
    }

    @Test void synchronousEntryWaitsForCompletionEvenThroughSpringProxy() throws Exception {
        try(var context=context()) {
            var jobs=context.getBean(PipelineJobService.class);var tasks=context.getBean(PipelineTaskRepository.class);
            var resume=context.getBean(BookTaskResumption.class);var task=UUID.randomUUID();var run=UUID.randomUUID();
            var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
            doAnswer(call->{entered.countDown();assertThat(release.await(5,TimeUnit.SECONDS)).isTrue();return null;}).when(jobs).executeBookTask(task,run);
            when(tasks.findById(task)).thenReturn(Optional.of(PipelineTask.builder().id(task).status("WARN").build()));
            var caller=Executors.newSingleThreadExecutor();
            try {
                var result=caller.submit(()->resume.resumeTaskSync(task,run));
                assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();assertThat(result.isDone()).isFalse();verifyNoInteractions(tasks);
                release.countDown();assertThat(result.get(2,TimeUnit.SECONDS).taskStatus()).isEqualTo("WARN");
            } finally {release.countDown();caller.shutdownNow();}
        }
    }
}
