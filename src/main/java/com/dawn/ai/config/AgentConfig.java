package com.dawn.ai.config;

import com.dawn.ai.agent.trace.StepCollector;
import com.dawn.ai.agent.trace.StepCollectorContextAccessor;
import com.dawn.ai.exception.MaxStepsExceededException;
import com.dawn.ai.sse.StreamSinkHolderAccessor;
import io.micrometer.context.ContextRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.BatchingStrategy;
import org.springframework.ai.embedding.TokenCountBatchingStrategy;
import org.springframework.ai.tool.execution.DefaultToolExecutionExceptionProcessor;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import reactor.core.publisher.Hooks;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

@Slf4j
@Configuration
public class AgentConfig {

    @Bean
    public ToolExecutionExceptionProcessor toolExecutionExceptionProcessor() {
        ToolExecutionExceptionProcessor defaultProcessor = DefaultToolExecutionExceptionProcessor.builder().build();
        return exception -> {
            Throwable cause = exception;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            String processed;
            if (cause instanceof MaxStepsExceededException) {
                processed = cause.getMessage();
            } else {
                processed = defaultProcessor.process(exception);
            }

            String recoveryGuidance = StepCollector.consumePendingRecoveryGuidance();
            if (recoveryGuidance == null || recoveryGuidance.isBlank()) {
                return processed;
            }
            return processed == null || processed.isBlank()
                    ? recoveryGuidance
                    : processed + "\n\n" + recoveryGuidance;
        };
    }

    /**
     * SSE 流式请求专用的线程池。
     * 每个活跃的 SSE 流在整个请求期间都会独占一个线程。
     *
     * <p>用 {@link ThreadPoolExecutor.AbortPolicy}，这样过载时会直接抛出
     * {@link java.util.concurrent.RejectedExecutionException}，由 {@code ChatService}
     * 转成 {@code CAPACITY_EXCEEDED} 错误事件和 HTTP 层的 503，而不是悄悄 fallback
     * 到 Tomcat 的 servlet 线程上（那样会把它卡住整整 120 秒的 SSE timeout）。
     */
    @Bean(name = "chatStreamExecutor", destroyMethod = "shutdown")
    public ExecutorService chatStreamExecutor() {
        return new ThreadPoolExecutor(
                8, 32,
                60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(64),
                r -> {
                    Thread t = new Thread(r, "chat-stream-" + System.nanoTime());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    @Bean(name = "ragRetrievalExecutor", destroyMethod = "shutdown")
    public ExecutorService ragRetrievalExecutor() {
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                4, 16,
                60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(128),
                r -> {
                    Thread t = new Thread(r, "rag-retrieval-" + System.nanoTime());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.CallerRunsPolicy()
        );
        return new SessionAwareExecutor(pool);
    }

    /**
     * 把项目自定义的 ThreadLocal accessor 注册到 Micrometer 全局 {@link ContextRegistry}，
     * 并打开 Reactor 的自动上下文传播。方法名沿用历史命名，实际作用不止 Reactor。
     *
     * <p><b>accessor 注册到的是全局 registry，不是 Reactor。</b>谁读这个 registry，
     * 谁就能在别的线程上恢复这些 ThreadLocal。目前有三个读者：
     * <ul>
     *   <li><b>Reactor</b>：{@link Hooks#enableAutomaticContextPropagation()} 加上
     *       {@code AgentOrchestrator} 里的 {@code .contextCapture()}。流式 chunk 在 JDK HttpClient
     *       的 {@code HttpClient-N-Worker-M} 线程上到达（classpath 没有 reactor-netty，WebClient
     *       用的是 {@code JdkClientHttpConnector}），Spring AI 再把 tool 执行切到 Reactor 全局的
     *       {@code boundedElastic-*}。这两类线程都不归项目管，拿不到 executor，只能靠 Reactor Context 恢复。</li>
     *   <li><b>{@link SessionAwareExecutor}</b>：它默认的 {@code ContextSnapshotFactory} 读的是同一个
     *       registry，所以 {@code ragRetrievalExecutor} 也会带上这些 ThreadLocal。这条路不依赖 Reactor hook。</li>
     * </ul>
     *
     * <p>不读 registry 的线程池不会自动传播：{@code chatStreamExecutor}（worker 里重新 set）、
     * {@code subAgentExecutor}（手动 {@code AiInteractionContext.wrap}，StepCollector 故意隔离）、
     * {@code @Async}（数据走 event 参数）。新线程池需要传播时，用 {@link SessionAwareExecutor}
     * 或 {@code ContextExecutorService.wrap} 包一层。
     *
     * <p>registry 里还有 micrometer-observation 通过 ServiceLoader 自动注册的
     * {@code ObservationThreadLocalAccessor}，所以当前 Observation 也会一起传播。
     *
     * <p>传播的是<em>对象引用</em>，不是副本：所有线程共享同一个
     * {@link com.dawn.ai.agent.trace.StepCollectorContext}，步骤计数与收集结果跨线程一致，
     * 代价是这个对象必须线程安全。
     *
     * <p>注意：ApplicationRunner 在内嵌 Web 容器启动之后才执行，启动瞬间有一个很短的窗口，
     * 这期间进来的请求还拿不到这些 accessor。
     */
    @Bean
    public ApplicationRunner enableReactorContextPropagation() {
        return args -> {
            // 注册到全局 ContextRegistry：Reactor 和 SessionAwareExecutor 都从这里读 accessor
            ContextRegistry registry = ContextRegistry.getInstance()
                    .registerThreadLocalAccessor(new StepCollectorContextAccessor())
                    .registerThreadLocalAccessor(new AiInteractionContextAccessor())
                    .registerThreadLocalAccessor(new StreamSinkHolderAccessor());
            // 只影响 Reactor：切线程时按 registry 里的 accessor 恢复 ThreadLocal。
            // SessionAwareExecutor 那条路自己拍快照，不依赖这个开关。
            Hooks.enableAutomaticContextPropagation();
            log.info("[AgentConfig] Context propagation ready: accessors={} in global ContextRegistry; "
                            + "consumers=[Reactor automatic propagation, SessionAwareExecutor(ragRetrievalExecutor)]",
                    registry.getThreadLocalAccessors().stream()
                            .map(accessor -> String.valueOf(accessor.key()))
                            .toList());
        };
    }


    /**
     * Embedding 批处理策略。覆盖 Spring AI pgvector 自动配置提供的默认
     * {@link TokenCountBatchingStrategy}（默认仅按 token 总量分批，不限制条数）。
     *
     * <p>DashScope 的 {@code text-embedding-v4} 接口对单次 embeddings 请求有
     * "input.contents 最多 10 条" 的硬限制，超过会直接返回 HTTP 400。短文本场景下
     * 多个 chunk 的 token 总量很容易低于 token 上限却超过 10 条，因此这里先用 token
     * 策略保证不超 token 上限，再把每个子批进一步按条数切到 {@code maxBatchSize}。
     */
    @Bean
    public BatchingStrategy embeddingBatchingStrategy(
            @Value("${app.ai.embedding.max-batch-size:10}") int maxBatchSize) {
        TokenCountBatchingStrategy tokenStrategy = new TokenCountBatchingStrategy();
        return documents -> {
            List<List<Document>> result = new ArrayList<>();
            for (List<Document> tokenBatch : tokenStrategy.batch(documents)) {
                for (int i = 0; i < tokenBatch.size(); i += maxBatchSize) {
                    int end = Math.min(i + maxBatchSize, tokenBatch.size());
                    result.add(new ArrayList<>(tokenBatch.subList(i, end)));
                }
            }
            return result;
        };
    }
}
