package com.dawn.ai.config;

import io.micrometer.context.ThreadLocalAccessor;

/**
 * 把 Micrometer 的上下文传播和 {@link AiInteractionContext} 接起来，让不可变的请求快照
 * 能跨 worker 线程流转。
 *
 * <p>在 {@link AgentConfig#enableReactorContextPropagation()} 里注册到全局 {@code ContextRegistry}，
 * 不专属于 Reactor。读这个 registry 的地方都会用到它：
 * <ul>
 *   <li>Reactor 自动传播：流式 chunk 所在的 JDK HttpClient worker 线程，以及 Spring AI
 *       执行 tool callback 的 {@code boundedElastic} 线程。</li>
 *   <li>{@link SessionAwareExecutor}：{@code ragRetrievalExecutor} 的 worker 线程。</li>
 * </ul>
 * {@code subAgentExecutor} 不读 registry，改用 {@link AiInteractionContext#wrap} 手动传。
 */
public class AiInteractionContextAccessor implements ThreadLocalAccessor<AiInteractionContext.State> {

    public static final String KEY = "dawn.ai.interactionSession";

    @Override
    public Object key() {
        return KEY;
    }

    @Override
    public AiInteractionContext.State getValue() {
        return AiInteractionContext.snapshot();
    }

    @Override
    public void setValue(AiInteractionContext.State value) {
        AiInteractionContext.restore(value);
    }

    @Override
    public void setValue() {
        AiInteractionContext.clear();
    }
}
